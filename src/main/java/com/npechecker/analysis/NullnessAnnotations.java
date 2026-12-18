package com.npechecker.analysis;

import org.apache.bcel.classfile.AnnotationEntry;
import org.apache.bcel.classfile.ArrayElementValue;
import org.apache.bcel.classfile.Attribute;
import org.apache.bcel.classfile.ConstantPool;
import org.apache.bcel.classfile.ElementValue;
import org.apache.bcel.classfile.ElementValuePair;
import org.apache.bcel.classfile.Field;
import org.apache.bcel.classfile.JavaClass;
import org.apache.bcel.classfile.Method;
import org.apache.bcel.classfile.ParameterAnnotationEntry;
import org.apache.bcel.classfile.Unknown;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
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
    private static final Set<String> CHECK_FOR_NULL_ANNOTATIONS = Set.of(
            "edu.umd.cs.findbugs.annotations.CheckForNull",
            "javax.annotation.CheckForNull",
            "jakarta.annotation.CheckForNull",
            "org.eclipse.jdt.annotation.Nullable"
    );
    private static final Set<String> UNKNOWN_NULLNESS_ANNOTATIONS = Set.of(
            "edu.umd.cs.findbugs.annotations.UnknownNullness",
            "org.jspecify.annotations.NullUnmarked",
            "edu.umd.cs.findbugs.annotations.NullableNoWarning"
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
    private static final Set<String> REQUIRES_NON_NULL_ANNOTATIONS = Set.of(
            "org.checkerframework.checker.nullness.qual.RequiresNonNull",
            "edu.umd.cs.findbugs.annotations.RequiresNonNull"
    );
    private static final Set<String> ENSURES_NON_NULL_ANNOTATIONS = Set.of(
            "org.checkerframework.checker.nullness.qual.EnsuresNonNull"
    );
    private static final Set<String> ENSURES_NON_NULL_IF_ANNOTATIONS = Set.of(
            "org.checkerframework.checker.nullness.qual.EnsuresNonNullIf"
    );
    private static final Set<String> MONOTONIC_NON_NULL_ANNOTATIONS = Set.of(
            "org.checkerframework.checker.nullness.qual.MonotonicNonNull",
            "org.jspecify.annotations.MonotonicNonNull"
    );
    private static final Set<String> DEPENDENCY_INJECTION_ANNOTATIONS = Set.of(
            "org.springframework.beans.factory.annotation.Autowired",
            "javax.inject.Inject",
            "jakarta.inject.Inject",
            "javax.annotation.Resource",
            "jakarta.annotation.Resource"
    );

    /** 条件非空后置契约：表达式在 result 返回值时保证非空。 */
    public record EnsuresNonNullIf(String expression, boolean result) {}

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

    /** 显式 @UnknownNullness 的方法返回值：不进入核心结论，只作为未验证输入。 */
    public static boolean hasUnknownNullnessReturnContract(Method method) {
        return hasAnnotation(method.getAnnotationEntries(), UNKNOWN_NULLNESS_ANNOTATIONS)
                || hasTypeUseAnnotation(method.getAttributes(), 0x14, -1, UNKNOWN_NULLNESS_ANNOTATIONS);
    }

    public static boolean hasUnknownNullnessParameterContract(Method method, int parameterIndex) {
        ParameterAnnotationEntry[] parameters = method.getParameterAnnotationEntries();
        if (parameterIndex >= 0 && parameterIndex < parameters.length
                && hasAnnotation(parameters[parameterIndex].getAnnotationEntries(),
                        UNKNOWN_NULLNESS_ANNOTATIONS)) {
            return true;
        }
        return hasTypeUseAnnotation(method.getAttributes(), 0x16, parameterIndex,
                UNKNOWN_NULLNESS_ANNOTATIONS);
    }

    public static boolean hasMonotonicNonNullFieldContract(Field field) {
        return hasAnnotation(field.getAnnotationEntries(), MONOTONIC_NON_NULL_ANNOTATIONS)
                || hasTypeUseAnnotation(field.getAttributes(), 0x13, -1,
                        MONOTONIC_NON_NULL_ANNOTATIONS);
    }

    public static boolean hasDependencyInjectionFieldContract(Field field) {
        return hasAnnotation(field.getAnnotationEntries(), DEPENDENCY_INJECTION_ANNOTATIONS);
    }

    public static boolean hasUnknownNullnessFieldContract(Field field) {
        return hasAnnotation(field.getAnnotationEntries(), UNKNOWN_NULLNESS_ANNOTATIONS)
                || hasTypeUseAnnotation(field.getAttributes(), 0x13, -1, UNKNOWN_NULLNESS_ANNOTATIONS);
    }

    /** @CheckForNull 是 SpotBugs 可报告的返回值/字段约束，强度高于通用 @Nullable。 */
    public static boolean hasCheckForNullReturnContract(Method method) {
        return hasAnnotation(method.getAnnotationEntries(), CHECK_FOR_NULL_ANNOTATIONS)
                || hasTypeUseAnnotation(method.getAttributes(), 0x14, -1, CHECK_FOR_NULL_ANNOTATIONS);
    }

    public static boolean isCheckForNullAnnotation(AnnotationEntry annotation) {
        return CHECK_FOR_NULL_ANNOTATIONS.contains(annotationName(annotation));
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

    public static List<String> requiresNonNullFields(Method method) {
        return annotationStringValues(method, REQUIRES_NON_NULL_ANNOTATIONS);
    }

    public static List<String> ensuresNonNullFields(Method method) {
        return annotationStringValues(method, ENSURES_NON_NULL_ANNOTATIONS);
    }

    public static List<EnsuresNonNullIf> ensuresNonNullIf(Method method) {
        List<EnsuresNonNullIf> result = new ArrayList<>();
        for (AnnotationEntry annotation : method.getAnnotationEntries()) {
            if (!ENSURES_NON_NULL_IF_ANNOTATIONS.contains(annotationName(annotation))) continue;
            String expression = null;
            boolean outcome = true;
            for (ElementValuePair pair : annotation.getElementValuePairs()) {
                String name = pair.getNameString();
                String value = pair.getValue().stringifyValue();
                if ("expression".equals(name) || "value".equals(name)) {
                    expression = stripQuotes(value);
                } else if ("result".equals(name)) {
                    outcome = Boolean.parseBoolean(value);
                }
            }
            if (expression != null && !expression.isBlank()) {
                result.add(new EnsuresNonNullIf(expression, outcome));
            }
        }
        return result;
    }

    private static List<String> annotationStringValues(Method method, Set<String> supportedNames) {
        List<String> values = new ArrayList<>();
        for (AnnotationEntry annotation : method.getAnnotationEntries()) {
            if (!supportedNames.contains(annotationName(annotation))) continue;
            for (ElementValuePair pair : annotation.getElementValuePairs()) {
                for (String value : stringValues(pair.getValue())) {
                    String stripped = stripQuotes(value);
                    if (!stripped.isBlank()) values.add(stripped);
                }
            }
        }
        return values;
    }

    private static List<String> stringValues(ElementValue value) {
        List<String> result = new ArrayList<>();
        if (value instanceof ArrayElementValue array) {
            for (ElementValue element : array.getElementValuesArray()) {
                result.add(element.stringifyValue());
            }
        } else {
            result.add(value.stringifyValue());
        }
        return result;
    }

    private static String stripQuotes(String value) {
        if (value == null) return "";
        String trimmed = value.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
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

    /** 只匹配根类型路径。 */
    private static boolean hasTypeUseAnnotation(Attribute[] attributes,
                                                int targetType,
                                                int parameterIndex,
                                                Set<String> supportedNames) {
        return hasTypeUseAnnotation(attributes, targetType, parameterIndex, supportedNames, "");
    }

    /**
     * 匹配指定 type path。typePath 使用 JVMS type_path 的 "kind:arg" 序列，如
     * {@code 3:0} 表示泛型第一个类型实参，{@code 0:} 表示数组组件。
     */
    public static boolean hasTypeUseAnnotation(Attribute[] attributes,
                                                int targetType,
                                                int parameterIndex,
                                                Set<String> supportedNames,
                                                String typePath) {
        boolean found = false;
        String expectedPath = typePath == null ? "" : typePath;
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
                    StringBuilder actualPath = new StringBuilder();
                    for (int pathIndex = 0; pathIndex < pathLength; pathIndex++) {
                        int kind = input.readUnsignedByte();
                        int argument = input.readUnsignedByte();
                        if (pathIndex > 0) actualPath.append(',');
                        actualPath.append(kind).append(':').append(argument);
                    }
                    String typeName = annotationName(input.readUnsignedShort(), attribute.getConstantPool());
                    int pairCount = input.readUnsignedShort();
                    for (int pairIndex = 0; pairIndex < pairCount; pairIndex++) {
                        input.readUnsignedShort();
                        skipElementValue(input);
                    }
                    if (currentTargetType == targetType
                            && (targetType != 0x16 || currentParameterIndex == parameterIndex)
                            && expectedPath.equals(actualPath.toString())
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

    public static boolean hasNullableReturnTypeArgument(Method method, int argumentIndex) {
        return hasTypeUseAnnotation(method.getAttributes(), 0x14, -1,
                NULLABLE_ANNOTATIONS, "3:" + argumentIndex);
    }

    public static boolean hasNullableParameterTypeArgument(Method method,
                                                           int parameterIndex,
                                                           int argumentIndex) {
        return hasTypeUseAnnotation(method.getAttributes(), 0x16, parameterIndex,
                NULLABLE_ANNOTATIONS, "3:" + argumentIndex);
    }

    public static boolean hasNullableFieldTypeArgument(Field field, int argumentIndex) {
        return hasTypeUseAnnotation(field.getAttributes(), 0x13, -1,
                NULLABLE_ANNOTATIONS, "3:" + argumentIndex);
    }

    public static Set<Integer> nullableReturnTypeArgumentIndices(Method method) {
        return nullableTypeArgumentIndices(method.getAttributes(), 0x14, -1);
    }

    public static Set<Integer> nullableParameterTypeArgumentIndices(Method method, int parameterIndex) {
        return nullableTypeArgumentIndices(method.getAttributes(), 0x16, parameterIndex);
    }

    public static Set<Integer> nullableFieldTypeArgumentIndices(Field field) {
        return nullableTypeArgumentIndices(field.getAttributes(), 0x13, -1);
    }

    private static Set<Integer> nullableTypeArgumentIndices(Attribute[] attributes,
                                                             int targetType,
                                                             int parameterIndex) {
        Set<Integer> indices = new java.util.HashSet<>();
        for (int i = 0; i < 16; i++) {
            if (hasTypeUseAnnotation(attributes, targetType, parameterIndex,
                    NULLABLE_ANNOTATIONS, "3:" + i)) {
                indices.add(i);
            }
        }
        return indices;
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
