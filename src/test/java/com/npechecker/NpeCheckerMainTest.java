package com.npechecker;

import com.npechecker.callgraph.BytecodeCallEdgeExtractor;
import com.npechecker.callgraph.CallEdge;
import com.npechecker.callgraph.CallEdgeInput;
import com.npechecker.demo.SampleTarget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
        var callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(classesPath);
        Path callEdges = Files.createTempFile("npe-call-edges", ".json");
        Files.writeString(callEdges, BytecodeCallEdgeExtractor.extract(callGraph).toJson(),
                StandardCharsets.UTF_8);
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();

        int exitCode;
        try (PrintStream out = new PrintStream(stdout);
             PrintStream err = new PrintStream(new ByteArrayOutputStream())) {
            exitCode = NpeCheckerMain.run(new String[]{
                    "--classes", classesPath.toString(),
                    "--changes", "com.npechecker.demo.SampleTarget:24",
                    "--call-edges", callEdges.toString(),
                    "--format", "json",
                    "--fail-on-risk"
            }, out, err);
        } finally {
            Files.deleteIfExists(callEdges);
        }

        assertEquals(2, exitCode);
        assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("\"CONFIRMED_NPE\""));
    }

    @Test
    void warnsAboutUnresolvedExternalCallEdges(@TempDir Path tempDir) throws Exception {
        Path classesPath = Path.of(SampleTarget.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        Path callEdges = tempDir.resolve("call-edges.json");
        Files.writeString(callEdges, new CallEdgeInput(java.util.List.of(new CallEdge(
                "missing.Type", "caller", "()V",
                SampleTarget.class.getName(), "processRiskyParam", "(Ljava/lang/String;)I"))).toJson());
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        int exitCode;
        try (PrintStream out = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
             PrintStream err = new PrintStream(stderr, true, StandardCharsets.UTF_8)) {
            exitCode = NpeCheckerMain.run(new String[]{
                    "--classes", classesPath.toString(),
                    "--changes", "com.npechecker.demo.SampleTarget:24",
                    "--call-edges", callEdges.toString(),
                    "--format", "json"
            }, out, err);
        }

        assertEquals(0, exitCode);
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("未能在 caller 字节码中定位调用点"));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("未定位调用点=1"));
    }

    @Test
    void textFormatStillReportsFindingsAndProgress() throws Exception {
        Path classesPath = Path.of(SampleTarget.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        int exitCode;
        try (PrintStream out = new PrintStream(stdout);
             PrintStream err = new PrintStream(stderr)) {
            exitCode = NpeCheckerMain.run(new String[]{
                    "--classes", classesPath.toString(),
                    "--changes", "com.npechecker.demo.SampleTarget:24",
                    "--format", "text"
            }, out, err);
        }

        assertEquals(0, exitCode);
        String text = stdout.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("[Step 1]"));
        assertTrue(text.contains("com.npechecker.demo.SampleTarget"));
    }

    @Test
    void classWithoutLineNumberTableProducesMethodLevelJson(@TempDir Path tempDir) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        Path sourceDir = Files.createDirectories(tempDir.resolve("src"));
        Path classesDir = Files.createDirectories(tempDir.resolve("classes"));
        Path source = sourceDir.resolve("NoLntTarget.java");
        Files.writeString(source, """
                package com.example;
                public class NoLntTarget {
                    public static int deref(String value) {
                        return value.length();
                    }
                }
                """);
        assertEquals(0, compiler.run(null, null, null,
                "-g:none", "-d", classesDir.toString(), source.toString()));

        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        int exitCode;
        try (PrintStream out = new PrintStream(stdout);
             PrintStream err = new PrintStream(new ByteArrayOutputStream())) {
            exitCode = NpeCheckerMain.run(new String[]{
                    "--classes", classesDir.toString(),
                    "--changes", "com.example.NoLntTarget:4",
                    "--format", "json"
            }, out, err);
        }

        assertEquals(0, exitCode);
        String json = stdout.toString(StandardCharsets.UTF_8);
        assertTrue(json.contains("\"accuracy\":\"METHOD\""));
        assertTrue(json.contains("\"line\":null"));
        assertTrue(json.contains("com.example.NoLntTarget"));
    }
}
