package com.npechecker.analysis;

import com.npechecker.callgraph.CallGraphBuilder;
import com.npechecker.model.MethodSignature;
import com.npechecker.model.MethodSignature.MethodContext;
import com.npechecker.model.NullState;
import com.npechecker.model.NullState.*;
import org.apache.bcel.Const;
import org.apache.bcel.classfile.ConstantDynamic;
import org.apache.bcel.classfile.ExceptionTable;
import org.apache.bcel.classfile.JavaClass;
import org.apache.bcel.classfile.Method;
import org.apache.bcel.generic.*;

import java.util.*;

/**
 * 第 3 步：方法内控制流 + 抽象解释（JVM 槽位级操作数栈 & 局部变量表），
 * 支持 IFNULL / IFNONNULL 路径敏感精化，并识别变更指令处的空指针解引用风险。
 */
public class IntraProceduralNullAnalyzer {

    private static final String NULL_CHECK_PREDICATE_PREFIX = "null-check|";
    private static final String INSTANCEOF_PREDICATE_PREFIX = "instanceof|";

    public record StackSlot(NullState state, Integer sourceLocalSlot, int size, String valueId) {
        public StackSlot(NullState state, Integer sourceLocalSlot) {
            this(state, sourceLocalSlot, 1, null);
        }

        public StackSlot(NullState state, Integer sourceLocalSlot, int size) {
            this(state, sourceLocalSlot, size, null);
        }

        static StackSlot of(NullState state) { return new StackSlot(state, null, 1, null); }

        static StackSlot of(NullState state, int size) { return new StackSlot(state, null, size, null); }
    }

    public static final class FrameState {
        final List<StackSlot> stack;
        final Map<Integer, NullState> locals;
        final Map<Integer, String> localValueIds;
        final Map<String, NullState> valueFacts;
        final Map<String, String> phiAliases;
        boolean exceptionPath;
        boolean switchDefaultPath;

        FrameState(List<StackSlot> stack, Map<Integer, NullState> locals) {
            this(stack, locals, new HashMap<>(), new HashMap<>(), new HashMap<>(), false, false);
        }

        FrameState(List<StackSlot> stack,
                   Map<Integer, NullState> locals,
                   Map<Integer, String> localValueIds,
                   Map<String, NullState> valueFacts) {
            this(stack, locals, localValueIds, valueFacts, new HashMap<>(), false, false);
        }

        FrameState(List<StackSlot> stack,
                   Map<Integer, NullState> locals,
                   Map<Integer, String> localValueIds,
                   Map<String, NullState> valueFacts,
                   Map<String, String> phiAliases,
                   boolean exceptionPath) {
            this(stack, locals, localValueIds, valueFacts, phiAliases, exceptionPath, false);
        }

        FrameState(List<StackSlot> stack,
                   Map<Integer, NullState> locals,
                   Map<Integer, String> localValueIds,
                   Map<String, NullState> valueFacts,
                   Map<String, String> phiAliases,
                   boolean exceptionPath,
                   boolean switchDefaultPath) {
            this.stack = stack;
            this.locals = locals;
            this.localValueIds = localValueIds;
            this.valueFacts = valueFacts;
            this.phiAliases = phiAliases;
            this.exceptionPath = exceptionPath;
            this.switchDefaultPath = switchDefaultPath;
        }

        FrameState copy() {
            return new FrameState(new ArrayList<>(stack), new HashMap<>(locals),
                    new HashMap<>(localValueIds), new HashMap<>(valueFacts),
                    new HashMap<>(phiAliases), exceptionPath, switchDefaultPath);
        }

        boolean isExceptionPath() {
            return exceptionPath;
        }

        boolean isSwitchDefaultPath() {
            return switchDefaultPath;
        }

        Map<String, String> getPhiAliases() {
            return Collections.unmodifiableMap(phiAliases);
        }

        /** 将旧值号解析为合并后的规范 phi 值号。 */
        String canonicalValueId(String valueId) {
            String current = valueId;
            Set<String> seen = new HashSet<>();
            while (current != null && phiAliases.containsKey(current) && seen.add(current)) {
                current = phiAliases.get(current);
            }
            return current;
        }

        private static String phiId(String a, String b) {
            TreeSet<String> parts = new TreeSet<>();
            addPhiParts(parts, a);
            addPhiParts(parts, b);
            return "phi:" + String.join("|", parts);
        }

        private static void addPhiParts(Set<String> out, String id) {
            if (id == null) return;
            if (id.startsWith("phi:")) {
                for (String part : id.substring(4).split("\\|")) {
                    if (!part.isEmpty()) out.add(part);
                }
            } else {
                out.add(id);
            }
        }

        private String mergeValueIds(String existing, String incoming, FrameState other) {
            if (Objects.equals(existing, incoming)) return existing;
            if (existing == null || incoming == null) return null;
            String merged = phiId(existing, incoming);
            recordAlias(existing, merged);
            recordAlias(incoming, merged);
            NullState joined = NullState.join(valueFacts.get(existing), other.valueFacts.get(incoming));
            if (joined != null) valueFacts.put(merged, joined);
            return merged;
        }

        private void recordAlias(String source, String target) {
            String current = phiAliases.get(source);
            phiAliases.put(source, current == null ? target : phiId(current, target));
        }

        void push(StackSlot slot) {
            stack.add(slot);
        }

        void pushState(NullState state) {
            stack.add(StackSlot.of(state));
        }

        void pushState(NullState state, int size) {
            stack.add(StackSlot.of(state, size));
        }

        StackSlot pop() {
            if (stack.isEmpty()) {
                throw new IllegalStateException("Operand stack underflow during nullness analysis");
            }
            return stack.remove(stack.size() - 1);
        }

        void popSlots(int slotCount) {
            int poppedSlots = 0;
            while (poppedSlots < slotCount) {
                poppedSlots += pop().size();
            }
            if (poppedSlots != slotCount) {
                throw new IllegalStateException("Instruction consumed an incomplete category-2 value");
            }
        }

        StackSlot peek(int depthFromTop) {
            int idx = stack.size() - 1 - depthFromTop;
            if (idx < 0 || idx >= stack.size()) return StackSlot.of(NullState.UNKNOWN);
            return stack.get(idx);
        }

        boolean mergeFrom(FrameState other) {
            if (stack.size() != other.stack.size()) {
                throw new IllegalStateException("Incompatible operand stack heights at control-flow merge: "
                        + stack.size() + " and " + other.stack.size());
            }
            boolean changed = false;
            if (other.exceptionPath && !exceptionPath) {
                exceptionPath = true;
                changed = true;
            }
            if (other.switchDefaultPath && !switchDefaultPath) {
                switchDefaultPath = true;
                changed = true;
            }
            for (Map.Entry<String, String> alias : other.phiAliases.entrySet()) {
                String existing = phiAliases.get(alias.getKey());
                String merged = existing == null ? alias.getValue() : phiId(existing, alias.getValue());
                if (!Objects.equals(existing, merged)) {
                    phiAliases.put(alias.getKey(), merged);
                    changed = true;
                }
            }
            Set<Integer> localSlots = new HashSet<>(locals.keySet());
            localSlots.addAll(other.locals.keySet());
            for (int slot : localSlots) {
                NullState existing = locals.getOrDefault(slot, NullState.UNKNOWN);
                NullState incoming = other.locals.getOrDefault(slot, NullState.UNKNOWN);
                NullState merged = NullState.join(existing, incoming);
                if (!Objects.equals(existing, merged)) {
                    locals.put(slot, merged);
                    changed = true;
                }
            }
            Set<Integer> identitySlots = new HashSet<>(localValueIds.keySet());
            identitySlots.addAll(other.localValueIds.keySet());
            for (int slot : identitySlots) {
                String existing = localValueIds.get(slot);
                String incoming = other.localValueIds.get(slot);
                if (Objects.equals(existing, incoming)) continue;
                String merged = mergeValueIds(existing, incoming, other);
                if (merged == null) {
                    if (localValueIds.remove(slot) != null) changed = true;
                } else {
                    if (!merged.equals(existing)) changed = true;
                    localValueIds.put(slot, merged);
                }
            }
            Set<String> factIds = new HashSet<>(valueFacts.keySet());
            factIds.retainAll(other.valueFacts.keySet());
            if (valueFacts.keySet().removeIf(valueId -> !factIds.contains(valueId))) changed = true;
            for (String valueId : factIds) {
                NullState existing = valueFacts.get(valueId);
                NullState incoming = other.valueFacts.get(valueId);
                NullState merged = NullState.join(existing, incoming);
                if (!Objects.equals(existing, merged)) {
                    valueFacts.put(valueId, merged);
                    changed = true;
                }
            }
            // 合并操作数栈
            for (int i = 0; i < stack.size(); i++) {
                StackSlot cur = stack.get(i);
                StackSlot inc = other.stack.get(i);
                if (cur.size() != inc.size()) {
                    throw new IllegalStateException("Incompatible operand stack value widths at control-flow merge");
                }
                NullState merged = NullState.join(cur.state(), inc.state());
                Integer mergedSlot = Objects.equals(cur.sourceLocalSlot(), inc.sourceLocalSlot())
                        ? cur.sourceLocalSlot() : null;
                String mergedValueId = Objects.equals(cur.valueId(), inc.valueId())
                        ? cur.valueId() : mergeValueIds(cur.valueId(), inc.valueId(), other);
                if (!Objects.equals(cur.state(), merged) || !Objects.equals(cur.sourceLocalSlot(), mergedSlot)
                        || !Objects.equals(cur.valueId(), mergedValueId)) {
                    stack.set(i, new StackSlot(merged, mergedSlot, cur.size(), mergedValueId));
                    changed = true;
                }
            }
            return changed;
        }
    }

