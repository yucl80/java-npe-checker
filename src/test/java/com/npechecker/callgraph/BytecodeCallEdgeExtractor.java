package com.npechecker.callgraph;

import com.npechecker.model.MethodSignature;
import com.npechecker.model.MethodSignature.MethodContext;
import org.apache.bcel.generic.INVOKEINTERFACE;
import org.apache.bcel.generic.INVOKEVIRTUAL;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InvokeInstruction;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 测试辅助工具：从字节码生成外部调用边。
 * 生产流程不使用本工具。
 */
public final class BytecodeCallEdgeExtractor {

    private BytecodeCallEdgeExtractor() {}

    public static CallGraphBuilder builderWithBytecodeCallEdges(Path classOrJarPath) throws IOException {
        CallGraphBuilder callGraph = new CallGraphBuilder();
        callGraph.scanPath(classOrJarPath);
        callGraph.applyCallEdges(extract(callGraph));
        return callGraph;
    }

    public static CallEdgeInput extract(CallGraphBuilder callGraph) {
        Set<CallEdge> edges = new LinkedHashSet<>();
        for (MethodContext caller : callGraph.getAllMethods().values()) {
            if (caller.getInstructionList() == null) continue;
            for (InstructionHandle handle : caller.getInstructionList().getInstructionHandles()) {
                if (!(handle.getInstruction() instanceof InvokeInstruction invoke)) continue;
                MethodSignature directCallee = new MethodSignature(
                        invoke.getClassName(caller.getCpg()),
                        invoke.getMethodName(caller.getCpg()),
                        invoke.getSignature(caller.getCpg()));
                edges.add(toEdge(caller.getSignature(), directCallee));

                boolean virtual = handle.getInstruction() instanceof INVOKEVIRTUAL
                        || handle.getInstruction() instanceof INVOKEINTERFACE;
                if (virtual) {
                    for (MethodContext implementation : callGraph.getPotentialCallees(directCallee)) {
                        edges.add(toEdge(caller.getSignature(), implementation.getSignature()));
                    }
                }
            }
        }
        return new CallEdgeInput(List.copyOf(edges));
    }

    private static CallEdge toEdge(MethodSignature caller, MethodSignature callee) {
        return new CallEdge(
                caller.getClassName(),
                caller.getMethodName(),
                caller.getDescriptor(),
                callee.getClassName(),
                callee.getMethodName(),
                callee.getDescriptor());
    }
}
