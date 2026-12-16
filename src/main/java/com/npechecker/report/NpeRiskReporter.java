package com.npechecker.report;

import com.npechecker.model.NpeRisk;
import com.npechecker.model.NpeRisk.RiskVerdict;
import com.npechecker.model.NullState;

import java.util.List;
import java.util.stream.Collectors;

public final class NpeRiskReporter {

    private NpeRiskReporter() {}

    public static String renderJson(List<NpeRisk> risks) {
        String findings = risks.stream()
                .map(NpeRiskReporter::renderJsonFinding)
                .collect(Collectors.joining(","));
        return "{\"findings\":[" + findings + "]}";
    }

    public static String renderSarif(List<NpeRisk> risks) {
        String rules = """
                {"id":"NP_ALWAYS_NULL","shortDescription":{"text":"Definite null dereference"},"defaultConfiguration":{"level":"error"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_NULL_ON_SOME_PATH","shortDescription":{"text":"Potential null dereference"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_GUARANTEED_DEREF","shortDescription":{"text":"Null value is guaranteed to be dereferenced"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"RCN_REDUNDANT_NULLCHECK_OF_NONNULL_VALUE","shortDescription":{"text":"Redundant null check of known non-null value"},"defaultConfiguration":{"level":"note"},"properties":{"tags":["correctness","redundant-code"]}},
                {"id":"RCN_REDUNDANT_NULLCHECK_WOULD_HAVE_BEEN_A_NPE","shortDescription":{"text":"Null check after value was already dereferenced"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","redundant-code"]}},
                {"id":"NP_NONNULL_PARAM_VIOLATION","shortDescription":{"text":"Null passed to nonnull parameter"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_NONNULL_RETURN_VIOLATION","shortDescription":{"text":"Null returned from nonnull method"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_STORE_INTO_NONNULL_FIELD","shortDescription":{"text":"Null stored into nonnull field"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_BOOLEAN_RETURN_NULL","shortDescription":{"text":"Boolean method returns null"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_OPTIONAL_RETURN_NULL","shortDescription":{"text":"Optional method returns null"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_PARAMETER_MUST_BE_NONNULL_BUT_MARKED_AS_NULLABLE","shortDescription":{"text":"Parameter is always dereferenced but annotated nullable"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_UNWRITTEN_FIELD","shortDescription":{"text":"Read of a field that is never written in scanned code"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_METHOD_PARAMETER_TIGHTENS_ANNOTATION","shortDescription":{"text":"Overriding method tightens a parameter nullness contract"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_METHOD_PARAMETER_RELAXES_ANNOTATION","shortDescription":{"text":"Overriding method relaxes a parameter nullness contract"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_METHOD_RETURN_TIGHTENS_ANNOTATION","shortDescription":{"text":"Overriding method tightens a return nullness contract"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_METHOD_RETURN_RELAXES_ANNOTATION","shortDescription":{"text":"Overriding method relaxes a return nullness contract"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_EQUALS_SHOULD_HANDLE_NULL_ARGUMENT","shortDescription":{"text":"equals(Object) dereferences its argument without a null check"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_DEREFERENCE_OF_READLINE_VALUE","shortDescription":{"text":"Dereference of a readLine() result that may be null"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_CLONE_COULD_RETURN_NULL","shortDescription":{"text":"Dereference of a clone() result that may be null"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_TOSTRING_COULD_RETURN_NULL","shortDescription":{"text":"Dereference of a toString() result that may be null"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_NULL_PARAM_DEREF","shortDescription":{"text":"Null passed to a parameter that is dereferenced"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_NULL_PARAM_DEREF_ALL_TARGETS_DANGEROUS","shortDescription":{"text":"Null passed to a parameter dereferenced by all call targets"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_NULL_PARAM_DEREF_NONVIRTUAL","shortDescription":{"text":"Null passed to a non-virtual method that dereferences it"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE","shortDescription":{"text":"Potential null dereference of a method return value"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_ALWAYS_NULL_EXCEPTION","shortDescription":{"text":"Definite null dereference on an exception path"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_NULL_ON_SOME_PATH_EXCEPTION","shortDescription":{"text":"Potential null dereference on an exception path"},"defaultConfiguration":{"level":"warning"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NP_NULL_ON_SOME_PATH_MIGHT_BE_INFEASIBLE","shortDescription":{"text":"Potential null dereference that may be infeasible"},"defaultConfiguration":{"level":"note"},"properties":{"tags":["correctness","null-dereference"]}},
                {"id":"NPE_UNVALIDATED_INPUT","shortDescription":{"text":"Nullness could not be validated"},"defaultConfiguration":{"level":"note"},"properties":{"tags":["correctness","null-dereference"]}}
                """.strip();
        String results = risks.stream()
                .filter(risk -> risk.verdict() != RiskVerdict.SAFE)
                .map(NpeRiskReporter::renderSarifResult)
                .collect(Collectors.joining(","));
        return "{\"$schema\":\"https://json.schemastore.org/sarif-2.1.0.json\","
                + "\"version\":\"2.1.0\",\"runs\":[{\"tool\":{\"driver\":{\"name\":\"BCEL NPE Checker\","
                + "\"rules\":[" + rules + "]}},\"results\":[" + results + "]}]}";
    }

