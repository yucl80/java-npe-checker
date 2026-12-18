package com.npechecker.analysis;

import com.npechecker.analysis.IntraProceduralNullAnalyzer.DerefCandidate;
import com.npechecker.analysis.IntraProceduralNullAnalyzer.FrameState;
import com.npechecker.analysis.IntraProceduralNullAnalyzer.StackSlot;
import com.npechecker.callgraph.ClassRepository;
import com.npechecker.callgraph.ClassRepository.FieldWriteSite;
import com.npechecker.model.MethodSignature;
import com.npechecker.model.MethodSignature.CallSite;
import com.npechecker.model.MethodSignature.MethodContext;
import com.npechecker.model.NpeRisk;
import com.npechecker.model.NpeRisk.RiskVerdict;
import com.npechecker.model.NullState;
import com.npechecker.model.NullState.*;
import com.npechecker.model.WarningProperty;
import com.npechecker.model.RootCause;
import org.apache.bcel.generic.ARETURN;
import org.apache.bcel.generic.ATHROW;
import org.apache.bcel.generic.BranchInstruction;
import org.apache.bcel.generic.FieldInstruction;
import org.apache.bcel.generic.GotoInstruction;
import org.apache.bcel.generic.Instruction;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InstructionList;
import org.apache.bcel.generic.InvokeInstruction;
import org.apache.bcel.generic.PUTFIELD;
import org.apache.bcel.generic.PUTSTATIC;
import org.apache.bcel.generic.ReturnInstruction;
import org.apache.bcel.generic.Select;

import java.util.*;

/**
 * 第 4 步：沿调用链逆向计算，判断存在风险的变量是否在前面的调用节点中被赋值或初始化。
 */
public class InterProceduralBackwardTracer {

    private final ClassRepository callGraph;
    private final IntraProceduralNullAnalyzer intraAnalyzer;
    private final MethodEffectAnalyzer effects;
    private final int maxDepth;
    private final NullnessSummaryDatabase summaries;

    /** 结构化的根因证据；trace 仅用于人可读展示，不再参与核心判定。 */
    private static final class TraceContext {
        final List<MethodEffectAnalyzer.RootCauseHint> hints = new ArrayList<>();
        final List<MethodSignature> callChain = new ArrayList<>();
        boolean nullRootFound;
        boolean safePath;
        boolean locatedRoot;
        String rootKind;
        MethodSignature rootMethod;
        int rootLine = -1;
        String rootDescription;
        Integer callSiteLine;
        Integer callSiteOrdinal;
        String libraryModelHit;

        void markLibraryModel(String model) {
            if (libraryModelHit == null && model != null) libraryModelHit = model;
        }

        void markCallSite(Integer line, Integer ordinal) {
            if (callSiteLine == null) callSiteLine = line;
            if (callSiteOrdinal == null) callSiteOrdinal = ordinal;
        }

        void markNullRoot(String kind, MethodSignature method, int line, String description) {
            nullRootFound = true;
            locatedRoot = true;
            rootKind = kind;
            rootMethod = method;
            rootLine = line;
            rootDescription = description;
        }

        void markSafe() {
            safePath = true;
        }

        boolean hasStructuredRoot() {
            return rootMethod != null || !hints.isEmpty() || locatedRoot;
        }
    }

    public InterProceduralBackwardTracer() {
        this(null, new IntraProceduralNullAnalyzer(), 8, null);
    }

    public InterProceduralBackwardTracer(ClassRepository callGraph,
                                         IntraProceduralNullAnalyzer intraAnalyzer,
                                         int maxDepth) {
        this(callGraph, intraAnalyzer, maxDepth, null);
    }

    public InterProceduralBackwardTracer(ClassRepository callGraph,
                                         IntraProceduralNullAnalyzer intraAnalyzer,
                                         int maxDepth,
                                         NullnessSummaryDatabase summaries) {
        this.callGraph = callGraph;
        this.intraAnalyzer = intraAnalyzer;
        this.effects = new MethodEffectAnalyzer(intraAnalyzer);
        this.maxDepth = maxDepth;
        this.summaries = summaries;
    }

