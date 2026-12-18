package com.npechecker;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NpeBenchmarkCatalogTest {

    private static final Set<String> VERDICTS = Set.of(
            "CONFIRMED_NPE", "POTENTIAL_NPE", "UNVALIDATED_INPUT",
            "SAFE", "REDUNDANT_NULL_CHECK", "CONTRACT_VIOLATION");

    @Test
    void benchmarkCatalogHasStableColumnsAndVerdicts() throws Exception {
        Path file = Path.of("benchmark", "npe-cases.tsv");
        assertTrue(Files.isRegularFile(file));

        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertEquals("id\tfixture\tmethod\texpected_verdict\texpected_rule\tnote", lines.get(0));
        assertTrue(lines.size() >= 13);

        for (String line : lines.subList(1, lines.size())) {
            String[] columns = line.split("\t", -1);
            assertEquals(6, columns.length, line);
            assertTrue(VERDICTS.contains(columns[3]), line);
            assertTrue(columns[4].startsWith("NP_") || columns[4].startsWith("RCN_"), line);
        }
    }
}
