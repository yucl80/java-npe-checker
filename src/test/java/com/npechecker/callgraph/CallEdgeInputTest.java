package com.npechecker.callgraph;

import com.npechecker.demo.SampleTarget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CallEdgeInputTest {

    private static CallEdge edge() {
        return new CallEdge(
                "com.example.A", "caller", "()V",
                "com.example.B", "callee", "(Ljava/lang/String;)V");
    }

    @Test
    void roundTripsExternalCallEdgeJson() {
        CallEdgeInput input = new CallEdgeInput(List.of(edge()));
        String json = input.toJson();

        CallEdgeInput parsed = CallEdgeInput.fromJson(json);

        assertEquals(1, parsed.edges().size());
        assertEquals(edge(), parsed.edges().get(0));
        assertTrue(json.contains("\"callerClass\":\"com.example.A\""));
    }

    @Test
    void roundTripsCallSiteDisambiguationFields() {
        CallEdge precise = new CallEdge("com.example.A", "caller", "()V",
                "com.example.B", "callee", "()V", 42, 1);
        CallEdgeInput input = new CallEdgeInput(List.of(precise));

        CallEdgeInput parsed = CallEdgeInput.fromJson(input.toJson());

        assertEquals(List.of(precise), parsed.edges());
        assertEquals(42, parsed.edges().get(0).callSiteLine());
        assertEquals(1, parsed.edges().get(0).callSiteOrdinal());
        assertThrows(IllegalArgumentException.class,
                () -> CallEdgeInput.fromJson("{\"edges\":[{\"callerClass\":\"A\","
                        + "\"callerMethod\":\"m\",\"callerDescriptor\":\"()V\","
                        + "\"calleeClass\":\"B\",\"calleeMethod\":\"n\","
                        + "\"calleeDescriptor\":\"()V\",\"callSiteLine\":\"x\"}]}"));
    }

    @Test
    void loadsCallEdgesFromJsonFile(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("call-edges.json");
        Files.writeString(file, new CallEdgeInput(List.of(edge())).toJson(), StandardCharsets.UTF_8);

        CallEdgeInput loaded = new JsonCallEdgeProvider(file).load();

        assertEquals(List.of(edge()), loaded.edges());
    }

    @Test
    void emptyInputHasNoEdges() {
        assertTrue(CallEdgeInput.empty().edges().isEmpty());
        assertTrue(CallEdgeInput.fromJson("{\"edges\":[]}").edges().isEmpty());
    }

    @Test
    void rejectsMalformedCallEdgeJsonWithClearMessage() {
        assertThrows(IllegalArgumentException.class, () -> CallEdgeInput.fromJson("not json"));
        assertThrows(IllegalArgumentException.class, () -> CallEdgeInput.fromJson("{}"));
        assertThrows(IllegalArgumentException.class,
                () -> CallEdgeInput.fromJson("{\"edges\":[123]}"));
        assertThrows(IllegalArgumentException.class,
                () -> CallEdgeInput.fromJson("{\"edges\":[{\"callerClass\":\"A\"}]}"));
        assertThrows(IllegalArgumentException.class,
                () -> CallEdgeInput.fromJson("{\"edges\":[]} trailing"));
    }

    @Test
    void reportsEdgesThatCannotBeLocatedInCallerBytecode() throws Exception {
        Path classes = Path.of(SampleTarget.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = new CallGraphBuilder();
        callGraph.scanPath(classes);
        CallEdge bad = new CallEdge("missing.Type", "caller", "()V",
                SampleTarget.class.getName(), "processRiskyParam", "(Ljava/lang/String;)I");

        int resolved = callGraph.applyCallEdges(new CallEdgeInput(List.of(bad)));

        assertEquals(0, resolved);
        assertEquals(List.of(bad), callGraph.getUnresolvedCallEdges());
    }

    @Test
    void rejectsDuplicateCallEdges() {
        String json = new CallEdgeInput(List.of(edge(), edge())).toJson();

        assertThrows(IllegalArgumentException.class, () -> CallEdgeInput.fromJson(json));
    }

    @Test
    void providerReportsFilePathForInvalidJson(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("bad-call-edges.json");
        Files.writeString(file, "{\"edges\":[{\"callerClass\":\"\"}]}", StandardCharsets.UTF_8);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> new JsonCallEdgeProvider(file).load());
        assertTrue(error.getMessage().contains("调用边文件格式错误"));
        assertTrue(error.getMessage().contains(file.toString()));
    }
}
