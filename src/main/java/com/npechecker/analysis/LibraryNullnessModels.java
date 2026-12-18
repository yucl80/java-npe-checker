package com.npechecker.analysis;

import com.npechecker.model.MethodSignature;
import com.npechecker.model.NullState;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 外部库空值契约模型。只描述返回值与断言式参数契约，不改变调用边来源。 */
public record LibraryNullnessModels(Map<MethodSignature, MethodRule> rules) {

    public enum ReturnNullness { NON_NULL, NULLABLE, MAYBE, UNKNOWN }

    public record MethodRule(MethodSignature signature,
                             ReturnNullness returnNullness,
                             Set<Integer> nonNullParams) {
        public MethodRule {
            Objects.requireNonNull(signature, "signature");
            returnNullness = returnNullness == null ? ReturnNullness.UNKNOWN : returnNullness;
            nonNullParams = nonNullParams == null ? Set.of() : Set.copyOf(nonNullParams);
        }
    }

    public static final LibraryNullnessModels EMPTY =
            new LibraryNullnessModels(Map.of());

    public LibraryNullnessModels {
        Map<MethodSignature, MethodRule> copy = new LinkedHashMap<>();
        rules.forEach((key, value) -> {
            if (key != null && value != null) copy.put(key, value);
        });
        rules = Map.copyOf(copy);
    }

    public LibraryNullnessModels merge(LibraryNullnessModels other) {
        if (other == null || other.rules.isEmpty()) return this;
        Map<MethodSignature, MethodRule> merged = new LinkedHashMap<>(rules);
        merged.putAll(other.rules);
        return new LibraryNullnessModels(merged);
    }

    public MethodRule rule(MethodSignature signature) {
        return signature == null ? null : rules.get(signature);
    }

    public String nullableMethodName(MethodSignature signature) {
        MethodRule rule = rule(signature);
        if (rule == null) return null;
        return rule.returnNullness() == ReturnNullness.NULLABLE
                || rule.returnNullness() == ReturnNullness.MAYBE
                ? signature.toString() : null;
    }

    public boolean isNonNullReturn(MethodSignature signature) {
        MethodRule rule = rule(signature);
        return rule != null && rule.returnNullness() == ReturnNullness.NON_NULL;
    }

    public boolean isAssertionMethod(MethodSignature signature) {
        MethodRule rule = rule(signature);
        return rule != null && !rule.nonNullParams().isEmpty();
    }

    public NullState returnState(MethodSignature signature) {
        MethodRule rule = rule(signature);
        if (rule == null) return null;
        return switch (rule.returnNullness()) {
            case NON_NULL -> NullState.DEFINITE_NON_NULL;
            case NULLABLE -> new NullState.FromLibraryNullable(signature.toString());
            case MAYBE -> new NullState.MaybeNull();
            case UNKNOWN -> null;
        };
    }
}