    public NpeRisk traceRisk(MethodContext changedMethod, DerefCandidate candidate) {
        NullState state = candidate.targetState();
        List<String> trace = new ArrayList<>();
        TraceContext ctx = new TraceContext();
        String startNode = changedMethod.getSignature() + " (line " + candidate.lineNumber() + ")";
        NullState source = state instanceof MaybeNull && candidate.origin() != null
                ? candidate.origin() : state;

        if (source instanceof DefiniteNull) {
            trace.add(startNode + " -> 解引用对象确定为空: " + state);
            return createRisk(changedMethod, candidate, state, RiskVerdict.CONFIRMED_NPE, trace, ctx);
        }
        if (source instanceof MaybeNull || source.isComplexPath()) {
            trace.add(startNode + " -> 存在解引用对象为空的可行路径: " + state);
            if (candidate.unconditionalDeref()) {
                trace.add("后向分析: 该值在后续正常路径上必然被解引用");
            }
            if (candidate.weakEvidence()) {
                trace.add(startNode + " -> 弱证据: 路径来自异常处理器或 switch default");
            }
            return createRisk(changedMethod, candidate, state, RiskVerdict.POTENTIAL_NPE, trace, ctx);
        }

        if (source instanceof FromParam fromParam) {
            int paramIndex = fromParam.paramIndex();
            RiskVerdict verdict = traceParamBackward(
                    changedMethod.getSignature(), paramIndex, 0,
                    new HashSet<>(), trace, startNode + " [param #" + paramIndex + "]", ctx);
            return createRisk(changedMethod, candidate, state,
                    finalizeVerdict(candidate, verdict, ctx, trace), trace, ctx);
        }
        if (source instanceof FromStaticField fromField) {
            RiskVerdict verdict = traceStaticFieldInitialization(
                    changedMethod.getSignature(), fromField.ownerClass(), fromField.fieldName(), trace, ctx);
            verdict = preserveMaybeNullVerdict(state, verdict, ctx);
            return createRisk(changedMethod, candidate, state,
                    finalizeVerdict(candidate, verdict, ctx, trace), trace, ctx);
        }

        if (source instanceof FromField fromField) {
            RiskVerdict verdict = traceFieldInitialization(changedMethod.getSignature(),
                    fromField.ownerClass(), fromField.fieldName(), trace, ctx);
            verdict = preserveMaybeNullVerdict(state, verdict, ctx);
            return createRisk(changedMethod, candidate, state,
                    finalizeVerdict(candidate, verdict, ctx, trace), trace, ctx);
        }

        if (source instanceof FromLambda fromLambda) {
            FromCall synthetic = new FromCall(fromLambda.implementation(), fromLambda.captures(), false);
            trace.add(startNode + " -> lambda 实现 " + fromLambda.implementation());
            RiskVerdict verdict = traceCalleeReturn(
                    synthetic, changedMethod.getSignature(), trace, startNode, new HashSet<>(), ctx);
            return createRisk(changedMethod, candidate, state,
                    finalizeVerdict(candidate, verdict, ctx, trace), trace, ctx);
        }

        if (source instanceof FromCall fromCall) {
            RiskVerdict verdict = traceCalleeReturn(
                    fromCall, changedMethod.getSignature(), trace, startNode, new HashSet<>(), ctx);
            return createRisk(changedMethod, candidate, state,
                    finalizeVerdict(candidate, verdict, ctx, trace), trace, ctx);
        }

        if (source instanceof NullState.FromLibraryNullable library) {
            ctx.markLibraryModel(library.methodName());
            trace.add(startNode + " -> 库方法 " + library.methodName() + " 可能返回 null: " + state);
            if (candidate.weakEvidence()) {
                trace.add(startNode + " -> 弱证据: 路径来自异常处理器或 switch default");
            }
            return createRisk(changedMethod, candidate, state, RiskVerdict.POTENTIAL_NPE,
                    trace, library.methodName(), ctx);
        }

        trace.add(startNode + " -> 状态未知: " + state);
        return createRisk(changedMethod, candidate, state, RiskVerdict.UNVALIDATED_INPUT, trace, ctx);
    }

    /**
     * 对齐 SpotBugs：来源可追溯的返回值/字段空值若在所有正常路径上必然解引用，
     * 即使抽象状态不是 DefiniteNull，也升级为核心结论。
     */
    private static RiskVerdict finalizeVerdict(DerefCandidate candidate,
                                               RiskVerdict verdict,
                                               TraceContext ctx,
                                               List<String> trace) {
        if ((verdict == RiskVerdict.POTENTIAL_NPE || verdict == RiskVerdict.UNVALIDATED_INPUT)
                && candidate.changeAnchored()
                && !(candidate.targetState() instanceof NullState.Invalidated)
                && candidate.valueUnconditionallyDereferenced()
                && isProvenanceQualified(candidate.origin())
                && ctx.nullRootFound
                && !ctx.safePath
                && ctx.locatedRoot) {
            trace.add("保证解引用: 可追溯的返回值/字段空值在所有正常路径上必然被解引用");
            return RiskVerdict.CONFIRMED_NPE;
        }
        return verdict;
    }

    private static RiskVerdict preserveMaybeNullVerdict(NullState state,
                                                       RiskVerdict verdict,
                                                       TraceContext ctx) {
        if (verdict == RiskVerdict.UNVALIDATED_INPUT
                && state instanceof MaybeNull
                && !ctx.locatedRoot) {
            return RiskVerdict.POTENTIAL_NPE;
        }
        return verdict;
    }

    private static boolean isProvenanceQualified(NullState origin) {
        return origin instanceof FromCall
                || origin instanceof FromField
                || origin instanceof FromStaticField;
    }

    private NpeRisk createRisk(MethodContext method,
                               DerefCandidate candidate,
                               NullState state,
                               RiskVerdict verdict,
                               List<String> trace,
                               TraceContext ctx) {
        return createRisk(method, candidate, state, verdict, trace,
                candidate.weakEvidenceReason(), ctx);
    }

