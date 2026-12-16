package com.npechecker.diff;

import com.npechecker.callgraph.CallGraphBuilder;
import com.npechecker.model.MethodSignature.MethodContext;
import org.apache.bcel.classfile.LineNumberTable;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InstructionList;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 第 2 步：解析 Git Diff 或显式变更行号，映射到 BCEL 方法及其变更指令集合。
 */
public class DiffMapper {

    private static final Pattern DIFF_FILE_PATTERN = Pattern.compile("^\\+\\+\\+ b/(?:.*/)?src/(?:main|test)/java/(.+)\\.java$");
    private static final Pattern FALLBACK_JAVA_PATTERN = Pattern.compile("^\\+\\+\\+ b/(.+)\\.java$");
    private static final Pattern HUNK_HEADER_PATTERN = Pattern.compile("^@@ -\\d+(?:,\\d+)? \\+(\\d+)(?:,(\\d+))? @@");

    public record ChangedMethodDetail(MethodContext methodContext, Set<InstructionHandle> changedHandles, Set<Integer> changedLines) {}

    /**
     * 解析标准 unified git diff 文件，返回 ClassName (e.g. com.example.Foo) -> 变更行号集合。
     */
    public Map<String, Set<Integer>> parseUnifiedDiff(Path diffFile) throws IOException {
        List<String> lines = Files.readAllLines(diffFile);
        Map<String, Set<Integer>> result = new LinkedHashMap<>();

        String currentClass = null;
        int currentNewLine = -1;
        boolean inHunk = false;

        for (String line : lines) {
            if (line.startsWith("+++ ")) {
                currentClass = null;
                inHunk = false;
                Matcher fileMatcher = DIFF_FILE_PATTERN.matcher(line);
                if (fileMatcher.matches()) {
                    currentClass = fileMatcher.group(1).replace('/', '.');
                    continue;
                }
                Matcher fallbackMatcher = FALLBACK_JAVA_PATTERN.matcher(line);
                if (fallbackMatcher.matches()) {
                    currentClass = fallbackMatcher.group(1).replace('/', '.');
                }
                continue;
            }

            Matcher hunkMatcher = HUNK_HEADER_PATTERN.matcher(line);
            if (hunkMatcher.matches() && currentClass != null) {
                currentNewLine = Integer.parseInt(hunkMatcher.group(1));
                inHunk = true;
                continue;
            }

            if (!inHunk || currentClass == null) continue;

            if (line.startsWith("+") && !line.startsWith("+++")) {
                result.computeIfAbsent(currentClass, k -> new LinkedHashSet<>()).add(currentNewLine);
                currentNewLine++;
            } else if (line.startsWith("-") && !line.startsWith("---")) {
                result.computeIfAbsent(currentClass, k -> new LinkedHashSet<>()).add(Math.max(1, currentNewLine));
            } else if (line.startsWith(" ")) {
                currentNewLine++;
            }
        }
        return result;
    }

    /**
     * 将 (ClassName -> 变更行号) 映射到具体的 BCEL 方法和指令句柄。
     */
    public List<ChangedMethodDetail> mapChangesToMethods(CallGraphBuilder cg, Map<String, Set<Integer>> changedLinesByClass) {
        List<ChangedMethodDetail> details = new ArrayList<>();

        for (var entry : changedLinesByClass.entrySet()) {
            String className = entry.getKey();
            Set<Integer> changedLines = entry.getValue();

            for (MethodContext ctx : cg.getMethodsInClass(className)) {
                LineNumberTable lnt = ctx.getMethod().getLineNumberTable();
                InstructionList il = ctx.getInstructionList();
                if (lnt == null || il == null) continue;

                Set<InstructionHandle> matchedHandles = new LinkedHashSet<>();
                Set<Integer> matchedLines = new LinkedHashSet<>();

                for (InstructionHandle ih : il.getInstructionHandles()) {
                    int srcLine = lnt.getSourceLine(ih.getPosition());
                    if (changedLines.contains(srcLine)) {
                        matchedHandles.add(ih);
                        matchedLines.add(srcLine);
                    }
                }

                if (!matchedHandles.isEmpty()) {
                    details.add(new ChangedMethodDetail(ctx, matchedHandles, matchedLines));
                }
            }
        }
        return details;
    }
}