    public record DerefCandidate(
            InstructionHandle handle,
            int lineNumber,
            String instructionText,
            NullState targetState,
            boolean unconditionalDeref,
            int pathComplexity,
            boolean weakEvidence,
            String weakEvidenceReason
    ) {
        public DerefCandidate(InstructionHandle handle,
                              int lineNumber,
                              String instructionText,
                              NullState targetState) {
            this(handle, lineNumber, instructionText, targetState, false, 0, false, null);
        }

        public DerefCandidate(InstructionHandle handle,
                              int lineNumber,
                              String instructionText,
                              NullState targetState,
                              boolean unconditionalDeref,
                              int pathComplexity,
                              boolean weakEvidence) {
            this(handle, lineNumber, instructionText, targetState,
                    unconditionalDeref, pathComplexity, weakEvidence, null);
        }
    }

    /** 冗余 null 比较候选，对应 FindBugs 的 RCN_* 模式。 */
    public record RedundantCheckCandidate(
            InstructionHandle handle,
            int lineNumber,
            String instructionText,
            String kind
    ) {}

    /** 注解/类型契约违背候选，对应 FindBugs 的 NP_NONNULL_* / NP_*_RETURN_NULL 模式。 */
    public record ContractViolationCandidate(
            InstructionHandle handle,
            int lineNumber,
            String instructionText,
            String kind
    ) {}

    private record ExceptionTypeSet(Set<String> types, boolean unknown) {}

    private final CallGraphBuilder callGraph;
    private final Map<MethodContext, Map<InstructionHandle, FrameState>> analysisCache = new IdentityHashMap<>();
    private final Map<MethodContext, NullState> returnSummaryCache = new IdentityHashMap<>();
    private final Map<MethodContext, UnconditionalDerefAnalyzer> derefAnalyzerCache = new IdentityHashMap<>();

    private UnconditionalDerefAnalyzer derefAnalyzer(MethodContext ctx) {
        return derefAnalyzerCache.computeIfAbsent(ctx, key -> new UnconditionalDerefAnalyzer(this, key));
    }

    /** 供摘要构建使用：判断形参在方法内是否沿所有正常路径必然被解引用。 */
    public boolean isParameterUnconditionallyDereferenced(MethodContext ctx, int paramIndex) {
        InstructionList il = ctx.getInstructionList();
        if (il == null || il.isEmpty()) return false;
        return derefAnalyzer(ctx).isUnconditionallyDereferenced(il.getStart(), "param:" + paramIndex);
    }

    public IntraProceduralNullAnalyzer() {
        this(null);
    }

    public IntraProceduralNullAnalyzer(CallGraphBuilder callGraph) {
        this.callGraph = callGraph;
    }

    /**
     * 运行方法内数据流分析，返回每条指令执行前的 FrameState 快照。
     */
    public Map<InstructionHandle, FrameState> analyze(MethodContext ctx) {
        return analysisCache.computeIfAbsent(ctx, this::runDataflow);
    }

    private Map<InstructionHandle, FrameState> runDataflow(MethodContext ctx) {
        InstructionList il = ctx.getInstructionList();
        if (il == null || il.isEmpty()) return Map.of();

        ConstantPoolGen cpg = ctx.getCpg();
        MethodGen mg = ctx.getMethodGen();

        Map<InstructionHandle, FrameState> inStates = new LinkedHashMap<>();
        InstructionHandle entry = il.getStart();
        inStates.put(entry, createInitialFrame(ctx));

        Deque<InstructionHandle> worklist = new ArrayDeque<>();
        Set<InstructionHandle> inQueue = new HashSet<>();
        worklist.add(entry);
        inQueue.add(entry);

        while (!worklist.isEmpty()) {
            InstructionHandle ih = worklist.poll();
            inQueue.remove(ih);

            FrameState state = inStates.get(ih);
            if (state == null) continue;

            FrameState nextState = state.copy();
            Instruction inst = ih.getInstruction();

            propagateExceptionHandlers(ih, state, ctx, inStates, worklist, inQueue);

            // Refine locals for null comparisons before propagating each branch.
            if (inst instanceof IFNULL || inst instanceof IFNONNULL) {
                StackSlot tested = nextState.pop();
                InstructionHandle target = ((BranchInstruction) inst).getTarget();
                InstructionHandle fallThrough = ih.getNext();

                boolean branchIsNull = inst instanceof IFNULL;
                FrameState branchState = nextState.copy();
                FrameState fallState = nextState.copy();
                refineLocal(branchState, tested, branchIsNull);
                refineLocal(fallState, tested, !branchIsNull);
                branchState = downgraded(branchState);
                fallState = downgraded(fallState);
                boolean knownNull = tested.state() instanceof DefiniteNull;
                boolean knownNonNull = tested.state().isDefinitelyNonNull();
                if (!((branchIsNull && knownNonNull) || (!branchIsNull && knownNull))) {
                    propagate(target, branchState, inStates, worklist, inQueue);
                }
                if (fallThrough != null
                        && !((branchIsNull && knownNull) || (!branchIsNull && knownNonNull))) {
                    propagate(fallThrough, fallState, inStates, worklist, inQueue);
                }
                continue;
            }

            if (inst instanceof IF_ACMPEQ || inst instanceof IF_ACMPNE) {
                StackSlot right = nextState.pop();
                StackSlot left = nextState.pop();
                InstructionHandle target = ((BranchInstruction) inst).getTarget();
                InstructionHandle fallThrough = ih.getNext();
                boolean branchIsEqual = inst instanceof IF_ACMPEQ;

                FrameState branchState = nextState.copy();
                FrameState fallState = nextState.copy();
                refineComparedNull(branchState, left, right, branchIsEqual);
                refineComparedNull(fallState, left, right, !branchIsEqual);
                branchState = downgraded(branchState);
                fallState = downgraded(fallState);
                Boolean knownEqual = knownReferenceEquality(left, right);
                if (knownEqual == null || knownEqual == branchIsEqual) {
                    propagate(target, branchState, inStates, worklist, inQueue);
                }
                if (fallThrough != null && (knownEqual == null || knownEqual != branchIsEqual)) {
                    propagate(fallThrough, fallState, inStates, worklist, inQueue);
                }
                continue;
            }

            if ((inst instanceof IFEQ || inst instanceof IFNE)
                    && refineBooleanPredicateBranch(ih, inst, nextState, inStates, worklist, inQueue)) {
                continue;
            }

            // 模拟普通指令转移
            transfer(ih, inst, nextState, ctx);

            // 成功解引用本身即是非空断言（NO_KABOOM_NN 语义）；monitor 指令保留独立风险判定
            StackSlot dereferenced = dereferencedSlot(inst, state, cpg);
            if (dereferenced != null && !(inst instanceof MONITORENTER)
                    && !(inst instanceof MONITOREXIT)) {
                refineTo(nextState, dereferenced,
                        new NullState.NonNullAfterDeref(ih.getPosition()));
            }

            // 分发后继边
            if (inst instanceof GotoInstruction gotoInst) {
                propagate(gotoInst.getTarget(), nextState, inStates, worklist, inQueue);
            } else if (inst instanceof Select selectInst) {
                FrameState splitState = downgraded(nextState);
                for (InstructionHandle target : selectInst.getTargets()) {
                    propagate(target, splitState, inStates, worklist, inQueue);
                }
                if (selectInst.getTarget() != null) {
                    // switch default 按 FindBugs 约定视为弱证据路径
                    propagate(selectInst.getTarget(), weakEvidence(splitState), inStates, worklist, inQueue);
                }
            } else if (inst instanceof BranchInstruction branchInst) {
                FrameState splitState = downgraded(nextState);
                propagate(branchInst.getTarget(), splitState, inStates, worklist, inQueue);
                if (ih.getNext() != null) {
                    propagate(ih.getNext(), splitState, inStates, worklist, inQueue);
                }
            } else if (!(inst instanceof ReturnInstruction) && !(inst instanceof ATHROW)) {
                if (ih.getNext() != null) {
                    propagate(ih.getNext(), nextState, inStates, worklist, inQueue);
                }
            }
        }
        return inStates;
    }

