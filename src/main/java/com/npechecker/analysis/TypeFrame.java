package com.npechecker.analysis;

import com.npechecker.model.MethodSignature.MethodContext;
import org.apache.bcel.classfile.LocalVariable;
import org.apache.bcel.classfile.LocalVariableTable;
import org.apache.bcel.generic.ALOAD;
import org.apache.bcel.generic.CHECKCAST;
import org.apache.bcel.generic.ObjectType;
import org.apache.bcel.generic.FieldOrMethod;
import org.apache.bcel.generic.Instruction;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InvokeInstruction;
import org.apache.bcel.generic.Type;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 轻量类型帧：利用 BCEL 的局部变量表与参数类型推断 receiver 的声明类型。
 * 仅用于证据补充与外部调用边一致性校验，不做本地 CHA 展开。
 */
public final class TypeFrame {

    private final Map<Integer, String> localTypes = new HashMap<>();
    private final Map<InstructionHandle, String> receiverTypes = new IdentityHashMap<>();

    private TypeFrame() {}

    public static TypeFrame forMethod(MethodContext ctx) {
        TypeFrame frame = new TypeFrame();
        frame.initialize(ctx);
        frame.inferReceivers(ctx);
        return frame;
    }

    private void initialize(MethodContext ctx) {
        if (!ctx.getMethodGen().isStatic()) {
            localTypes.put(0, ctx.getJavaClass().getClassName());
        }
        Type[] arguments = ctx.getMethodGen().getArgumentTypes();
        int slot = ctx.getMethodGen().isStatic() ? 0 : 1;
        for (Type argument : arguments) {
            localTypes.put(slot, argument.toString());
            slot += argument.getSize();
        }
        LocalVariableTable table = ctx.getMethod().getLocalVariableTable();
        if (table == null) return;
        for (LocalVariable variable : table.getLocalVariableTable()) {
            if (variable == null) continue;
            Type type = Type.getType(variable.getSignature());
            localTypes.put(variable.getIndex(), type.toString());
        }
    }

    private void inferReceivers(MethodContext ctx) {
        if (ctx.getInstructionList() == null) return;
        InstructionHandle[] handles = ctx.getInstructionList().getInstructionHandles();
        for (int i = 0; i < handles.length; i++) {
            InstructionHandle handle = handles[i];
            Instruction inst = handle.getInstruction();
            if (!(inst instanceof FieldOrMethod) && !(inst instanceof InvokeInstruction)) continue;
            String type = nearestLoadedType(handles, i, ctx.getCpg());
            if (type != null) receiverTypes.put(handle, type);
            else if (inst instanceof CHECKCAST cast) {
                receiverTypes.put(handle, cast.getType(ctx.getCpg()).toString());
            }
        }
    }

    private String nearestLoadedType(InstructionHandle[] handles, int index,
                                     org.apache.bcel.generic.ConstantPoolGen cpg) {
        for (int i = index - 1; i >= 0 && index - i <= 12; i--) {
            Instruction inst = handles[i].getInstruction();
            if (inst instanceof ALOAD load) {
                String type = localTypes.get(load.getIndex());
                if (type != null) return type;
            }
            if (inst instanceof CHECKCAST cast && cast.getType(cpg) instanceof ObjectType) {
                return cast.getType(cpg).toString();
            }
        }
        return null;
    }

    public String receiverTypeAt(InstructionHandle handle) {
        return handle == null ? null : receiverTypes.get(handle);
    }

    public List<String> describe(InstructionHandle handle) {
        String type = receiverTypeAt(handle);
        return type == null ? List.of() : List.of("receiverType=" + type);
    }

    public static boolean typeMismatch(String invokedOwner, String calleeOwner) {
        if (invokedOwner == null || calleeOwner == null) return false;
        if (invokedOwner.equals(calleeOwner)) return false;
        return !"java.lang.Object".equals(invokedOwner) && !"java/lang/Object".equals(invokedOwner);
    }
}