    private static String renderJsonFinding(NpeRisk risk) {
        String trace = risk.traceChain().stream()
                .map(NpeRiskReporter::quote)
                .collect(Collectors.joining(","));
        return "{\"ruleId\":" + quote(ruleId(risk))
                + ",\"verdict\":" + quote(risk.verdict().name())
                + ",\"method\":" + quote(risk.method().toString())
                + ",\"uri\":" + quote(sourceUri(risk))
                + ",\"line\":" + risk.lineNumber()
                + ",\"instruction\":" + quote(risk.derefInstruction())
                + ",\"nullState\":" + quote(risk.initialState().toString())
                + ",\"unconditionalDeref\":" + risk.unconditionalDeref()
                + ",\"pathComplexity\":" + risk.pathComplexity()
                + ",\"weakEvidence\":" + risk.weakEvidence()
                + ",\"redundancyKind\":" + quote(risk.redundancyKind() == null ? "" : risk.redundancyKind())
                + ",\"contractKind\":" + quote(risk.contractKind() == null ? "" : risk.contractKind())
                + ",\"trace\":[" + trace + "]}";
    }

    private static String renderSarifResult(NpeRisk risk) {
        String region = risk.lineNumber() > 0
                ? ",\"region\":{\"startLine\":" + risk.lineNumber() + "}"
                : "";
        String trace = risk.traceChain().stream()
                .map(NpeRiskReporter::quote)
                .collect(Collectors.joining(","));
        String properties = "{\"verdict\":" + quote(risk.verdict().name())
                + ",\"confidence\":" + quote(confidence(risk))
                + ",\"unconditionalDeref\":" + risk.unconditionalDeref()
                + ",\"pathComplexity\":" + risk.pathComplexity()
                + ",\"weakEvidence\":" + risk.weakEvidence()
                + ",\"redundancyKind\":" + quote(risk.redundancyKind() == null ? "" : risk.redundancyKind())
                + ",\"contractKind\":" + quote(risk.contractKind() == null ? "" : risk.contractKind())
                + ",\"nullState\":" + quote(risk.initialState().toString())
                + ",\"instruction\":" + quote(risk.derefInstruction())
                + ",\"trace\":[" + trace + "]}";
        return "{\"ruleId\":" + quote(ruleId(risk))
                + ",\"level\":" + quote(level(risk.verdict()))
                + ",\"rank\":" + rank(risk)
                + ",\"message\":{\"text\":" + quote(message(risk))
                + "},\"locations\":[{\"physicalLocation\":{\"artifactLocation\":{\"uri\":"
                + quote(sourceUri(risk)) + "}" + region + "}}],\"properties\":" + properties + "}";
    }