    private void propagateExceptionHandlers(InstructionHandle handle,
                                            FrameState state,
                                            MethodContext context,
                                            Map<InstructionHandle, FrameState> inStates,
                                            Deque<InstructionHandle> worklist,
                                            Set<InstructionHandle> inQueue) {
        if (!(handle.getInstruction() instanceof ExceptionThrower)) return;
        int position = handle.getPosition();
        for (CodeExceptionGen handler : context.getMethodGen().getExceptionHandlers()) {
            if (position < handler.getStartPC().getPosition() || position > handler.getEndPC().getPosition()) {
                continue;
            }
            if (!mayReachHandler(handle.getInstruction(), handler, context)) continue;
            FrameState exceptionalState = state.copy();
            exceptionalState.exceptionPath = true;
            exceptionalState.stack.clear();
            exceptionalState.valueFacts.clear();
            exceptionalState.pushState(NullState.DEFINITE_NON_NULL);
            propagate(handler.getHandlerPC(), exceptionalState, inStates, worklist, inQueue);
        }
    }

    private boolean mayReachHandler(Instruction instruction,
                                    CodeExceptionGen handler,
                                    MethodContext context) {
        ObjectType catchType = handler.getCatchType();
        if (catchType == null) return true;
        String catchTypeName = catchType.getClassName();
        Class<?> catchClass = loadExceptionClass(catchTypeName);
        ExceptionTypeSet thrownTypes = possibleExceptionTypes(instruction, context);
        if (thrownTypes.unknown() || thrownTypes.types().isEmpty()) return true;

        for (String thrownName : thrownTypes.types()) {
            Class<?> thrownClass = loadExceptionClass(thrownName);
            if (exceptionTypesMayMatch(catchTypeName, catchClass, thrownName, thrownClass)) return true;
        }
        return false;
    }

    private boolean exceptionTypesMayMatch(String catchTypeName,
                                           Class<?> catchClass,
                                           String thrownTypeName,
                                           Class<?> thrownClass) {
        if (catchClass != null && thrownClass != null) {
            return catchClass.isAssignableFrom(thrownClass) || thrownClass.isAssignableFrom(catchClass);
        }
        return callGraph == null
                || callGraph.exceptionTypesMayMatch(catchTypeName, thrownTypeName).orElse(true);
    }

    private ExceptionTypeSet possibleExceptionTypes(Instruction instruction, MethodContext context) {
        Set<String> types = new HashSet<>();
        for (Class<?> exceptionType : ((ExceptionThrower) instruction).getExceptions()) {
            types.add(exceptionType.getName());
        }
        if (!(instruction instanceof InvokeInstruction invoke)) {
            return new ExceptionTypeSet(types, false);
        }

        types.add(RuntimeException.class.getName());
        types.add(Error.class.getName());
        if (callGraph == null) return new ExceptionTypeSet(types, true);

        MethodSignature signature = new MethodSignature(
                invoke.getClassName(context.getCpg()),
                invoke.getMethodName(context.getCpg()),
                invoke.getSignature(context.getCpg()));
        List<MethodContext> targets = instruction instanceof INVOKEVIRTUAL || instruction instanceof INVOKEINTERFACE
                ? callGraph.getPotentialCallees(signature)
                : Optional.ofNullable(callGraph.getMethodContext(signature)).stream().toList();
        if (targets.isEmpty()) return new ExceptionTypeSet(types, true);

        for (MethodContext target : targets) {
            ExceptionTable declaredExceptions = target.getMethod().getExceptionTable();
            if (declaredExceptions != null) {
                types.addAll(Arrays.asList(declaredExceptions.getExceptionNames()));
            }
        }
        return new ExceptionTypeSet(types, false);
    }

    private Class<?> loadExceptionClass(String className) {
        try {
            return Class.forName(className, false, getClass().getClassLoader());
        } catch (ClassNotFoundException ignored) {
            return null;
        }
    }

    private void refineLocal(FrameState frame, StackSlot value, boolean isNull) {
        refineTo(frame, value, isNull ? NullState.DEFINITE_NULL : NullState.DEFINITE_NON_NULL);
    }

    private void refineTo(FrameState frame, StackSlot value, NullState refined) {
        if (value.sourceLocalSlot() != null) {
            frame.locals.put(value.sourceLocalSlot(), refined);
        }
        if (value.valueId() != null) {
            frame.valueFacts.put(value.valueId(), refined);
            for (Map.Entry<Integer, String> local : frame.localValueIds.entrySet()) {
                if (value.valueId().equals(local.getValue())) {
                    frame.locals.put(local.getKey(), refined);
                }
            }
        }
    }

    private void refineComparedNull(FrameState frame, StackSlot left, StackSlot right, boolean equal) {
        if (left.state() instanceof DefiniteNull) {
            refineLocal(frame, right, equal);
        } else if (right.state() instanceof DefiniteNull) {
            refineLocal(frame, left, equal);
        } else if (equal && left.state().isDefinitelyNonNull()) {
            refineLocal(frame, right, false);
        } else if (equal && right.state().isDefinitelyNonNull()) {
            refineLocal(frame, left, false);
        }
    }

    private Boolean knownReferenceEquality(StackSlot left, StackSlot right) {
        if (left.state() instanceof DefiniteNull && right.state() instanceof DefiniteNull) return true;
        if ((left.state() instanceof DefiniteNull && right.state().isDefinitelyNonNull())
                || (right.state() instanceof DefiniteNull && left.state().isDefinitelyNonNull())) {
            return false;
        }
        if (left.valueId() != null && left.valueId().equals(right.valueId())) return true;
        if (left.sourceLocalSlot() != null && left.sourceLocalSlot().equals(right.sourceLocalSlot())) return true;
        return null;
    }

    private boolean refineBooleanPredicateBranch(InstructionHandle handle,
                                                 Instruction instruction,
                                                 FrameState frame,
                                                 Map<InstructionHandle, FrameState> inStates,
                                                 Deque<InstructionHandle> worklist,
                                                 Set<InstructionHandle> inQueue) {
        StackSlot predicate = frame.peek(0);
        String predicateId = predicate.valueId();
        if (predicateId == null) return false;
        if (predicateId.startsWith(INSTANCEOF_PREDICATE_PREFIX)) {
            return propagateInstanceOfBranch(handle, instruction, frame, predicateId,
                    inStates, worklist, inQueue);
        }
        if (!predicateId.startsWith(NULL_CHECK_PREDICATE_PREFIX)) return false;

        int separator = predicateId.indexOf('|', NULL_CHECK_PREDICATE_PREFIX.length());
        if (separator < 0) return false;
        boolean trueMeansNull = predicateId.substring(NULL_CHECK_PREDICATE_PREFIX.length(), separator)
                .equals("null");
        String source = predicateId.substring(separator + 1);
        StackSlot sourceValue = predicateSource(source);
        if (sourceValue == null) return false;

        frame.pop();
        FrameState branchState = frame.copy();
        FrameState fallState = frame.copy();
        boolean targetMeansTrue = instruction instanceof IFNE;
        boolean targetMeansNull = targetMeansTrue == trueMeansNull;
        refineLocal(branchState, sourceValue, targetMeansNull);
        refineLocal(fallState, sourceValue, !targetMeansNull);
        branchState = downgraded(branchState);
        fallState = downgraded(fallState);

        InstructionHandle fallThrough = handle.getNext();
        InstructionHandle target = ((BranchInstruction) instruction).getTarget();
        propagate(target, branchState, inStates, worklist, inQueue);
        if (fallThrough != null) propagate(fallThrough, fallState, inStates, worklist, inQueue);
        return true;
    }

    private boolean propagateInstanceOfBranch(InstructionHandle handle,
                                              Instruction instruction,
                                              FrameState frame,
                                              String predicateId,
                                              Map<InstructionHandle, FrameState> inStates,
                                              Deque<InstructionHandle> worklist,
                                              Set<InstructionHandle> inQueue) {
        String source = predicateId.substring(INSTANCEOF_PREDICATE_PREFIX.length());
        StackSlot sourceValue = predicateSource(source);
        if (sourceValue == null) return false;

        frame.pop();
        FrameState branchState = frame.copy();
        FrameState fallState = frame.copy();
        boolean trueBranchIsTarget = instruction instanceof IFNE;
        if (instruction instanceof IFNE) {
            refineLocal(branchState, sourceValue, false);
        } else {
            refineLocal(fallState, sourceValue, false);
        }
        branchState = downgraded(branchState);
        fallState = downgraded(fallState);
        InstructionHandle fallThrough = handle.getNext();
        InstructionHandle target = ((BranchInstruction) instruction).getTarget();
        NullState testedState = sourceState(frame, sourceValue);
        if (testedState instanceof DefiniteNull) {
            if (trueBranchIsTarget) {
                if (fallThrough != null) propagate(fallThrough, fallState, inStates, worklist, inQueue);
            } else {
                propagate(target, branchState, inStates, worklist, inQueue);
            }
        } else {
            propagate(target, branchState, inStates, worklist, inQueue);
            if (fallThrough != null) propagate(fallThrough, fallState, inStates, worklist, inQueue);
        }
        return true;
    }

    private NullState sourceState(FrameState frame, StackSlot source) {
        if (source.sourceLocalSlot() != null) {
            return frame.locals.getOrDefault(source.sourceLocalSlot(), NullState.UNKNOWN);
        }
        if (source.valueId() != null) {
            return frame.valueFacts.getOrDefault(source.valueId(), NullState.UNKNOWN);
        }
        return NullState.UNKNOWN;
    }

