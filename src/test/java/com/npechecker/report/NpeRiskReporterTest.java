package com.npechecker.report;

import com.npechecker.model.Location;
import com.npechecker.model.MethodSignature;
import com.npechecker.model.NpeRisk;
import com.npechecker.model.NpeRisk.FindingType;
import com.npechecker.model.NullState.DefiniteNull;
import com.npechecker.model.RootCause;
import com.npechecker.model.WarningProperty;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NpeRiskReporterTest {

    private static NpeRisk confirmedRisk() {
        return new NpeRisk(
                new MethodSignature("com.example.Sample$Nested", "check", "()V"),
                "SampleSource.java",
                null,
                17,
                "invokevirtual java.lang.String.length",
                new DefiniteNull(),
                NpeRisk.RiskVerdict.CONFIRMED_NPE,
                List.of("value was null: \"input\"")
        );
    }

    @Test
    void emitsEscapedJsonFindingWithLocationAndTrace() {
        String json = NpeRiskReporter.renderJson(List.of(confirmedRisk()));

        assertTrue(json.startsWith("{\"findings\":["));
        assertTrue(json.contains("\"ruleId\":\"NP_ALWAYS_NULL\""));
        assertTrue(json.contains("\"canonicalRuleId\":\"NP_DEFINITE_NULL_DEREFERENCE\""));
        assertTrue(json.contains("\"uri\":\"com/example/SampleSource.java\""));
        assertTrue(json.contains("\"file\":\"com/example/SampleSource.java\""));
        assertTrue(json.contains("\"class\":\"com.example.Sample$Nested\""));
        assertTrue(json.contains("\"methodName\":\"check\""));
        assertTrue(json.contains("\"line\":17"));
        assertTrue(json.contains("value was null: \\\"input\\\""));
    }

    @Test
    void emitsSarif21ResultWithSeverityAndSourceRegion() {
        String sarif = NpeRiskReporter.renderSarif(List.of(confirmedRisk()));

        assertTrue(sarif.contains("\"version\":\"2.1.0\""));
        assertTrue(sarif.contains("\"level\":\"error\""));
        assertTrue(sarif.contains("\"rank\":1"));
        assertTrue(sarif.contains("\"warningProperties\":[\"NULL_ROOT_LOCATED\",\"NO_SAFE_COMPETING_PATH\"]"));
        assertTrue(sarif.contains("\"confidence\":\"high\""));
        assertTrue(sarif.contains("\"startLine\":17"));
        assertTrue(sarif.contains("\"NP_ALWAYS_NULL\""));
    }

    @Test
    void excludesSafeFindingsFromSarifResults() {
        NpeRisk safe = new NpeRisk(
                new MethodSignature("com.example.Sample", "check", "()V"),
                null,
                3,
                "invokevirtual java.lang.String.length",
                new DefiniteNull(),
                NpeRisk.RiskVerdict.SAFE,
                List.of()
        );

        String sarif = NpeRiskReporter.renderSarif(List.of(safe));

        assertTrue(sarif.endsWith("\"results\":[]}]}"));
    }

    @Test
    void emitsCoreFindingWithDereferenceAndRootCause() {
        MethodSignature caller = new MethodSignature("com.example.A", "entry", "()V");
        RootCause rootCause = new RootCause(
                "NULL_ARGUMENT_FROM_CALLER",
                Location.line("src/main/java/com/example/A.java", caller, 16, -1),
                "null argument passed at call site");
        NpeRisk core = confirmedRisk().withRootCause(rootCause);

        String json = NpeRiskReporter.renderJson(List.of(core));

        assertTrue(json.contains("\"findingType\":\"DEFINITE_NPE\""));
        assertTrue(json.contains("\"dereference\":{"));
        assertTrue(json.contains("\"rootCause\":{"));
        assertTrue(json.contains("\"kind\":\"NULL_ARGUMENT_FROM_CALLER\""));
        assertTrue(json.contains("\"rootCauseKind\":\"NULL_ARGUMENT_FROM_CALLER\""));
        assertTrue(json.contains("\"confidence\":\"high\""));
        assertTrue(json.contains("\"accuracy\":\"LINE\""));
    }

    @Test
    void weakEvidenceAffectsRankAndWarningProperties() {
        MethodSignature method = new MethodSignature("com.example.Sample", "check", "()V");
        NpeRisk risk = new NpeRisk(method, null, 17, "invokevirtual java.lang.String.length",
                new DefiniteNull(), NpeRisk.RiskVerdict.CONFIRMED_NPE, List.of(),
                false, 0, true);

        assertTrue(risk.warningProperties().contains(WarningProperty.ON_EXCEPTION_PATH));
        assertTrue(risk.warningProperties().contains(WarningProperty.NULL_ROOT_LOCATED));
        assertEquals(2, risk.rank());
        assertTrue(NpeRiskReporter.renderJson(List.of(risk))
                .contains("\"warningProperties\":[\"ON_EXCEPTION_PATH\",\"NULL_ROOT_LOCATED\",\"NO_SAFE_COMPETING_PATH\"]"));
    }

    @Test
    void degradesCoreFindingToMethodLevelWithoutLineNumber() {
        MethodSignature method = new MethodSignature("com.example.Sample", "check", "()V");
        RootCause rootCause = new RootCause(
                "NULL_LITERAL_ASSIGNMENT",
                Location.method("SampleSource.java", method),
                "null literal");
        NpeRisk core = new NpeRisk(method, "SampleSource.java", null, -1,
                "invokevirtual java.lang.String.length", new DefiniteNull(),
                NpeRisk.RiskVerdict.CONFIRMED_NPE, List.of(), false, 0, false,
                null, null, FindingType.DEFINITE_NPE, rootCause);

        String json = NpeRiskReporter.renderJson(List.of(core));

        assertTrue(json.contains("\"line\":null"));
        assertTrue(json.contains("\"accuracy\":\"METHOD\""));
        assertTrue(json.contains("\"dereference\":{\"file\":\"com/example/SampleSource.java\""));
    }

    @Test
    void emitsExtendedFindingWithoutCoreDoubleLocationFields() {
        NpeRisk potential = new NpeRisk(
                new MethodSignature("com.example.Sample", "check", "()V"),
                "SampleSource.java",
                null,
                9,
                "invokevirtual java.lang.String.length",
                new com.npechecker.model.NullState.MaybeNull(),
                NpeRisk.RiskVerdict.POTENTIAL_NPE,
                List.of("possible null on one path"));

        String json = NpeRiskReporter.renderJson(List.of(potential));

        assertTrue(json.contains("\"findingType\":\"EXTENDED\""));
        assertTrue(json.contains("\"verdict\":\"POTENTIAL_NPE\""));
        assertTrue(json.contains("\"uri\":\"com/example/SampleSource.java\""));
        assertTrue(json.contains("\"line\":9"));
        assertTrue(!json.contains("\"dereference\""));
        assertTrue(!json.contains("\"rootCause\""));
    }
}
