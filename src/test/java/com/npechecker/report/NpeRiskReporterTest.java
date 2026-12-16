package com.npechecker.report;

import com.npechecker.model.MethodSignature;
import com.npechecker.model.NpeRisk;
import com.npechecker.model.NullState.DefiniteNull;
import org.junit.jupiter.api.Test;

import java.util.List;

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
        assertTrue(json.contains("\"uri\":\"com/example/SampleSource.java\""));
        assertTrue(json.contains("\"line\":17"));
        assertTrue(json.contains("value was null: \\\"input\\\""));
    }

    @Test
    void emitsSarif21ResultWithSeverityAndSourceRegion() {
        String sarif = NpeRiskReporter.renderSarif(List.of(confirmedRisk()));

        assertTrue(sarif.contains("\"version\":\"2.1.0\""));
        assertTrue(sarif.contains("\"level\":\"error\""));
        assertTrue(sarif.contains("\"rank\":90"));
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
}
