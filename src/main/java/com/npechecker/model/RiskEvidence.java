package com.npechecker.model;

import java.util.List;

/**
 * 结构化扩展证据：变更归因、传播路径、触发条件、调用链与类型证据。
 * 该记录作为 {@link NpeRisk} 的附加组件，所有字段均有安全默认值，保持既有输出兼容。
 */
public record RiskEvidence(
        boolean changeAnchored,
        boolean changeIntroduced,
        boolean preExisting,
        List<Step> propagationPath,
        List<Step> triggerConditions,
        List<String> callChain,
        List<String> typeEvidence,
        Integer callSiteLine,
        Integer callSiteOrdinal,
        String unvalidatedReason,
        String suggestedRuntimeCheck,
        String confidence,
        String libraryModelHit
) {
    public RiskEvidence(boolean changeAnchored,
                        boolean changeIntroduced,
                        boolean preExisting,
                        List<Step> propagationPath,
                        List<Step> triggerConditions,
                        List<String> callChain,
                        List<String> typeEvidence) {
        this(changeAnchored, changeIntroduced, preExisting, propagationPath, triggerConditions,
                callChain, typeEvidence, null, null, null, null, null, null);
    }

    public record Step(String kind, String location, Integer line, String state) {
        public Step {
            kind = kind == null ? "" : kind;
            location = location == null ? "" : location;
        }

        public static Step of(String kind, String location, Integer line, String state) {
            return new Step(kind, location, line, state);
        }
    }

    public static final RiskEvidence EMPTY = new RiskEvidence(
            false, false, false, List.of(), List.of(), List.of(), List.of());

    public RiskEvidence {
        propagationPath = propagationPath == null ? List.of() : List.copyOf(propagationPath);
        triggerConditions = triggerConditions == null ? List.of() : List.copyOf(triggerConditions);
        callChain = callChain == null ? List.of() : List.copyOf(callChain);
        typeEvidence = typeEvidence == null ? List.of() : List.copyOf(typeEvidence);
    }

    public RiskEvidence withChangeAnchored(boolean value) {
        return canonical(value, changeIntroduced, preExisting,
                propagationPath, triggerConditions, callChain, typeEvidence);
    }

    public RiskEvidence withAttribution(boolean introduced, boolean pre) {
        return canonical(changeAnchored, introduced, pre,
                propagationPath, triggerConditions, callChain, typeEvidence);
    }

    public RiskEvidence withTrace(List<Step> path, List<Step> triggers, List<String> calls) {
        return canonical(changeAnchored, changeIntroduced, preExisting,
                path, triggers, calls, typeEvidence);
    }

    public RiskEvidence withTypeEvidence(List<String> types) {
        return canonical(changeAnchored, changeIntroduced, preExisting,
                propagationPath, triggerConditions, callChain, types);
    }

    public RiskEvidence withCallSite(Integer line, Integer ordinal) {
        return new RiskEvidence(changeAnchored, changeIntroduced, preExisting,
                propagationPath, triggerConditions, callChain, typeEvidence,
                line, ordinal, unvalidatedReason, suggestedRuntimeCheck, confidence, libraryModelHit);
    }

    public RiskEvidence withUnvalidated(String reason, String runtimeCheck, String level) {
        return new RiskEvidence(changeAnchored, changeIntroduced, preExisting,
                propagationPath, triggerConditions, callChain, typeEvidence,
                callSiteLine, callSiteOrdinal, reason, runtimeCheck, level, libraryModelHit);
    }

    public RiskEvidence withLibraryModel(String model) {
        return new RiskEvidence(changeAnchored, changeIntroduced, preExisting,
                propagationPath, triggerConditions, callChain, typeEvidence,
                callSiteLine, callSiteOrdinal, unvalidatedReason, suggestedRuntimeCheck, confidence, model);
    }

    private RiskEvidence canonical(boolean anchored, boolean introduced, boolean pre,
                                   List<Step> path, List<Step> triggers, List<String> calls,
                                   List<String> types) {
        return new RiskEvidence(anchored, introduced, pre, path, triggers, calls, types,
                callSiteLine, callSiteOrdinal, unvalidatedReason, suggestedRuntimeCheck,
                confidence, libraryModelHit);
    }

    public boolean isEmpty() {
        return !changeAnchored && !changeIntroduced && !preExisting
                && propagationPath.isEmpty() && triggerConditions.isEmpty()
                && callChain.isEmpty() && typeEvidence.isEmpty()
                && callSiteLine == null && callSiteOrdinal == null
                && unvalidatedReason == null && suggestedRuntimeCheck == null
                && confidence == null && libraryModelHit == null;
    }
}