    private NpeRisk createRisk(MethodContext method,
                               DerefCandidate candidate,
                               NullState state,
                               RiskVerdict verdict,
                               List<String> trace,
                               String contractKind,
                               TraceContext ctx) {
        boolean anchored = candidate.changeAnchored();
        if (!anchored && verdict == RiskVerdict.CONFIRMED_NPE) {
            verdict = RiskVerdict.POTENTIAL_NPE;
        }
        List<WarningProperty> properties = WarningProperty.combine(
                WarningProperty.fromWeakReason(candidate.weakEvidenceReason()),
                deriveWarningProperties(method, candidate, ctx));
        int rank = WarningProperty.rank(verdict, candidate.weakEvidence(),
                candidate.pathComplexity(), properties);
        NpeRisk risk = new NpeRisk(method.getSignature(), method.getJavaClass().getSourceFileName(),
                candidate.handle(), candidate.lineNumber(), candidate.instructionText(),
                state, verdict, trace,
                candidate.unconditionalDeref(), candidate.pathComplexity(), candidate.weakEvidence(),
                null, contractKind,
                candidate.valueUnconditionallyDereferenced(),
                evidenceLines(method, candidate.assignedNullHandles()),
                evidenceLines(method, candidate.doomedHandles()),
                evidenceLines(method, candidate.derefHandles()),
                properties, rank);
        if (verdict == RiskVerdict.UNVALIDATED_INPUT) {
            String joinedTrace = String.join("\n", trace);
            String reason;
            if (joinedTrace.contains("无已知上游调用者") || joinedTrace.contains("达到最大回溯深度")) {
                reason = "CALL_EDGE_MISSING";
            } else if (joinedTrace.contains("字段写入点") || joinedTrace.contains("构造")) {
                reason = "FIELD_WRITE_UNPROVEN";
            } else if (joinedTrace.contains("路径") || candidate.weakEvidence()) {
                reason = "PATH_CONDITION_UNKNOWN";
            } else {
                reason = "EXTERNAL_LIBRARY_UNKNOWN";
            }
            risk = risk.withEvidence(risk.evidence().withUnvalidated(
                    reason, "Objects.requireNonNull(...)", "low"));
        }
        if (verdict == RiskVerdict.CONFIRMED_NPE) {
            MethodEffectAnalyzer.RootCauseHint hint = ctx.hints.isEmpty() ? null : ctx.hints.get(0);
            RootCause rootCause = ctx.hasStructuredRoot()
                    ? RootCause.fromEvidence(method, candidate, state, ctx.rootKind,
                            ctx.rootMethod, ctx.rootLine, ctx.rootDescription, hint)
                    : RootCause.fromTrace(method, candidate, state, trace, candidate.origin(), hint);
            com.npechecker.model.RiskEvidence evidence = buildEvidence(
                    risk.evidence(), method, candidate, ctx, anchored);
            return risk.withRootCause(rootCause).withEvidence(evidence);
        }
        com.npechecker.model.RiskEvidence evidence = buildEvidence(
                risk.evidence(), method, candidate, ctx, anchored);
        return risk.withEvidence(evidence);
    }

    private com.npechecker.model.RiskEvidence buildEvidence(
            com.npechecker.model.RiskEvidence base,
            MethodContext method,
            DerefCandidate candidate,
            TraceContext ctx,
            boolean anchored) {
        List<com.npechecker.model.RiskEvidence.Step> path = new ArrayList<>();
        path.addAll(evidenceSteps(method, candidate.assignedNullHandles(), "NULL_SOURCE",
                candidate.targetState()));
        path.addAll(evidenceSteps(method, candidate.doomedHandles(), "DOOMED", candidate.targetState()));
        path.addAll(evidenceSteps(method, candidate.derefHandles(), "DEREFERENCE", candidate.targetState()));
        if (path.isEmpty()) {
            path.add(com.npechecker.model.RiskEvidence.Step.of("DEREFERENCE",
                    method.getSignature().toString(),
                    candidate.lineNumber() > 0 ? candidate.lineNumber() : null,
                    candidate.targetState().toString()));
        }

        List<com.npechecker.model.RiskEvidence.Step> triggers = new ArrayList<>();
        String location = method.getSignature().toString();
        if (candidate.weakEvidenceReason() != null) {
            triggers.add(com.npechecker.model.RiskEvidence.Step.of(candidate.weakEvidenceReason(),
                    location, candidate.lineNumber() > 0 ? candidate.lineNumber() : null,
                    candidate.targetState().toString()));
        }
        if (candidate.unconditionalDeref()) {
            triggers.add(com.npechecker.model.RiskEvidence.Step.of("UNCONDITIONAL_DEREF",
                    location, candidate.lineNumber() > 0 ? candidate.lineNumber() : null, ""));
        }
        if (candidate.valueUnconditionallyDereferenced()) {
            triggers.add(com.npechecker.model.RiskEvidence.Step.of("VALUE_UNCONDITIONAL_DEREF",
                    location, candidate.lineNumber() > 0 ? candidate.lineNumber() : null, ""));
        }
        if (ctx.rootKind != null) {
            triggers.add(com.npechecker.model.RiskEvidence.Step.of("NULL_ROOT:" + ctx.rootKind,
                    ctx.rootMethod == null ? location : ctx.rootMethod.toString(),
                    ctx.rootLine > 0 ? ctx.rootLine : null, ctx.rootDescription == null ? "" : ctx.rootDescription));
        }

        List<String> calls = ctx.callChain.stream().map(MethodSignature::toString).distinct().toList();
        return base.withChangeAnchored(anchored)
                .withTypeEvidence(intraAnalyzer.typeEvidence(method, candidate.handle()))
                .withTrace(path, triggers, calls)
                .withCallSite(ctx.callSiteLine, ctx.callSiteOrdinal)
                .withLibraryModel(ctx.libraryModelHit);
    }

    private static List<com.npechecker.model.RiskEvidence.Step> evidenceSteps(
            MethodContext method, List<InstructionHandle> handles, String kind, NullState state) {
        List<com.npechecker.model.RiskEvidence.Step> steps = new ArrayList<>();
        for (InstructionHandle handle : handles) {
            int line = method.getLineNumber(handle);
            steps.add(com.npechecker.model.RiskEvidence.Step.of(kind,
                    method.getSignature().toString(), line > 0 ? line : null, state.toString()));
        }
        return steps;
    }

    private static void appendCall(TraceContext ctx, MethodSignature signature) {
        if (signature != null && !ctx.callChain.contains(signature)) ctx.callChain.add(signature);
    }

    private static List<String> evidenceLines(MethodContext method, List<InstructionHandle> handles) {
        if (handles == null || handles.isEmpty()) return List.of();
        List<String> result = new ArrayList<>();
        for (InstructionHandle handle : handles) {
            int line = method.getLineNumber(handle);
            result.add(method.getSignature() + "@" + handle.getPosition()
                    + (line > 0 ? "(line " + line + ")" : ""));
        }
        return List.copyOf(result);
    }