    private StackSlot predicateSource(String source) {
        Integer sourceSlot = null;
        String sourceValueId = null;
        if (source.startsWith("slot:")) {
            try {
                sourceSlot = Integer.parseInt(source.substring("slot:".length()));
            } catch (NumberFormatException ignored) {
                return null;
            }
        } else if (source.startsWith("id:")) {
            sourceValueId = source.substring("id:".length());
        } else {
            return null;
        }
        return new StackSlot(NullState.UNKNOWN, sourceSlot, 1, sourceValueId);
    }

    /** 控制流分叉降级：对齐 FindBugs downgradeOnControlSplit。 */
    private static FrameState downgraded(FrameState state) {
        FrameState copy = state.copy();
        copy.locals.replaceAll((slot, value) -> NullState.downgradeOnControlSplit(value));
        copy.valueFacts.replaceAll((id, value) -> NullState.downgradeOnControlSplit(value));
        for (int i = 0; i < copy.stack.size(); i++) {
            StackSlot slot = copy.stack.get(i);
            copy.stack.set(i, new StackSlot(NullState.downgradeOnControlSplit(slot.state()),
                    slot.sourceLocalSlot(), slot.size(), slot.valueId()));
        }
        return copy;
    }

    private static FrameState weakEvidence(FrameState state) {
        FrameState copy = state.copy();
        copy.switchDefaultPath = true;
        return copy;
    }

    private void propagate(InstructionHandle target,
                           FrameState outgoing,
                           Map<InstructionHandle, FrameState> inStates,
                           Deque<InstructionHandle> worklist,
                           Set<InstructionHandle> inQueue) {
        if (target == null) return;
        FrameState existing = inStates.get(target);
        if (existing == null) {
            inStates.put(target, outgoing.copy());
            if (inQueue.add(target)) worklist.add(target);
        } else if (existing.mergeFrom(outgoing)) {
            if (inQueue.add(target)) worklist.add(target);
        }
    }

    private FrameState createInitialFrame(MethodContext ctx) {
        MethodGen mg = ctx.getMethodGen();
        Map<Integer, NullState> locals = new HashMap<>();
        Map<Integer, String> localValueIds = new HashMap<>();
        int slot = 0;
        if (!mg.isStatic()) {
            locals.put(slot, NullState.DEFINITE_NON_NULL);
            localValueIds.put(slot, "this");
            slot++;
        }
        Type[] argTypes = mg.getArgumentTypes();
        for (int i = 0; i < argTypes.length; i++) {
            if (argTypes[i] instanceof ReferenceType) {
                locals.put(slot, hasNonNullParameterContract(ctx, i)
                        ? NullState.DEFINITE_NON_NULL : new FromParam(i));
                localValueIds.put(slot, "param:" + i);
            } else {
                locals.put(slot, NullState.UNKNOWN);
            }
            slot += argTypes[i].getSize();
        }
        return new FrameState(new ArrayList<>(), locals, localValueIds, new HashMap<>());
    }

