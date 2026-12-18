package com.npechecker.analysis;

import com.npechecker.callgraph.ClassRepository;
import com.npechecker.diff.DiffMapper.ChangedMethodDetail;
import com.npechecker.model.MethodSignature;
import com.npechecker.model.MethodSignature.MethodContext;
import com.npechecker.model.NullState;
import com.npechecker.model.NullState.*;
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
    private static final String MAP_KEY_PREDICATE_PREFIX = "map-key|";
    private static final String OPTIONAL_PRESENT_PREDICATE_PREFIX = "optional-present|";
    private static final String CONTRACT_PREDICATE_PREFIX = "contract-nonnull|";
    private static final String INT_CONSTANT_PREFIX = "intconst:";
    private static final String INSTANCEOF_PREDICATE_PREFIX = "instanceof|";
    private static final String NON_SHORT_CIRCUIT_PREFIX = "nonshort|";

    public record LambdaBinding(MethodSignature implementation, List<StackSlot> captures) {}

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
        final Map<String, NullState> valueOrigins;
        final Map<String, String> phiAliases;
        final         Map<String, String> valueNumberKeys;
        final Map<String, Integer> fieldVersions;
        final Set<String> contractNonNullFields;
        final Map<String, LambdaBinding> lambdaBindings;
        final Map<String, Set<Integer>> nullableTypeArguments;
        final List<PathConstraint> pathConstraints;
        boolean exceptionPath;
        boolean switchDefaultPath;
        boolean nonShortCircuit;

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
            this(stack, locals, localValueIds, valueFacts, phiAliases, exceptionPath,
                    switchDefaultPath, new HashMap<>());
        }

        FrameState(List<StackSlot> stack,
                   Map<Integer, NullState> locals,
                   Map<Integer, String> localValueIds,
                   Map<String, NullState> valueFacts,
                   Map<String, String> phiAliases,
                   boolean exceptionPath,
                   boolean switchDefaultPath,
                   Map<String, NullState> valueOrigins) {
            this(stack, locals, localValueIds, valueFacts, phiAliases, exceptionPath,
                    switchDefaultPath, valueOrigins, new HashMap<>(), false);
        }

        FrameState(List<StackSlot> stack,
                   Map<Integer, NullState> locals,
                   Map<Integer, String> localValueIds,
                   Map<String, NullState> valueFacts,
                   Map<String, String> phiAliases,
                   boolean exceptionPath,
                   boolean switchDefaultPath,
                   Map<String, NullState> valueOrigins,
                   Map<String, String> valueNumberKeys) {
            this(stack, locals, localValueIds, valueFacts, phiAliases, exceptionPath,
                    switchDefaultPath, valueOrigins, valueNumberKeys, false);
        }

        FrameState(List<StackSlot> stack,
                   Map<Integer, NullState> locals,
                   Map<Integer, String> localValueIds,
                   Map<String, NullState> valueFacts,
                   Map<String, String> phiAliases,
                   boolean exceptionPath,
                   boolean switchDefaultPath,
                   Map<String, NullState> valueOrigins,
                   Map<String, String> valueNumberKeys,
                   boolean nonShortCircuit) {
            this(stack, locals, localValueIds, valueFacts, phiAliases, exceptionPath,
                    switchDefaultPath, valueOrigins, valueNumberKeys, nonShortCircuit, new HashMap<>());
        }

        FrameState(List<StackSlot> stack,
                   Map<Integer, NullState> locals,
                   Map<Integer, String> localValueIds,
                   Map<String, NullState> valueFacts,
                   Map<String, String> phiAliases,
                   boolean exceptionPath,
                   boolean switchDefaultPath,
                   Map<String, NullState> valueOrigins,
                   Map<String, String> valueNumberKeys,
                   boolean nonShortCircuit,
                   Map<String, Integer> fieldVersions) {
            this(stack, locals, localValueIds, valueFacts, phiAliases, exceptionPath,
                    switchDefaultPath, valueOrigins, valueNumberKeys, nonShortCircuit,
                    fieldVersions, new HashSet<>());
        }

        FrameState(List<StackSlot> stack,
                   Map<Integer, NullState> locals,
                   Map<Integer, String> localValueIds,
                   Map<String, NullState> valueFacts,
                   Map<String, String> phiAliases,
                   boolean exceptionPath,
                   boolean switchDefaultPath,
                   Map<String, NullState> valueOrigins,
                   Map<String, String> valueNumberKeys,
                   boolean nonShortCircuit,
                   Map<String, Integer> fieldVersions,
                   Set<String> contractNonNullFields) {
            this(stack, locals, localValueIds, valueFacts, phiAliases, exceptionPath,
                    switchDefaultPath, valueOrigins, valueNumberKeys, nonShortCircuit,
                    fieldVersions, contractNonNullFields, new HashMap<>());
        }

        FrameState(List<StackSlot> stack,
                   Map<Integer, NullState> locals,
                   Map<Integer, String> localValueIds,
                   Map<String, NullState> valueFacts,
                   Map<String, String> phiAliases,
                   boolean exceptionPath,
                   boolean switchDefaultPath,
                   Map<String, NullState> valueOrigins,
                   Map<String, String> valueNumberKeys,
                   boolean nonShortCircuit,
                   Map<String, Integer> fieldVersions,
                   Set<String> contractNonNullFields,
                   Map<String, LambdaBinding> lambdaBindings) {
            this(stack, locals, localValueIds, valueFacts, phiAliases, exceptionPath,
                    switchDefaultPath, valueOrigins, valueNumberKeys, nonShortCircuit,
                    fieldVersions, contractNonNullFields, lambdaBindings, new HashMap<>());
        }

        FrameState(List<StackSlot> stack,
                   Map<Integer, NullState> locals,
                   Map<Integer, String> localValueIds,
                   Map<String, NullState> valueFacts,
                   Map<String, String> phiAliases,
                   boolean exceptionPath,
                   boolean switchDefaultPath,
                   Map<String, NullState> valueOrigins,
                   Map<String, String> valueNumberKeys,
                   boolean nonShortCircuit,
                   Map<String, Integer> fieldVersions,
                   Set<String> contractNonNullFields,
                   Map<String, LambdaBinding> lambdaBindings,
                   Map<String, Set<Integer>> nullableTypeArguments) {
            this(stack, locals, localValueIds, valueFacts, phiAliases, exceptionPath,
                    switchDefaultPath, valueOrigins, valueNumberKeys, nonShortCircuit,
                    fieldVersions, contractNonNullFields, lambdaBindings, nullableTypeArguments,
                    List.of());
        }

        FrameState(List<StackSlot> stack,
                   Map<Integer, NullState> locals,
                   Map<Integer, String> localValueIds,
                   Map<String, NullState> valueFacts,
                   Map<String, String> phiAliases,
                   boolean exceptionPath,
                   boolean switchDefaultPath,
                   Map<String, NullState> valueOrigins,
                   Map<String, String> valueNumberKeys,
                   boolean nonShortCircuit,
                   Map<String, Integer> fieldVersions,
                   Set<String> contractNonNullFields,
                   Map<String, LambdaBinding> lambdaBindings,
                   Map<String, Set<Integer>> nullableTypeArguments,
                   List<PathConstraint> pathConstraints) {
            this.stack = stack;
            this.locals = locals;
            this.localValueIds = localValueIds;
            this.valueFacts = valueFacts;
            this.phiAliases = phiAliases;
            this.exceptionPath = exceptionPath;
            this.switchDefaultPath = switchDefaultPath;
            this.valueOrigins = valueOrigins;
            this.valueNumberKeys = valueNumberKeys;
            this.nonShortCircuit = nonShortCircuit;
            this.fieldVersions = fieldVersions;
            this.contractNonNullFields = contractNonNullFields;
            this.lambdaBindings = lambdaBindings;
            this.nullableTypeArguments = nullableTypeArguments;
            this.pathConstraints = pathConstraints;
        }

        FrameState copy() {
            Map<String, Set<Integer>> copiedTypeArguments = new HashMap<>();
            nullableTypeArguments.forEach((key, value) -> copiedTypeArguments.put(key, new HashSet<>(value)));
            return new FrameState(new ArrayList<>(stack), new HashMap<>(locals),
                    new HashMap<>(localValueIds), new HashMap<>(valueFacts),
                    new HashMap<>(phiAliases), exceptionPath, switchDefaultPath,
                    new HashMap<>(valueOrigins), new HashMap<>(valueNumberKeys),
                    nonShortCircuit, new HashMap<>(fieldVersions),
                    new HashSet<>(contractNonNullFields), new HashMap<>(lambdaBindings),
                    copiedTypeArguments, new ArrayList<>(pathConstraints));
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

        /** 把两个已知等价的值号合并到同一规范值号（union-find 语义）。 */
        String unionValueNumbers(String a, String b) {
            if (a == null) return b;
            if (b == null) return a;
            String rootA = canonicalValueId(a);
            String rootB = canonicalValueId(b);
            if (Objects.equals(rootA, rootB)) return rootA;

            String root = rootA;
            String other = rootB;
            phiAliases.put(other, root);

            NullState leftFact = valueFacts.get(rootA);
            NullState rightFact = valueFacts.get(rootB);
            if (leftFact != null || rightFact != null) {
                valueFacts.put(root, NullState.join(leftFact, rightFact));
            }
            NullState leftOrigin = valueOrigins.get(rootA);
            NullState rightOrigin = valueOrigins.get(rootB);
            if (leftOrigin == null) leftOrigin = rightOrigin;
            if (leftOrigin != null) valueOrigins.put(root, leftOrigin);
            valueNumberKeys.replaceAll((key, value) -> canonicalValueId(value));
            return root;
        }

        /** 表达式键值号绑定：同一字段/数组加载表达式复用同一个 ValueNumber。 */
        String valueNumber(String expressionKey, String preferredId) {
            if (expressionKey == null || preferredId == null) return preferredId;
            String canonical = canonicalValueId(preferredId);
            String existing = valueNumberKeys.get(expressionKey);
            if (existing == null) {
                valueNumberKeys.put(expressionKey, canonical);
                return canonical;
            }
            return unionValueNumbers(existing, canonical);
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
            NullState origin = valueOrigins.get(existing);
            if (origin == null) origin = other.valueOrigins.get(incoming);
            if (origin != null) valueOrigins.put(merged, origin);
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
            if (other.nonShortCircuit && !nonShortCircuit) {
                nonShortCircuit = true;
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
            for (Map.Entry<String, String> binding : other.valueNumberKeys.entrySet()) {
                String existing = valueNumberKeys.get(binding.getKey());
                String incoming = canonicalValueId(binding.getValue());
                if (existing == null) {
                    valueNumberKeys.put(binding.getKey(), incoming);
                    changed = true;
                } else {
                    String merged = unionValueNumbers(existing, incoming);
                    if (!Objects.equals(existing, merged)) {
                        valueNumberKeys.put(binding.getKey(), merged);
                        changed = true;
                    }
                }
            }
            if (!contractNonNullFields.containsAll(other.contractNonNullFields)) {
                contractNonNullFields.addAll(other.contractNonNullFields);
                changed = true;
            }
            for (Map.Entry<String, LambdaBinding> binding : other.lambdaBindings.entrySet()) {
                if (!lambdaBindings.containsKey(binding.getKey())) {
                    lambdaBindings.put(binding.getKey(), binding.getValue());
                    changed = true;
                }
            }
            for (Map.Entry<String, Set<Integer>> argument : other.nullableTypeArguments.entrySet()) {
                Set<Integer> existing = nullableTypeArguments.computeIfAbsent(
                        argument.getKey(), key -> new HashSet<>());
                if (!existing.containsAll(argument.getValue())) {
                    existing.addAll(argument.getValue());
                    changed = true;
                }
            }
            List<PathConstraint> commonConstraints = new ArrayList<>();
            for (PathConstraint constraint : pathConstraints) {
                if (other.pathConstraints.contains(constraint)) commonConstraints.add(constraint);
            }
            if (!pathConstraints.equals(commonConstraints)) {
                pathConstraints.clear();
                pathConstraints.addAll(commonConstraints);
                changed = true;
            }
            for (Map.Entry<String, Integer> version : other.fieldVersions.entrySet()) {
                int existing = fieldVersions.getOrDefault(version.getKey(), 0);
                int merged = Math.max(existing, version.getValue());
                if (merged != existing) {
                    fieldVersions.put(version.getKey(), merged);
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
            Set<String> originIds = new HashSet<>(valueOrigins.keySet());
            originIds.retainAll(other.valueOrigins.keySet());
            if (valueOrigins.keySet().removeIf(valueId -> !originIds.contains(valueId))) changed = true;
            for (String valueId : originIds) {
                if (valueOrigins.get(valueId) == null && other.valueOrigins.get(valueId) != null) {
                    valueOrigins.put(valueId, other.valueOrigins.get(valueId));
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
            String weakEvidenceReason,
            String valueId,
            NullState origin,
            boolean valueUnconditionallyDereferenced,
            List<InstructionHandle> assignedNullHandles,
            List<InstructionHandle> doomedHandles,
            List<InstructionHandle> derefHandles,
            boolean changeAnchored
    ) {
        public DerefCandidate(InstructionHandle handle,
                              int lineNumber,
                              String instructionText,
                              NullState targetState) {
            this(handle, lineNumber, instructionText, targetState, false, 0, false, null, null, null,
                    false, List.of(), List.of(), List.of(), true);
        }

        public DerefCandidate(InstructionHandle handle,
                              int lineNumber,
                              String instructionText,
                              NullState targetState,
                              boolean unconditionalDeref,
                              int pathComplexity,
                              boolean weakEvidence) {
            this(handle, lineNumber, instructionText, targetState,
                    unconditionalDeref, pathComplexity, weakEvidence, null, null, null,
                    false, List.of(), List.of(), List.of(), true);
        }

        public DerefCandidate(InstructionHandle handle,
                              int lineNumber,
                              String instructionText,
                              NullState targetState,
                              boolean unconditionalDeref,
                              int pathComplexity,
                              boolean weakEvidence,
                              String weakEvidenceReason) {
            this(handle, lineNumber, instructionText, targetState,
                    unconditionalDeref, pathComplexity, weakEvidence, weakEvidenceReason, null, null,
                    false, List.of(), List.of(), List.of(), true);
        }

        public DerefCandidate(InstructionHandle handle,
                              int lineNumber,
                              String instructionText,
                              NullState targetState,
                              boolean unconditionalDeref,
                              int pathComplexity,
                              boolean weakEvidence,
                              String weakEvidenceReason,
                              String valueId,
                              NullState origin) {
            this(handle, lineNumber, instructionText, targetState, unconditionalDeref, pathComplexity,
                    weakEvidence, weakEvidenceReason, valueId, origin, false, List.of(), List.of(), List.of(), true);
        }

        public DerefCandidate {
            assignedNullHandles = assignedNullHandles == null
                    ? List.of() : List.copyOf(assignedNullHandles);
            doomedHandles = doomedHandles == null ? List.of() : List.copyOf(doomedHandles);
            derefHandles = derefHandles == null ? List.of() : List.copyOf(derefHandles);
        }

        public DerefCandidate withChangeAnchored(boolean anchored) {
            return new DerefCandidate(handle, lineNumber, instructionText, targetState,
                    unconditionalDeref, pathComplexity, weakEvidence, weakEvidenceReason,
                    valueId, origin, valueUnconditionallyDereferenced,
                    assignedNullHandles, doomedHandles, derefHandles, anchored);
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

    private record EdgeKey(int from, int to) {}

    private final ClassRepository callGraph;
    private final LibraryNullnessModels libraryModels;
    private final Map<MethodContext, Set<EdgeKey>> infeasibleEdges = new IdentityHashMap<>();
    private final Map<MethodContext, Map<InstructionHandle, FrameState>> analysisCache = new IdentityHashMap<>();
    private final Map<MethodContext, NullState> returnSummaryCache = new IdentityHashMap<>();
    private final Map<MethodContext, UnconditionalDerefAnalyzer> derefAnalyzerCache = new IdentityHashMap<>();
    private final Map<MethodContext, TypeFrame> typeFrameCache = new IdentityHashMap<>();

    /** 供风险报告使用：给出解引用点 receiver 的轻量类型证据。 */
    public List<String> typeEvidence(MethodContext ctx, org.apache.bcel.generic.InstructionHandle handle) {
        if (ctx == null || handle == null) return List.of();
        return typeFrameCache.computeIfAbsent(ctx, TypeFrame::forMethod).describe(handle);
    }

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
        this(null, LibraryNullnessModels.EMPTY);
    }

    public IntraProceduralNullAnalyzer(ClassRepository callGraph) {
        this(callGraph, LibraryNullnessModels.EMPTY);
    }

    public IntraProceduralNullAnalyzer(ClassRepository callGraph, LibraryNullnessModels libraryModels) {
        this.callGraph = callGraph;
        this.libraryModels = libraryModels == null ? LibraryNullnessModels.EMPTY : libraryModels;
    }

    public LibraryNullnessModels libraryModels() {
        return libraryModels;
    }

    /**
     * 运行方法内数据流分析，返回每条指令执行前的 FrameState 快照。
     */
    public Map<InstructionHandle, FrameState> analyze(MethodContext ctx) {
        return analysisCache.computeIfAbsent(ctx, this::runDataflow);
    }

    boolean isEdgeFeasible(MethodContext ctx, InstructionHandle from, InstructionHandle to) {
        Set<EdgeKey> blocked = infeasibleEdges.get(ctx);
        if (blocked == null) {
            analyze(ctx);
            blocked = infeasibleEdges.get(ctx);
        }
        return blocked == null || !blocked.contains(new EdgeKey(from.getPosition(), to.getPosition()));
    }

    private Map<InstructionHandle, FrameState> runDataflow(MethodContext ctx) {
        InstructionList il = ctx.getInstructionList();
        if (il == null || il.isEmpty()) return Map.of();

        ConstantPoolGen cpg = ctx.getCpg();
        Set<EdgeKey> blocked = infeasibleEdges.computeIfAbsent(ctx, key -> new HashSet<>());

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
                if (hasForwardNonShortCircuit(ih)) {
                    branchState.nonShortCircuit = true;
                    fallState.nonShortCircuit = true;
                }
                boolean knownNull = tested.state().isDefinitelyNull();
                boolean knownNonNull = tested.state().isDefinitelyNonNull();
                boolean targetFeasible = !((branchIsNull && knownNonNull) || (!branchIsNull && knownNull));
                boolean fallFeasible = !((branchIsNull && knownNull) || (!branchIsNull && knownNonNull));
                if (targetFeasible) {
                    propagate(target, branchState, inStates, worklist, inQueue);
                } else {
                    blocked.add(new EdgeKey(ih.getPosition(), target.getPosition()));
                }
                if (fallThrough != null && fallFeasible) {
                    propagate(fallThrough, fallState, inStates, worklist, inQueue);
                } else if (fallThrough != null) {
                    blocked.add(new EdgeKey(ih.getPosition(), fallThrough.getPosition()));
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
                Boolean knownEqual = knownReferenceEquality(nextState, left, right);
                boolean targetFeasible = knownEqual == null || knownEqual == branchIsEqual;
                boolean fallFeasible = knownEqual == null || knownEqual != branchIsEqual;
                if (targetFeasible) {
                    propagate(target, branchState, inStates, worklist, inQueue);
                } else {
                    blocked.add(new EdgeKey(ih.getPosition(), target.getPosition()));
                }
                if (fallThrough != null && fallFeasible) {
                    propagate(fallThrough, fallState, inStates, worklist, inQueue);
                } else if (fallThrough != null) {
                    blocked.add(new EdgeKey(ih.getPosition(), fallThrough.getPosition()));
                }
                continue;
            }

            if ((inst instanceof IFEQ || inst instanceof IFNE)
                    && refineBooleanPredicateBranch(ih, inst, nextState, inStates, worklist, inQueue)) {
                continue;
            }

            // 模拟普通指令转移
            transfer(ih, inst, nextState, ctx);

            // 成功解引用本身即是非空断言（NO_KABOOM_NN 语义）
            StackSlot dereferenced = dereferencedSlot(inst, state, cpg);
            if (dereferenced != null) {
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
            exceptionalState.valueFacts.replaceAll((id, value) -> new NullState.ExceptionValue(value));
            exceptionalState.valueOrigins.replaceAll((id, value) -> new NullState.ExceptionValue(value));
            exceptionalState.locals.replaceAll((slot, value) -> new NullState.ExceptionValue(value));
            exceptionalState.pushState(new NullState.ExceptionValue(NullState.DEFINITE_NON_NULL));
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
        List<MethodContext> targets = callTargets(context.getSignature(), signature,
                instruction instanceof INVOKEVIRTUAL || instruction instanceof INVOKEINTERFACE);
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
        refineTo(frame, value, isNull ? NullState.CHECKED_NULL : NullState.CHECKED_NON_NULL);
    }

    private void refineTo(FrameState frame, StackSlot value, NullState refined) {
        if (value.sourceLocalSlot() != null) {
            frame.locals.put(value.sourceLocalSlot(), refined);
        }
        if (value.valueId() != null) {
            String canonical = frame.canonicalValueId(value.valueId());
            frame.valueFacts.put(value.valueId(), refined);
            frame.valueFacts.put(canonical, refined);
            for (Map.Entry<Integer, String> local : frame.localValueIds.entrySet()) {
                if (canonical.equals(frame.canonicalValueId(local.getValue()))) {
                    frame.locals.put(local.getKey(), refined);
                }
            }
        }
    }

    private void refineComparedNull(FrameState frame, StackSlot left, StackSlot right, boolean equal) {
        if (left.state().isDefinitelyNull()) {
            refineLocal(frame, right, equal);
        } else if (right.state().isDefinitelyNull()) {
            refineLocal(frame, left, equal);
        } else if (equal && left.state().isDefinitelyNonNull()) {
            refineLocal(frame, right, false);
        } else if (equal && right.state().isDefinitelyNonNull()) {
            refineLocal(frame, left, false);
        }
    }

    private Boolean knownReferenceEquality(FrameState frame, StackSlot left, StackSlot right) {
        if (left.state().isDefinitelyNull() && right.state().isDefinitelyNull()) return true;
        if ((left.state().isDefinitelyNull() && right.state().isDefinitelyNonNull())
                || (right.state().isDefinitelyNull() && left.state().isDefinitelyNonNull())) {
            return false;
        }
        if (left.valueId() != null && right.valueId() != null
                && Objects.equals(frame.canonicalValueId(left.valueId()),
                                  frame.canonicalValueId(right.valueId()))) {
            return true;
        }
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
        if (predicateId.startsWith(INT_CONSTANT_PREFIX)) {
            return propagateConstantBranch(handle, instruction, frame, predicateId,
                    inStates, worklist, inQueue);
        }
        if (predicateId.startsWith(NON_SHORT_CIRCUIT_PREFIX)) {
            frame.pop();
            FrameState branchState = downgraded(frame.copy());
            FrameState fallState = downgraded(frame.copy());
            branchState.nonShortCircuit = true;
            fallState.nonShortCircuit = true;
            InstructionHandle target = ((BranchInstruction) instruction).getTarget();
            propagate(target, branchState, inStates, worklist, inQueue);
            if (handle.getNext() != null) {
                propagate(handle.getNext(), fallState, inStates, worklist, inQueue);
            }
            return true;
        }
        if (predicateId.startsWith(INSTANCEOF_PREDICATE_PREFIX)) {
            return propagateInstanceOfBranch(handle, instruction, frame, predicateId,
                    inStates, worklist, inQueue);
        }
        if (predicateId.startsWith(MAP_KEY_PREDICATE_PREFIX)) {
            return propagateMapKeyBranch(handle, instruction, frame, predicateId,
                    inStates, worklist, inQueue);
        }
        if (predicateId.startsWith(OPTIONAL_PRESENT_PREDICATE_PREFIX)) {
            return propagateOptionalPresentBranch(handle, instruction, frame, predicateId,
                    inStates, worklist, inQueue);
        }
        if (predicateId.startsWith(CONTRACT_PREDICATE_PREFIX)) {
            return propagateContractBranch(handle, instruction, frame, predicateId,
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
        withConstraint(branchState, predicateId, targetMeansTrue);
        withConstraint(fallState, predicateId, !targetMeansTrue);
        branchState = downgraded(branchState);
        fallState = downgraded(fallState);

        InstructionHandle fallThrough = handle.getNext();
        InstructionHandle target = ((BranchInstruction) instruction).getTarget();
        propagate(target, branchState, inStates, worklist, inQueue);
        if (fallThrough != null) propagate(fallThrough, fallState, inStates, worklist, inQueue);
        return true;
    }

    private boolean propagateConstantBranch(InstructionHandle handle,
                                            Instruction instruction,
                                            FrameState frame,
                                            String predicateId,
                                            Map<InstructionHandle, FrameState> inStates,
                                            Deque<InstructionHandle> worklist,
                                            Set<InstructionHandle> inQueue) {
        int value;
        try {
            value = Integer.parseInt(predicateId.substring(INT_CONSTANT_PREFIX.length()));
        } catch (NumberFormatException e) {
            return false;
        }
        frame.pop();
        FrameState state = downgraded(frame.copy());
        boolean conditionTrue = value != 0;
        boolean targetFeasible = (instruction instanceof IFNE) == conditionTrue;
        InstructionHandle target = ((BranchInstruction) instruction).getTarget();
        InstructionHandle fallThrough = handle.getNext();
        if (targetFeasible) propagate(target, state, inStates, worklist, inQueue);
        else if (fallThrough != null) propagate(fallThrough, state, inStates, worklist, inQueue);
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
        if (testedState.isDefinitelyNull()) {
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

    private boolean propagateMapKeyBranch(InstructionHandle handle,
                                          Instruction instruction,
                                          FrameState frame,
                                          String predicateId,
                                          Map<InstructionHandle, FrameState> inStates,
                                          Deque<InstructionHandle> worklist,
                                          Set<InstructionHandle> inQueue) {
        String body = predicateId.substring(MAP_KEY_PREDICATE_PREFIX.length());
        String[] parts = body.split("\\|", 2);
        if (parts.length != 2) return false;
        return propagatePresenceBranch(handle, instruction, frame,
                "mapget|" + parts[0] + "|" + parts[1], predicateId, inStates, worklist, inQueue);
    }

    private boolean propagateOptionalPresentBranch(InstructionHandle handle,
                                                   Instruction instruction,
                                                   FrameState frame,
                                                   String predicateId,
                                                   Map<InstructionHandle, FrameState> inStates,
                                                   Deque<InstructionHandle> worklist,
                                                   Set<InstructionHandle> inQueue) {
        String receiver = predicateId.substring(OPTIONAL_PRESENT_PREDICATE_PREFIX.length());
        if (receiver.isEmpty()) return false;
        return propagatePresenceBranch(handle, instruction, frame,
                "optionalget|" + receiver, predicateId, inStates, worklist, inQueue);
    }

    private boolean propagateContractBranch(InstructionHandle handle,
                                            Instruction instruction,
                                            FrameState frame,
                                            String predicateId,
                                            Map<InstructionHandle, FrameState> inStates,
                                            Deque<InstructionHandle> worklist,
                                            Set<InstructionHandle> inQueue) {
        String[] parts = predicateId.substring(CONTRACT_PREDICATE_PREFIX.length()).split("\\|", 4);
        if (parts.length != 4) return false;
        boolean contractResult = Boolean.parseBoolean(parts[0]);
        StackSlot receiver = predicateSource(parts[1]);
        if (receiver == null) return false;

        frame.pop();
        FrameState branchState = frame.copy();
        FrameState fallState = frame.copy();
        String fieldId = fieldValueId(branchState, receiver.valueId(), parts[2], parts[3]);
        if (fieldId != null) {
            StackSlot field = new StackSlot(NullState.UNKNOWN, null, 1, fieldId);
            boolean targetIsContract = (instruction instanceof IFNE) == contractResult;
            if (targetIsContract) {
                branchState.contractNonNullFields.add(parts[3]);
                refineTo(branchState, field, NullState.CHECKED_NON_NULL);
            } else {
                fallState.contractNonNullFields.add(parts[3]);
                refineTo(fallState, field, NullState.CHECKED_NON_NULL);
            }
        }
        boolean targetMeansTrue = instruction instanceof IFNE;
        withConstraint(branchState, predicateId, targetMeansTrue);
        withConstraint(fallState, predicateId, !targetMeansTrue);
        branchState = downgraded(branchState);
        fallState = downgraded(fallState);
        propagate(((BranchInstruction) instruction).getTarget(), branchState, inStates, worklist, inQueue);
        if (handle.getNext() != null) {
            propagate(handle.getNext(), fallState, inStates, worklist, inQueue);
        }
        return true;
    }

    private boolean propagatePresenceBranch(InstructionHandle handle,
                                            Instruction instruction,
                                            FrameState frame,
                                            String resultId,
                                            String predicateId,
                                            Map<InstructionHandle, FrameState> inStates,
                                            Deque<InstructionHandle> worklist,
                                            Set<InstructionHandle> inQueue) {
        frame.pop();
        FrameState branchState = frame.copy();
        FrameState fallState = frame.copy();
        boolean targetMeansPresent = instruction instanceof IFNE;
        StackSlot result = new StackSlot(NullState.UNKNOWN, null, 1, resultId);
        refineTo(branchState, result,
                targetMeansPresent ? NullState.CHECKED_NON_NULL : NullState.CHECKED_NULL);
        refineTo(fallState, result,
                targetMeansPresent ? NullState.CHECKED_NULL : NullState.CHECKED_NON_NULL);
        boolean targetMeansTrue = instruction instanceof IFNE;
        withConstraint(branchState, predicateId, targetMeansTrue);
        withConstraint(fallState, predicateId, !targetMeansTrue);
        branchState = downgraded(branchState);
        fallState = downgraded(fallState);
        propagate(((BranchInstruction) instruction).getTarget(), branchState, inStates, worklist, inQueue);
        if (handle.getNext() != null) {
            propagate(handle.getNext(), fallState, inStates, worklist, inQueue);
        }
        return true;
    }

    private NullState sourceState(FrameState frame, StackSlot source) {
        if (source.sourceLocalSlot() != null) {
            return frame.locals.getOrDefault(source.sourceLocalSlot(), NullState.UNKNOWN);
        }
        if (source.valueId() != null) {
            String canonical = frame.canonicalValueId(source.valueId());
            NullState fact = frame.valueFacts.get(canonical);
            if (fact == null) fact = frame.valueFacts.get(source.valueId());
            return fact == null ? source.state() : fact;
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

    private FrameState withConstraint(FrameState state, String predicateId, boolean truthValue) {
        if (predicateId != null) state.pathConstraints.add(new PathConstraint(predicateId, truthValue));
        return state;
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
                locals.put(slot, NullnessAnnotations.hasUnknownNullnessParameterContract(ctx.getMethod(), i)
                        ? NullState.UNKNOWN
                        : hasNonNullParameterContract(ctx, i)
                        ? NullState.DEFINITE_NON_NULL : new FromParam(i));
                localValueIds.put(slot, "param:" + i);
            } else {
                locals.put(slot, NullState.UNKNOWN);
            }
            slot += argTypes[i].getSize();
        }
        FrameState frame = new FrameState(new ArrayList<>(), locals, localValueIds, new HashMap<>());
        for (int i = 0; i < argTypes.length; i++) {
            if (!(argTypes[i] instanceof ReferenceType)) continue;
            Set<Integer> indices = NullnessAnnotations
                    .nullableParameterTypeArgumentIndices(ctx.getMethod(), i);
            if (!indices.isEmpty()) frame.nullableTypeArguments.put("param:" + i, indices);
        }
        frame.contractNonNullFields.addAll(
                NullnessAnnotations.requiresNonNullFields(ctx.getMethod()));
        return frame;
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
            String localId = frame.localValueIds.get(load.getIndex());
            frame.push(new StackSlot(val, load.getIndex(), 1,
                    localId == null ? null : frame.canonicalValueId(localId)));
        } else if (inst instanceof ASTORE store) {
            StackSlot top = frame.pop();
            frame.locals.put(store.getIndex(), top.state());
            if (top.valueId() == null) frame.localValueIds.remove(store.getIndex());
            else frame.localValueIds.put(store.getIndex(), frame.canonicalValueId(top.valueId()));
        } else if (inst instanceof LoadInstruction load) {
            Type type = load.getType(cpg);
            NullState value = frame.locals.getOrDefault(load.getIndex(), NullState.UNKNOWN);
            String localId = frame.localValueIds.get(load.getIndex());
            frame.push(new StackSlot(value, load.getIndex(), type.getSize(),
                    localId == null ? null : frame.canonicalValueId(localId)));
        } else if (inst instanceof StoreInstruction store) {
            StackSlot value = frame.pop();
            frame.locals.put(store.getIndex(), value.state());
            if (value.valueId() == null) frame.localValueIds.remove(store.getIndex());
            else frame.localValueIds.put(store.getIndex(), frame.canonicalValueId(value.valueId()));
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
        } else if (inst instanceof IAND || inst instanceof IOR) {
            StackSlot right = frame.pop();
            StackSlot left = frame.pop();
            boolean booleanOperands = isBooleanPredicate(left) && isBooleanPredicate(right);
            boolean nullCheckOperand = isNullPredicate(left) || isNullPredicate(right)
                    || hasNearNullComparison(handle);
            if ((booleanOperands && nullCheckOperand) || hasNearNullComparison(handle)) {
                frame.push(new StackSlot(NullState.UNKNOWN, null, 1,
                        NON_SHORT_CIRCUIT_PREFIX + "boolean"));
            } else {
                frame.pushState(NullState.UNKNOWN, 1);
            }
        } else if (inst instanceof INSTANCEOF) {
            StackSlot tested = frame.pop();
            String source = predicateSourceId(tested);
            frame.push(new StackSlot(NullState.UNKNOWN, null, 1,
                    source == null ? null : INSTANCEOF_PREDICATE_PREFIX + source));
        } else if (inst instanceof CHECKCAST) {
            // CHECKCAST 保持栈顶引用空值状态不变
        } else if (inst instanceof GETFIELD gf) {
            StackSlot receiver = frame.pop();
            String valueId = fieldValueId(frame, receiver.valueId(), gf.getClassName(cpg), gf.getFieldName(cpg));
            putNullableTypeArguments(frame, valueId,
                    nullableTypeArgumentsForField(ctx, gf.getFieldName(cpg)));
            NullState res = NullState.UNKNOWN;
            if (gf.getType(cpg) instanceof ReferenceType) {
                res = frame.valueFacts.get(valueId);
                if (res == null && frame.contractNonNullFields.contains(gf.getFieldName(cpg))) {
                    res = NullState.CHECKED_NON_NULL;
                }
                if (res == null) {
                    res = fieldContractState(gf.getClassName(cpg), gf.getFieldName(cpg),
                            gf.getType(cpg).getSignature());
                }
                if (res == null) res = new FromField(gf.getClassName(cpg), gf.getFieldName(cpg));
                if (valueId != null) {
                    frame.valueOrigins.put(valueId,
                            new FromField(gf.getClassName(cpg), gf.getFieldName(cpg)));
                }
            }
            frame.push(new StackSlot(res, null, gf.getType(cpg).getSize(), valueId));
        } else if (inst instanceof GETSTATIC gs) {
            String valueId = staticFieldValueId(frame, gs.getClassName(cpg), gs.getFieldName(cpg));
            putNullableTypeArguments(frame, valueId,
                    nullableTypeArgumentsForField(ctx, gs.getFieldName(cpg)));
            NullState res = NullState.UNKNOWN;
            if (gs.getType(cpg) instanceof ReferenceType) {
                res = frame.valueFacts.get(valueId);
                if (res == null) {
                    res = fieldContractState(gs.getClassName(cpg), gs.getFieldName(cpg),
                            gs.getType(cpg).getSignature());
                }
                if (res == null) res = new FromStaticField(gs.getClassName(cpg), gs.getFieldName(cpg));
                frame.valueOrigins.put(valueId,
                        new FromStaticField(gs.getClassName(cpg), gs.getFieldName(cpg)));
            }
            frame.push(new StackSlot(res, null, gs.getType(cpg).getSize(), valueId));
        } else if (inst instanceof AALOAD) {
            StackSlot index = frame.pop();
            StackSlot array = frame.pop();
            String elementId = arrayElementValueId(frame, array.valueId(), index.valueId());
            NullState elementState = elementId == null
                    ? NullState.UNKNOWN : frame.valueFacts.getOrDefault(elementId, NullState.UNKNOWN);
            frame.push(new StackSlot(elementState, null, 1, elementId));
        } else if (inst instanceof AASTORE) {
            StackSlot value = frame.pop();
            StackSlot index = frame.pop();
            StackSlot array = frame.pop();
            if (array.valueId() != null) {
                String elementId = arrayElementValueId(frame, array.valueId(), index.valueId());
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
            String owner = putField.getClassName(cpg);
            String field = putField.getFieldName(cpg);
            if (receiver.valueId() != null) {
                String key = frame.canonicalValueId(receiver.valueId()) + "|" + owner + "|" + field;
                setFieldVersion(frame, "instance:" + key, handle.getPosition());
            }
            String fieldId = fieldValueId(frame, receiver.valueId(), owner, field);
            if (fieldId != null) {
                if (value.state() instanceof Unknown) {
                    frame.valueFacts.remove(fieldId);
                    frame.valueOrigins.remove(fieldId);
                } else {
                    frame.valueFacts.put(fieldId, value.state());
                    frame.valueOrigins.put(fieldId, new FromField(owner, field));
                }
            } else {
                invalidateValuePath(frame, null);
            }
        } else if (inst instanceof PUTSTATIC putStatic) {
            StackSlot value = frame.pop();
            String owner = putStatic.getClassName(cpg);
            String field = putStatic.getFieldName(cpg);
            setFieldVersion(frame, "static:" + owner + "." + field, handle.getPosition());
            String fieldId = staticFieldValueId(frame, owner, field);
            if (value.state() instanceof Unknown) {
                frame.valueFacts.remove(fieldId);
                frame.valueOrigins.remove(fieldId);
            } else {
                frame.valueFacts.put(fieldId, value.state());
                frame.valueOrigins.put(fieldId, new FromStaticField(owner, field));
            }
        } else if (inst instanceof INVOKEDYNAMIC dynamic) {
            int consumedSlots = Math.max(0, inst.consumeStack(cpg));
            List<StackSlot> captures = new ArrayList<>();
            int poppedSlots = 0;
            while (poppedSlots < consumedSlots && !frame.stack.isEmpty()) {
                StackSlot value = frame.pop();
                captures.add(value);
                poppedSlots += value.size();
            }
            Type returnType = dynamic.getReturnType(cpg);
            if (!Type.VOID.equals(returnType)) {
                boolean reference = returnType instanceof ReferenceType;
                String lambdaId = reference ? "lambda:" + instructionId : null;
                if (lambdaId != null) {
                    LambdaImplementationResolver.resolve(ctx, dynamic).ifPresent(implementation ->
                            frame.lambdaBindings.put(lambdaId,
                                    new LambdaBinding(implementation, List.copyOf(captures))));
                }
                NullState state = reference ? NullState.DEFINITE_NON_NULL : NullState.UNKNOWN;
                frame.push(new StackSlot(state, null, returnType.getSize(), lambdaId));
            }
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
            LambdaBinding lambdaBinding = null;
            String receiverId = consumedValues.isEmpty() ? null : consumedValues.get(0).valueId();
            if (receiverId != null && receiverId.startsWith("lambda:")) {
                lambdaBinding = frame.lambdaBindings.get(receiverId);
            }
            if (lambdaBinding == null && !consumedValues.isEmpty()) {
                NullState receiverState = consumedValues.get(0).state();
                if (receiverState instanceof NullState.FromLambda fromLambda) {
                    lambdaBinding = lambdaBinding(fromLambda, List.of());
                } else if (receiverState instanceof FromCall receiverCall) {
                    MethodContext producer = callGraph == null
                            || receiverCall.callee().equals(ctx.getSignature())
                            ? null : callGraph.getMethodContext(receiverCall.callee());
                    NullState produced = producer == null ? null : summarizeReturnState(producer);
                    if (produced instanceof NullState.FromLambda fromLambda) {
                        lambdaBinding = lambdaBinding(fromLambda, receiverCall.arguments());
                    }
                }
            }
            MethodSignature tracedCallee = lambdaBinding == null ? callee : lambdaBinding.implementation();
            List<NullState> tracedArgumentStates = lambdaBinding == null
                    ? argumentStates : concat(lambdaBinding.captures(), argumentStates);
            if (!isKnownNonMutatingCall(callee)) {
                for (StackSlot value : consumedValues) {
                    if (value.valueId() != null) {
                        invalidateReceiverFields(frame, value.valueId());
                        invalidateCheckedFacts(frame, value.valueId(), "CALL_SIDE_EFFECT");
                    }
                }
                frame.valueFacts.keySet().removeIf(valueId -> valueId.startsWith("static:")
                        || valueId.startsWith("array-element:"));
            }
            applyEnsuresNonNull(frame, callee, consumedValues);
            if (isAssertionMethod(callee) && argumentTypes.length > 0) {
                int firstArgumentIndex = consumedValues.size() - argumentTypes.length;
                if (firstArgumentIndex >= 0 && firstArgumentIndex < consumedValues.size()) {
                    refineTo(frame, consumedValues.get(firstArgumentIndex), NullState.CHECKED_NON_NULL);
                }
            }
            Type retType = invoke.getReturnType(cpg);
            if (!Type.VOID.equals(retType)) {
                NullState res;
                if (retType instanceof ReferenceType) {
                    NullState modeled = libraryModels.returnState(callee);
                    String libraryNullable = nullableLibraryMethod(callee);
                    boolean nullableElement = isNullableContainerElement(callee, frame, consumedValues);
                    res = lambdaBinding != null
                            ? new FromCall(tracedCallee, tracedArgumentStates, false)
                            : nullableElement
                            ? new NullState.FromLibraryNullable("GenericElement:" + callee.getMethodName())
                            : modeled != null
                            ? modeled
                            : libraryNullable != null
                            ? new NullState.FromLibraryNullable(libraryNullable)
                            : isRequireNonNull(callee)
                            ? NullState.DEFINITE_NON_NULL
                            : new FromCall(callee, argumentStates,
                            inst instanceof INVOKEVIRTUAL || inst instanceof INVOKEINTERFACE);
                    String resultId = syntheticResultId(callee, consumedValues, instructionId);
                    MethodContext calleeCtx = callGraph == null
                            ? null : callGraph.getMethodContext(callee);
                    if (calleeCtx != null) {
                        putNullableTypeArguments(frame, resultId, NullnessAnnotations
                                .nullableReturnTypeArgumentIndices(calleeCtx.getMethod()));
                    }
                    NullState refined = frame.valueFacts.get(frame.canonicalValueId(resultId));
                    if (refined == null) refined = frame.valueFacts.get(resultId);
                    if (refined != null
                            && (refined.isDefinitelyNonNull() || refined.isDefinitelyNull())) {
                        res = refined;
                    }
                    frame.valueFacts.remove(resultId);
                    if (res instanceof NullState.FromLibraryNullable || res instanceof FromCall) {
                        frame.valueOrigins.put(resultId, res);
                    } else {
                        frame.valueOrigins.remove(resultId);
                    }
                    frame.push(new StackSlot(res, null, retType.getSize(), resultId));
                } else {
                    String nullCheckPredicate = Type.BOOLEAN.equals(retType)
                            ? booleanPredicateId(callee, nullCheckArgument, consumedValues, frame)
                            : null;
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

    private static boolean isBooleanPredicate(StackSlot slot) {
        String id = slot.valueId();
        return id != null && (id.startsWith(NULL_CHECK_PREDICATE_PREFIX)
                || id.startsWith(MAP_KEY_PREDICATE_PREFIX)
                || id.startsWith(OPTIONAL_PRESENT_PREDICATE_PREFIX)
                || id.startsWith(INSTANCEOF_PREDICATE_PREFIX)
                || id.startsWith(NON_SHORT_CIRCUIT_PREFIX));
    }

    private static boolean isNullPredicate(StackSlot slot) {
        String id = slot.valueId();
        return id != null && id.startsWith(NULL_CHECK_PREDICATE_PREFIX);
    }

    /** 从 null 比较向前查找按位布尔运算，识别 `x != null & expr` 形态。 */
    private static boolean hasForwardNonShortCircuit(InstructionHandle handle) {
        InstructionHandle current = handle.getNext();
        for (int i = 0; i < 16 && current != null; i++, current = current.getNext()) {
            Instruction inst = current.getInstruction();
            if (inst instanceof org.apache.bcel.generic.IAND
                    || inst instanceof org.apache.bcel.generic.IOR) {
                return true;
            }
            if (inst instanceof ReturnInstruction) break;
        }
        return false;
    }

    /** 源码 `x != null & expr` 会先生成 null 分支再按位与，这里做有界回溯识别。 */
    private static boolean hasNearNullComparison(InstructionHandle handle) {
        InstructionHandle current = handle.getPrev();
        for (int i = 0; i < 10 && current != null; i++, current = current.getPrev()) {
            Instruction inst = current.getInstruction();
            if (inst instanceof org.apache.bcel.generic.IFNULL
                    || inst instanceof org.apache.bcel.generic.IFNONNULL
                    || inst instanceof org.apache.bcel.generic.IF_ACMPEQ
                    || inst instanceof org.apache.bcel.generic.IF_ACMPNE) {
                return true;
            }
        }
        return false;
    }

    private boolean isNullableContainerElement(MethodSignature signature,
                                               FrameState frame,
                                               List<StackSlot> consumedValues) {
        if (consumedValues.isEmpty()) return false;
        String owner = signature.getClassName();
        String name = signature.getMethodName();
        int argumentIndex;
        if (("java.util.List".equals(owner) || "java.util.ArrayList".equals(owner)
                || "java.util.LinkedList".equals(owner) || "java.util.Collection".equals(owner))
                && "get".equals(name)) {
            argumentIndex = 0;
        } else if (("java.util.Map".equals(owner) || "java.util.HashMap".equals(owner)
                || "java.util.LinkedHashMap".equals(owner) || "java.util.TreeMap".equals(owner))
                && ("get".equals(name) || "getOrDefault".equals(name))) {
            argumentIndex = 1;
        } else if ("java.util.Optional".equals(owner)
                && ("get".equals(name) || "orElse".equals(name) || "orElseThrow".equals(name))) {
            argumentIndex = 0;
        } else {
            return false;
        }
        return nullableTypeArgumentsOf(frame, consumedValues.get(0).valueId()).contains(argumentIndex);
    }

    private String nullableLibraryMethod(MethodSignature signature) {
        String modeled = libraryModels.nullableMethodName(signature);
        if (modeled != null) return modeled;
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
        return libraryModels.isNonNullReturn(signature) || isAssertionMethod(signature);
    }

    private boolean isAssertionMethod(MethodSignature signature) {
        if (libraryModels.isAssertionMethod(signature)) return true;
        String owner = signature.getClassName();
        String name = signature.getMethodName();
        return ("java.util.Objects".equals(owner) && "requireNonNull".equals(name))
                || ("com.google.common.base.Preconditions".equals(owner) && "checkNotNull".equals(name))
                || ("org.springframework.util.Assert".equals(owner)
                    && ("notNull".equals(name) || "stateNotNull".equals(name)))
                || ("org.apache.commons.lang3.Validate".equals(owner) && "notNull".equals(name))
                || ("org.junit.Assert".equals(owner) && "assertNotNull".equals(name))
                || ("org.junit.jupiter.api.Assertions".equals(owner) && "assertNotNull".equals(name));
    }

    public boolean isKnownNonMutatingCall(MethodSignature signature) {
        if (isAssertionMethod(signature)) return true;
        String owner = signature.getClassName();
        String name = signature.getMethodName();
        if ("java.util.Objects".equals(owner)) {
            return switch (name) {
                case "isNull", "nonNull" -> "(Ljava/lang/Object;)Z".equals(signature.getDescriptor());
                case "equals", "deepEquals" -> "(Ljava/lang/Object;Ljava/lang/Object;)Z"
                        .equals(signature.getDescriptor());
                default -> false;
            };
        }
        if ("java.lang.String".equals(owner) && "equals".equals(name)) {
            return "(Ljava/lang/Object;)Z".equals(signature.getDescriptor());
        }
        if ("java.util.Map".equals(owner) || "java.util.HashMap".equals(owner)
                || "java.util.LinkedHashMap".equals(owner) || "java.util.TreeMap".equals(owner)) {
            return "containsKey".equals(name) && "(Ljava/lang/Object;)Z".equals(signature.getDescriptor());
        }
        if ("java.util.Optional".equals(owner)) {
            return "isPresent".equals(name) && "()Z".equals(signature.getDescriptor());
        }
        return false;
    }

    private void applyEnsuresNonNull(FrameState frame,
                                     MethodSignature callee,
                                     List<StackSlot> consumedValues) {
        MethodContext calleeCtx = callGraph == null ? null : callGraph.getMethodContext(callee);
        if (calleeCtx == null) return;
        List<String> fields = NullnessAnnotations.ensuresNonNullFields(calleeCtx.getMethod());
        if (fields.isEmpty()) return;
        String owner = callee.getClassName();
        boolean isStatic = calleeCtx.getMethod().isStatic();
        String receiver = consumedValues.isEmpty() ? null : predicateSourceId(consumedValues.get(0));
        frame.contractNonNullFields.addAll(fields);
        for (String field : fields) {
            String fieldId = isStatic
                    ? staticFieldValueId(frame, owner, field)
                    : receiver == null ? null : fieldValueId(frame, receiver, owner, field);
            if (fieldId != null) frame.valueFacts.put(fieldId, NullState.CHECKED_NON_NULL);
        }
    }

    private String booleanPredicateId(MethodSignature signature,
                                      StackSlot argument,
                                      List<StackSlot> consumedValues,
                                      FrameState frame) {
        String nullPredicate = nullCheckPredicateId(signature, argument);
        if (nullPredicate != null) return nullPredicate;
        nullPredicate = equalsNullPredicateId(signature, consumedValues, frame);
        if (nullPredicate != null) return nullPredicate;
        MethodContext calleeCtx = callGraph == null ? null : callGraph.getMethodContext(signature);
        if (calleeCtx != null && !consumedValues.isEmpty()) {
            String receiver = predicateSourceId(consumedValues.get(0));
            String owner = signature.getClassName();
            for (NullnessAnnotations.EnsuresNonNullIf contract
                    : NullnessAnnotations.ensuresNonNullIf(calleeCtx.getMethod())) {
                boolean declared = Arrays.stream(calleeCtx.getJavaClass().getFields())
                        .anyMatch(field -> field.getName().equals(contract.expression()));
                if (declared && receiver != null) {
                    return CONTRACT_PREDICATE_PREFIX + contract.result() + "|" + receiver
                            + "|" + owner + "|" + contract.expression();
                }
            }
        }
        String owner = signature.getClassName();
        String name = signature.getMethodName();
        if (("java.util.Map".equals(owner) || "java.util.HashMap".equals(owner)
                || "java.util.LinkedHashMap".equals(owner) || "java.util.TreeMap".equals(owner))
                && "containsKey".equals(name) && consumedValues.size() >= 2) {
            String receiver = predicateSourceId(consumedValues.get(0));
            String key = predicateSourceId(consumedValues.get(1));
            return receiver == null || key == null
                    ? null : MAP_KEY_PREDICATE_PREFIX + receiver + "|" + key;
        }
        if ("java.util.Optional".equals(owner) && "isPresent".equals(name)
                && !consumedValues.isEmpty()) {
            String receiver = predicateSourceId(consumedValues.get(0));
            return receiver == null ? null : OPTIONAL_PRESENT_PREDICATE_PREFIX + receiver;
        }
        return null;
    }

    private String syntheticResultId(MethodSignature signature,
                                     List<StackSlot> consumedValues,
                                     String fallbackId) {
        if (consumedValues.isEmpty()) return fallbackId;
        String receiver = predicateSourceId(consumedValues.get(0));
        String owner = signature.getClassName();
        String name = signature.getMethodName();
        if (("java.util.Map".equals(owner) || "java.util.HashMap".equals(owner)
                || "java.util.LinkedHashMap".equals(owner) || "java.util.TreeMap".equals(owner))
                && "get".equals(name) && consumedValues.size() >= 2) {
            String key = predicateSourceId(consumedValues.get(1));
            return receiver == null || key == null ? fallbackId
                    : "mapget|" + receiver + "|" + key;
        }
        if ("java.util.Optional".equals(owner)
                && ("get".equals(name) || "orElseThrow".equals(name))) {
            return receiver == null ? fallbackId
                    : "optionalget|" + receiver;
        }
        return fallbackId;
    }

    private String equalsNullPredicateId(MethodSignature signature,
                                         List<StackSlot> consumedValues,
                                         FrameState frame) {
        String owner = signature.getClassName();
        String name = signature.getMethodName();
        boolean objectsEquals = "java.util.Objects".equals(owner)
                && ("equals".equals(name) || "deepEquals".equals(name));
        boolean stringEquals = "java.lang.String".equals(owner) && "equals".equals(name);
        if (!objectsEquals && !stringEquals) return null;
        if (objectsEquals && consumedValues.size() >= 2) {
            for (int i = 0; i < 2; i++) {
                if (!(sourceState(frame, consumedValues.get(i)) instanceof DefiniteNull)) continue;
                String other = predicateSourceId(consumedValues.get(1 - i));
                if (other != null) return NULL_CHECK_PREDICATE_PREFIX + "null|" + other;
            }
        }
        if (stringEquals && consumedValues.size() >= 2
                && sourceState(frame, consumedValues.get(1)) instanceof DefiniteNull) {
            String receiver = predicateSourceId(consumedValues.get(0));
            if (receiver != null) return NULL_CHECK_PREDICATE_PREFIX + "null|" + receiver;
        }
        return null;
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

    private static LambdaBinding lambdaBinding(NullState.FromLambda lambda,
                                               List<NullState> outerArguments) {
        List<StackSlot> captures = lambda.captures().stream()
                .map(capture -> {
                    if (capture instanceof NullState.FromParam fromParam
                            && fromParam.paramIndex() >= 0
                            && fromParam.paramIndex() < outerArguments.size()) {
                        return outerArguments.get(fromParam.paramIndex());
                    }
                    return capture;
                })
                .map(state -> new StackSlot(state, null, 1, null))
                .toList();
        return new LambdaBinding(lambda.implementation(), captures);
    }

    private static List<NullState> concat(List<StackSlot> captures, List<NullState> arguments) {
        List<NullState> result = new ArrayList<>(captures.size() + arguments.size());
        for (StackSlot capture : captures) result.add(capture.state());
        result.addAll(arguments);
        return result;
    }

    private String predicateSourceId(StackSlot value) {
        return value.valueId() == null
                ? value.sourceLocalSlot() == null ? null : "slot:" + value.sourceLocalSlot()
                : "id:" + value.valueId();
    }

    private List<MethodContext> callTargets(MethodSignature caller,
                                            MethodSignature callee,
                                            boolean virtualDispatch) {
        if (callGraph == null) return List.of();
        if (!virtualDispatch) {
            return Optional.ofNullable(callGraph.getMethodContext(callee)).stream().toList();
        }
        return callGraph.getExternalCalleeContexts(caller, callee);
    }

    private String fieldValueId(FrameState frame, String receiverId, String ownerClass, String fieldName) {
        if (receiverId == null) return null;
        String canonical = frame.canonicalValueId(receiverId);
        String key = canonical + "|" + ownerClass + "|" + fieldName;
        int version = frame.fieldVersions.getOrDefault("instance:" + key, 0);
        String preferred = "field:" + canonical + "." + ownerClass + "." + fieldName + "@v" + version;
        return frame.valueNumber("field|" + key + "@v" + version, preferred);
    }

    private Set<Integer> nullableTypeArgumentsForField(MethodContext context, String fieldName) {
        org.apache.bcel.classfile.Field[] fields = context.getJavaClass().getFields();
        for (org.apache.bcel.classfile.Field field : fields) {
            if (fieldName.equals(field.getName())) {
                return NullnessAnnotations.nullableFieldTypeArgumentIndices(field);
            }
        }
        return Set.of();
    }

    private void putNullableTypeArguments(FrameState frame, String valueId, Set<Integer> indices) {
        if (valueId == null || indices.isEmpty()) return;
        frame.nullableTypeArguments.put(frame.canonicalValueId(valueId), new HashSet<>(indices));
    }

    private Set<Integer> nullableTypeArgumentsOf(FrameState frame, String valueId) {
        if (valueId == null) return Set.of();
        Set<Integer> indices = frame.nullableTypeArguments.get(frame.canonicalValueId(valueId));
        if (indices == null) indices = frame.nullableTypeArguments.get(valueId);
        return indices == null ? Set.of() : indices;
    }

    private void setFieldVersion(FrameState frame, String key, int instructionPosition) {
        frame.fieldVersions.put(key, instructionPosition);
    }

    private String staticFieldValueId(FrameState frame, String ownerClass, String fieldName) {
        String key = ownerClass + "." + fieldName;
        int version = frame.fieldVersions.getOrDefault("static:" + key, 0);
        return "static:" + key + "@v" + version;
    }

    private NullState fieldContractState(String ownerClass, String fieldName, String fieldDescriptor) {
        if (callGraph == null) return null;
        return callGraph.getFieldDeclaration(ownerClass, fieldName, fieldDescriptor)
                .map(declaration -> {
                    if (NullnessAnnotations.hasUnknownNullnessFieldContract(declaration.field())) {
                        return NullState.UNKNOWN;
                    }
                    if (NullnessAnnotations.hasNullableFieldContract(declaration.field())) {
                        return NullState.MAYBE_NULL;
                    }
                    return NullnessAnnotations.hasNonNullFieldContract(
                            declaration.field(), declaration.declaringClass(), declaration.packageNullMarked())
                            ? NullState.DEFINITE_NON_NULL : null;
                })
                .orElse(null);
    }

    private String arrayElementValueId(FrameState frame, String arrayId, String indexId) {
        if (arrayId == null || indexId == null) return null;
        String canonicalArray = frame.canonicalValueId(arrayId);
        String canonicalIndex = frame.canonicalValueId(indexId);
        String preferred = "array-element:" + canonicalArray + "[" + canonicalIndex + "]";
        return frame.valueNumber("array-element|" + canonicalArray + "|" + canonicalIndex, preferred);
    }

    private void invalidateArrayElements(FrameState frame, String arrayId) {
        if (arrayId == null) return;
        String canonical = frame.canonicalValueId(arrayId);
        String prefix = "array-element:" + canonical + "[";
        frame.valueFacts.keySet().removeIf(valueId -> valueId.startsWith(prefix));
    }

    private void invalidateValuePath(FrameState frame, String valueId) {
        if (valueId != null) {
            String canonical = frame.canonicalValueId(valueId);
            frame.valueFacts.keySet().removeIf(candidate ->
                    candidate.equals(canonical) || candidate.startsWith(canonical + "."));
            frame.valueOrigins.keySet().removeIf(candidate ->
                    candidate.equals(canonical) || candidate.startsWith(canonical + "."));
        }
    }

    private void invalidateReceiverFields(FrameState frame, String receiverId) {
        if (receiverId == null) return;
        String canonical = frame.canonicalValueId(receiverId);
        String prefix = "field:" + canonical + ".";
        frame.valueFacts.keySet().removeIf(valueId -> valueId.startsWith(prefix));
        frame.valueOrigins.keySet().removeIf(valueId -> valueId.startsWith(prefix));
    }

    /** 把因未知副作用而不可信的判空结论标记为 Invalidated，而不是直接沿用。 */
    private void invalidateCheckedFacts(FrameState frame, String receiverId, String cause) {
        if (receiverId == null) return;
        String canonical = frame.canonicalValueId(receiverId);
        String fieldPrefix = "field:" + canonical + ".";
        Set<String> affected = new HashSet<>();
        for (Map.Entry<String, NullState> entry : frame.valueFacts.entrySet()) {
            if (!entry.getValue().isChecked()) continue;
            String key = frame.canonicalValueId(entry.getKey());
            if (key.equals(canonical) || key.startsWith(fieldPrefix) || key.startsWith("static:")) {
                affected.add(entry.getKey());
            }
        }
        for (String key : affected) {
            frame.valueFacts.put(key, new NullState.Invalidated(frame.valueFacts.get(key), cause));
        }
        for (Map.Entry<Integer, String> local : frame.localValueIds.entrySet()) {
            String key = frame.canonicalValueId(local.getValue());
            if (!affected.contains(key) && !affected.contains(local.getValue())) continue;
            NullState state = frame.locals.get(local.getKey());
            if (state != null && state.isChecked()) {
                frame.locals.put(local.getKey(), new NullState.Invalidated(state, cause));
            }
        }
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
            StackSlot targetSlot = dereferencedSlot(inst, frame, cpg);
            NullState targetState = targetSlot == null ? null : targetSlot.state();
            if (targetState == null || !targetState.isPotentiallyRisky()) continue;

            boolean unconditional = derefAnalyzer.isOnAllPaths(ih);
            int pathComplexity = targetState instanceof NullState.MaybeNullOnComplexPath complex
                    ? complex.depth()
                    : (targetState instanceof NullState.MaybeNull ? 1 : 0);
            String weakReason = null;
            if (!PathFeasibilityChecker.isFeasible(frame.pathConstraints)) {
                weakReason = "INFEASIBLE_PATH";
            } else if (frame.isExceptionPath()) weakReason = "EXCEPTION_PATH";
            else if (frame.isSwitchDefaultPath()) weakReason = "SWITCH_DEFAULT";
            else if (isInsideExplicitNullCatch(ctx, ih)) weakReason = "NULL_CATCH";
            else if (hasManyPrecedingNullTests(ctx, ih)) weakReason = "MANY_NULL_TESTS";
            else if (targetState instanceof NullState.Invalidated) weakReason = "INVALIDATED_BY_CALL";
            else if (frame.nonShortCircuit) weakReason = "NON_SHORT_CIRCUIT";

            String valueId = targetSlot.valueId();
            String canonical = frame.canonicalValueId(valueId);
            NullState origin = canonical == null ? null : frame.valueOrigins.get(canonical);
            if (origin == null && valueId != null) origin = frame.valueOrigins.get(valueId);
            if (origin == null && (targetState instanceof FromCall
                    || targetState instanceof FromField || targetState instanceof FromStaticField
                    || targetState instanceof NullState.FromLibraryNullable)) {
                origin = targetState;
            }
            List<InstructionHandle> nullSources = prunePostDominated(
                    findNullSourceHandles(ctx, frames, frame, canonical), derefAnalyzer);
            List<InstructionHandle> doomedHandles = prunePostDominated(
                    findDoomedHandles(ctx, frames, frame, canonical, derefAnalyzer), derefAnalyzer);
            List<InstructionHandle> derefHandles = prunePostDominated(
                    findDerefHandles(ctx, frames, frame, canonical), derefAnalyzer);
            boolean valueUnconditional = nullSources.stream()
                    .anyMatch(source -> derefAnalyzer.isUnconditionallyDereferenced(source, canonical));
            risks.add(new DerefCandidate(ih, ctx.getLineNumber(ih), inst.toString(cpg.getConstantPool()),
                    targetState, unconditional, pathComplexity, weakReason != null, weakReason,
                    valueId, origin, valueUnconditional, nullSources, doomedHandles, derefHandles, true));
        }
        return risks;
    }

    /**
     * 以变更点为锚点扩展候选：除了变更指令本身，还覆盖从变更点沿 CFG 可达的解引用指令。
     * 这样“变更处赋空、未变更处解引用”也能产生候选，再由 ChangeImpactAnalyzer 判定是否真正锚定。
     */
    public List<DerefCandidate> findDereferenceRisks(MethodContext ctx, ChangedMethodDetail detail) {
        if (detail == null || detail.methodLevel() || detail.changedHandles().isEmpty()) {
            return findDereferenceRisks(ctx, detail == null ? Set.of() : detail.changedHandles());
        }
        ChangeImpactAnalyzer impact = new ChangeImpactAnalyzer(this);
        Set<InstructionHandle> reachable = impact.reachableFromChange(ctx, detail);
        Set<InstructionHandle> expanded = new LinkedHashSet<>(detail.changedHandles());
        Map<InstructionHandle, FrameState> frames = analyze(ctx);
        ConstantPoolGen cpg = ctx.getCpg();
        for (InstructionHandle handle : reachable) {
            FrameState frame = frames.get(handle);
            if (frame != null && dereferencedSlot(handle.getInstruction(), frame, cpg) != null) {
                expanded.add(handle);
            }
        }
        List<DerefCandidate> candidates = findDereferenceRisks(ctx, expanded);
        List<DerefCandidate> anchored = new ArrayList<>();
        for (DerefCandidate candidate : candidates) {
            anchored.add(candidate.withChangeAnchored(impact.isAnchored(ctx, detail, candidate)));
        }
        return anchored;
    }

    private List<InstructionHandle> findNullSourceHandles(MethodContext ctx,
                                                          Map<InstructionHandle, FrameState> frames,
                                                          FrameState derefFrame,
                                                          String canonicalValueId) {
        if (canonicalValueId == null || ctx.getInstructionList() == null) return List.of();
        ConstantPoolGen cpg = ctx.getCpg();
        List<InstructionHandle> sources = new ArrayList<>();
        for (InstructionHandle handle : ctx.getInstructionList().getInstructionHandles()) {
            FrameState state = frames.get(handle);
            if (state == null) continue;
            Instruction inst = handle.getInstruction();
            if (valueIdMatchesFieldRead(inst, state, cpg, derefFrame, canonicalValueId)) {
                sources.add(handle);
                continue;
            }
            String producedId = instructionId(ctx, handle);
            if (canonicalValueId.equals(derefFrame.canonicalValueId(producedId))
                    && producesNullableReference(inst, cpg)) {
                sources.add(handle);
                continue;
            }
            if (isNullComparison(inst)) {
                for (StackSlot slot : state.stack) {
                    if (slot.valueId() != null
                            && canonicalValueId.equals(derefFrame.canonicalValueId(slot.valueId()))) {
                        sources.add(handle);
                        break;
                    }
                }
            }
        }
        return sources;
    }

    private static String instructionId(MethodContext ctx, InstructionHandle handle) {
        return ctx.getSignature() + "@" + handle.getPosition();
    }

    private static boolean producesNullableReference(Instruction inst, ConstantPoolGen cpg) {
        if (inst instanceof ACONST_NULL || inst instanceof GETFIELD
                || inst instanceof GETSTATIC || inst instanceof AALOAD) {
            return true;
        }
        return inst instanceof InvokeInstruction invoke
                && !Type.VOID.equals(invoke.getReturnType(cpg));
    }

    private boolean valueIdMatchesFieldRead(Instruction inst,
                                            FrameState state,
                                            ConstantPoolGen cpg,
                                            FrameState derefFrame,
                                            String canonicalValueId) {
        if (inst instanceof GETSTATIC gs) {
            String fieldId = staticFieldValueId(derefFrame, gs.getClassName(cpg), gs.getFieldName(cpg));
            return canonicalValueId.equals(derefFrame.canonicalValueId(fieldId));
        }
        if (inst instanceof GETFIELD gf && !state.stack.isEmpty()) {
            String receiverId = state.stack.get(state.stack.size() - 1).valueId();
            String fieldId = fieldValueId(state, receiverId, gf.getClassName(cpg), gf.getFieldName(cpg));
            return fieldId != null && canonicalValueId.equals(derefFrame.canonicalValueId(fieldId));
        }
        return false;
    }

    private static boolean isNullComparison(Instruction inst) {
        return inst instanceof IFNULL || inst instanceof IFNONNULL
                || inst instanceof IF_ACMPEQ || inst instanceof IF_ACMPNE;
    }

    private List<InstructionHandle> findDerefHandles(MethodContext ctx,
                                                    Map<InstructionHandle, FrameState> frames,
                                                    FrameState derefFrame,
                                                    String canonicalValueId) {
        if (canonicalValueId == null || ctx.getInstructionList() == null) return List.of();
        ConstantPoolGen cpg = ctx.getCpg();
        List<InstructionHandle> handles = new ArrayList<>();
        for (InstructionHandle handle : ctx.getInstructionList().getInstructionHandles()) {
            FrameState frame = frames.get(handle);
            if (frame == null) continue;
            StackSlot slot = dereferencedSlot(handle.getInstruction(), frame, cpg);
            if (slot != null && slot.valueId() != null
                    && canonicalValueId.equals(derefFrame.canonicalValueId(slot.valueId()))) {
                handles.add(handle);
            }
        }
        return handles;
    }

    private List<InstructionHandle> findDoomedHandles(MethodContext ctx,
                                                      Map<InstructionHandle, FrameState> frames,
                                                      FrameState derefFrame,
                                                      String canonicalValueId,
                                                      UnconditionalDerefAnalyzer derefAnalyzer) {
        if (canonicalValueId == null || ctx.getInstructionList() == null) return List.of();
        List<InstructionHandle> handles = new ArrayList<>();
        for (InstructionHandle handle : ctx.getInstructionList().getInstructionHandles()) {
            FrameState frame = frames.get(handle);
            if (frame == null) continue;
            boolean knownNull = frame.valueFacts.entrySet().stream()
                    .anyMatch(entry -> canonicalValueId.equals(derefFrame.canonicalValueId(entry.getKey()))
                            && isNullOriginState(entry.getValue()));
            if (knownNull && derefAnalyzer.isUnconditionallyDereferenced(handle, canonicalValueId)) {
                handles.add(handle);
            }
        }
        return handles;
    }

    private static boolean isNullOriginState(NullState state) {
        return state.isDefinitelyNull()
                || state instanceof MaybeNull
                || state instanceof FromCall
                || state instanceof FromField
                || state instanceof FromStaticField
                || state instanceof NullState.FromLibraryNullable
                || (state instanceof NullState.ExceptionValue exception
                    && isNullOriginState(exception.delegate()));
    }

    private static List<InstructionHandle> prunePostDominated(List<InstructionHandle> handles,
                                                              UnconditionalDerefAnalyzer analyzer) {
        List<InstructionHandle> result = new ArrayList<>();
        for (InstructionHandle handle : handles) {
            boolean redundant = handles.stream()
                    .anyMatch(other -> analyzer.isStrictlyPostDominatedBy(handle, other));
            if (!redundant) result.add(handle);
        }
        return result;
    }

    /** 编译器为 try-with-resources 生成的 close()/addSuppressed() 前置判空不应作为冗余检查报告。 */
    private boolean isGeneratedCloseCheck(MethodContext ctx, InstructionHandle handle) {
        Instruction inst = handle.getInstruction();
        if (!(inst instanceof IFNULL || inst instanceof IFNONNULL
                || inst instanceof IF_ACMPEQ || inst instanceof IF_ACMPNE)) return false;
        ConstantPoolGen cpg = ctx.getCpg();
        InstructionHandle current = handle.getNext();
        for (int i = 0; i < 12 && current != null; i++, current = current.getNext()) {
            Instruction candidate = current.getInstruction();
            if (!(candidate instanceof InvokeInstruction invoke)) continue;
            String owner = invoke.getClassName(cpg);
            String name = invoke.getMethodName(cpg);
            if ("close".equals(name)
                    && ("java.lang.AutoCloseable".equals(owner) || "java.io.Closeable".equals(owner))) {
                return true;
            }
            if ("addSuppressed".equals(name) && isThrowable(owner)) {
                return true;
            }
        }
        return false;
    }

    private boolean isThrowable(String owner) {
        if ("java.lang.Throwable".equals(owner)) return true;
        return callGraph != null && callGraph.isSubtypeOf(owner, "java.lang.Throwable");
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
            if (isGeneratedCloseCheck(ctx, ih)) continue;
            Instruction inst = ih.getInstruction();
            String kind = null;
            if (inst instanceof IFNULL || inst instanceof IFNONNULL) {
                NullState state = frame.peek(0).state();
                if (state.isDefinitelyNull()) {
                    kind = "NULL_VALUE";
                } else if (state.isDefinitelyNonNull()) {
                    kind = state.wouldHaveBeenAKaboom() ? "WOULD_HAVE_BEEN_A_NPE" : "NONNULL_VALUE";
                }
            } else if (inst instanceof IF_ACMPEQ || inst instanceof IF_ACMPNE) {
                StackSlot left = frame.peek(1);
                StackSlot right = frame.peek(0);
                boolean involvesNull = left.state().isDefinitelyNull()
                        || right.state().isDefinitelyNull();
                if (involvesNull && knownReferenceEquality(frame, left, right) != null) {
                    kind = left.state().isDefinitelyNull() && right.state().isDefinitelyNull()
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
                    ClassRepository.FieldDeclaration declaration =
                            callGraph.getFieldDeclaration(owner, name, descriptor).orElse(null);
                    if (declaration != null && NullnessAnnotations.hasNonNullFieldContract(
                            declaration.field(), declaration.declaringClass(), declaration.packageNullMarked())) {
                        kind = "STORE_INTO_NONNULL_FIELD";
                    }
                }
            } else if (inst instanceof InvokeInstruction invoke) {
                MethodSignature callee = new MethodSignature(
                        invoke.getClassName(cpg), invoke.getMethodName(cpg), invoke.getSignature(cpg));
                List<MethodContext> targets = callTargets(ctx.getSignature(), callee,
                        inst instanceof INVOKEVIRTUAL || inst instanceof INVOKEINTERFACE);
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
            List<MethodContext> targets = callTargets(ctx.getSignature(), callee,
                    inst instanceof INVOKEVIRTUAL || inst instanceof INVOKEINTERFACE);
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

    boolean isInsideExplicitNullCatch(MethodContext ctx, InstructionHandle handle) {
        int position = handle.getPosition();
        for (CodeExceptionGen handler : ctx.getMethodGen().getExceptionHandlers()) {
            ObjectType catchType = handler.getCatchType();
            if (catchType == null
                    || !"java.lang.NullPointerException".equals(catchType.getClassName())) {
                continue;
            }
            int start = handler.getStartPC().getPosition();
            int end = handler.getEndPC().getPosition();
            if (position >= start && position <= end) return true;
        }
        return false;
    }

    boolean isInsideNullCatch(MethodContext ctx, InstructionHandle handle) {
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
                    StackSlot slot = frame.peek(0);
                    LambdaBinding binding = slot.valueId() == null
                            ? null : frame.lambdaBindings.get(slot.valueId());
                    NullState retVal = binding == null
                            ? slot.state()
                            : new NullState.FromLambda(binding.implementation(),
                                    binding.captures().stream().map(StackSlot::state).toList());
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
        List<ClassRepository.MethodDeclaration> inherited =
                callGraph.getInheritedMethodDeclarations(context.getSignature());
        for (ClassRepository.MethodDeclaration declaration : inherited) {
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
        List<ClassRepository.MethodDeclaration> inherited =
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
