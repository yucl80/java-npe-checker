package com.npechecker.analysis;

import com.npechecker.callgraph.ClassRepository;
import com.npechecker.model.MethodSignature;
import com.npechecker.model.MethodSignature.MethodContext;
import com.npechecker.model.NullState;
import org.apache.bcel.generic.ReferenceType;
import org.apache.bcel.generic.Type;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** 从现有字节码证据推断候选空值注解；只输出建议，不修改源码。 */
public final class NullnessAnnotationInferrer {

    public record Suggestion(String target,
                             String annotation,
                             double confidence,
                             MethodSignature method,
                             String evidence) {}

    private final ClassRepository callGraph;
    private final IntraProceduralNullAnalyzer intra;

    public NullnessAnnotationInferrer(ClassRepository callGraph, IntraProceduralNullAnalyzer intra) {
        this.callGraph = Objects.requireNonNull(callGraph, "callGraph");
        this.intra = Objects.requireNonNull(intra, "intra");
    }

    public List<Suggestion> infer() {
        List<Suggestion> suggestions = new ArrayList<>();
        for (MethodContext context : callGraph.getAllMethods().values()) {
            MethodSignature signature = context.getSignature();
            Type[] parameters = context.getMethodGen().getArgumentTypes();
            for (int i = 0; i < parameters.length; i++) {
                if (!(parameters[i] instanceof ReferenceType)) continue;
                if (NullnessAnnotations.hasNullableParameterContract(context.getMethod(), i)) continue;
                if (intra.isParameterUnconditionallyDereferenced(context, i)) {
                    suggestions.add(new Suggestion("parameter:" + i, "@NonNull", 0.9,
                            signature, "形参在所有正常路径上被直接解引用"));
                }
            }

            if (!NullnessAnnotations.hasNullableReturnContract(context.getMethod())) {
                NullState returnState = intra.summarizeReturnState(context);
                if (returnState instanceof NullState.DefiniteNull) {
                    suggestions.add(new Suggestion("return", "@Nullable", 0.9,
                            signature, "存在确定返回 null 的路径"));
                } else if (returnState instanceof NullState.MaybeNull) {
                    suggestions.add(new Suggestion("return", "@Nullable", 0.6,
                            signature, "存在可能返回 null 的路径"));
                } else if (returnState instanceof NullState.DefiniteNonNull) {
                    suggestions.add(new Suggestion("return", "@NonNull", 0.5,
                            signature, "所有返回路径均为非空值"));
                }
            }
        }
        suggestions.sort(Comparator.comparingDouble(Suggestion::confidence).reversed()
                .thenComparing(suggestion -> suggestion.method().toString())
                .thenComparing(Suggestion::target));
        return suggestions;
    }

    public void write(Path file, List<Suggestion> suggestions) {
        List<String> lines = new ArrayList<>();
        lines.add("target\tannotation\tconfidence\tmethod\tevidence");
        for (Suggestion suggestion : suggestions) {
            MethodSignature method = suggestion.method();
            lines.add(suggestion.target() + "\t" + suggestion.annotation() + "\t"
                    + String.format("%.2f", suggestion.confidence()) + "\t"
                    + method.getClassName() + "#" + method.getMethodName()
                    + method.getDescriptor() + "\t" + suggestion.evidence());
        }
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.write(file, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalArgumentException("无法写入注解建议文件: " + file, e);
        }
    }
}