    private void transfer(InstructionHandle handle, Instruction inst, FrameState frame, MethodContext ctx) {
        ConstantPoolGen cpg = ctx.getCpg();
        String instructionId = ctx.getSignature() + "@" + handle.getPosition();
        if (inst instanceof ACONST_NULL) {
            frame.push(new StackSlot(NullState.DEFINITE_NULL, null, 1, instructionId));
        } else if (inst instanceof NEW || inst instanceof NEWARRAY
                || inst instanceof ANEWARRAY || inst instanceof MULTIANEWARRAY) {
            frame.popSlots(inst.consumeStack(cpg));
            frame.valueFacts.remove(instructionId);
            frame.push(new StackSlot(NullState.DEFINITE_NON_NULL, null, 1, instructionId));
        } else if (inst instanceof LDC || inst instanceof LDC2_W) {
            Type type = ((TypedInstruction) inst).getType(cpg);
            boolean nullableDynamicConstant = inst instanceof LDC ldc
                    && cpg.getConstantPool().getConstant(ldc.getIndex()) instanceof ConstantDynamic;
            NullState state = type instanceof ReferenceType && !nullableDynamicConstant
                    ? NullState.DEFINITE_NON_NULL : NullState.UNKNOWN;
            String valueId = state instanceof DefiniteNonNull
                    ? "constant:" + inst.toString(cpg.getConstantPool()) : null;
            frame.push(new StackSlot(state, null, type.getSize(), valueId));
        } else if (inst instanceof ConstantPushInstruction constant
                && constant.getValue() instanceof Integer value) {
            frame.push(new StackSlot(NullState.UNKNOWN, null, 1, "intconst:" + value));
        } else if (inst instanceof ALOAD load) {
            NullState val = frame.locals.getOrDefault(load.getIndex(), NullState.UNKNOWN);
            frame.push(new StackSlot(val, load.getIndex(), 1, frame.localValueIds.get(load.getIndex())));
        } else if (inst instanceof ASTORE store) {
            StackSlot top = frame.pop();
            frame.locals.put(store.getIndex(), top.state());
            if (top.valueId() == null) frame.localValueIds.remove(store.getIndex());
            else frame.localValueIds.put(store.getIndex(), top.valueId());
        } else if (inst instanceof LoadInstruction load) {
            Type type = load.getType(cpg);
            NullState value = frame.locals.getOrDefault(load.getIndex(), NullState.UNKNOWN);
            frame.push(new StackSlot(value, load.getIndex(), type.getSize(),
                    frame.localValueIds.get(load.getIndex())));
        } else if (inst instanceof StoreInstruction store) {
            StackSlot value = frame.pop();
            frame.locals.put(store.getIndex(), value.state());
            if (value.valueId() == null) frame.localValueIds.remove(store.getIndex());
            else frame.localValueIds.put(store.getIndex(), value.valueId());
            if (value.size() == 2) {
                frame.locals.remove(store.getIndex() + 1);
                frame.localValueIds.remove(store.getIndex() + 1);
            }
        } else if (inst instanceof IINC increment) {
            frame.locals.remove(increment.getIndex());
            frame.localValueIds.remove(increment.getIndex());
        } else if (inst instanceof DUP) {
            StackSlot value1 = frame.pop();
            requireSize(value1, 1);
            frame.push(value1);
            frame.push(value1);
        } else if (inst instanceof DUP_X1) {
            StackSlot value1 = frame.pop();
            StackSlot value2 = frame.pop();
            requireSize(value1, 1);
            requireSize(value2, 1);
            frame.push(value1);
            frame.push(value2);
            frame.push(value1);
        } else if (inst instanceof DUP_X2) {
            StackSlot value1 = frame.pop();
            StackSlot value2 = frame.pop();
            requireSize(value1, 1);
            if (value2.size() == 2) {
                frame.push(value1);
                frame.push(value2);
                frame.push(value1);
            } else {
                StackSlot value3 = frame.pop();
                requireSize(value3, 1);
                frame.push(value1);
                frame.push(value3);
                frame.push(value2);
                frame.push(value1);
            }
        } else if (inst instanceof DUP2) {
            StackSlot value1 = frame.pop();
            if (value1.size() == 2) {
                frame.push(value1);
                frame.push(value1);
            } else {
                StackSlot value2 = frame.pop();
                requireSize(value2, 1);
                frame.push(value2);
                frame.push(value1);
                frame.push(value2);
                frame.push(value1);
            }
        } else if (inst instanceof DUP2_X1) {
            StackSlot value1 = frame.pop();
            if (value1.size() == 2) {
                StackSlot value2 = frame.pop();
                requireSize(value2, 1);
                frame.push(value1);
                frame.push(value2);
                frame.push(value1);
            } else {
                StackSlot value2 = frame.pop();
                StackSlot value3 = frame.pop();
                requireSize(value2, 1);
                requireSize(value3, 1);
                frame.push(value2);
                frame.push(value1);
                frame.push(value3);
                frame.push(value2);
                frame.push(value1);
            }
        } else if (inst instanceof DUP2_X2) {
            StackSlot value1 = frame.pop();
            if (value1.size() == 2) {
                StackSlot value2 = frame.pop();
                if (value2.size() == 2) {
                    frame.push(value1);
                    frame.push(value2);
                    frame.push(value1);
                } else {
                    StackSlot value3 = frame.pop();
                    requireSize(value3, 1);
                    frame.push(value1);
                    frame.push(value3);
                    frame.push(value2);
                    frame.push(value1);
                }
            } else {
                StackSlot value2 = frame.pop();
                requireSize(value2, 1);
                StackSlot value3 = frame.pop();
                if (value3.size() == 2) {
                    frame.push(value2);
                    frame.push(value1);
                    frame.push(value3);
                    frame.push(value2);
                    frame.push(value1);
                } else {
                    StackSlot value4 = frame.pop();
                    requireSize(value4, 1);
                    frame.push(value2);
                    frame.push(value1);
                    frame.push(value4);
                    frame.push(value3);
                    frame.push(value2);
                    frame.push(value1);
                }
            }
        } else if (inst instanceof POP) {
            requireSize(frame.pop(), 1);
        } else if (inst instanceof POP2) {
            StackSlot value1 = frame.pop();
            if (value1.size() == 1) requireSize(frame.pop(), 1);
        } else if (inst instanceof SWAP) {
            StackSlot value1 = frame.pop();
            StackSlot value2 = frame.pop();
            requireSize(value1, 1);
            requireSize(value2, 1);
            frame.push(value1);
            frame.push(value2);
        } else if (inst instanceof INSTANCEOF) {
            StackSlot tested = frame.pop();
            String source = predicateSourceId(tested);
            frame.push(new StackSlot(NullState.UNKNOWN, null, 1,
                    source == null ? null : INSTANCEOF_PREDICATE_PREFIX + source));
        } else if (inst instanceof CHECKCAST) {
            // CHECKCAST 保持栈顶引用空值状态不变
        } else if (inst instanceof GETFIELD gf) {
            StackSlot receiver = frame.pop();
            String valueId = fieldValueId(receiver.valueId(), gf.getClassName(cpg), gf.getFieldName(cpg));
            NullState res = NullState.UNKNOWN;
            if (gf.getType(cpg) instanceof ReferenceType) {
                res = frame.valueFacts.get(valueId);
                if (res == null) {
                    res = fieldContractState(gf.getClassName(cpg), gf.getFieldName(cpg),
                            gf.getType(cpg).getSignature());
                }
                if (res == null) res = new FromField(gf.getClassName(cpg), gf.getFieldName(cpg));
            }
            frame.push(new StackSlot(res, null, gf.getType(cpg).getSize(), valueId));
        } else if (inst instanceof GETSTATIC gs) {
            String valueId = staticFieldValueId(gs.getClassName(cpg), gs.getFieldName(cpg));
            NullState res = NullState.UNKNOWN;
            if (gs.getType(cpg) instanceof ReferenceType) {
                res = frame.valueFacts.get(valueId);
                if (res == null) {
                    res = fieldContractState(gs.getClassName(cpg), gs.getFieldName(cpg),
                            gs.getType(cpg).getSignature());
                }
                if (res == null) res = new FromStaticField(gs.getClassName(cpg), gs.getFieldName(cpg));
            }
            frame.push(new StackSlot(res, null, gs.getType(cpg).getSize(), valueId));
        } else if (inst instanceof AALOAD) {
            StackSlot index = frame.pop();
            StackSlot array = frame.pop();
            String elementId = arrayElementValueId(array.valueId(), index.valueId());
            NullState elementState = elementId == null
                    ? NullState.UNKNOWN : frame.valueFacts.getOrDefault(elementId, NullState.UNKNOWN);
            frame.push(new StackSlot(elementState, null, 1, elementId));
        } else if (inst instanceof AASTORE) {
            StackSlot value = frame.pop();
            StackSlot index = frame.pop();
            StackSlot array = frame.pop();
            if (array.valueId() != null) {
                String elementId = arrayElementValueId(array.valueId(), index.valueId());
                if (elementId == null) {
                    invalidateArrayElements(frame, array.valueId());
                } else if (value.state() instanceof Unknown) {
                    frame.valueFacts.remove(elementId);
                } else {
                    frame.valueFacts.put(elementId, value.state());
                }
            }
        } else if (inst instanceof PUTFIELD putField) {
            StackSlot value = frame.pop();
            StackSlot receiver = frame.pop();
            invalidateValuePath(frame, fieldValueId(receiver.valueId(),
                    putField.getClassName(cpg), putField.getFieldName(cpg)));
        } else if (inst instanceof PUTSTATIC putStatic) {
            frame.pop();
            invalidateValuePath(frame, staticFieldValueId(
                    putStatic.getClassName(cpg), putStatic.getFieldName(cpg)));
        } else if (inst instanceof InvokeInstruction invoke) {
            Type[] argumentTypes = invoke.getArgumentTypes(cpg);
            MethodSignature callee = new MethodSignature(
                    invoke.getClassName(cpg), invoke.getMethodName(cpg), invoke.getSignature(cpg));
            List<NullState> argumentStates = new ArrayList<>(argumentTypes.length);
            for (int i = 0; i < argumentTypes.length; i++) {
                argumentStates.add(frame.peek(argumentTypes.length - i - 1).state());
            }
            StackSlot nullCheckArgument = argumentTypes.length == 1
                    && argumentTypes[0] instanceof ReferenceType ? frame.peek(0) : null;
            int consumedSlots = invoke.consumeStack(cpg);
            int poppedSlots = 0;
            List<StackSlot> consumedValues = new ArrayList<>();
            while (poppedSlots < consumedSlots) {
                StackSlot value = frame.pop();
                consumedValues.add(value);
                poppedSlots += value.size();
            }
            if (poppedSlots != consumedSlots) {
                throw new IllegalStateException("Invocation consumed an incomplete category-2 value");
            }
            if (!isKnownNonMutatingCall(callee)) {
                for (StackSlot value : consumedValues) {
                    if (value.valueId() != null) invalidateReceiverFields(frame, value.valueId());
                }
                frame.valueFacts.keySet().removeIf(valueId -> valueId.startsWith("static:")
                        || valueId.startsWith("array-element:"));
            }
            Type retType = invoke.getReturnType(cpg);
            if (!Type.VOID.equals(retType)) {
                NullState res;
                if (retType instanceof ReferenceType) {
                    String libraryNullable = nullableLibraryMethod(callee);
                    res = libraryNullable != null
                            ? new NullState.FromLibraryNullable(libraryNullable)
                            : isRequireNonNull(callee)
                            ? NullState.DEFINITE_NON_NULL
                            : new FromCall(callee, argumentStates,
                            inst instanceof INVOKEVIRTUAL || inst instanceof INVOKEINTERFACE);
                    frame.valueFacts.remove(instructionId);
                    frame.push(new StackSlot(res, null, retType.getSize(), instructionId));
                } else {
                    String nullCheckPredicate = Type.BOOLEAN.equals(retType) && nullCheckArgument != null
                            ? nullCheckPredicateId(callee, nullCheckArgument) : null;
                    if (nullCheckPredicate != null) {
                        frame.push(new StackSlot(NullState.UNKNOWN, null, retType.getSize(), nullCheckPredicate));
                    } else {
                        res = NullState.UNKNOWN;
                        frame.pushState(res, retType.getSize());
                    }
                }
            }
        } else {
            frame.popSlots(Math.max(0, inst.consumeStack(cpg)));
            int producedSlots = Math.max(0, inst.produceStack(cpg));
            if (producedSlots > 0) {
                int size = producedSlots;
                if (inst instanceof TypedInstruction typed) {
                    int typeSize = typed.getType(cpg).getSize();
                    if (typeSize == producedSlots) size = typeSize;
                }
                frame.pushState(NullState.UNKNOWN, size);
            }
        }
    }

    private static String nullableLibraryMethod(MethodSignature signature) {
        String owner = signature.getClassName();
        String name = signature.getMethodName();
        String descriptor = signature.getDescriptor();

        if ("readLine".equals(name) && "()Ljava/lang/String;".equals(descriptor)
                && (owner.equals("java.io.BufferedReader")
                || owner.equals("java.io.LineNumberReader")
                || owner.equals("java.io.StringReader")
                || owner.equals("java.io.CharArrayReader"))) {
            return "READLINE";
        }
        if ("clone".equals(name) && "()Ljava/lang/Object;".equals(descriptor)
                && !owner.equals("java.lang.Object")) {
            return "CLONE";
        }
        if ("toString".equals(name) && "()Ljava/lang/String;".equals(descriptor)
                && !owner.equals("java.lang.String")
                && !owner.equals("java.lang.StringBuilder")
                && !owner.equals("java.lang.StringBuffer")) {
            return "TOSTRING";
        }
        return null;
    }

    private boolean isRequireNonNull(MethodSignature signature) {
        return "java.util.Objects".equals(signature.getClassName())
                && "requireNonNull".equals(signature.getMethodName());
    }

    private boolean isKnownNonMutatingCall(MethodSignature signature) {
        if (!"java.util.Objects".equals(signature.getClassName())) return false;
        return switch (signature.getMethodName()) {
            case "isNull" -> "(Ljava/lang/Object;)Z".equals(signature.getDescriptor());
            case "nonNull" -> "(Ljava/lang/Object;)Z".equals(signature.getDescriptor());
            case "requireNonNull" -> "(Ljava/lang/Object;)Ljava/lang/Object;".equals(signature.getDescriptor())
                    || "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;".equals(signature.getDescriptor());
            default -> false;
        };
    }

    private String nullCheckPredicateId(MethodSignature signature, StackSlot argument) {
        if (!"java.util.Objects".equals(signature.getClassName())
                || !("isNull".equals(signature.getMethodName())
                || "nonNull".equals(signature.getMethodName()))) {
            return null;
        }
        String source = predicateSourceId(argument);
        if (source == null) return null;
        boolean trueMeansNull = "isNull".equals(signature.getMethodName());
        return NULL_CHECK_PREDICATE_PREFIX + (trueMeansNull ? "null" : "nonnull") + "|" + source;
    }

    private String predicateSourceId(StackSlot value) {
        return value.valueId() == null
                ? value.sourceLocalSlot() == null ? null : "slot:" + value.sourceLocalSlot()
                : "id:" + value.valueId();
    }

