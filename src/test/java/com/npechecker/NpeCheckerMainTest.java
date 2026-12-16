package com.npechecker;

import com.npechecker.demo.SampleTarget;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NpeCheckerMainTest {

    @Test
    void parsesPositiveLineNumbersAndMergesRepeatedClassEntries() {
        Map<String, Set<Integer>> changes = new LinkedHashMap<>();

        NpeCheckerMain.parseExplicitChanges("com.example.Foo:4,9", changes);
        NpeCheckerMain.parseExplicitChanges("com.example.Foo:12", changes);

        assertEquals(Map.of("com.example.Foo", Set.of(4, 9, 12)), changes);
    }

    @Test
    void rejectsNonPositiveAndMalformedLineNumbersWithoutPartialUpdates() {
        Map<String, Set<Integer>> changes = new LinkedHashMap<>();

        assertThrows(IllegalArgumentException.class,
                () -> NpeCheckerMain.parseExplicitChanges("com.example.Foo:2,0", changes));
        assertThrows(IllegalArgumentException.class,
                () -> NpeCheckerMain.parseExplicitChanges("com.example.Foo:3,", changes));

        assertEquals(Map.of(), changes);
    }

    @Test
    void reportsMissingOptionValueClearly() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> NpeCheckerMain.requireValue(new String[]{"--classes"}, 1, "--classes"));

        assertEquals("参数 --classes 缺少值", error.getMessage());
    }

    @Test
    void acceptsSupportedReportFormatsCaseInsensitively() {
        assertEquals("json", NpeCheckerMain.parseReportFormat("JSON"));
        assertEquals("sarif", NpeCheckerMain.parseReportFormat("sarif"));
        assertEquals("text", NpeCheckerMain.parseReportFormat("text"));
    }

    @Test
    void rejectsUnsupportedReportFormats() {
        assertThrows(IllegalArgumentException.class,
                () -> NpeCheckerMain.parseReportFormat("xml"));
    }

    @Test
    void helpReturnsSuccessWithoutWritingToStandardOutput() throws Exception {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        int exitCode;
        try (PrintStream out = new PrintStream(stdout);
             PrintStream err = new PrintStream(stderr)) {
            exitCode = NpeCheckerMain.run(new String[]{"--help"}, out, err);
        }

        assertEquals(0, exitCode);
        assertEquals("", stdout.toString(StandardCharsets.UTF_8));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("--classes"));
    }

    @Test
    void missingRequiredArgumentsReturnUsageErrorWithoutTerminatingTheJvm() throws Exception {
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        int exitCode;
        try (PrintStream out = new PrintStream(new ByteArrayOutputStream());
             PrintStream err = new PrintStream(stderr)) {
            exitCode = NpeCheckerMain.run(new String[0], out, err);
        }

        assertEquals(1, exitCode);
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("用法"));
    }

    @Test
    void structuredOutputKeepsProgressMessagesOffStandardOutput() throws Exception {
        Path classesPath = Path.of(NpeCheckerMain.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        int exitCode;
        try (PrintStream out = new PrintStream(stdout);
             PrintStream err = new PrintStream(stderr)) {
            exitCode = NpeCheckerMain.run(new String[]{
                    "--classes", classesPath.toString(),
                    "--changes", "missing.Type:1",
                    "--format", "json"
            }, out, err);
        }

        assertEquals(0, exitCode);
        assertEquals("{\"findings\":[]}" + System.lineSeparator(),
                stdout.toString(StandardCharsets.UTF_8));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("[Step 1]"));
    }

    @Test
    void failOnRiskReturnsCiFailureCodeForConfirmedDereference() throws Exception {
        Path classesPath = Path.of(SampleTarget.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();

        int exitCode;
        try (PrintStream out = new PrintStream(stdout);
             PrintStream err = new PrintStream(new ByteArrayOutputStream())) {
            exitCode = NpeCheckerMain.run(new String[]{
                    "--classes", classesPath.toString(),
                    "--changes", "com.npechecker.demo.SampleTarget:24",
                    "--format", "json",
                    "--fail-on-risk"
            }, out, err);
        }

        assertEquals(2, exitCode);
        assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("\"CONFIRMED_NPE\""));
    }
}