    private List<WarningProperty> deriveWarningProperties(MethodContext method,
                                                          DerefCandidate candidate,
                                                          TraceContext ctx) {
        List<WarningProperty> properties = new ArrayList<>();
        if (candidate.pathComplexity() >= 2) properties.add(WarningProperty.COMPLEX_PATH);
        if ("NULL_CATCH".equals(candidate.weakEvidenceReason())) {
            properties.add(WarningProperty.EXPLICIT_NPE_CATCH);
        }
        if (candidate.unconditionalDeref()) properties.add(WarningProperty.UNCONDITIONAL_DEREF);
        if (candidate.valueUnconditionallyDereferenced()) {
            properties.add(WarningProperty.VALUE_UNCONDITIONAL_DEREF);
        }
        if (ctx.locatedRoot) properties.add(WarningProperty.NULL_ROOT_LOCATED);
        if (!ctx.safePath) properties.add(WarningProperty.NO_SAFE_COMPETING_PATH);
        if (candidate.targetState() instanceof DefiniteNull) {
            properties.add(WarningProperty.ACTUAL_PARAMETER_GUARANTEED_NULL);
        }
        if (candidate.origin() instanceof FromCall && !ctx.locatedRoot) {
            properties.add(WarningProperty.EXTERNAL_CALLEE_UNTRACED);
        }
        if (isLongRange(method, candidate)) {
            properties.add(WarningProperty.LONG_RANGE_NULL_SOURCE);
        }
        return properties;
    }

    private boolean isLongRange(MethodContext method, DerefCandidate candidate) {
        if (candidate.assignedNullHandles().isEmpty()) return false;
        InstructionHandle source = candidate.assignedNullHandles().get(0);
        return candidate.handle().getPosition() - source.getPosition() > 100;
    }

    /**
     * 情况 A：沿反向调用链递归追踪形参实参来源。
     */
    private RiskVerdict traceParamBackward(MethodSignature targetMethod,
                                           int paramIndex,
                                           int depth,
                                           Set<String> visited,
                                           List<String> trace,
                                           String currentPathDesc,
                                           TraceContext ctx) {
        appendCall(ctx, targetMethod);
        String visitKey = targetMethod + "#" + paramIndex;
        if (!visited.add(visitKey)) {
            trace.add(currentPathDesc + " -> 检测到调用环，停止回溯");
            return RiskVerdict.UNVALIDATED_INPUT;
        }
        if (depth >= maxDepth) {
            trace.add(currentPathDesc + " -> 达到最大回溯深度(" + maxDepth + ")");
            return RiskVerdict.UNVALIDATED_INPUT;
        }

        if (summaries != null && summaries.isAlwaysDereferencedParam(targetMethod, paramIndex)) {
            trace.add(currentPathDesc + " -> 全代码摘要: 该形参在方法内所有正常路径均被解引用");
        }
        List<CallSite> callers = new ArrayList<>(callGraph.getCallers(targetMethod));
        callers.sort(java.util.Comparator.comparingInt((CallSite site) -> site.invokeHandle().getPosition())
                .thenComparingInt(CallSite::lineNumber));
        if (callers.isEmpty()) {
            MethodContext method = callGraph.getMethodContext(targetMethod);
            if (method != null
                    && NullnessAnnotations.hasNullableParameterContract(method.getMethod(), paramIndex)) {
                trace.add(currentPathDesc + " -> 参数具有 nullable 契约，允许调用者传入 null");
                return RiskVerdict.POTENTIAL_NPE;
            }
            trace.add(currentPathDesc + " <- 到达入口/无已知上游调用者，参数未在内部赋非空值");
            return RiskVerdict.UNVALIDATED_INPUT;
        }

        List<RiskVerdict> callerVerdicts = new ArrayList<>();
        for (int callOrdinal = 0; callOrdinal < callers.size(); callOrdinal++) {
            CallSite site = callers.get(callOrdinal);
            MethodContext callerCtx = callGraph.getMethodContext(site.caller());
            if (callerCtx == null) {
                callerVerdicts.add(RiskVerdict.UNVALIDATED_INPUT);
                continue;
            }

            NullState argState = intraAnalyzer.getArgumentStateAtCall(callerCtx, site.invokeHandle(), paramIndex);
            String stepDesc = site.caller() + " (line " + site.lineNumber() + ") 传入实参状态=" + argState;
            RiskVerdict verdict;

            if (argState instanceof DefiniteNonNull) {
                trace.add(currentPathDesc + " <- [安全] " + stepDesc);
                ctx.markSafe();
                verdict = RiskVerdict.SAFE;
            } else if (argState instanceof DefiniteNull) {
                trace.add(currentPathDesc + " <- [高危] " + stepDesc);
                verdict = RiskVerdict.CONFIRMED_NPE;
            } else if (argState instanceof MaybeNull) {
                trace.add(currentPathDesc + " <- [可能高危] " + stepDesc);
                verdict = RiskVerdict.POTENTIAL_NPE;
            } else if (argState instanceof FromParam fromParam) {
                verdict = traceParamBackward(
                        site.caller(), fromParam.paramIndex(), depth + 1,
                        new HashSet<>(visited), trace,
                        currentPathDesc + " <- " + stepDesc, ctx
                );
            } else if (argState instanceof FromCall fromCall) {
                verdict = traceCalleeReturn(
                        fromCall, site.caller(), trace, currentPathDesc + " <- " + stepDesc,
                        new HashSet<>(), ctx
                );
            } else if (argState instanceof FromField fromField) {
                verdict = traceFieldInitialization(
                        site.caller(), fromField.ownerClass(), fromField.fieldName(), trace, ctx
                );
            } else if (argState instanceof FromStaticField fromField) {
                verdict = traceStaticFieldInitialization(
                        site.caller(), fromField.ownerClass(), fromField.fieldName(), trace, ctx
                );
            } else {
                trace.add(currentPathDesc + " <- [未知] " + stepDesc);
                verdict = RiskVerdict.UNVALIDATED_INPUT;
            }

            if (verdict == RiskVerdict.CONFIRMED_NPE) {
                ctx.markCallSite(site.lineNumber() > 0 ? site.lineNumber() : null, callOrdinal);
                trace.add("选中首个确定为空的调用点: " + stepDesc);
                return RiskVerdict.CONFIRMED_NPE;
            }
            callerVerdicts.add(verdict);
        }
        return combineCallerVerdicts(callerVerdicts);
    }

