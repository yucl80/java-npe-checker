package com.npechecker.model;

import com.npechecker.analysis.IntraProceduralNullAnalyzer.DerefCandidate;
import com.npechecker.analysis.MethodEffectAnalyzer.RootCauseHint;
import com.npechecker.model.MethodSignature.MethodContext;
import org.apache.bcel.generic.InstructionHandle;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 核心 NPE finding 的根因描述及其位置。
 */
public record RootCause(String kind, Location location, String description) {

    private static final Pattern LINE_PATTERN = Pattern.compile("\\(line (\\d+)\\)");

    public static RootCause fromTrace(MethodContext method,
                                      DerefCandidate candidate,
                                      NullState state,
                                      List<String> trace) {
        return fromTrace(method, candidate, state, trace, null);
    }

    public static RootCause fromTrace(MethodContext method,
                                      DerefCandidate candidate,
                                      NullState state,
                                      List<String> trace,
                                      NullState origin,
                                      RootCauseHint hint) {
        if (hint != null) {
            return new RootCause(hint.kind(), hint.location(), hint.description());
        }
        return fromTrace(method, candidate, state, trace, origin);
    }

    public static RootCause fromTrace(MethodContext method,
                                      DerefCandidate candidate,
                                      NullState state,
                                      List<String> trace,
                                      NullState origin) {
        String kind = inferKind(origin, state, trace);
        TraceStep step = findRootStep(trace);

        Location location;
        if (step != null) {
            MethodSignature signature = parseSignature(step.methodToken());
            String sourceFile = sourceFileFromSignature(signature, method);
            location = step.line() > 0
                    ? Location.line(sourceFile, signature, step.line(), -1)
                    : Location.method(sourceFile, signature);
        } else {
            String sourceFile = method.getJavaClass().getSourceFileName();
            int line = candidate.lineNumber();
            location = line > 0
                    ? Location.line(sourceFile, method.getSignature(), line, candidate.handle().getPosition())
                    : Location.method(sourceFile, method.getSignature());
        }

        String description = step == null ? "确定为空的引用在此处被解引用" : step.text();
        return new RootCause(kind, location, description);
    }

    /** 由结构化证据直接构造根因，无需从 trace 文本反推位置和类型。 */
    public static RootCause fromEvidence(MethodContext method,
                                         DerefCandidate candidate,
                                         NullState state,
                                         String kind,
                                         MethodSignature rootMethod,
                                         int rootLine,
                                         String description,
                                         RootCauseHint hint) {
        if (hint != null) {
            return new RootCause(hint.kind(), hint.location(), hint.description());
        }
        String resolvedKind = kind == null ? inferKind(candidate.origin(), state, List.of()) : kind;
        Location location = locationFromEvidence(method, candidate, rootMethod, rootLine);
        String resolvedDescription = description == null ? "确定为空的根因位置" : description;
        return new RootCause(resolvedKind, location, resolvedDescription);
    }

    private static Location locationFromEvidence(MethodContext method,
                                                  DerefCandidate candidate,
                                                  MethodSignature rootMethod,
                                                  int rootLine) {
        if (rootMethod != null) {
            String source = sourceFileFromSignature(rootMethod, method);
            return rootLine > 0
                    ? Location.line(source, rootMethod, rootLine, -1)
                    : Location.method(source, rootMethod);
        }
        if (!candidate.assignedNullHandles().isEmpty()) {
            InstructionHandle handle = candidate.assignedNullHandles().get(0);
            int line = method.getLineNumber(handle);
            return line > 0
                    ? Location.line(method.getJavaClass().getSourceFileName(),
                            method.getSignature(), line, handle.getPosition())
                    : Location.method(method.getJavaClass().getSourceFileName(), method.getSignature());
        }
        int line = candidate.lineNumber();
        return line > 0
                ? Location.line(method.getJavaClass().getSourceFileName(),
                        method.getSignature(), line, candidate.handle().getPosition())
                : Location.method(method.getJavaClass().getSourceFileName(), method.getSignature());
    }

    private static String inferKind(NullState origin, NullState state, List<String> trace) {
        if (origin instanceof NullState.FromCall || origin instanceof NullState.FromLibraryNullable) {
            return "NULL_RETURN_FROM_CALLEE";
        }
        if (origin instanceof NullState.FromParam) {
            return "NULL_ARGUMENT_FROM_CALLER";
        }
        if (origin instanceof NullState.FromField || origin instanceof NullState.FromStaticField) {
            return String.join("\n", trace).contains("未找到可验证的赋值")
                    ? "FIELD_NEVER_INITIALIZED" : "FIELD_SET_TO_NULL";
        }
        String joined = String.join("\n", trace);
        if (joined.contains("返回 null")) return "NULL_RETURN_FROM_CALLEE";
        if (joined.contains("传入实参状态=DEFINITE_NULL")) return "NULL_ARGUMENT_FROM_CALLER";
        if (joined.contains("字段写入点")) return "FIELD_SET_TO_NULL";
        if (joined.contains("未找到可验证的赋值")) return "FIELD_NEVER_INITIALIZED";
        if (state instanceof NullState.DefiniteNull) return "NULL_LITERAL_ASSIGNMENT";
        return "NULL_LITERAL_ASSIGNMENT";
    }

    private static TraceStep findRootStep(List<String> trace) {
        for (int i = trace.size() - 1; i >= 0; i--) {
            String text = trace.get(i);
            String methodToken = findMethodToken(text);
            if (methodToken == null) continue;
            Matcher lineMatcher = LINE_PATTERN.matcher(text);
            int line = lineMatcher.find() ? Integer.parseInt(lineMatcher.group(1)) : -1;
            if (line > 0) return new TraceStep(text, methodToken, line);
        }
        return null;
    }

    private static String findMethodToken(String text) {
        for (String token : text.split("\\s+")) {
            if (token.contains("#")) return token;
        }
        return null;
    }

    private static MethodSignature parseSignature(String token) {
        int hash = token.indexOf('#');
        String className = token.substring(0, hash);
        String rest = token.substring(hash + 1);
        int paren = rest.indexOf('(');
        if (paren < 0) return new MethodSignature(className, rest, "()V");
        String methodName = rest.substring(0, paren);
        String descriptor = rest.substring(paren);
        int descriptorEnd = descriptor.indexOf(')');
        if (descriptorEnd >= 0 && descriptorEnd + 1 < descriptor.length()) {
            descriptor = descriptor.substring(0, descriptorEnd + 1) + descriptor.substring(descriptorEnd + 1).split("\\s+")[0];
        }
        return new MethodSignature(className, methodName, descriptor);
    }

    private static String sourceFileFromSignature(MethodSignature signature, MethodContext fallback) {
        String className = signature.getClassName();
        int packageEnd = className.lastIndexOf('.');
        String topLevel = packageEnd < 0 ? className : className.substring(packageEnd + 1);
        int nested = topLevel.indexOf('$');
        if (nested >= 0) topLevel = topLevel.substring(0, nested);
        String source = topLevel + ".java";
        return source.isBlank() ? fallback.getJavaClass().getSourceFileName() : source;
    }

    private record TraceStep(String text, String methodToken, int line) {}
}