    public static String ruleId(NpeRisk risk) {
        String specialRule = specialRuleId(risk.contractKind(), risk.verdict());
        if (specialRule != null) return specialRule;
        if (risk.initialState() instanceof NullState.FromCall
                && (risk.verdict() == RiskVerdict.POTENTIAL_NPE
                || risk.verdict() == RiskVerdict.CONFIRMED_NPE)) {
            return "NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE";
        }
        return switch (risk.verdict()) {
            case CONFIRMED_NPE -> "NP_ALWAYS_NULL";
            case POTENTIAL_NPE -> risk.unconditionalDeref() ? "NP_GUARANTEED_DEREF" : "NP_NULL_ON_SOME_PATH";
            case UNVALIDATED_INPUT -> "NPE_UNVALIDATED_INPUT";
            case REDUNDANT_NULL_CHECK -> "WOULD_HAVE_BEEN_A_NPE".equals(risk.redundancyKind())
                    ? "RCN_REDUNDANT_NULLCHECK_WOULD_HAVE_BEEN_A_NPE"
                    : "RCN_REDUNDANT_NULLCHECK_OF_NONNULL_VALUE";
            case CONTRACT_VIOLATION -> contractRuleId(risk.contractKind());
            case SAFE -> "NPE_SAFE";
        };
    }

    private static String specialRuleId(String kind, RiskVerdict verdict) {
        if (kind == null) return null;
        if ("EXCEPTION_PATH".equals(kind)) {
            return verdict == RiskVerdict.CONFIRMED_NPE
                    ? "NP_ALWAYS_NULL_EXCEPTION" : "NP_NULL_ON_SOME_PATH_EXCEPTION";
        }
        if ("MANY_NULL_TESTS".equals(kind)) {
            return "NP_NULL_ON_SOME_PATH_MIGHT_BE_INFEASIBLE";
        }
        return switch (kind) {
            case "READLINE" -> "NP_DEREFERENCE_OF_READLINE_VALUE";
            case "CLONE" -> "NP_CLONE_COULD_RETURN_NULL";
            case "TOSTRING" -> "NP_TOSTRING_COULD_RETURN_NULL";
            case "EQUALS_SHOULD_HANDLE_NULL_ARGUMENT" -> "NP_EQUALS_SHOULD_HANDLE_NULL_ARGUMENT";
            case "NULL_PARAM_DEREF" -> "NP_NULL_PARAM_DEREF";
            case "NULL_PARAM_DEREF_ALL_TARGETS_DANGEROUS" -> "NP_NULL_PARAM_DEREF_ALL_TARGETS_DANGEROUS";
            case "NULL_PARAM_DEREF_NONVIRTUAL" -> "NP_NULL_PARAM_DEREF_NONVIRTUAL";
            default -> null;
        };
    }

    private static String contractRuleId(String kind) {
        if (kind == null) return "NP_NONNULL_PARAM_VIOLATION";
        return switch (kind) {
            case "NONNULL_RETURN_VIOLATION" -> "NP_NONNULL_RETURN_VIOLATION";
            case "STORE_INTO_NONNULL_FIELD" -> "NP_STORE_INTO_NONNULL_FIELD";
            case "BOOLEAN_RETURN_NULL" -> "NP_BOOLEAN_RETURN_NULL";
            case "OPTIONAL_RETURN_NULL" -> "NP_OPTIONAL_RETURN_NULL";
            case "PARAM_MUST_BE_NONNULL_BUT_MARKED_NULLABLE" ->
                    "NP_PARAMETER_MUST_BE_NONNULL_BUT_MARKED_AS_NULLABLE";
            case "UNWRITTEN_FIELD" -> "NP_UNWRITTEN_FIELD";
            case "METHOD_PARAMETER_TIGHTENS_ANNOTATION" -> "NP_METHOD_PARAMETER_TIGHTENS_ANNOTATION";
            case "METHOD_PARAMETER_RELAXES_ANNOTATION" -> "NP_METHOD_PARAMETER_RELAXES_ANNOTATION";
            case "METHOD_RETURN_TIGHTENS_ANNOTATION" -> "NP_METHOD_RETURN_TIGHTENS_ANNOTATION";
            case "METHOD_RETURN_RELAXES_ANNOTATION" -> "NP_METHOD_RETURN_RELAXES_ANNOTATION";
            default -> "NP_NONNULL_PARAM_VIOLATION";
        };
    }

