package com.npechecker.model;

import com.npechecker.model.NpeRisk.RiskVerdict;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** SpotBugs WarningProperty 风格的结构化证据标签。 */
public enum WarningProperty {
    ON_EXCEPTION_PATH,
    SWITCH_DEFAULT,
    NULL_CATCH,
    MANY_PRECEDING_NULL_TESTS,
    LONG_RANGE_NULL_SOURCE,
    COMPLEX_PATH,
    UNCONDITIONAL_DEREF,
    VALUE_UNCONDITIONAL_DEREF,
    NULL_ROOT_LOCATED,
    NO_SAFE_COMPETING_PATH,
    ACTUAL_PARAMETER_GUARANTEED_NULL,
    EXTERNAL_CALLEE_UNTRACED,
    EXPLICIT_NPE_CATCH,
    GENERATED_TRY_WITH_RESOURCES,
    ASSERTION_METHOD,
    INVALIDATED_BY_CALL,
    NON_SHORT_CIRCUIT;

    public static List<WarningProperty> fromWeakReason(String weakReason) {
        if (weakReason == null) return List.of();
        return switch (weakReason) {
            case "EXCEPTION_PATH" -> List.of(ON_EXCEPTION_PATH);
            case "SWITCH_DEFAULT" -> List.of(SWITCH_DEFAULT);
            case "NULL_CATCH" -> List.of(NULL_CATCH);
            case "MANY_NULL_TESTS" -> List.of(MANY_PRECEDING_NULL_TESTS);
            case "LONG_RANGE_NULL_SOURCE" -> List.of(LONG_RANGE_NULL_SOURCE);
            case "GENERATED_TRY_WITH_RESOURCES" -> List.of(GENERATED_TRY_WITH_RESOURCES);
            case "ASSERTION_METHOD" -> List.of(ASSERTION_METHOD);
            case "INVALIDATED_BY_CALL" -> List.of(INVALIDATED_BY_CALL);
            case "NON_SHORT_CIRCUIT" -> List.of(NON_SHORT_CIRCUIT);
            default -> List.of();
        };
    }

    public static List<WarningProperty> combine(List<WarningProperty> base,
                                                List<WarningProperty> extra) {
        Set<WarningProperty> properties = new LinkedHashSet<>();
        if (base != null) properties.addAll(base);
        if (extra != null) properties.addAll(extra);
        return List.copyOf(properties);
    }

    /**
     * rank 越小置信度越高，约定对齐 SpotBugs priority。
     * 1=高置信核心结论，2=普通核心结论，3=弱核心结论，
     * 4=潜在风险，5=未验证输入，9=安全/不报告。
     */
    public static int rank(RiskVerdict verdict,
                           boolean weakEvidence,
                           int pathComplexity,
                           List<WarningProperty> properties) {
        if (verdict == RiskVerdict.SAFE) return 9;
        if (verdict == RiskVerdict.UNVALIDATED_INPUT) return 5;
        if (verdict == RiskVerdict.POTENTIAL_NPE) {
            return weakEvidence || pathComplexity >= 2 ? 4 : 3;
        }
        if (verdict == RiskVerdict.CONFIRMED_NPE) {
            if (has(properties, LONG_RANGE_NULL_SOURCE)
                    || has(properties, MANY_PRECEDING_NULL_TESTS)
                    || has(properties, NULL_CATCH)
                    || has(properties, EXPLICIT_NPE_CATCH)
                    || has(properties, GENERATED_TRY_WITH_RESOURCES)
                    || has(properties, INVALIDATED_BY_CALL)
                    || has(properties, NON_SHORT_CIRCUIT)
                    || has(properties, ON_EXCEPTION_PATH)) {
                return 2;
            }
            return weakEvidence || pathComplexity >= 2 ? 2 : 1;
        }
        return 4;
    }

    private static boolean has(List<WarningProperty> properties, WarningProperty target) {
        return properties != null && properties.contains(target);
    }

    public static List<WarningProperty> defaults(RiskVerdict verdict,
                                                 boolean weakEvidence,
                                                 int pathComplexity) {
        List<WarningProperty> properties = new ArrayList<>();
        if (weakEvidence) properties.add(ON_EXCEPTION_PATH);
        if (pathComplexity >= 2) properties.add(COMPLEX_PATH);
        if (verdict == RiskVerdict.CONFIRMED_NPE) {
            properties.add(NULL_ROOT_LOCATED);
            properties.add(NO_SAFE_COMPETING_PATH);
        }
        return List.copyOf(properties);
    }
}
