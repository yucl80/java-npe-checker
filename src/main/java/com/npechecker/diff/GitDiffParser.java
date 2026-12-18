package com.npechecker.diff;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析标准 git diff，提取新增/修改行、删除行锚点、新增文件标记与方法名提示。
 */
public final class GitDiffParser {

    private static final Pattern DIFF_FILE_PATTERN =
            Pattern.compile("^\\+\\+\\+ b/(?:.*/)?src/(?:main|test)/java/(.+)\\.java$");
    private static final Pattern FALLBACK_JAVA_PATTERN = Pattern.compile("^\\+\\+\\+ b/(.+)\\.java$");
    private static final Pattern HUNK_HEADER_PATTERN =
            Pattern.compile("^@@ -\\d+(?:,\\d+)? \\+(\\d+)(?:,(\\d+))? @@(.*)$");
    private static final Pattern METHOD_HINT_PATTERN = Pattern.compile("([A-Za-z_$][\\w$]*)\\s*\\(");
    private static final Pattern METHOD_DECLARATION_PATTERN =
            Pattern.compile("([\\w$.\\[\\]<>?,@ ]+?)\\s+([A-Za-z_$][\\w$]*)\\s*\\(([^)]*)\\)");

    public record DeletedLine(int line, String methodHint, String methodDescriptorHint) {
        public DeletedLine(int line, String methodHint) {
            this(line, methodHint, null);
        }
    }

    public record ChangedFile(String className,
                              Set<Integer> changedLines,
                              List<DeletedLine> deletedLines,
                              boolean newFile) {
        public ChangedFile {
            changedLines = Set.copyOf(changedLines);
            deletedLines = List.copyOf(deletedLines);
        }
    }

    public record DiffResult(Map<String, ChangedFile> files) {
        public DiffResult {
            files = Map.copyOf(files);
        }

        public static DiffResult fromLines(Map<String, Set<Integer>> linesByClass) {
            Map<String, ChangedFile> files = new LinkedHashMap<>();
            linesByClass.forEach((className, lines) -> files.put(className,
                    new ChangedFile(className, lines, List.of(), false)));
            return new DiffResult(files);
        }
    }

    public DiffResult parse(Path diffFile) throws IOException {
        Map<String, ChangedFile> files = new LinkedHashMap<>();
        List<String> lines = Files.readAllLines(diffFile);

        String currentClass = null;
        ChangedFile currentFile = null;
        int currentNewLine = -1;
        String currentMethodHint = null;
        String currentMethodDescriptorHint = null;
        boolean inHunk = false;
        boolean newFile = false;

        for (String line : lines) {
            if (line.startsWith("diff --git ")) {
                currentClass = null;
                currentFile = null;
                currentNewLine = -1;
                currentMethodHint = null;
                currentMethodDescriptorHint = null;
                inHunk = false;
                newFile = false;
                continue;
            }
            if (line.startsWith("new file mode ")) {
                newFile = true;
                continue;
            }
            if (line.startsWith("+++ ")) {
                boolean isNewFile = newFile;
                currentClass = extractClassName(line);
                currentFile = currentClass == null ? null : files.computeIfAbsent(currentClass,
                        key -> new MutableChangedFile(isNewFile).toRecord(key));
                if (currentFile != null && isNewFile) {
                    currentFile = new ChangedFile(currentClass, currentFile.changedLines(),
                            currentFile.deletedLines(), true);
                    files.put(currentClass, currentFile);
                }
                currentNewLine = -1;
                currentMethodHint = null;
                currentMethodDescriptorHint = null;
                inHunk = false;
                newFile = false;
                continue;
            }

            Matcher hunkMatcher = HUNK_HEADER_PATTERN.matcher(line);
            if (hunkMatcher.matches() && currentFile != null) {
                currentNewLine = Integer.parseInt(hunkMatcher.group(1));
                currentMethodHint = extractMethodHint(hunkMatcher.group(3));
                currentMethodDescriptorHint = extractMethodDescriptor(hunkMatcher.group(3));
                inHunk = true;
                continue;
            }

            if (!inHunk || currentFile == null) continue;

            if (line.startsWith("+") && !line.startsWith("+++")) {
                addChangedLine(currentClass, currentFile, files, currentNewLine);
                currentNewLine++;
            } else if (line.startsWith("-") && !line.startsWith("---")) {
                int anchor = Math.max(1, currentNewLine);
                addDeletedLine(currentClass, currentFile, files, anchor,
                        currentMethodHint, currentMethodDescriptorHint);
            } else if (line.startsWith(" ")) {
                currentNewLine++;
            }
        }
        return new DiffResult(files);
    }

    private static String extractClassName(String plusLine) {
        Matcher matcher = DIFF_FILE_PATTERN.matcher(plusLine);
        if (matcher.matches()) return matcher.group(1).replace('/', '.');
        matcher = FALLBACK_JAVA_PATTERN.matcher(plusLine);
        return matcher.matches() ? matcher.group(1).replace('/', '.') : null;
    }

