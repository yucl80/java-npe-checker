package com.npechecker.analysis;

import org.apache.bcel.classfile.AnnotationEntry;
import org.apache.bcel.classfile.Attribute;
import org.apache.bcel.classfile.ConstantPool;
import org.apache.bcel.classfile.Field;
import org.apache.bcel.classfile.JavaClass;
import org.apache.bcel.classfile.Method;
import org.apache.bcel.classfile.ParameterAnnotationEntry;
import org.apache.bcel.classfile.Unknown;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Set;

public final class NullnessAnnotations {

    private static final Set<String> NON_NULL_ANNOTATIONS = Set.of(
            "android.annotation.NonNull",
            "androidx.annotation.NonNull",
            "edu.umd.cs.findbugs.annotations.NonNull",
            "jakarta.annotation.Nonnull",
            "javax.annotation.Nonnull",
            "org.eclipse.jdt.annotation.NonNull",
            "org.jetbrains.annotations.NotNull",
            "org.jspecify.annotations.NonNull",
            "org.springframework.lang.NonNull",
            "reactor.util.annotation.NonNull"
    );
    private static final Set<String> NULLABLE_ANNOTATIONS = Set.of(
            "android.annotation.Nullable",
            "androidx.annotation.Nullable",
            "edu.umd.cs.findbugs.annotations.CheckForNull",
            "edu.umd.cs.findbugs.annotations.Nullable",
            "jakarta.annotation.Nullable",
            "javax.annotation.CheckForNull",
            "javax.annotation.Nullable",
            "org.eclipse.jdt.annotation.Nullable",
            "org.jetbrains.annotations.Nullable",
            "org.jspecify.annotations.Nullable",
            "org.springframework.lang.Nullable",
            "reactor.util.annotation.Nullable"
    );
    private static final Set<String> NULL_MARKED_ANNOTATIONS = Set.of(
            "org.jspecify.annotations.NullMarked",
            "org.checkerframework.checker.nullness.qual.NullMarked"
    );
    private static final Set<String> NULL_UNMARKED_ANNOTATIONS = Set.of(
            "org.jspecify.annotations.NullUnmarked",
            "org.checkerframework.checker.nullness.qual.NullUnmarked"
    );
    private static final Set<String> PARAMETER_NON_NULL_DEFAULT_ANNOTATIONS = Set.of(
            "jakarta.annotation.ParametersAreNonnullByDefault",
            "javax.annotation.ParametersAreNonnullByDefault",
            "org.springframework.lang.NonNullApi"
    );

    private NullnessAnnotations() {}

    static boolean hasNonNullParameterContract(Method method,
                                               JavaClass declaringClass,
                                               boolean packageNullMarked,
                                               boolean packageParametersNonNull,
                                               int parameterIndex) {
        if (hasNullableParameterContract(method, parameterIndex)) return false;
        if (hasTypeUseAnnotation(method.getAttributes(), 0x16, parameterIndex, NULLABLE_ANNOTATIONS)) {
            return false;
        }
        ParameterAnnotationEntry[] parameters = method.getParameterAnnotationEntries();
        if (parameterIndex >= 0 && parameterIndex < parameters.length) {
            for (AnnotationEntry annotation : parameters[parameterIndex].getAnnotationEntries()) {
                if (isNonNull(annotation)) return true;
            }
        }
        if (hasTypeUseAnnotation(method.getAttributes(), 0x16, parameterIndex, NON_NULL_ANNOTATIONS)) {
            return true;
        }
        return hasNonNullDefault(declaringClass, method, packageNullMarked)
                || packageParametersNonNull
                || hasAnnotation(declaringClass.getAnnotationEntries(), PARAMETER_NON_NULL_DEFAULT_ANNOTATIONS);
    }

    static boolean hasNonNullReturnContract(Method method,
                                            JavaClass declaringClass,
                                            boolean packageNullMarked) {
        if (hasNullableReturnContract(method)) return false;
        if (hasTypeUseAnnotation(method.getAttributes(), 0x14, -1, NULLABLE_ANNOTATIONS)) return false;
        for (AnnotationEntry annotation : method.getAnnotationEntries()) {
            if (isNonNull(annotation)) return true;
        }
        if (hasTypeUseAnnotation(method.getAttributes(), 0x14, -1, NON_NULL_ANNOTATIONS)) return true;
        return hasNonNullDefault(declaringClass, method, packageNullMarked);
    }