    /**
     * 情况 B：追踪类成员变量是否在构造函数或上游调用节点中完成非空初始化。
     */
    private RiskVerdict traceFieldInitialization(MethodSignature currentMethod,
                                               String ownerClass,
                                               String fieldName,
                                               List<String> trace,
                                               TraceContext ctx) {
        appendCall(ctx, currentMethod);
        List<FieldWriteSite> writes = callGraph.getFieldWrites(ownerClass, fieldName);
        if (writes.isEmpty()) {
            trace.add(currentMethod + " -> 字段 " + ownerClass + "." + fieldName
                    + " 未找到可验证的赋值；扫描范围外的初始化方式无法排除");
            return RiskVerdict.UNVALIDATED_INPUT;
        }

        boolean hasUnprovenWrite = false;
        boolean hasDefiniteNullWrite = false;
        String fieldKey = "FIELD:" + ownerClass + "." + fieldName;

        for (FieldWriteSite ws : writes) {
            MethodContext writerCtx = callGraph.getMethodContext(ws.method());
            if (writerCtx == null) continue;
            MethodEffectAnalyzer.MethodEffectSummary summary = effects.summarize(writerCtx);
            List<MethodEffectAnalyzer.FieldWriteEffect> matching = summary.fieldWrites().stream()
                    .filter(write -> !write.staticField()
                            && ownerClass.equals(write.ownerClass())
                            && fieldName.equals(write.fieldName()))
                    .toList();
            if (matching.isEmpty()) continue;
            int latestVersion = matching.stream()
                    .mapToInt(MethodEffectAnalyzer.FieldWriteEffect::version)
                    .max().orElse(0);
            List<MethodEffectAnalyzer.FieldWriteEffect> latestWrites = matching.stream()
                    .filter(write -> write.version() == latestVersion)
                    .toList();

            for (MethodEffectAnalyzer.FieldWriteEffect write : latestWrites) {
                NullState writtenVal = write.writtenValue();
                if (writtenVal instanceof DefiniteNull) {
                    hasDefiniteNullWrite = true;
                    String description = "字段写入点 " + ws.method() + " (line " + write.lineNumber()
                            + ", version " + write.version() + ") 被赋值为 null: " + writtenVal;
                    trace.add("[NULL_ROOT] " + description);
                    ctx.markNullRoot("FIELD_SET_TO_NULL", ws.method(), write.lineNumber(), description);
                    if (ctx.hints.isEmpty()) {
                        List<MethodEffectAnalyzer.RootCauseHint> fieldHints =
                                summary.originLocations().get(fieldKey);
                        if (fieldHints != null && !fieldHints.isEmpty()) ctx.hints.add(fieldHints.get(0));
                    }
                } else if (!(writtenVal instanceof DefiniteNonNull)) {
                    hasUnprovenWrite = true;
                    trace.add("字段写入点 " + ws.method() + " (line " + write.lineNumber()
                            + ", version " + write.version() + ") 无法证明写入值非空: " + writtenVal);
                }
            }
        }

        if (!hasUnprovenWrite && !hasDefiniteNullWrite
                && (allConstructorsInitializeField(ownerClass, fieldName)
                || allConstructorsCallEnsuringMethod(ownerClass, fieldName)
                || isDependencyInjectedField(ownerClass, fieldName))) {
            trace.add("字段 " + ownerClass + "." + fieldName + " 已被证明由构造/初始化契约保证非空");
            return RiskVerdict.SAFE;
        }
        if (!hasUnprovenWrite && isMonotonicNonNullField(ownerClass, fieldName)) {
            trace.add("字段 " + ownerClass + "." + fieldName
                    + " 具有 MonotonicNonNull 契约，已观察到的写入均为非空");
            return RiskVerdict.SAFE;
        }

        trace.add("字段 " + ownerClass + "." + fieldName
                + " 存在无法证明非空的写入，或无法证明所有构造路径都完成非空初始化");
        return RiskVerdict.UNVALIDATED_INPUT;
    }

    private boolean allConstructorsInitializeField(String ownerClass, String fieldName) {
        List<MethodContext> constructors = callGraph.getMethodsInClass(ownerClass).stream()
                .filter(context -> "<init>".equals(context.getSignature().getMethodName()))
                .toList();
        return !constructors.isEmpty()
                && constructors.stream().allMatch(context ->
                initializerAlwaysWritesNonNull(context, ownerClass, fieldName, false));
    }

    private boolean allConstructorsCallEnsuringMethod(String ownerClass, String fieldName) {
        List<MethodContext> constructors = callGraph.getMethodsInClass(ownerClass).stream()
                .filter(context -> "<init>".equals(context.getSignature().getMethodName()))
                .toList();
        if (constructors.isEmpty()) return false;
        for (MethodContext constructor : constructors) {
            InstructionList instructions = constructor.getInstructionList();
            if (instructions == null) return false;
            boolean ensured = Arrays.stream(instructions.getInstructionHandles())
                    .map(InstructionHandle::getInstruction)
                    .filter(InvokeInstruction.class::isInstance)
                    .map(InvokeInstruction.class::cast)
                    .map(invoke -> new MethodSignature(
                            invoke.getClassName(constructor.getCpg()),
                            invoke.getMethodName(constructor.getCpg()),
                            invoke.getSignature(constructor.getCpg())))
                    .map(callGraph::getMethodContext)
                    .filter(Objects::nonNull)
                    .anyMatch(context -> NullnessAnnotations
                            .ensuresNonNullFields(context.getMethod()).contains(fieldName));
            if (!ensured) return false;
        }
        return true;
    }