    private String fieldValueId(String receiverId, String ownerClass, String fieldName) {
        return receiverId == null ? null : "field:" + receiverId + "." + ownerClass + "." + fieldName;
    }

    private String staticFieldValueId(String ownerClass, String fieldName) {
        return "static:" + ownerClass + "." + fieldName;
    }

    private NullState fieldContractState(String ownerClass, String fieldName, String fieldDescriptor) {
        if (callGraph == null) return null;
        return callGraph.getFieldDeclaration(ownerClass, fieldName, fieldDescriptor)
                .map(declaration -> {
                    if (NullnessAnnotations.hasNullableFieldContract(declaration.field())) {
                        return NullState.MAYBE_NULL;
                    }
                    return NullnessAnnotations.hasNonNullFieldContract(
                            declaration.field(), declaration.declaringClass(), declaration.packageNullMarked())
                            ? NullState.DEFINITE_NON_NULL : null;
                })
                .orElse(null);
    }

    private String arrayElementValueId(String arrayId, String indexId) {
        return arrayId == null || indexId == null ? null : "array-element:" + arrayId + "[" + indexId + "]";
    }

    private void invalidateArrayElements(FrameState frame, String arrayId) {
        String prefix = "array-element:" + arrayId + "[";
        frame.valueFacts.keySet().removeIf(valueId -> valueId.startsWith(prefix));
    }

    private void invalidateValuePath(FrameState frame, String valueId) {
        if (valueId != null) {
            frame.valueFacts.keySet().removeIf(candidate ->
                    candidate.equals(valueId) || candidate.startsWith(valueId + "."));
        }
    }

    private void invalidateReceiverFields(FrameState frame, String receiverId) {
        String prefix = "field:" + receiverId + ".";
        frame.valueFacts.keySet().removeIf(valueId -> valueId.startsWith(prefix));
    }

    private void requireSize(StackSlot value, int expectedSize) {
        if (value.size() != expectedSize) {
            throw new IllegalStateException("Invalid category-" + value.size()
                    + " value for category-" + expectedSize + " stack operation");
        }
    }

    /**
     * 在变更指令集合中检查所有解引用点（Dereference Sites）的空指针风险。
     */
    public List<DerefCandidate> findDereferenceRisks(MethodContext ctx, Set<InstructionHandle> changedHandles) {
        Map<InstructionHandle, FrameState> frames = analyze(ctx);
        ConstantPoolGen cpg = ctx.getCpg();
        UnconditionalDerefAnalyzer derefAnalyzer = derefAnalyzer(ctx);
        List<DerefCandidate> risks = new ArrayList<>();

        for (InstructionHandle ih : changedHandles) {
            FrameState frame = frames.get(ih);
            if (frame == null) continue;

            Instruction inst = ih.getInstruction();
            NullState targetState = extractDereferencedState(inst, frame, cpg);
            if (targetState == null || !targetState.isPotentiallyRisky()) continue;

            boolean unconditional = derefAnalyzer.isOnAllPaths(ih);
            int pathComplexity = targetState instanceof NullState.MaybeNullOnComplexPath complex
                    ? complex.depth()
                    : (targetState instanceof NullState.MaybeNull ? 1 : 0);
            String weakReason = null;
            if (frame.isExceptionPath()) weakReason = "EXCEPTION_PATH";
            else if (frame.isSwitchDefaultPath()) weakReason = "SWITCH_DEFAULT";
            else if (isInsideNullCatch(ctx, ih)) weakReason = "NULL_CATCH";
            else if (hasManyPrecedingNullTests(ctx, ih)) weakReason = "MANY_NULL_TESTS";
            risks.add(new DerefCandidate(ih, ctx.getLineNumber(ih), inst.toString(cpg.getConstantPool()),
                    targetState, unconditional, pathComplexity, weakReason != null, weakReason));
        }
        return risks;
    }

    /** 与 null 已知状态矛盾的比较，对应 FindBugs 的 RCN_* 模式。 */
    public List<RedundantCheckCandidate> findRedundantNullChecks(MethodContext ctx,
                                                                 Set<InstructionHandle> changedHandles) {
        Map<InstructionHandle, FrameState> frames = analyze(ctx);
        ConstantPoolGen cpg = ctx.getCpg();
        List<RedundantCheckCandidate> checks = new ArrayList<>();
        for (InstructionHandle ih : changedHandles) {
            FrameState frame = frames.get(ih);
            if (frame == null) continue;
            Instruction inst = ih.getInstruction();
            String kind = null;
            if (inst instanceof IFNULL || inst instanceof IFNONNULL) {
                NullState state = frame.peek(0).state();
                if (state instanceof DefiniteNull) {
                    kind = "NULL_VALUE";
                } else if (state.isDefinitelyNonNull()) {
                    kind = state.wouldHaveBeenAKaboom() ? "WOULD_HAVE_BEEN_A_NPE" : "NONNULL_VALUE";
                }
            } else if (inst instanceof IF_ACMPEQ || inst instanceof IF_ACMPNE) {
                StackSlot left = frame.peek(1);
                StackSlot right = frame.peek(0);
                boolean involvesNull = left.state() instanceof DefiniteNull
                        || right.state() instanceof DefiniteNull;
                if (involvesNull && knownReferenceEquality(left, right) != null) {
                    kind = left.state() instanceof DefiniteNull && right.state() instanceof DefiniteNull
                            ? "TWO_NULL_VALUES" : "NULL_AND_NONNULL";
                }
            }
            if (kind != null) {
                checks.add(new RedundantCheckCandidate(ih, ctx.getLineNumber(ih),
                        inst.toString(cpg.getConstantPool()), kind));
            }
        }
        return checks;
    }

    /** 检查 @Nonnull 参数/字段/返回值契约与 Boolean/Optional 返回 null。 */
    public List<ContractViolationCandidate> findContractViolations(MethodContext ctx,
                                                                   Set<InstructionHandle> changedHandles) {
        Map<InstructionHandle, FrameState> frames = analyze(ctx);
        ConstantPoolGen cpg = ctx.getCpg();
        List<ContractViolationCandidate> violations = new ArrayList<>();
        if (callGraph == null) return violations;

        for (InstructionHandle ih : changedHandles) {
            FrameState frame = frames.get(ih);
            if (frame == null) continue;
            Instruction inst = ih.getInstruction();
            String kind = null;

            if (inst instanceof ARETURN) {
                NullState returned = frame.peek(0).state();
                if (returned instanceof DefiniteNull || returned instanceof MaybeNull) {
                    Type returnType = ctx.getMethodGen().getReturnType();
                    if (isBoxedBooleanType(returnType)) {
                        kind = "BOOLEAN_RETURN_NULL";
                    } else if (isOptionalType(returnType)) {
                        kind = "OPTIONAL_RETURN_NULL";
                    } else if (hasNonNullReturnContract(ctx)) {
                        kind = "NONNULL_RETURN_VIOLATION";
                    }
                }
            } else if (inst instanceof PUTFIELD || inst instanceof PUTSTATIC) {
                NullState stored = frame.peek(0).state();
                if (stored instanceof DefiniteNull || stored instanceof MaybeNull) {
                    FieldOrMethod field = (FieldOrMethod) inst;
                    String owner = field.getClassName(cpg);
                    String name = field.getName(cpg);
                    String descriptor = field.getSignature(cpg);
                    CallGraphBuilder.FieldDeclaration declaration =
                            callGraph.getFieldDeclaration(owner, name, descriptor).orElse(null);
                    if (declaration != null && NullnessAnnotations.hasNonNullFieldContract(
                            declaration.field(), declaration.declaringClass(), declaration.packageNullMarked())) {
                        kind = "STORE_INTO_NONNULL_FIELD";
                    }
                }
            } else if (inst instanceof InvokeInstruction invoke) {
                MethodSignature callee = new MethodSignature(
                        invoke.getClassName(cpg), invoke.getMethodName(cpg), invoke.getSignature(cpg));
                List<MethodContext> targets = inst instanceof INVOKEVIRTUAL || inst instanceof INVOKEINTERFACE
                        ? callGraph.getPotentialCallees(callee)
                        : Optional.ofNullable(callGraph.getMethodContext(callee)).stream().toList();
                Type[] argumentTypes = invoke.getArgumentTypes(cpg);
                for (int i = 0; i < argumentTypes.length; i++) {
                    if (!(argumentTypes[i] instanceof ReferenceType)) continue;
                    int parameterIndex = i;
                    NullState argumentState = frame.peek(argumentTypes.length - i - 1).state();
                    if (argumentState instanceof DefiniteNonNull) continue;
                    if (targets.stream().anyMatch(target -> NullnessAnnotations.hasNonNullParameterContract(
                            target.getMethod(), target.getJavaClass(), target.isPackageNullMarked(),
                            target.arePackageParametersNonNull(), parameterIndex))) {
                        kind = "NONNULL_PARAM_VIOLATION";
                        break;
                    }
                }
            }

            if (kind != null) {
                violations.add(new ContractViolationCandidate(ih, ctx.getLineNumber(ih),
                        inst.toString(cpg.getConstantPool()), kind));
            }
        }
        return violations;
    }