    static boolean hasNullableParameterContract(Method method, int parameterIndex) {
        ParameterAnnotationEntry[] parameters = method.getParameterAnnotationEntries();
        if (parameterIndex >= 0 && parameterIndex < parameters.length) {
            for (AnnotationEntry annotation : parameters[parameterIndex].getAnnotationEntries()) {
                if (isNullable(annotation)) return true;
            }
        }
        return hasTypeUseAnnotation(method.getAttributes(), 0x16, parameterIndex, NULLABLE_ANNOTATIONS);
    }

    static boolean hasNullableReturnContract(Method method) {
        for (AnnotationEntry annotation : method.getAnnotationEntries()) {
            if (isNullable(annotation)) return true;
        }
        return hasTypeUseAnnotation(method.getAttributes(), 0x14, -1, NULLABLE_ANNOTATIONS);
    }

    static boolean hasNonNullFieldContract(Field field,
                                           JavaClass declaringClass,
                                           boolean packageNullMarked) {
        if (hasNullableFieldContract(field)) return false;
        for (AnnotationEntry annotation : field.getAnnotationEntries()) {
            if (isNonNull(annotation)) return true;
        }
        if (hasTypeUseAnnotation(field.getAttributes(), 0x13, -1, NULLABLE_ANNOTATIONS)) return false;
        if (hasTypeUseAnnotation(field.getAttributes(), 0x13, -1, NON_NULL_ANNOTATIONS)) return true;
        return hasNonNullDefault(declaringClass, packageNullMarked);
    }

    static boolean hasNullableFieldContract(Field field) {
        for (AnnotationEntry annotation : field.getAnnotationEntries()) {
            if (isNullable(annotation)) return true;
        }
        return hasTypeUseAnnotation(field.getAttributes(), 0x13, -1, NULLABLE_ANNOTATIONS);
    }

    static boolean isNullMarked(JavaClass declaringClass) {
        return hasAnnotation(declaringClass.getAnnotationEntries(), NULL_MARKED_ANNOTATIONS)
                && !isNullUnmarked(declaringClass);
    }

    public static boolean isNullMarkedAnnotation(AnnotationEntry annotation) {
        return NULL_MARKED_ANNOTATIONS.contains(annotationName(annotation));
    }

    public static boolean isNullUnmarkedAnnotation(AnnotationEntry annotation) {
        return NULL_UNMARKED_ANNOTATIONS.contains(annotationName(annotation));
    }

    public static boolean isParameterNonNullDefaultAnnotation(AnnotationEntry annotation) {
        return PARAMETER_NON_NULL_DEFAULT_ANNOTATIONS.contains(annotationName(annotation));
    }

    private static boolean isNullUnmarked(JavaClass declaringClass) {
        return hasAnnotation(declaringClass.getAnnotationEntries(), NULL_UNMARKED_ANNOTATIONS);
    }

    private static boolean hasNonNullDefault(JavaClass declaringClass, boolean packageNullMarked) {
        if (isNullUnmarked(declaringClass)) return false;
        return packageNullMarked || isNullMarked(declaringClass);
    }

    private static boolean hasNonNullDefault(JavaClass declaringClass,
                                             Method method,
                                             boolean packageNullMarked) {
        AnnotationEntry[] methodAnnotations = method.getAnnotationEntries();
        if (hasAnnotation(methodAnnotations, NULL_UNMARKED_ANNOTATIONS)) return false;
        if (hasAnnotation(methodAnnotations, NULL_MARKED_ANNOTATIONS)) return true;
        return hasNonNullDefault(declaringClass, packageNullMarked);
    }

    private static boolean hasAnnotation(AnnotationEntry[] annotations, Set<String> supportedNames) {
        for (AnnotationEntry annotation : annotations) {
            if (supportedNames.contains(annotationName(annotation))) return true;
        }
        return false;
    }

    private static boolean isNonNull(AnnotationEntry annotation) {
        return NON_NULL_ANNOTATIONS.contains(annotationName(annotation));
    }

    private static boolean isNullable(AnnotationEntry annotation) {
        return NULLABLE_ANNOTATIONS.contains(annotationName(annotation));
    }

