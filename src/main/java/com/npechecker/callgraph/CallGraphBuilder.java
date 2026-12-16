package com.npechecker.callgraph;

import com.npechecker.analysis.NullnessAnnotations;
import com.npechecker.model.MethodSignature;
import com.npechecker.model.MethodSignature.CallSite;
import com.npechecker.model.MethodSignature.MethodContext;
import org.apache.bcel.classfile.AnnotationEntry;
import org.apache.bcel.classfile.ClassParser;
import org.apache.bcel.classfile.Field;
import org.apache.bcel.classfile.JavaClass;
import org.apache.bcel.classfile.Method;
import org.apache.bcel.generic.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 第 1 步：基于 Apache BCEL 构建函数调用链（含反向调用图、CHA 多态解析及字段写入索引）。
 */
public class CallGraphBuilder {

    public record FieldWriteSite(MethodSignature method, InstructionHandle putFieldHandle, int lineNumber) {}
    public record FieldDeclaration(Field field, JavaClass declaringClass, boolean packageNullMarked) {}
    public record MethodDeclaration(Method method,
                                    JavaClass declaringClass,
                                    boolean packageNullMarked,
                                    boolean packageParametersNonNull) {}

    private final Map<MethodSignature, MethodContext> methodContexts = new LinkedHashMap<>();
    private final Map<String, List<MethodContext>> methodsByClass = new HashMap<>();
    private final Map<MethodSignature, List<CallSite>> reverseCallGraph = new HashMap<>();
    private final Map<String, List<FieldWriteSite>> fieldWriteSites = new HashMap<>();
    private final Map<String, List<FieldWriteSite>> staticFieldWriteSites = new HashMap<>();
    private final Map<String, Set<String>> classHierarchy = new HashMap<>();
    private final Map<String, List<String>> parentTypes = new HashMap<>();
    private final Map<String, JavaClass> javaClasses = new HashMap<>();
    private final Map<String, Boolean> packageNullMarkedByClass = new HashMap<>();
    private final Map<String, Boolean> packageParametersNonNullByClass = new HashMap<>();
    private final Map<MethodSignature, MethodDeclaration> methodDeclarations = new HashMap<>();
    private final Set<MethodSignature> declaredMethods = new HashSet<>();
    private final List<JavaClass> parsedClasses = new ArrayList<>();

