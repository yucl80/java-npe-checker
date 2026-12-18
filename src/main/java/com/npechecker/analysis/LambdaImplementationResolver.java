package com.npechecker.analysis;

import com.npechecker.model.MethodSignature;
import com.npechecker.model.MethodSignature.MethodContext;
import org.apache.bcel.classfile.Attribute;
import org.apache.bcel.classfile.BootstrapMethod;
import org.apache.bcel.classfile.BootstrapMethods;
import org.apache.bcel.classfile.Constant;
import org.apache.bcel.classfile.ConstantCP;
import org.apache.bcel.classfile.ConstantInvokeDynamic;
import org.apache.bcel.classfile.ConstantMethodHandle;
import org.apache.bcel.classfile.ConstantNameAndType;
import org.apache.bcel.generic.INVOKEDYNAMIC;

import java.util.Optional;

/** 从 invokedynamic 的 BootstrapMethods 中解析 lambda/method reference 的实现方法。 */
public final class LambdaImplementationResolver {

    private LambdaImplementationResolver() {}

    public static Optional<MethodSignature> resolve(MethodContext context, INVOKEDYNAMIC dynamic) {
        ConstantPoolSource source = constantSource(context, dynamic);
        if (source == null) return Optional.empty();
        for (int argument : source.bootstrapArguments()) {
            Constant constant = source.constant(argument);
            if (!(constant instanceof ConstantMethodHandle handle)) continue;
            Constant target = source.constant(handle.getReferenceIndex());
            if (!(target instanceof ConstantCP methodRef)) continue;
            Constant nameAndType = source.constant(methodRef.getNameAndTypeIndex());
            if (!(nameAndType instanceof ConstantNameAndType nat)) continue;
            return Optional.of(new MethodSignature(
                    methodRef.getClass(source.constantPool()),
                    nat.getName(source.constantPool()),
                    nat.getSignature(source.constantPool())));
        }
        return Optional.empty();
    }

    private static ConstantPoolSource constantSource(MethodContext context, INVOKEDYNAMIC dynamic) {
        if (context.getJavaClass() == null) return null;
        var constantPool = context.getJavaClass().getConstantPool();
        if (constantPool == null) return null;
        int dynamicIndex = dynamic.getIndex();
        Constant constant = constantPool.getConstant(dynamicIndex);
        if (!(constant instanceof ConstantInvokeDynamic invokedynamic)) return null;
        int bootstrapIndex = invokedynamic.getBootstrapMethodAttrIndex();
        for (Attribute attribute : context.getJavaClass().getAttributes()) {
            if (!(attribute instanceof BootstrapMethods bootstrap)) continue;
            BootstrapMethod[] methods = bootstrap.getBootstrapMethods();
            if (bootstrapIndex < 0 || bootstrapIndex >= methods.length) return null;
            return new ConstantPoolSource(constantPool,
                    methods[bootstrapIndex].getBootstrapArguments());
        }
        return null;
    }

    private record ConstantPoolSource(org.apache.bcel.classfile.ConstantPool constantPool,
                                      int[] bootstrapArguments) {
        Constant constant(int index) {
            return constantPool.getConstant(index);
        }
    }
}
