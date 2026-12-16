package com.npechecker.model;

import org.apache.bcel.classfile.JavaClass;
import org.apache.bcel.classfile.LineNumberTable;
import org.apache.bcel.classfile.Method;
import org.apache.bcel.generic.ConstantPoolGen;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InstructionList;
import org.apache.bcel.generic.MethodGen;

import java.util.Objects;

/**
 * 规范化方法签名与上下文封装。
 */
public final class MethodSignature {
    private final String className;
    private final String methodName;
    private final String descriptor;

    public MethodSignature(String className, String methodName, String descriptor) {
        this.className = Objects.requireNonNull(className);
        this.methodName = Objects.requireNonNull(methodName);
        this.descriptor = Objects.requireNonNull(descriptor);
    }

    public String getClassName() { return className; }
    public String getMethodName() { return methodName; }
    public String getDescriptor() { return descriptor; }

    @Override
    public String toString() {
        return className + "#" + methodName + descriptor;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof MethodSignature that)) return false;
        return className.equals(that.className)
                && methodName.equals(that.methodName)
                && descriptor.equals(that.descriptor);
    }

    @Override
    public int hashCode() {
        return Objects.hash(className, methodName, descriptor);
    }

    /**
     * 调用点记录：表示在 caller 中某条指令调用了目标方法。
     */
    public record CallSite(MethodSignature caller, InstructionHandle invokeHandle, int lineNumber) {}

    /**
     * 单个方法的 BCEL 解析上下文，复用同一个 InstructionHandle 对象引用。
     */
    public static final class MethodContext {
        private final MethodSignature signature;
        private final JavaClass javaClass;
        private final Method method;
        private final MethodGen methodGen;
        private final ConstantPoolGen cpg;
        private final boolean packageNullMarked;
        private final boolean packageParametersNonNull;

        public MethodContext(MethodSignature signature,
                             JavaClass javaClass,
                             Method method,
                             MethodGen methodGen,
                             ConstantPoolGen cpg) {
            this(signature, javaClass, method, methodGen, cpg, false);
        }

        public MethodContext(MethodSignature signature,
                             JavaClass javaClass,
                             Method method,
                             MethodGen methodGen,
                             ConstantPoolGen cpg,
                             boolean packageNullMarked) {
            this(signature, javaClass, method, methodGen, cpg, packageNullMarked, false);
        }

        public MethodContext(MethodSignature signature,
                             JavaClass javaClass,
                             Method method,
                             MethodGen methodGen,
                             ConstantPoolGen cpg,
                             boolean packageNullMarked,
                             boolean packageParametersNonNull) {
            this.signature = signature;
            this.javaClass = javaClass;
            this.method = method;
            this.methodGen = methodGen;
            this.cpg = cpg;
            this.packageNullMarked = packageNullMarked;
            this.packageParametersNonNull = packageParametersNonNull;
        }

        public MethodSignature getSignature() { return signature; }
        public JavaClass getJavaClass() { return javaClass; }
        public Method getMethod() { return method; }
        public MethodGen getMethodGen() { return methodGen; }
        public ConstantPoolGen getCpg() { return cpg; }
        public boolean isPackageNullMarked() { return packageNullMarked; }
        public boolean arePackageParametersNonNull() { return packageParametersNonNull; }
        public InstructionList getInstructionList() { return methodGen.getInstructionList(); }

        public int getLineNumber(InstructionHandle ih) {
            LineNumberTable lnt = method.getLineNumberTable();
            return (lnt != null && ih != null) ? lnt.getSourceLine(ih.getPosition()) : -1;
        }
    }
}
