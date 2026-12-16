package com.npechecker.diff;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DiffMapperTest {

    @Test
    void mapsDeletedLinesToTheirCurrentLineAnchor(@TempDir Path tempDir) throws Exception {
        Path diff = tempDir.resolve("changes.diff");
        Files.writeString(diff, """
                diff --git a/src/main/java/com/example/Guarded.java b/src/main/java/com/example/Guarded.java
                --- a/src/main/java/com/example/Guarded.java
                +++ b/src/main/java/com/example/Guarded.java
                @@ -10,1 +10,0 @@
                -if (value == null) return;
                """);

        Map<String, Set<Integer>> changes = new DiffMapper().parseUnifiedDiff(diff);

        assertEquals(Set.of(10), changes.get("com.example.Guarded"));
    }

    @Test
    void doesNotAttributeNonJavaFileHunksToThePreviousJavaClass(@TempDir Path tempDir) throws Exception {
        Path diff = tempDir.resolve("changes.diff");
        Files.writeString(diff, """
                diff --git a/src/main/java/com/example/Guarded.java b/src/main/java/com/example/Guarded.java
                --- a/src/main/java/com/example/Guarded.java
                +++ b/src/main/java/com/example/Guarded.java
                @@ -2,1 +2,1 @@
                -old
                +new
                diff --git a/pom.xml b/pom.xml
                --- a/pom.xml
                +++ b/pom.xml
                @@ -1,1 +1,1 @@
                -old
                +new
                """);

        Map<String, Set<Integer>> changes = new DiffMapper().parseUnifiedDiff(diff);

        assertEquals(Map.of("com.example.Guarded", Set.of(2)), changes);
    }
}