    public void scanPath(Path classOrJarPath) throws IOException {
        if (Files.isDirectory(classOrJarPath)) {
            try (var stream = Files.walk(classOrJarPath)) {
                List<Path> classFiles = stream
                        .filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".class"))
                        .toList();
                for (Path p : classFiles) {
                    try (InputStream is = Files.newInputStream(p)) {
                        JavaClass jc = new ClassParser(is, p.toString()).parse();
                        parsedClasses.add(jc);
                    }
                }
            }
        } else if (classOrJarPath.toString().endsWith(".jar")) {
            try (JarFile jar = new JarFile(classOrJarPath.toFile())) {
                Enumeration<JarEntry> entries = jar.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    if (!entry.isDirectory() && entry.getName().endsWith(".class")) {
                        try (InputStream is = jar.getInputStream(entry)) {
                            JavaClass jc = new ClassParser(is, entry.getName()).parse();
                            parsedClasses.add(jc);
                        }
                    }
                }
            }
        } else {
            throw new IllegalArgumentException("Unsupported path (expect directory or .jar): " + classOrJarPath);
        }

        Set<String> nullMarkedPackages = parsedClasses.stream()
                .filter(jc -> jc.getClassName().endsWith(".package-info"))
                .filter(this::hasNullMarkedAnnotation)
                .map(JavaClass::getPackageName)
                .collect(java.util.stream.Collectors.toSet());
        Set<String> nullUnmarkedPackages = parsedClasses.stream()
                .filter(jc -> jc.getClassName().endsWith(".package-info"))
                .filter(this::hasNullUnmarkedAnnotation)
                .map(JavaClass::getPackageName)
                .collect(java.util.stream.Collectors.toSet());
        Set<String> parameterNonNullPackages = parsedClasses.stream()
                .filter(jc -> jc.getClassName().endsWith(".package-info"))
                .filter(this::hasParameterNonNullDefault)
                .map(JavaClass::getPackageName)
                .collect(java.util.stream.Collectors.toSet());

        // 第一遍：收集类继承树与所有 MethodContext
        for (JavaClass jc : parsedClasses) {
            registerHierarchy(jc);
            boolean packageNullMarked = nullMarkedPackages.contains(jc.getPackageName())
                    && !nullUnmarkedPackages.contains(jc.getPackageName());
            boolean packageParametersNonNull = parameterNonNullPackages.contains(jc.getPackageName());
            javaClasses.put(jc.getClassName(), jc);
            packageNullMarkedByClass.put(jc.getClassName(), packageNullMarked);
            packageParametersNonNullByClass.put(jc.getClassName(), packageParametersNonNull);
            registerMethods(jc, packageNullMarked, packageParametersNonNull);
        }

        // 第二遍：扫描指令，建立反向调用边与字段写入索引
        for (MethodContext ctx : methodContexts.values()) {
            indexMethodInstructions(ctx);
        }
    }

    private void registerHierarchy(JavaClass jc) {
        String cls = jc.getClassName();
        String superCls = jc.getSuperclassName();
        List<String> parents = new ArrayList<>();
        if (superCls != null && !superCls.isEmpty()) {
            classHierarchy.computeIfAbsent(superCls, k -> new HashSet<>()).add(cls);
            parents.add(superCls);
        }
        for (String iface : jc.getInterfaceNames()) {
            classHierarchy.computeIfAbsent(iface, k -> new HashSet<>()).add(cls);
            parents.add(iface);
        }
        parentTypes.put(cls, List.copyOf(parents));
    }

    private void registerMethods(JavaClass jc,
                                 boolean packageNullMarked,
                                 boolean packageParametersNonNull) {
        String className = jc.getClassName();
        ConstantPoolGen cpg = new ConstantPoolGen(jc.getConstantPool());
        for (Method method : jc.getMethods()) {
            MethodSignature sig = new MethodSignature(className, method.getName(), method.getSignature());
            declaredMethods.add(sig);
            methodDeclarations.put(sig, new MethodDeclaration(
                    method, jc, packageNullMarked, packageParametersNonNull));
            if (method.isAbstract() || method.isNative() || method.getCode() == null) {
                continue;
            }
            MethodGen mg = new MethodGen(method, className, cpg);
            if (mg.getInstructionList() == null) {
                continue;
            }
            MethodContext ctx = new MethodContext(
                    sig, jc, method, mg, cpg, packageNullMarked, packageParametersNonNull);
            methodContexts.put(sig, ctx);
            methodsByClass.computeIfAbsent(className, k -> new ArrayList<>()).add(ctx);
        }
    }

    private boolean hasNullMarkedAnnotation(JavaClass javaClass) {
        for (AnnotationEntry annotation : javaClass.getAnnotationEntries()) {
            if (NullnessAnnotations.isNullMarkedAnnotation(annotation)) return true;
        }
        return false;
    }

    private boolean hasNullUnmarkedAnnotation(JavaClass javaClass) {
        for (AnnotationEntry annotation : javaClass.getAnnotationEntries()) {
            if (NullnessAnnotations.isNullUnmarkedAnnotation(annotation)) return true;
        }
        return false;
    }

    private boolean hasParameterNonNullDefault(JavaClass javaClass) {
        for (AnnotationEntry annotation : javaClass.getAnnotationEntries()) {
            if (NullnessAnnotations.isParameterNonNullDefaultAnnotation(annotation)) return true;
        }
        return false;
    }

    private void indexMethodInstructions(MethodContext ctx) {
        ConstantPoolGen cpg = ctx.getCpg();
        InstructionList il = ctx.getInstructionList();
        for (InstructionHandle ih : il.getInstructionHandles()) {
            Instruction inst = ih.getInstruction();
            int line = ctx.getLineNumber(ih);

            if (inst instanceof InvokeInstruction invoke) {
                String targetClass = invoke.getClassName(cpg);
                String targetMethod = invoke.getMethodName(cpg);
                String targetDesc = invoke.getSignature(cpg);
                MethodSignature directCallee = new MethodSignature(targetClass, targetMethod, targetDesc);
                CallSite site = new CallSite(ctx.getSignature(), ih, line);

                reverseCallGraph.computeIfAbsent(directCallee, k -> new ArrayList<>()).add(site);

                // CHA 展开：若为虚方法或接口方法，同时关联已知子类的实现方法
                if (inst instanceof INVOKEVIRTUAL || inst instanceof INVOKEINTERFACE) {
                    for (MethodContext implementation : getPotentialCallees(directCallee)) {
                        reverseCallGraph.computeIfAbsent(implementation.getSignature(), k -> new ArrayList<>())
                                .add(site);
                    }
                }
            } else if (inst instanceof PUTFIELD putField) {
                String fieldKey = putField.getClassName(cpg) + "." + putField.getFieldName(cpg);
                fieldWriteSites
                        .computeIfAbsent(fieldKey, k -> new ArrayList<>())
                        .add(new FieldWriteSite(ctx.getSignature(), ih, line));
            } else if (inst instanceof PUTSTATIC putStatic) {
                String fieldKey = putStatic.getClassName(cpg) + "." + putStatic.getFieldName(cpg);
                staticFieldWriteSites
                        .computeIfAbsent(fieldKey, k -> new ArrayList<>())
                        .add(new FieldWriteSite(ctx.getSignature(), ih, line));
            }
        }
    }

    private Set<String> collectSubClasses(String baseClass) {
        Set<String> result = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(baseClass);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            Set<String> children = classHierarchy.getOrDefault(cur, Set.of());
            for (String child : children) {
                if (result.add(child)) {
                    queue.add(child);
                }
            }
        }
        return result;
    }

    public MethodContext getMethodContext(MethodSignature sig) {
        return methodContexts.get(sig);
    }

    public List<MethodContext> getMethodsInClass(String className) {
        return methodsByClass.getOrDefault(className, List.of());
    }

    public Optional<FieldDeclaration> getFieldDeclaration(String ownerClass,
                                                           String fieldName,
                                                           String fieldDescriptor) {
        Deque<String> queue = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        queue.add(ownerClass);
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            if (!visited.add(current)) continue;
            JavaClass javaClass = javaClasses.get(current);
            if (javaClass != null) {
                for (Field field : javaClass.getFields()) {
                    if (field.getName().equals(fieldName) && field.getSignature().equals(fieldDescriptor)) {
                        return Optional.of(new FieldDeclaration(field, javaClass,
                                packageNullMarkedByClass.getOrDefault(current, false)));
                    }
                }
            }
            queue.addAll(parentTypes.getOrDefault(current, List.of()));
        }
        return Optional.empty();
    }

    public List<MethodDeclaration> getInheritedMethodDeclarations(MethodSignature signature) {
        MethodDeclaration declaration = methodDeclarations.get(signature);
        if (declaration == null || declaration.method().isStatic() || declaration.method().isPrivate()) {
            return List.of();
        }

        List<MethodDeclaration> result = new ArrayList<>();
        Deque<String> queue = new ArrayDeque<>(parentTypes.getOrDefault(signature.getClassName(), List.of()));
        Set<String> visited = new HashSet<>();
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            if (!visited.add(current)) continue;
            MethodSignature parentSignature = new MethodSignature(
                    current, signature.getMethodName(), signature.getDescriptor());
            MethodDeclaration parent = methodDeclarations.get(parentSignature);
            if (parent != null && !parent.method().isStatic() && !parent.method().isPrivate()) {
                result.add(parent);
            }
            queue.addAll(parentTypes.getOrDefault(current, List.of()));
        }
        return List.copyOf(result);
    }

    public Optional<Boolean> exceptionTypesMayMatch(String catchType, String thrownType) {
        if (!isKnownType(catchType) || !isKnownType(thrownType)) return Optional.empty();
        return Optional.of(isSubtype(thrownType, catchType) || isSubtype(catchType, thrownType));
    }

    private boolean isKnownType(String typeName) {
        return javaClasses.containsKey(typeName)
                || parentTypes.containsKey(typeName)
                || classHierarchy.containsKey(typeName);
    }

    private boolean isSubtype(String subtype, String supertype) {
        if (subtype.equals(supertype)) return true;
        Deque<String> queue = new ArrayDeque<>(parentTypes.getOrDefault(subtype, List.of()));
        Set<String> visited = new HashSet<>();
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            if (!visited.add(current)) continue;
            if (current.equals(supertype)) return true;
            queue.addAll(parentTypes.getOrDefault(current, List.of()));
        }
        return false;
    }

    public List<MethodContext> getPotentialCallees(MethodSignature target) {
        Map<MethodSignature, MethodContext> targets = new LinkedHashMap<>();
        MethodContext directTarget = methodContexts.get(target);
        if (directTarget != null) targets.put(target, directTarget);

        for (String subtype : collectSubClasses(target.getClassName())) {
            MethodContext context = resolveMethod(subtype, target.getMethodName(), target.getDescriptor());
            if (context != null) targets.put(context.getSignature(), context);
        }
        return List.copyOf(targets.values());
    }

    private MethodContext resolveMethod(String className, String methodName, String descriptor) {
        Deque<String> queue = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        queue.add(className);
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            if (!visited.add(current)) continue;
            MethodSignature signature = new MethodSignature(current, methodName, descriptor);
            if (declaredMethods.contains(signature)) {
                return methodContexts.get(signature);
            }
            queue.addAll(parentTypes.getOrDefault(current, List.of()));
        }
        return null;
    }

    public List<CallSite> getCallers(MethodSignature callee) {
        return reverseCallGraph.getOrDefault(callee, List.of());
    }

    public List<FieldWriteSite> getFieldWrites(String ownerClass, String fieldName) {
        return fieldWriteSites.getOrDefault(ownerClass + "." + fieldName, List.of());
    }

    public List<FieldWriteSite> getStaticFieldWrites(String ownerClass, String fieldName) {
        return staticFieldWriteSites.getOrDefault(ownerClass + "." + fieldName, List.of());
    }

    public Map<MethodSignature, MethodContext> getAllMethods() {
        return Collections.unmodifiableMap(methodContexts);
    }
}