    private static String extractMethodHint(String hunkContext) {
        if (hunkContext == null || hunkContext.isBlank()) return null;
        Matcher matcher = METHOD_HINT_PATTERN.matcher(hunkContext);
        String hint = null;
        while (matcher.find()) {
            hint = matcher.group(1);
        }
        return hint;
    }

    private static void addChangedLine(String className,
                                       ChangedFile current,
                                       Map<String, ChangedFile> files,
                                       int line) {
        MutableChangedFile mutable = mutableOf(className, current, files);
        mutable.changedLines.add(line);
        files.put(className, mutable.toRecord(className));
    }

    private static String extractMethodDescriptor(String hunkContext) {
        if (hunkContext == null || hunkContext.isBlank()) return null;
        Matcher matcher = METHOD_DECLARATION_PATTERN.matcher(hunkContext);
        if (!matcher.find()) return null;
        StringBuilder descriptor = new StringBuilder("(");
        for (String parameter : splitParameters(matcher.group(3))) {
            descriptor.append(typeDescriptor(parameter));
        }
        return descriptor.append(')').append(typeDescriptor(lastReturnType(matcher.group(1)))).toString();
    }

    private static List<String> splitParameters(String parameters) {
        if (parameters == null || parameters.isBlank()) return List.of();
        List<String> result = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < parameters.length(); i++) {
            char c = parameters.charAt(i);
            if (c == '<' || c == '(') depth++;
            else if (c == '>' || c == ')') depth--;
            else if (c == ',' && depth == 0) {
                result.add(parameters.substring(start, i));
                start = i + 1;
            }
        }
        result.add(parameters.substring(start));
        return result.stream().map(String::trim).filter(value -> !value.isEmpty()).toList();
    }

    private static String lastReturnType(String declarationPrefix) {
        String cleaned = declarationPrefix.replaceAll("@[\\w.]+", "").trim();
        String[] tokens = cleaned.split("\\s+");
        for (int i = tokens.length - 1; i >= 0; i--) {
            if (!isModifier(tokens[i])) return tokens[i];
        }
        return "void";
    }

    private static boolean isModifier(String token) {
        return switch (token) {
            case "public", "protected", "private", "static", "final", "abstract",
                    "synchronized", "native", "strictfp", "default" -> true;
            default -> false;
        };
    }

    private static String javaLangBinaryName(String type) {
        if (type.contains(".") || type.contains("/")) return type.replace('.', '/');
        if (type.endsWith("[]")) return "java/lang/" + type;
        return switch (type) {
            case "String", "Object", "Integer", "Long", "Double", "Float",
                    "Boolean", "Byte", "Short", "Character", "Number", "CharSequence",
                    "Throwable", "Exception", "RuntimeException" -> "java/lang/" + type;
            default -> type;
        };
    }

    private static String typeDescriptor(String typeText) {
        String type = typeText.replaceAll("@[\\w.]+", "")
                .replaceAll("\\bfinal\\b", "")
                .trim();
        while (type.contains("<")) {
            int open = type.indexOf('<');
            int close = type.lastIndexOf('>');
            if (close < open) break;
            type = (type.substring(0, open) + type.substring(close + 1)).trim();
        }
        if (type.endsWith("...")) {
            type = type.substring(0, type.length() - 3) + "[]";
        }
        type = type.split("\\s+")[0];
        int dimensions = 0;
        while (type.endsWith("[]")) {
            dimensions++;
            type = type.substring(0, type.length() - 2).trim();
        }
        String base = switch (type) {
            case "byte" -> "B";
            case "char" -> "C";
            case "double" -> "D";
            case "float" -> "F";
            case "int" -> "I";
            case "long" -> "J";
            case "short" -> "S";
            case "boolean" -> "Z";
            case "void" -> "V";
            default -> "L" + javaLangBinaryName(type) + ";";
        };
        return "[".repeat(dimensions) + base;
    }

    private static void addDeletedLine(String className,
                                       ChangedFile current,
                                       Map<String, ChangedFile> files,
                                       int line,
                                       String methodHint,
                                       String methodDescriptorHint) {
        MutableChangedFile mutable = mutableOf(className, current, files);
        mutable.deletedLines.add(new DeletedLine(line, methodHint, methodDescriptorHint));
        files.put(className, mutable.toRecord(className));
    }

    private static MutableChangedFile mutableOf(String className,
                                                ChangedFile current,
                                                Map<String, ChangedFile> files) {
        ChangedFile base = files.getOrDefault(className, current);
        return new MutableChangedFile(base);
    }

    private static final class MutableChangedFile {
        private final Set<Integer> changedLines;
        private final List<DeletedLine> deletedLines;
        private final boolean newFile;

        private MutableChangedFile(boolean newFile) {
            this.changedLines = new LinkedHashSet<>();
            this.deletedLines = new ArrayList<>();
            this.newFile = newFile;
        }

        private MutableChangedFile(ChangedFile file) {
            this.changedLines = new LinkedHashSet<>(file.changedLines());
            this.deletedLines = new ArrayList<>(file.deletedLines());
            this.newFile = file.newFile();
        }

        private ChangedFile toRecord(String className) {
            return new ChangedFile(className, changedLines, deletedLines, newFile);
        }
    }
}
