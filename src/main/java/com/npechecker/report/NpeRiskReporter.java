package com.npechecker.report;

import com.npechecker.analysis.DefiniteNullDereferenceDetector;
import com.npechecker.model.Location;
import com.npechecker.model.NpeRisk;
import com.npechecker.model.NpeRisk.RiskVerdict;
import com.npechecker.model.NullState;
import com.npechecker.model.RootCause;
import com.npechecker.model.RiskEvidence;
import com.npechecker.model.WarningProperty;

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
        boolean core = DefiniteNullDereferenceDetector.isCoreFinding(risk);
        String trace = risk.traceChain().stream()
                .map(NpeRiskReporter::quote)
                .collect(Collectors.joining(","));
        StringBuilder json = new StringBuilder("{");
        json.append("\"findingType\":").append(quote(core ? "DEFINITE_NPE" : "EXTENDED"));
        json.append(",\"ruleId\":").append(quote(ruleId(risk)));
        json.append(",\"verdict\":").append(quote(risk.verdict().name()));
        json.append(",\"method\":").append(quote(risk.method().toString()));
        json.append(",\"uri\":").append(quote(sourceUri(risk)));
        json.append(",\"file\":").append(quote(sourceUri(risk)));
        json.append(",\"class\":").append(quote(risk.method().getClassName()));
        json.append(",\"methodName\":").append(quote(risk.method().getMethodName()));
        json.append(",\"line\":").append(lineJson(risk.lineNumber()));
        json.append(",\"accuracy\":").append(quote(risk.lineNumber() > 0 ? "LINE" : "METHOD"));
        json.append(",\"instruction\":").append(quote(risk.derefInstruction()));
        json.append(",\"nullState\":").append(quote(risk.initialState().toString()));
        json.append(",\"unconditionalDeref\":").append(risk.unconditionalDeref());
        json.append(",\"pathComplexity\":").append(risk.pathComplexity());
        json.append(",\"weakEvidence\":").append(risk.weakEvidence());
        json.append(",\"valueUnconditionallyDereferenced\":")
                .append(risk.valueUnconditionallyDereferenced());
        json.append(",\"nullSourceEvidence\":").append(stringArrayJson(risk.nullSourceEvidence()));
        json.append(",\"doomedEvidence\":").append(stringArrayJson(risk.doomedEvidence()));
        json.append(",\"derefEvidence\":").append(stringArrayJson(risk.derefEvidence()));
        json.append(",\"warningProperties\":").append(warningPropertiesJson(risk.warningProperties()));
        json.append(",\"rank\":").append(risk.rank());
        json.append(",\"confidence\":").append(quote(confidence(risk)));
        json.append(",\"rootCauseKind\":")
                .append(quote(risk.rootCause() == null ? "" : risk.rootCause().kind()));
        json.append(",\"redundancyKind\":")
                .append(quote(risk.redundancyKind() == null ? "" : risk.redundancyKind()));
        json.append(",\"contractKind\":")
                .append(quote(risk.contractKind() == null ? "" : risk.contractKind()));
        json.append(",\"trace\":[").append(trace).append("]");
        if (!risk.evidence().isEmpty()) {
            json.append(",\"changeAnchored\":").append(risk.evidence().changeAnchored());
            json.append(",\"changeIntroduced\":").append(risk.evidence().changeIntroduced());
            json.append(",\"preExisting\":").append(risk.evidence().preExisting());
            json.append(",\"propagationPath\":").append(stepsJson(risk.evidence().propagationPath()));
            json.append(",\"triggerConditions\":").append(stepsJson(risk.evidence().triggerConditions()));
            json.append(",\"callChain\":").append(stringArrayJson(risk.evidence().callChain()));
            json.append(",\"typeEvidence\":").append(stringArrayJson(risk.evidence().typeEvidence()));
            if (risk.evidence().callSiteLine() != null) {
                json.append(",\"callSiteLine\":").append(risk.evidence().callSiteLine());
            }
            if (risk.evidence().callSiteOrdinal() != null) {
                json.append(",\"callSiteOrdinal\":").append(risk.evidence().callSiteOrdinal());
            }
            if (risk.evidence().unvalidatedReason() != null) {
                json.append(",\"unvalidatedReason\":").append(quote(risk.evidence().unvalidatedReason()));
            }
            if (risk.evidence().suggestedRuntimeCheck() != null) {
                json.append(",\"suggestedRuntimeCheck\":").append(quote(risk.evidence().suggestedRuntimeCheck()));
            }
            if (risk.evidence().confidence() != null) {
                json.append(",\"evidenceConfidence\":").append(quote(risk.evidence().confidence()));
            }
            if (risk.evidence().libraryModelHit() != null) {
                json.append(",\"libraryModelHit\":").append(quote(risk.evidence().libraryModelHit()));
            }
        }

        if (core) {
            json.append(",\"canonicalRuleId\":\"NP_DEFINITE_NULL_DEREFERENCE\"");
            String source = sourceUri(risk);
            Location dereference = risk.lineNumber() > 0
                    ? Location.line(source, risk.method(), risk.lineNumber(), -1)
                    : Location.method(source, risk.method());
            json.append(",\"dereference\":").append(renderLocation(dereference));
            json.append(",\"rootCause\":").append(renderRootCause(risk.rootCause(), source, risk.method()));
        }
        return json.append("}").toString();
    }

    private static String renderRootCause(RootCause rootCause, String fallbackSource, com.npechecker.model.MethodSignature method) {
        if (rootCause == null) {
            Location fallback = Location.method(fallbackSource, method);
            return "{\"kind\":\"NULL_LITERAL_ASSIGNMENT\",\"description\":\"根因位置不可用\","
                    + renderLocationFields(fallback) + "}";
        }
        return "{\"kind\":" + quote(rootCause.kind())
                + ",\"description\":" + quote(rootCause.description())
                + "," + renderLocationFields(rootCause.location()) + "}";
    }

    private static String renderLocation(Location location) {
        return "{" + renderLocationFields(location) + "}";
    }

    private static String renderLocationFields(Location location) {
        return "\"file\":" + quote(location.file() == null ? "" : location.file())
                + ",\"class\":" + quote(location.className())
                + ",\"method\":" + quote(location.method())
                + ",\"line\":" + lineJson(location.line())
                + ",\"accuracy\":" + quote(location.accuracy().name());
    }

    private static String lineJson(Integer line) {
        return line == null || line <= 0 ? "null" : Integer.toString(line);
    }

    private static String renderSarifResult(NpeRisk risk) {
        boolean core = DefiniteNullDereferenceDetector.isCoreFinding(risk);
        String region = risk.lineNumber() > 0
                ? ",\"region\":{\"startLine\":" + risk.lineNumber() + "}"
                : "";
        String trace = risk.traceChain().stream()
                .map(NpeRiskReporter::quote)
                .collect(Collectors.joining(","));
        String properties = "{\"findingType\":" + quote(core ? "DEFINITE_NPE" : "EXTENDED")
                + ",\"rootCauseKind\":" + quote(risk.rootCause() == null ? "" : risk.rootCause().kind())
                + ",\"verdict\":" + quote(risk.verdict().name())
                + ",\"confidence\":" + quote(confidence(risk))
                + ",\"unconditionalDeref\":" + risk.unconditionalDeref()
                + ",\"pathComplexity\":" + risk.pathComplexity()
                + ",\"weakEvidence\":" + risk.weakEvidence()
                + ",\"valueUnconditionallyDereferenced\":" + risk.valueUnconditionallyDereferenced()
                + ",\"nullSourceEvidence\":" + stringArrayJson(risk.nullSourceEvidence())
                + ",\"doomedEvidence\":" + stringArrayJson(risk.doomedEvidence())
                + ",\"derefEvidence\":" + stringArrayJson(risk.derefEvidence())
                + ",\"warningProperties\":" + warningPropertiesJson(risk.warningProperties())
                + ",\"rank\":" + risk.rank()
                + ",\"redundancyKind\":" + quote(risk.redundancyKind() == null ? "" : risk.redundancyKind())
                + ",\"contractKind\":" + quote(risk.contractKind() == null ? "" : risk.contractKind())
                + ",\"nullState\":" + quote(risk.initialState().toString())
                + ",\"instruction\":" + quote(risk.derefInstruction())
                + ",\"trace\":[" + trace + "]"
                + (risk.evidence().isEmpty() ? "" :
                   ",\"changeAnchored\":" + risk.evidence().changeAnchored()
                   + ",\"changeIntroduced\":" + risk.evidence().changeIntroduced()
                   + ",\"preExisting\":" + risk.evidence().preExisting()
                   + ",\"propagationPath\":" + stepsJson(risk.evidence().propagationPath())
                   + ",\"triggerConditions\":" + stepsJson(risk.evidence().triggerConditions())
                   + ",\"callChain\":" + stringArrayJson(risk.evidence().callChain())
                   + ",\"typeEvidence\":" + stringArrayJson(risk.evidence().typeEvidence())
                   + (risk.evidence().callSiteLine() == null ? "" :
                      ",\"callSiteLine\":" + risk.evidence().callSiteLine())
                   + (risk.evidence().callSiteOrdinal() == null ? "" :
                      ",\"callSiteOrdinal\":" + risk.evidence().callSiteOrdinal())
                   + (risk.evidence().unvalidatedReason() == null ? "" :
                      ",\"unvalidatedReason\":" + quote(risk.evidence().unvalidatedReason()))
                   + (risk.evidence().suggestedRuntimeCheck() == null ? "" :
                      ",\"suggestedRuntimeCheck\":" + quote(risk.evidence().suggestedRuntimeCheck()))
                   + (risk.evidence().confidence() == null ? "" :
                      ",\"evidenceConfidence\":" + quote(risk.evidence().confidence()))
                   + (risk.evidence().libraryModelHit() == null ? "" :
                      ",\"libraryModelHit\":" + quote(risk.evidence().libraryModelHit())))
                + "}";
        return "{\"ruleId\":" + quote(ruleId(risk))
                + ",\"level\":" + quote(level(risk.verdict()))
                + ",\"rank\":" + risk.rank()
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
        if ((risk.initialState() instanceof NullState.FromField
                || risk.initialState() instanceof NullState.FromStaticField)
                && risk.verdict() == RiskVerdict.CONFIRMED_NPE) {
            return "NP_GUARANTEED_DEREF";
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

    private static String stepsJson(List<RiskEvidence.Step> steps) {
        if (steps == null || steps.isEmpty()) return "[]";
        return steps.stream().map(step -> "{"
                        + "\"kind\":" + quote(step.kind())
                        + ",\"location\":" + quote(step.location())
                        + ",\"line\":" + (step.line() == null ? "null" : step.line())
                        + ",\"state\":" + quote(step.state())
                        + "}")
                .collect(Collectors.joining(",", "[", "]"));
    }

    private static String stringArrayJson(List<String> values) {
        if (values == null || values.isEmpty()) return "[]";
        return values.stream().map(NpeRiskReporter::quote).collect(Collectors.joining(",", "[", "]"));
    }

    private static String warningPropertiesJson(List<WarningProperty> properties) {
        if (properties == null || properties.isEmpty()) return "[]";
        return properties.stream().map(WarningProperty::name).map(NpeRiskReporter::quote)
                .collect(Collectors.joining(",", "[", "]"));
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