    private boolean isDependencyInjectedField(String ownerClass, String fieldName) {
        return findFieldDeclaration(ownerClass, fieldName)
                .map(declaration -> NullnessAnnotations
                        .hasDependencyInjectionFieldContract(declaration.field()))
                .orElse(false);
    }

    private boolean isMonotonicNonNullField(String ownerClass, String fieldName) {
        return findFieldDeclaration(ownerClass, fieldName)
                .map(declaration -> NullnessAnnotations
                        .hasMonotonicNonNullFieldContract(declaration.field()))
                .orElse(false);
    }

    private Optional<ClassRepository.FieldDeclaration> findFieldDeclaration(String ownerClass,
                                                                              String fieldName) {
        for (MethodContext context : callGraph.getMethodsInClass(ownerClass)) {
            InstructionList instructions = context.getInstructionList();
            if (instructions == null) continue;
            for (InstructionHandle handle : instructions.getInstructionHandles()) {
                if (!(handle.getInstruction() instanceof FieldInstruction field)) continue;
                if (!fieldName.equals(field.getFieldName(context.getCpg()))) continue;
                String descriptor = field.getSignature(context.getCpg());
                Optional<ClassRepository.FieldDeclaration> declaration =
                        callGraph.getFieldDeclaration(ownerClass, fieldName, descriptor);
                if (declaration.isPresent()) return declaration;
            }
        }
        return Optional.empty();
    }

    private RiskVerdict traceStaticFieldInitialization(MethodSignature currentMethod,
                                                        String ownerClass,
                                                        String fieldName,
                                                        List<String> trace,
                                                        TraceContext ctx) {
        appendCall(ctx, currentMethod);
        List<FieldWriteSite> writes = callGraph.getStaticFieldWrites(ownerClass, fieldName);
        if (writes.isEmpty()) {
            trace.add(currentMethod + " -> 静态字段 " + ownerClass + "." + fieldName
                    + " 未找到可验证的赋值");
            return RiskVerdict.UNVALIDATED_INPUT;
        }

        String fieldKey = "FIELD:" + ownerClass + "." + fieldName;
        for (FieldWriteSite write : writes) {
            MethodContext writer = callGraph.getMethodContext(write.method());
            if (writer == null) continue;
            MethodEffectAnalyzer.MethodEffectSummary summary = effects.summarize(writer);
            List<MethodEffectAnalyzer.FieldWriteEffect> matching = summary.fieldWrites().stream()
                    .filter(candidate -> candidate.staticField()
                            && ownerClass.equals(candidate.ownerClass())
                            && fieldName.equals(candidate.fieldName()))
                    .toList();
            if (matching.isEmpty()) continue;
            int latestVersion = matching.stream()
                    .mapToInt(MethodEffectAnalyzer.FieldWriteEffect::version)
                    .max().orElse(0);
            List<MethodEffectAnalyzer.FieldWriteEffect> latestWrites = matching.stream()
                    .filter(candidate -> candidate.version() == latestVersion)
                    .toList();

            for (MethodEffectAnalyzer.FieldWriteEffect candidate : latestWrites) {
                NullState writtenVal = candidate.writtenValue();
                if (writtenVal instanceof DefiniteNull) {
                    String description = "静态字段写入点 " + write.method() + " (line " + candidate.lineNumber()
                            + ", version " + candidate.version() + ") 被赋值为 null: " + writtenVal;
                    trace.add("[NULL_ROOT] " + description);
                    ctx.markNullRoot("FIELD_SET_TO_NULL", write.method(), candidate.lineNumber(), description);
                    if (ctx.hints.isEmpty()) {
                        List<MethodEffectAnalyzer.RootCauseHint> fieldHints =
                                summary.originLocations().get(fieldKey);
                        if (fieldHints != null && !fieldHints.isEmpty()) ctx.hints.add(fieldHints.get(0));
                    }
                    return RiskVerdict.UNVALIDATED_INPUT;
                }
                if (!(writtenVal instanceof DefiniteNonNull)) {
                    trace.add("静态字段写入点 " + write.method() + " (line " + candidate.lineNumber()
                            + ", version " + candidate.version() + ") 无法证明写入值非空");
                    return RiskVerdict.UNVALIDATED_INPUT;
                }
            }
        }

        List<MethodContext> initializers = callGraph.getMethodsInClass(ownerClass).stream()
                .filter(context -> "<clinit>".equals(context.getSignature().getMethodName()))
                .toList();
        if (!initializers.isEmpty()
                && initializers.stream().allMatch(context ->
                initializerAlwaysWritesNonNull(context, ownerClass, fieldName, true))) {
            trace.add("静态字段 " + ownerClass + "." + fieldName + " 在所有可分析类初始化路径中均非空初始化");
            return RiskVerdict.SAFE;
        }
        trace.add("无法证明静态字段 " + ownerClass + "." + fieldName + " 在所有类初始化路径中非空");
        return RiskVerdict.UNVALIDATED_INPUT;
    }