    private static boolean hasTypeUseAnnotation(Attribute[] attributes,
                                                int targetType,
                                                int parameterIndex,
                                                Set<String> supportedNames) {
        boolean found = false;
        for (Attribute attribute : attributes) {
            if (!(attribute instanceof Unknown unknown)
                    || !("RuntimeVisibleTypeAnnotations".equals(unknown.getName())
                    || "RuntimeInvisibleTypeAnnotations".equals(unknown.getName()))) {
                continue;
            }
            try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(unknown.getBytes()))) {
                int annotationCount = input.readUnsignedShort();
                for (int i = 0; i < annotationCount; i++) {
                    int currentTargetType = input.readUnsignedByte();
                    int currentParameterIndex = readTargetInfo(input, currentTargetType);
                    int pathLength = input.readUnsignedByte();
                    for (int pathIndex = 0; pathIndex < pathLength; pathIndex++) {
                        input.readUnsignedByte();
                        input.readUnsignedByte();
                    }
                    String typeName = annotationName(input.readUnsignedShort(), attribute.getConstantPool());
                    int pairCount = input.readUnsignedShort();
                    for (int pairIndex = 0; pairIndex < pairCount; pairIndex++) {
                        input.readUnsignedShort();
                        skipElementValue(input);
                    }
                    if (currentTargetType == targetType
                            && (targetType != 0x16 || currentParameterIndex == parameterIndex)
                            && pathLength == 0
                            && supportedNames.contains(typeName)) {
                        found = true;
                    }
                }
                if (input.available() != 0) {
                    throw new IOException("Unexpected trailing bytes in " + unknown.getName());
                }
            } catch (IOException exception) {
                throw new IllegalArgumentException("Invalid " + unknown.getName() + " attribute", exception);
            }
        }
        return found;
    }

    private static int readTargetInfo(DataInputStream input, int targetType) throws IOException {
        return switch (targetType) {
            case 0x00, 0x01, 0x16 -> input.readUnsignedByte();
            case 0x10, 0x17, 0x42, 0x43, 0x44, 0x45, 0x46 -> input.readUnsignedShort();
            case 0x11, 0x12 -> {
                input.readUnsignedByte();
                yield input.readUnsignedByte();
            }
            case 0x13, 0x14, 0x15 -> -1;
            case 0x40, 0x41 -> {
                int tableLength = input.readUnsignedShort();
                for (int i = 0; i < tableLength; i++) {
                    input.readUnsignedShort();
                    input.readUnsignedShort();
                    input.readUnsignedShort();
                }
                yield -1;
            }
            case 0x47, 0x48, 0x49, 0x4a, 0x4b -> {
                input.readUnsignedShort();
                yield input.readUnsignedByte();
            }
            default -> throw new IOException("Unknown type annotation target: " + targetType);
        };
    }

    private static void skipElementValue(DataInputStream input) throws IOException {
        char tag = (char) input.readUnsignedByte();
        switch (tag) {
            case 'B', 'C', 'D', 'F', 'I', 'J', 'S', 'Z', 's', 'c' -> input.readUnsignedShort();
            case 'e' -> {
                input.readUnsignedShort();
                input.readUnsignedShort();
            }
            case '@' -> {
                input.readUnsignedShort();
                int pairCount = input.readUnsignedShort();
                for (int i = 0; i < pairCount; i++) {
                    input.readUnsignedShort();
                    skipElementValue(input);
                }
            }
            case '[' -> {
                int valueCount = input.readUnsignedShort();
                for (int i = 0; i < valueCount; i++) {
                    skipElementValue(input);
                }
            }
            default -> throw new IOException("Unknown annotation element tag: " + tag);
        }
    }

    private static String annotationName(int constantPoolIndex, ConstantPool constantPool) {
        String type = constantPool.getConstantUtf8(constantPoolIndex).getBytes();
        if (type.startsWith("L") && type.endsWith(";")) {
            type = type.substring(1, type.length() - 1);
        }
        return type.replace('/', '.');
    }

    private static String annotationName(AnnotationEntry annotation) {
        String type = annotation.getAnnotationType();
        if (type.startsWith("L") && type.endsWith(";")) {
            type = type.substring(1, type.length() - 1);
        }
        return type.replace('/', '.');
    }
}
