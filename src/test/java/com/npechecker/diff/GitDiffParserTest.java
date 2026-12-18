package com.npechecker.diff;

import com.npechecker.callgraph.CallGraphBuilder;
import com.npechecker.demo.SampleTarget;
import com.npechecker.diff.DiffMapper.ChangedMethodDetail;
import com.npechecker.diff.GitDiffParser.ChangedFile;
import com.npechecker.diff.GitDiffParser.DeletedLine;
import com.npechecker.diff.GitDiffParser.DiffResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitDiffParserTest {

    @Test
    void parsesNewFileMarkerAndDeletedLineMethodHint(@TempDir Path tempDir) throws Exception {
        Path diff = tempDir.resolve("changes.diff");
        Files.writeString(diff, """
                diff --git a/src/main/java/com/example/NewClass.java b/src/main/java/com/example/NewClass.java
                new file mode 100644
                --- /dev/null
                +++ b/src/main/java/com/example/NewClass.java
                @@ -0,0 +1,2 @@
                +public class NewClass {
                +  public int read() { return 1; }
                diff --git a/src/main/java/com/example/Existing.java b/src/main/java/com/example/Existing.java
                --- a/src/main/java/com/example/Existing.java
                +++ b/src/main/java/com/example/Existing.java
                @@ -10,1 +10,0 @@ public void reset() {
                -if (value == null) return;
                """);

        DiffResult result = new GitDiffParser().parse(diff);

        ChangedFile newFile = result.files().get("com.example.NewClass");
        assertTrue(newFile.newFile());
        assertEquals(Set.of(1, 2), newFile.changedLines());

        ChangedFile existing = result.files().get("com.example.Existing");
        assertFalse(existing.newFile());
        assertEquals(List.of(new DeletedLine(10, "reset", "()V")), existing.deletedLines());
    }

    @Test
    void parsesFullMethodDescriptorFromHunkContext(@TempDir Path tempDir) throws Exception {
        Path diff = tempDir.resolve("descriptor.diff");
        Files.writeString(diff, """
                diff --git a/src/main/java/com/example/Existing.java b/src/main/java/com/example/Existing.java
                --- a/src/main/java/com/example/Existing.java
                +++ b/src/main/java/com/example/Existing.java
                @@ -5,1 +5,0 @@ public int process(int count, @Nullable String[] names) {
                -if (count < 0) return;
                """);

        DiffResult result = new GitDiffParser().parse(diff);

        assertEquals(List.of(new DeletedLine(5, "process", "(I[Ljava/lang/String;)I")),
                result.files().get("com.example.Existing").deletedLines());
    }

    @Test
    void deletedLineMatchesOverloadByFullDescriptor() throws Exception {
        Path classes = Path.of(SampleTarget.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = new CallGraphBuilder();
        callGraph.scanPath(classes);
        String className = SampleTarget.class.getName();
        String descriptor = "(Ljava/lang/String;Ljava/lang/String;)I";

        DiffResult matching = new DiffResult(Map.of(className,
                new ChangedFile(className, Set.of(),
                        List.of(new DeletedLine(28, "processRiskyParam", descriptor)), false)));
        List<ChangedMethodDetail> methods = ChangedMethodResolver.resolve(callGraph, matching);

        assertEquals(1, methods.size());
        assertEquals(descriptor, methods.get(0).methodContext().getSignature().getDescriptor());

        DiffResult unmatched = new DiffResult(Map.of(className,
                new ChangedFile(className, Set.of(),
                        List.of(new DeletedLine(28, "processRiskyParam", "(I)I")), false)));
        assertTrue(ChangedMethodResolver.resolve(callGraph, unmatched).isEmpty());
    }

    @Test
    void newFileMarksEveryMethodAsChanged() throws Exception {
        Path classes = Path.of(SampleTarget.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = new CallGraphBuilder();
        callGraph.scanPath(classes);
        String className = SampleTarget.class.getName();
        DiffResult diff = new DiffResult(Map.of(className,
                new ChangedFile(className, Set.of(), List.of(), true)));

        List<ChangedMethodDetail> methods = ChangedMethodResolver.resolve(callGraph, diff);

        Set<String> names = methods.stream()
                .map(method -> method.methodContext().getSignature().getMethodName())
                .collect(java.util.stream.Collectors.toSet());
        assertTrue(names.contains("processRiskyParam"));
        assertTrue(names.contains("readFields"));
        assertTrue(names.contains("<init>"));
    }

    @Test
    void deletedLineMatchesStillExistingMethodByHintAndSkipsRemovedMethod() throws Exception {
        Path classes = Path.of(SampleTarget.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = new CallGraphBuilder();
        callGraph.scanPath(classes);
        String className = SampleTarget.class.getName();

        DiffResult existing = new DiffResult(Map.of(className,
                new ChangedFile(className, Set.of(24),
                        List.of(new DeletedLine(24, "processRiskyParam")), false)));
        List<ChangedMethodDetail> matched = ChangedMethodResolver.resolve(callGraph, existing);
        assertTrue(matched.stream().anyMatch(method ->
                "processRiskyParam".equals(method.methodContext().getSignature().getMethodName())));

        DiffResult removed = new DiffResult(Map.of(className,
                new ChangedFile(className, Set.of(999),
                        List.of(new DeletedLine(999, "missingMethod")), false)));
        assertTrue(ChangedMethodResolver.resolve(callGraph, removed).isEmpty());
    }
}