    /** 向"必然解引用形参"传入 null 的调用点，对应 NP_NULL_PARAM_DEREF 系列。 */
    public List<ContractViolationCandidate> findNullParamDerefs(
            MethodContext ctx,
            Set<InstructionHandle> changedHandles,
            NullnessSummaryDatabase summaries) {
        List<ContractViolationCandidate> violations = new ArrayList<>();
        if (callGraph == null || summaries == null) return violations;
        Map<InstructionHandle, FrameState> frames = analyze(ctx);
        ConstantPoolGen cpg = ctx.getCpg();

        for (InstructionHandle handle : changedHandles) {
            Instruction inst = handle.getInstruction();
            if (!(inst instanceof InvokeInstruction invoke)) continue;
            FrameState frame = frames.get(handle);
            if (frame == null) continue;

            MethodSignature callee = new MethodSignature(
                    invoke.getClassName(cpg), invoke.getMethodName(cpg), invoke.getSignature(cpg));
            List<MethodContext> targets = inst instanceof INVOKEVIRTUAL || inst instanceof INVOKEINTERFACE
                    ? callGraph.getPotentialCallees(callee)
                    : Optional.ofNullable(callGraph.getMethodContext(callee)).stream().toList();
            if (targets.isEmpty()) continue;

            Type[] argumentTypes = invoke.getArgumentTypes(cpg);
            for (int i = 0; i < argumentTypes.length; i++) {
                if (!(argumentTypes[i] instanceof ReferenceType)) continue;
                int parameterIndex = i;
                NullState argument = frame.peek(argumentTypes.length - i - 1).state();
                if (!(argument instanceof DefiniteNull || argument instanceof MaybeNull)) continue;

                long dangerousTargets = targets.stream()
                        .filter(target -> summaries.isAlwaysDereferencedParam(
                                target.getSignature(), parameterIndex))
                        .count();
                if (dangerousTargets == 0) continue;
                String kind;
                if (dangerousTargets == targets.size() && targets.size() > 1) {
                    kind = "NULL_PARAM_DEREF_ALL_TARGETS_DANGEROUS";
                } else if (!(inst instanceof INVOKEVIRTUAL || inst instanceof INVOKEINTERFACE)) {
                    kind = "NULL_PARAM_DEREF_NONVIRTUAL";
                } else {
                    kind = "NULL_PARAM_DEREF";
                }
                violations.add(new ContractViolationCandidate(handle, ctx.getLineNumber(handle),
                        inst.toString(cpg.getConstantPool()), kind));
                break;
            }
        }
        return violations;
    }

    /** equals(Object) 若直接解引用参数且未做 null 处理，应报告。 */
    public List<ContractViolationCandidate> findEqualsNullHandlingIssues(
            MethodContext ctx,
            Set<InstructionHandle> changedHandles) {
        List<ContractViolationCandidate> violations = new ArrayList<>();
        MethodSignature signature = ctx.getSignature();
        if (!"equals".equals(signature.getMethodName())
                || !"(Ljava/lang/Object;)Z".equals(signature.getDescriptor())) {
            return violations;
        }
        Map<InstructionHandle, FrameState> frames = analyze(ctx);
        ConstantPoolGen cpg = ctx.getCpg();
        for (InstructionHandle handle : changedHandles) {
            FrameState frame = frames.get(handle);
            if (frame == null) continue;
            StackSlot dereferenced = dereferencedSlot(handle.getInstruction(), frame, cpg);
            if (dereferenced != null && dereferenced.state() instanceof FromParam fromParam
                    && fromParam.paramIndex() == 0) {
                violations.add(new ContractViolationCandidate(handle, ctx.getLineNumber(handle),
                        handle.getInstruction().toString(cpg.getConstantPool()),
                        "EQUALS_SHOULD_HANDLE_NULL_ARGUMENT"));
            }
        }
        return violations;
    }

    /** 重写方法不能收紧形参约束，也不能放松返回值约束。 */
    public List<ContractViolationCandidate> findOverrideContractMismatches(
            MethodContext ctx,
            Set<InstructionHandle> changedHandles) {
        List<ContractViolationCandidate> violations = new ArrayList<>();
        if (callGraph == null || ctx.getInstructionList() == null) return violations;
        InstructionHandle entry = ctx.getInstructionList().getStart();
        if (!changedHandles.contains(entry)) return violations;

        Method method = ctx.getMethod();
        Type[] parameters = method.getArgumentTypes();
        boolean childReturnNonNull = NullnessAnnotations.hasNonNullReturnContract(
                method, ctx.getJavaClass(), ctx.isPackageNullMarked());
        boolean childReturnNullable = NullnessAnnotations.hasNullableReturnContract(method);

        for (MethodContext parent : findOverriddenMethods(ctx)) {
            Method parentMethod = parent.getMethod();
            Type[] parentParameters = parentMethod.getArgumentTypes();
            if (parentParameters.length != parameters.length) continue;

            for (int i = 0; i < parameters.length; i++) {
                if (!(parameters[i] instanceof ReferenceType)) continue;
                boolean parentNonNull = NullnessAnnotations.hasNonNullParameterContract(
                        parentMethod, parent.getJavaClass(), parent.isPackageNullMarked(),
                        parent.arePackageParametersNonNull(), i);
                boolean childNonNull = NullnessAnnotations.hasNonNullParameterContract(
                        method, ctx.getJavaClass(), ctx.isPackageNullMarked(),
                        ctx.arePackageParametersNonNull(), i);
                boolean childNullable = NullnessAnnotations.hasNullableParameterContract(method, i);
                String kind = null;
                if (parentNonNull && (childNullable || !childNonNull)) {
                    kind = "METHOD_PARAMETER_RELAXES_ANNOTATION";
                } else if (!parentNonNull && childNonNull) {
                    kind = "METHOD_PARAMETER_TIGHTENS_ANNOTATION";
                }
                if (kind != null) {
                    violations.add(new ContractViolationCandidate(entry, ctx.getLineNumber(entry),
                            "method override", kind));
                    break;
                }
            }

            boolean parentReturnNonNull = NullnessAnnotations.hasNonNullReturnContract(
                    parentMethod, parent.getJavaClass(), parent.isPackageNullMarked());
            String returnKind = null;
            if (parentReturnNonNull && childReturnNullable) {
                returnKind = "METHOD_RETURN_RELAXES_ANNOTATION";
            } else if (!parentReturnNonNull && childReturnNonNull) {
                returnKind = "METHOD_RETURN_TIGHTENS_ANNOTATION";
            }
            if (returnKind != null) {
                violations.add(new ContractViolationCandidate(entry, ctx.getLineNumber(entry),
                        "method override", returnKind));
            }
        }
        return violations;
    }

    private List<MethodContext> findOverriddenMethods(MethodContext ctx) {
        List<MethodContext> result = new ArrayList<>();
        JavaClass javaClass = ctx.getJavaClass();
        List<String> parents = new ArrayList<>();
        if (javaClass.getSuperclassName() != null) parents.add(javaClass.getSuperclassName());
        parents.addAll(Arrays.asList(javaClass.getInterfaceNames()));
        Method method = ctx.getMethod();
        for (String parentName : parents) {
            for (MethodContext candidate : callGraph.getMethodsInClass(parentName)) {
                Method parentMethod = candidate.getMethod();
                if (parentMethod.isStatic() != method.isStatic()) continue;
                if (parentMethod.isPrivate() || method.isPrivate()) continue;
                if (!parentMethod.getName().equals(method.getName())) continue;
                if (!parentMethod.getSignature().equals(method.getSignature())) continue;
                result.add(candidate);
            }
        }
        return result;
    }

    /** 形参被注解为可空，但方法体内所有正常路径都会解引用它。 */
    public List<ContractViolationCandidate> findParameterAnnotationMismatches(
            MethodContext ctx,
            Set<InstructionHandle> changedHandles,
            NullnessSummaryDatabase summaries) {
        List<ContractViolationCandidate> violations = new ArrayList<>();
        if (callGraph == null || summaries == null || ctx.getInstructionList() == null) return violations;
        InstructionHandle entry = ctx.getInstructionList().getStart();
        if (!changedHandles.contains(entry)) return violations;

        org.apache.bcel.classfile.Method method = ctx.getMethod();
        Type[] argumentTypes = method.getArgumentTypes();
        for (int i = 0; i < argumentTypes.length; i++) {
            if (!(argumentTypes[i] instanceof ReferenceType)) continue;
            if (!NullnessAnnotations.hasNullableParameterContract(method, i)) continue;
            if (!summaries.isAlwaysDereferencedParam(ctx.getSignature(), i)) continue;
            violations.add(new ContractViolationCandidate(entry, ctx.getLineNumber(entry),
                    "method entry",
                    "PARAM_MUST_BE_NONNULL_BUT_MARKED_NULLABLE"));
        }
        return violations;
    }