    private boolean initializerAlwaysWritesNonNull(MethodContext context,
                                                   String ownerClass,
                                                   String fieldName,
                                                   boolean staticField) {
        InstructionList instructions = context.getInstructionList();
        if (instructions == null || instructions.isEmpty()
                || context.getMethodGen().getExceptionHandlers().length > 0) {
            return false;
        }

        record PathState(InstructionHandle handle, boolean initialized) {}
        Deque<PathState> worklist = new ArrayDeque<>();
        Set<PathState> visited = new HashSet<>();
        worklist.add(new PathState(instructions.getStart(), false));
        Map<InstructionHandle, FrameState> frames = intraAnalyzer.analyze(context);
        boolean reachedReturn = false;

        while (!worklist.isEmpty()) {
            PathState path = worklist.removeFirst();
            if (!visited.add(path)) continue;

            InstructionHandle handle = path.handle();
            Instruction instruction = handle.getInstruction();
            boolean initialized = path.initialized();

            boolean matchingWrite = staticField
                    ? instruction instanceof PUTSTATIC putStatic
                    && ownerClass.equals(putStatic.getClassName(context.getCpg()))
                    && fieldName.equals(putStatic.getFieldName(context.getCpg()))
                    : instruction instanceof PUTFIELD putField
                    && ownerClass.equals(putField.getClassName(context.getCpg()))
                    && fieldName.equals(putField.getFieldName(context.getCpg()));
            if (matchingWrite) {
                FrameState frame = frames.get(handle);
                if (frame == null) return false;
                NullState valueState = frame.peek(0).state();
                if (staticField) {
                    initialized |= valueState instanceof DefiniteNonNull;
                } else {
                    StackSlot receiver = frame.peek(1);
                    initialized |= receiver.sourceLocalSlot() != null
                            && receiver.sourceLocalSlot() == 0
                            && valueState instanceof DefiniteNonNull;
                }
            }

            if (instruction instanceof ReturnInstruction) {
                reachedReturn = true;
                if (!initialized) return false;
                continue;
            }
            if (instruction instanceof ATHROW) continue;

            if (instruction instanceof GotoInstruction gotoInstruction) {
                worklist.addLast(new PathState(gotoInstruction.getTarget(), initialized));
            } else if (instruction instanceof Select select) {
                for (InstructionHandle target : select.getTargets()) {
                    worklist.addLast(new PathState(target, initialized));
                }
                worklist.addLast(new PathState(select.getTarget(), initialized));
            } else if (instruction instanceof BranchInstruction branch) {
                worklist.addLast(new PathState(branch.getTarget(), initialized));
                if (handle.getNext() != null) {
                    worklist.addLast(new PathState(handle.getNext(), initialized));
                }
            } else if (handle.getNext() != null) {
                worklist.addLast(new PathState(handle.getNext(), initialized));
            }
        }
        return reachedReturn;
    }

    /**
     * 情况 C：检查被调用子方法的所有 ARETURN 路径。
     */
    private RiskVerdict traceCalleeReturn(FromCall call,
                                          MethodSignature callerMethod,
                                          List<String> trace,
                                          String prefix,
                                          Set<MethodSignature> visited,
                                          TraceContext ctx) {
        MethodSignature calleeSig = call.callee();
        appendCall(ctx, callerMethod);
        appendCall(ctx, calleeSig);
        List<MethodContext> callees = call.virtualDispatch()
                ? callGraph.getExternalCalleeContexts(callerMethod, calleeSig)
                : Optional.ofNullable(callGraph.getMethodContext(calleeSig)).stream().toList();
        if (callees.isEmpty()) {
            trace.add(prefix + " -> 外部方法 " + calleeSig + " 无法进入内部（未在扫描路径中）");
            return RiskVerdict.UNVALIDATED_INPUT;
        }
        List<RiskVerdict> dispatchVerdicts = new ArrayList<>();
        for (MethodContext callee : callees) {
            MethodSignature implementation = callee.getSignature();
            if (visited.contains(implementation)) {
                trace.add(prefix + " -> 检测到返回值分析调用环: " + implementation);
                dispatchVerdicts.add(RiskVerdict.UNVALIDATED_INPUT);
                continue;
            }
            Set<MethodSignature> path = new HashSet<>(visited);
            path.add(implementation);
            if (callees.size() > 1) {
                trace.add(prefix + " -> CHA 目标 " + implementation);
            }
            dispatchVerdicts.add(traceReturnState(
                    call, callerMethod, callee, trace, prefix, path, ctx));
        }
        return combineCallerVerdicts(dispatchVerdicts);
    }