    private static String level(RiskVerdict verdict) {
        return switch (verdict) {
            case CONFIRMED_NPE -> "error";
            case POTENTIAL_NPE -> "warning";
            case UNVALIDATED_INPUT -> "note";
            case REDUNDANT_NULL_CHECK -> "note";
            case CONTRACT_VIOLATION -> "warning";
            case SAFE -> "none";
        };
    }

    private static String message(NpeRisk risk) {
        return switch (risk.verdict()) {
            case CONFIRMED_NPE -> "Dereferenced value is definitely null.";
            case POTENTIAL_NPE -> risk.unconditionalDeref()
                    ? "Null value may reach a dereference that is unconditional on all normal paths."
                    : "Dereferenced value may be null on a feasible path.";
            case UNVALIDATED_INPUT -> "Could not prove the dereferenced value is non-null.";
            case REDUNDANT_NULL_CHECK -> "Null comparison is redundant: " + risk.redundancyKind() + ".";
            case CONTRACT_VIOLATION -> "Nullness contract violated: " + risk.contractKind() + ".";
            case SAFE -> "Dereferenced value is proven non-null.";
        };
    }

    private static String confidence(NpeRisk risk) {
        return switch (risk.verdict()) {
            case CONFIRMED_NPE -> "high";
            case POTENTIAL_NPE -> {
                if (risk.weakEvidence()) yield "low";
                yield risk.unconditionalDeref() ? "medium-high" : "medium";
            }
            case UNVALIDATED_INPUT -> "low";
            case REDUNDANT_NULL_CHECK -> "low";
            case CONTRACT_VIOLATION -> "medium";
            case SAFE -> "none";
        };
    }

    private static int rank(NpeRisk risk) {
        return switch (risk.verdict()) {
            case CONFIRMED_NPE -> 90;
            case POTENTIAL_NPE -> {
                int value = risk.unconditionalDeref() ? 75 : 65;
                value -= Math.max(0, risk.pathComplexity() - 1) * 5;
                if (risk.weakEvidence()) value -= 20;
                yield Math.max(10, value);
            }
            case UNVALIDATED_INPUT -> 30;
            case REDUNDANT_NULL_CHECK -> 20;
            case CONTRACT_VIOLATION -> 60;
            case SAFE -> 0;
        };
    }

    private static String sourceUri(NpeRisk risk) {
        String className = risk.method().getClassName();
        int packageEnd = className.lastIndexOf('.');
        String packagePath = packageEnd < 0 ? "" : className.substring(0, packageEnd).replace('.', '/') + "/";
        String sourceFileName = risk.sourceFileName();
        if (sourceFileName == null || sourceFileName.isBlank()) {
            String topLevelClass = packageEnd < 0 ? className : className.substring(packageEnd + 1);
            int nestedClass = topLevelClass.indexOf('$');
            if (nestedClass >= 0) topLevelClass = topLevelClass.substring(0, nestedClass);
            sourceFileName = topLevelClass + ".java";
        }
        return packagePath + sourceFileName;
    }

    private static String quote(String value) {
        StringBuilder escaped = new StringBuilder(value.length() + 2).append('"');
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            switch (character) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\b' -> escaped.append("\\b");
                case '\f' -> escaped.append("\\f");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (character < 0x20) {
                        escaped.append(String.format("\\u%04x", (int) character));
                    } else {
                        escaped.append(character);
                    }
                }
            }
        }
        return escaped.append('"').toString();
    }
}
