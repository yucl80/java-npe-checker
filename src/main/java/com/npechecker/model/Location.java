package com.npechecker.model;

import java.util.Objects;

/**
 * 统一位置模型。无 LineNumberTable 时退化为方法级位置。
 */
public record Location(
        String file,
        String className,
        String method,
        Integer line,
        int instructionOffset,
        Accuracy accuracy
) {
    public enum Accuracy {
        LINE,
        METHOD
    }

    public Location {
        Objects.requireNonNull(className, "className");
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(accuracy, "accuracy");
        if (accuracy == Accuracy.LINE && line == null) {
            throw new IllegalArgumentException("LINE 精度必须提供行号");
        }
        if (accuracy == Accuracy.METHOD) {
            line = null;
        }
    }

    public static Location method(String file, MethodSignature signature) {
        return new Location(file, signature.getClassName(), signature.toString(), null, -1, Accuracy.METHOD);
    }

    public static Location line(String file, MethodSignature signature, int line, int instructionOffset) {
        return new Location(file, signature.getClassName(), signature.toString(), line,
                instructionOffset, Accuracy.LINE);
    }
}