    private RiskVerdict traceReturnState(FromCall call,
                                         MethodSignature callerMethod,
                                         MethodContext calleeCtx,
                                         List<String> trace,
                                         String prefix,
                                         Set<MethodSignature> visited,
                                         TraceContext ctx) {
        MethodSignature calleeSig = calleeCtx.getSignature();
        MethodEffectAnalyzer.MethodEffectSummary summary = effects.summarize(calleeCtx);
        NullState retState = summary.returnState();
        if (summaries != null && summaries.canReturnNull(calleeSig)) {
            trace.add(prefix + " -> 全代码摘要: 方法 " + calleeSig + " 存在可空返回路径");
        }
        if (retState instanceof FromParam fromParam) {
            if (fromParam.paramIndex() >= call.arguments().size()) {
                trace.add(prefix + " -> 返回状态引用无有效实参索引");
                return RiskVerdict.UNVALIDATED_INPUT;
            }
            return traceValueSource(call.arguments().get(fromParam.paramIndex()),
                    callerMethod, trace, prefix + " -> 返回值来自参数 #" + fromParam.paramIndex(), visited, ctx);
        }
        if (retState instanceof FromField fromField) {
            return traceFieldInitialization(calleeCtx.getSignature(),
                    fromField.ownerClass(), fromField.fieldName(), trace, ctx);
        }
        if (retState instanceof FromStaticField fromField) {
            return traceStaticFieldInitialization(calleeCtx.getSignature(),
                    fromField.ownerClass(), fromField.fieldName(), trace, ctx);
        }
        if (retState instanceof FromLambda fromLambda) {
            List<NullState> mapped = fromLambda.captures().stream()
                    .map(capture -> mapCapturedState(capture, call.arguments()))
                    .toList();
            trace.add(prefix + " -> 返回 lambda 实现 " + fromLambda.implementation());
            return traceCalleeReturn(new FromCall(fromLambda.implementation(), mapped, false),
                    calleeCtx.getSignature(), trace, prefix, visited, ctx);
        }
        if (retState instanceof FromCall fromCall) {
            return traceCalleeReturn(fromCall, calleeCtx.getSignature(), trace, prefix, visited, ctx);
        }
        if (retState instanceof DefiniteNonNull) {
            trace.add(prefix + " -> [安全] 方法 " + calleeSig + " 所有返回路径均非空");
            ctx.markSafe();
            return RiskVerdict.SAFE;
        }
        if (retState instanceof DefiniteNull) {
            int returnLine = findReturnLine(calleeCtx);
            String lineSuffix = returnLine > 0 ? " (line " + returnLine + ")" : "";
            String description = "方法 " + calleeSig + " 返回 null: " + retState + lineSuffix;
            trace.add(prefix + " -> [高危] " + description);
            ctx.markNullRoot("NULL_RETURN_FROM_CALLEE", calleeSig, returnLine, description);
            addFirstHint(ctx.hints, summary.originLocations().get("RETURN"));
            return RiskVerdict.CONFIRMED_NPE;
        }
        if (retState instanceof MaybeNull) {
            boolean concreteNullReturn = hasConcreteNullReturn(calleeCtx);
            int returnLine = concreteNullReturn ? findReturnLine(calleeCtx) : -1;
            String lineSuffix = returnLine > 0 ? " (line " + returnLine + ")" : "";
            String description = "方法 " + calleeSig + " 存在返回 null 的路径: " + retState + lineSuffix;
            trace.add(prefix + " -> " + (concreteNullReturn ? "[NULL_ROOT] " : "")
                    + "[可能高危] " + description);
            if (concreteNullReturn) {
                ctx.markNullRoot("NULL_RETURN_FROM_CALLEE", calleeSig, returnLine, description);
                addFirstHint(ctx.hints, summary.originLocations().get("RETURN"));
            }
            return RiskVerdict.POTENTIAL_NPE;
        }
        trace.add(prefix + " -> 方法 " + calleeSig + " 返回状态: " + retState);
        return RiskVerdict.UNVALIDATED_INPUT;
    }

    private static void addFirstHint(List<MethodEffectAnalyzer.RootCauseHint> hints,
                                     List<MethodEffectAnalyzer.RootCauseHint> candidates) {
        if (hints.isEmpty() && candidates != null && !candidates.isEmpty()) {
            hints.add(candidates.get(0));
        }
    }

    private boolean hasConcreteNullReturn(MethodContext calleeCtx) {
        if (calleeCtx.getInstructionList() == null) return false;
        Map<InstructionHandle, FrameState> frames = intraAnalyzer.analyze(calleeCtx);
        for (InstructionHandle handle : calleeCtx.getInstructionList().getInstructionHandles()) {
            if (handle.getInstruction() instanceof ARETURN) {
                FrameState frame = frames.get(handle);
                if (frame != null && frame.peek(0).state() instanceof DefiniteNull) return true;
            }
        }
        return false;
    }

    private int findReturnLine(MethodContext calleeCtx) {
        if (calleeCtx.getInstructionList() == null) return -1;
        for (InstructionHandle handle : calleeCtx.getInstructionList().getInstructionHandles()) {
            if (handle.getInstruction() instanceof ARETURN) {
                return calleeCtx.getLineNumber(handle);
            }
        }
        return -1;
    }

    private RiskVerdict traceValueSource(NullState state,
                                         MethodSignature method,
                                         List<String> trace,
                                         String prefix,
                                         Set<MethodSignature> visited,
                                         TraceContext ctx) {
        if (state instanceof DefiniteNonNull) return RiskVerdict.SAFE;
        if (state instanceof DefiniteNull) return RiskVerdict.CONFIRMED_NPE;
        if (state instanceof MaybeNull) return RiskVerdict.POTENTIAL_NPE;
        if (state instanceof FromParam fromParam) {
            return traceParamBackward(method, fromParam.paramIndex(), 0,
                    new HashSet<>(), trace, prefix, ctx);
        }
        if (state instanceof FromField fromField) {
            return traceFieldInitialization(method, fromField.ownerClass(), fromField.fieldName(), trace, ctx);
        }
        if (state instanceof FromStaticField fromField) {
            return traceStaticFieldInitialization(method, fromField.ownerClass(), fromField.fieldName(), trace, ctx);
        }
        if (state instanceof FromCall fromCall) {
            return traceCalleeReturn(fromCall, method, trace, prefix, visited, ctx);
        }
        return RiskVerdict.UNVALIDATED_INPUT;
    }

    private static NullState mapCapturedState(NullState captured, List<NullState> callArguments) {
        if (captured instanceof FromParam fromParam
                && fromParam.paramIndex() >= 0
                && fromParam.paramIndex() < callArguments.size()) {
            return callArguments.get(fromParam.paramIndex());
        }
        return captured;
    }

    private RiskVerdict combineCallerVerdicts(List<RiskVerdict> verdicts) {
        if (verdicts.isEmpty() || verdicts.contains(RiskVerdict.UNVALIDATED_INPUT)) {
            return RiskVerdict.UNVALIDATED_INPUT;
        }
        if (verdicts.contains(RiskVerdict.POTENTIAL_NPE)) return RiskVerdict.POTENTIAL_NPE;

        boolean hasConfirmed = verdicts.contains(RiskVerdict.CONFIRMED_NPE);
        boolean hasSafe = verdicts.contains(RiskVerdict.SAFE);
        if (hasConfirmed && hasSafe) return RiskVerdict.POTENTIAL_NPE;
        if (hasConfirmed) return RiskVerdict.CONFIRMED_NPE;
        return RiskVerdict.SAFE;
    }
}
