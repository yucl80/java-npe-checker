package com.npechecker.analysis;

import com.npechecker.model.MethodSignature;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** 磁盘持久化的空值摘要缓存；fingerprint 不匹配时整份忽略。 */
public record NullnessSummaryCache(String fingerprint,
                                   Set<MethodSignature> nullableReturnMethods,
                                   Set<NullnessSummaryDatabase.MethodParam> alwaysDereferencedParams,
                                   Set<String> writtenFields) {

    private static final String FILE_NAME = "nullness-summary-cache.tsv";

    public NullnessSummaryCache {
        nullableReturnMethods = Set.copyOf(nullableReturnMethods);
        alwaysDereferencedParams = Set.copyOf(alwaysDereferencedParams);
        writtenFields = Set.copyOf(writtenFields);
    }

    public static NullnessSummaryCache empty(String fingerprint) {
        return new NullnessSummaryCache(fingerprint, Set.of(), Set.of(), Set.of());
    }

    public static Path cacheFile(Path directory) {
        return directory.resolve(FILE_NAME);
    }

    public static String fingerprint(Path classesPath) {
        StringBuilder builder = new StringBuilder();
        try {
            if (Files.isDirectory(classesPath)) {
                try (Stream<Path> paths = Files.walk(classesPath)) {
                    List<Path> classFiles = paths.filter(Files::isRegularFile)
                            .filter(path -> path.getFileName().toString().endsWith(".class"))
                            .sorted(Comparator.comparing(Path::toString))
                            .toList();
                    for (Path file : classFiles) {
                        builder.append(classesPath.relativize(file)).append(':')
                                .append(Files.size(file)).append(':')
                                .append(Files.getLastModifiedTime(file).toMillis()).append('\n');
                    }
                }
            } else if (Files.isRegularFile(classesPath)) {
                builder.append(classesPath.getFileName()).append(':')
                        .append(Files.size(classesPath)).append(':')
                        .append(Files.getLastModifiedTime(classesPath).toMillis()).append('\n');
            }
        } catch (IOException e) {
            return "";
        }
        return Integer.toHexString(builder.toString().hashCode());
    }

    public static NullnessSummaryCache load(Path directory, String expectedFingerprint) {
        Path file = cacheFile(directory);
        if (!Files.isRegularFile(file)) return empty(expectedFingerprint);
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            if (lines.isEmpty()) return empty(expectedFingerprint);
            String[] header = lines.get(0).split("\\t", 2);
            if (header.length != 2 || !"fingerprint".equals(header[0])
                    || !header[1].equals(expectedFingerprint)) {
                return empty(expectedFingerprint);
            }
            Set<MethodSignature> nullables = new HashSet<>();
            Set<NullnessSummaryDatabase.MethodParam> params = new HashSet<>();
            Set<String> fields = new HashSet<>();
            for (int i = 1; i < lines.size(); i++) {
                String[] parts = lines.get(i).split("\\t", -1);
                if (parts.length < 2) continue;
                switch (parts[0]) {
                    case "R" -> {
                        if (parts.length >= 4) nullables.add(signature(parts[1], parts[2], parts[3]));
                    }
                    case "P" -> {
                        if (parts.length >= 5) {
                            params.add(new NullnessSummaryDatabase.MethodParam(
                                    signature(parts[1], parts[2], parts[3]),
                                    Integer.parseInt(parts[4])));
                        }
                    }
                    case "F" -> fields.add(parts[1]);
                    default -> { }
                }
            }
            return new NullnessSummaryCache(expectedFingerprint, nullables, params, fields);
        } catch (IOException | RuntimeException e) {
            return empty(expectedFingerprint);
        }
    }

    public void save(Path directory) {
        Path file = cacheFile(directory);
        List<String> lines = new ArrayList<>();
        lines.add("fingerprint\t" + fingerprint);
        for (MethodSignature method : nullableReturnMethods) {
            lines.add("R\t" + method.getClassName() + "\t"
                    + method.getMethodName() + "\t" + method.getDescriptor());
        }
        for (NullnessSummaryDatabase.MethodParam param : alwaysDereferencedParams) {
            MethodSignature method = param.method();
            lines.add("P\t" + method.getClassName() + "\t" + method.getMethodName()
                    + "\t" + method.getDescriptor() + "\t" + param.paramIndex());
        }
        for (String field : writtenFields) lines.add("F\t" + field);
        try {
            Files.createDirectories(directory);
            Files.write(file, lines, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // 缓存失败不应影响分析结果。
        }
    }

    private static MethodSignature signature(String owner, String name, String descriptor) {
        return new MethodSignature(owner, name, descriptor);
    }
}
