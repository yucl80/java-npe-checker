package com.npechecker.diff;

import com.npechecker.callgraph.ClassRepository;
import com.npechecker.diff.DiffMapper.ChangedMethodDetail;
import com.npechecker.model.MethodSignature.MethodContext;
import org.apache.bcel.classfile.LineNumberTable;
import org.apache.bcel.generic.InstructionHandle;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 将 git diff 信息映射到新版本 class 的变更方法。
 */
public final class ChangedMethodResolver {

    private ChangedMethodResolver() {}

    public static List<ChangedMethodDetail> resolve(ClassRepository callGraph,
                                                    GitDiffParser.DiffResult diff) {
        Map<MethodContext, Set<InstructionHandle>> handles = new LinkedHashMap<>();
        Map<MethodContext, Set<Integer>> lines = new LinkedHashMap<>();
        Map<MethodContext, Boolean> methodLevel = new LinkedHashMap<>();

        for (GitDiffParser.ChangedFile file : diff.files().values()) {
            List<MethodContext> methods = callGraph.getMethodsInClass(file.className());
            if (methods.isEmpty()) continue;

            if (file.newFile()) {
                for (MethodContext method : methods) {
                    addMethod(method, allHandles(method), allLines(method), method.getMethod().getLineNumberTable() == null,
                            handles, lines, methodLevel);
                }
                continue;
            }

            for (MethodContext method : methods) {
                LineNumberTable lnt = method.getMethod().getLineNumberTable();
                if (lnt == null) continue;
                for (InstructionHandle handle : allHandles(method)) {
                    int sourceLine = lnt.getSourceLine(handle.getPosition());
                    if (file.changedLines().contains(sourceLine)) {
                        addMethod(method, Set.of(handle), Set.of(sourceLine), false, handles, lines, methodLevel);
                    }
                }
            }

            for (GitDiffParser.DeletedLine deleted : file.deletedLines()) {
                for (MethodContext candidate : candidatesForDeletedLine(methods, deleted)) {
                    LineNumberTable lnt = candidate.getMethod().getLineNumberTable();
                    if (lnt == null) {
                        addMethod(candidate, allHandles(candidate), Set.of(), true,
                                handles, lines, methodLevel);
                        continue;
                    }
                    if (containsLine(candidate, deleted.line())) {
                        addMethod(candidate, allHandles(candidate), Set.of(deleted.line()), false,
                                handles, lines, methodLevel);
                    }
                }
            }

            boolean anyMapped = methods.stream().anyMatch(handles::containsKey);
            if (!anyMapped && !file.changedLines().isEmpty()) {
                for (MethodContext method : methods) {
                    if (method.getMethod().getLineNumberTable() == null) {
                        addMethod(method, allHandles(method), Set.of(), true,
                                handles, lines, methodLevel);
                    }
                }
            }
        }

        List<ChangedMethodDetail> result = new ArrayList<>();
        for (MethodContext method : handles.keySet()) {
            Set<InstructionHandle> changedHandles = handles.get(method);
            result.add(new ChangedMethodDetail(
                    method,
                    changedHandles,
                    lines.get(method),
                    methodLevel.getOrDefault(method, false),
                    DiffMapper.classify(method, changedHandles)));
        }
        return result;
    }

    private static List<MethodContext> candidatesForDeletedLine(List<MethodContext> methods,
                                                               GitDiffParser.DeletedLine deleted) {
        String hint = deleted.methodHint();
        if (hint == null || hint.isBlank()) return methods;
        String descriptor = deleted.methodDescriptorHint();
        List<MethodContext> named = methods.stream()
                .filter(method -> hint.equals(method.getSignature().getMethodName()))
                .filter(method -> descriptor == null || descriptor.isBlank()
                        || descriptor.equals(method.getSignature().getDescriptor()))
                .toList();
        if (!named.isEmpty()) return named;
        return List.of();
    }

    private static boolean containsLine(MethodContext method, int line) {
        LineNumberTable lnt = method.getMethod().getLineNumberTable();
        if (lnt == null) return false;
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (InstructionHandle handle : allHandles(method)) {
            int sourceLine = lnt.getSourceLine(handle.getPosition());
            if (sourceLine <= 0) continue;
            min = Math.min(min, sourceLine);
            max = Math.max(max, sourceLine);
        }
        return min <= line && line <= max;
    }

    private static Set<InstructionHandle> allHandles(MethodContext method) {
        if (method.getInstructionList() == null) return Set.of();
        return new LinkedHashSet<>(List.of(method.getInstructionList().getInstructionHandles()));
    }

    private static Set<Integer> allLines(MethodContext method) {
        LineNumberTable lnt = method.getMethod().getLineNumberTable();
        Set<Integer> result = new LinkedHashSet<>();
        if (lnt == null) return result;
        for (InstructionHandle handle : allHandles(method)) {
            result.add(lnt.getSourceLine(handle.getPosition()));
        }
        result.remove(0);
        return result;
    }

    private static void addMethod(MethodContext method,
                                  Set<InstructionHandle> newHandles,
                                  Set<Integer> newLines,
                                  boolean newMethodLevel,
                                  Map<MethodContext, Set<InstructionHandle>> handles,
                                  Map<MethodContext, Set<Integer>> lines,
                                  Map<MethodContext, Boolean> methodLevel) {
        handles.computeIfAbsent(method, key -> new LinkedHashSet<>()).addAll(newHandles);
        lines.computeIfAbsent(method, key -> new LinkedHashSet<>()).addAll(newLines);
        methodLevel.merge(method, newMethodLevel, (oldValue, value) -> oldValue && value);
    }
}