    /** 读取扫描范围内从未被写入的字段。 */
    public List<ContractViolationCandidate> findUnwrittenFieldReads(
            MethodContext ctx,
            Set<InstructionHandle> changedHandles,
            NullnessSummaryDatabase summaries) {
        List<ContractViolationCandidate> violations = new ArrayList<>();
        if (callGraph == null || summaries == null) return violations;
        ConstantPoolGen cpg = ctx.getCpg();
        for (InstructionHandle handle : changedHandles) {
            Instruction inst = handle.getInstruction();
            if (!(inst instanceof GETFIELD) && !(inst instanceof GETSTATIC)) continue;
            FieldOrMethod field = (FieldOrMethod) inst;
            String owner = field.getClassName(cpg);
            if (callGraph.getMethodsInClass(owner).isEmpty()) continue;
            String key = NullnessSummaryDatabase.fieldKey(owner, field.getName(cpg), field.getSignature(cpg));
            if (summaries.isFieldWritten(owner, field.getName(cpg), field.getSignature(cpg))
                    || key.isEmpty()) {
                continue;
            }
            violations.add(new ContractViolationCandidate(handle, ctx.getLineNumber(handle),
                    inst.toString(cpg.getConstantPool()), "UNWRITTEN_FIELD"));
        }
        return violations;
    }

    private static boolean isBoxedBooleanType(Type type) {
        return type instanceof ObjectType objectType
                && objectType.getClassName().equals("java.lang.Boolean");
    }

    private static boolean isOptionalType(Type type) {
        if (!(type instanceof ObjectType objectType)) return false;
        String className = objectType.getClassName();
        return className.equals("java.util.Optional")
                || className.equals("com.google.common.base.Optional");
    }

    private boolean isInsideNullCatch(MethodContext ctx, InstructionHandle handle) {
        int position = handle.getPosition();
        for (CodeExceptionGen handler : ctx.getMethodGen().getExceptionHandlers()) {
            ObjectType catchType = handler.getCatchType();
            if (catchType == null) continue;
            String name = catchType.getClassName();
            if (!name.equals("java.lang.NullPointerException")
                    && !name.equals("java.lang.RuntimeException")
                    && !name.equals("java.lang.Exception")) {
                continue;
            }
            int start = handler.getStartPC().getPosition();
            int end = handler.getEndPC().getPosition();
            int handlerStart = handler.getHandlerPC().getPosition();
            if ((position >= start && position <= end) || position >= handlerStart) return true;
        }
        return false;
    }

    private boolean hasManyPrecedingNullTests(MethodContext ctx, InstructionHandle handle) {
        int position = handle.getPosition();
        int count = 0;
        for (InstructionHandle candidate : ctx.getInstructionList().getInstructionHandles()) {
            int candidatePosition = candidate.getPosition();
            if (candidatePosition >= position) break;
            if (position - candidatePosition > 30) continue;
            Instruction inst = candidate.getInstruction();
            if (inst instanceof IFNULL || inst instanceof IFNONNULL
                    || inst instanceof IF_ACMPEQ || inst instanceof IF_ACMPNE) {
                count++;
            }
        }
        return count > 2;
    }

    /**
     * 提取解引用指令所依赖的对象引用槽位；非解引用指令返回 null。
     */
    public StackSlot dereferencedSlot(Instruction inst, FrameState frame, ConstantPoolGen cpg) {
        if (inst instanceof INVOKEVIRTUAL || inst instanceof INVOKEINTERFACE || inst instanceof INVOKESPECIAL) {
            InvokeInstruction invoke = (InvokeInstruction) inst;
            return frame.peek(invoke.getArgumentTypes(cpg).length);
        }
        if (inst instanceof GETFIELD || inst instanceof ARRAYLENGTH || inst instanceof ATHROW
                || inst instanceof MONITORENTER || inst instanceof MONITOREXIT) {
            return frame.peek(0);
        }
        if (inst instanceof PUTFIELD) {
            return frame.peek(1);
        }
        if (inst instanceof AALOAD || inst instanceof IALOAD || inst instanceof LALOAD
                || inst instanceof FALOAD || inst instanceof DALOAD
                || inst instanceof BALOAD || inst instanceof CALOAD || inst instanceof SALOAD) {
            // 栈布局: ..., arrayref, index
            return frame.peek(1);
        }
        if (inst instanceof AASTORE || inst instanceof IASTORE || inst instanceof FASTORE
                || inst instanceof BASTORE || inst instanceof CASTORE || inst instanceof SASTORE) {
            // 栈布局: ..., arrayref, index, value (1 slot)
            return frame.peek(2);
        }
        if (inst instanceof LASTORE || inst instanceof DASTORE) {
            return frame.peek(2);
        }
        return null;
    }

    private NullState extractDereferencedState(Instruction inst, FrameState frame, ConstantPoolGen cpg) {
        StackSlot slot = dereferencedSlot(inst, frame, cpg);
        return slot == null ? null : slot.state();
    }

    /**
     * 辅助方法：提取调用指令中第 paramIndex 个形参对应的实参 NullState。
     */
    public NullState getArgumentStateAtCall(MethodContext callerCtx, InstructionHandle invokeIh, int targetParamIndex) {
        Map<InstructionHandle, FrameState> frames = analyze(callerCtx);
        FrameState frame = frames.get(invokeIh);
        if (frame == null || !(invokeIh.getInstruction() instanceof InvokeInstruction invoke)) {
            return NullState.UNKNOWN;
        }
        Type[] argTypes = invoke.getArgumentTypes(callerCtx.getCpg());
        if (targetParamIndex < 0 || targetParamIndex >= argTypes.length) {
            return NullState.UNKNOWN;
        }
        int depthFromTop = argTypes.length - targetParamIndex - 1;
        return frame.peek(depthFromTop).state();
    }

    /**
     * 辅助方法：检查目标方法的所有 ARETURN 语句是否可能返回 null。
     */
    public NullState summarizeReturnState(MethodContext calleeCtx) {
        return returnSummaryCache.computeIfAbsent(calleeCtx, this::computeReturnSummary);
    }

    private NullState computeReturnSummary(MethodContext calleeCtx) {
        Map<InstructionHandle, FrameState> frames = analyze(calleeCtx);
        NullState combined = null;
        for (InstructionHandle ih : calleeCtx.getInstructionList().getInstructionHandles()) {
            if (ih.getInstruction() instanceof ARETURN) {
                FrameState frame = frames.get(ih);
                if (frame != null) {
                    NullState retVal = frame.peek(0).state();
                    combined = (combined == null) ? retVal : NullState.join(combined, retVal);
                }
            }
        }
        if (calleeCtx.getMethodGen().getReturnType() instanceof ReferenceType
                && hasNonNullReturnContract(calleeCtx)) {
            return NullState.DEFINITE_NON_NULL;
        }
        if (combined == null) return NullState.UNKNOWN;
        if (hasNullableReturnContract(calleeCtx)
                && !(combined instanceof DefiniteNull)
                && !(combined instanceof DefiniteNonNull)) {
            return NullState.MAYBE_NULL;
        }
        return combined;
    }

    private boolean hasNonNullParameterContract(MethodContext context, int parameterIndex) {
        if (NullnessAnnotations.hasNullableParameterContract(context.getMethod(), parameterIndex)) return false;
        if (NullnessAnnotations.hasNonNullParameterContract(
                context.getMethod(), context.getJavaClass(), context.isPackageNullMarked(),
                context.arePackageParametersNonNull(), parameterIndex)) {
            return true;
        }
        if (callGraph == null) return false;
        List<CallGraphBuilder.MethodDeclaration> inherited =
                callGraph.getInheritedMethodDeclarations(context.getSignature());
        for (CallGraphBuilder.MethodDeclaration declaration : inherited) {
            if (NullnessAnnotations.hasNullableParameterContract(declaration.method(), parameterIndex)) {
                return false;
            }
        }
        return inherited.stream().anyMatch(declaration -> NullnessAnnotations.hasNonNullParameterContract(
                declaration.method(), declaration.declaringClass(), declaration.packageNullMarked(),
                declaration.packageParametersNonNull(), parameterIndex));
    }

    private boolean hasNonNullReturnContract(MethodContext context) {
        if (NullnessAnnotations.hasNullableReturnContract(context.getMethod())) return false;
        if (NullnessAnnotations.hasNonNullReturnContract(
                context.getMethod(), context.getJavaClass(), context.isPackageNullMarked())) {
            return true;
        }
        if (callGraph == null) return false;
        List<CallGraphBuilder.MethodDeclaration> inherited =
                callGraph.getInheritedMethodDeclarations(context.getSignature());
        if (inherited.stream().anyMatch(declaration ->
                NullnessAnnotations.hasNullableReturnContract(declaration.method()))) {
            return false;
        }
        return inherited.stream().anyMatch(declaration -> NullnessAnnotations.hasNonNullReturnContract(
                declaration.method(), declaration.declaringClass(), declaration.packageNullMarked()));
    }

    private boolean hasNullableReturnContract(MethodContext context) {
        if (NullnessAnnotations.hasNullableReturnContract(context.getMethod())) return true;
        if (NullnessAnnotations.hasNonNullReturnContract(
                context.getMethod(), context.getJavaClass(), context.isPackageNullMarked())) {
            return false;
        }
        if (callGraph == null) return false;
        return callGraph.getInheritedMethodDeclarations(context.getSignature()).stream()
                .anyMatch(declaration -> NullnessAnnotations.hasNullableReturnContract(declaration.method()));
    }
}
