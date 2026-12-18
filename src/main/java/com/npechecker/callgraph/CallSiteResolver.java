package com.npechecker.callgraph;

import com.npechecker.model.MethodSignature;
import com.npechecker.model.MethodSignature.CallSite;
import com.npechecker.model.MethodSignature.MethodContext;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InvokeInstruction;

import java.util.ArrayList;
import java.util.List;

/**
 * 外部调用边没有 callSiteLine 时，从 caller 字节码中按 callee 签名定位调用指令。
 * 多次调用的消歧由调用方按字节码顺序处理。
 */
public final class CallSiteResolver {

    public record ResolvedCallSite(CallSite callSite, MethodSignature invokedSignature) {}

    private CallSiteResolver() {}

    public static List<ResolvedCallSite> resolve(ClassRepository callGraph, CallEdge edge) {
        MethodSignature callerSig = edge.caller();
        MethodSignature calleeSig = edge.callee();
        MethodContext caller = callGraph.getMethodContext(callerSig);
        if (caller == null || caller.getInstructionList() == null) {
            return List.of();
        }

        List<ResolvedCallSite> result = new ArrayList<>();
        for (InstructionHandle handle : caller.getInstructionList().getInstructionHandles()) {
            if (!(handle.getInstruction() instanceof InvokeInstruction invoke)) continue;

            String targetClass = invoke.getClassName(caller.getCpg());
            String targetMethod = invoke.getMethodName(caller.getCpg());
            String targetDesc = invoke.getSignature(caller.getCpg());
            if (!matches(calleeSig, targetClass, targetMethod, targetDesc, callGraph)) continue;

            CallSite site = new CallSite(callerSig, handle, caller.getLineNumber(handle));
            MethodSignature invokedSig = new MethodSignature(targetClass, targetMethod, targetDesc);
            result.add(new ResolvedCallSite(site, invokedSig));
        }
        return narrowByCallSite(result, edge);
    }

    private static List<ResolvedCallSite> narrowByCallSite(List<ResolvedCallSite> candidates, CallEdge edge) {
        if (edge.callSiteLine() == null && edge.callSiteOrdinal() == null) return candidates;
        List<ResolvedCallSite> narrowed = new ArrayList<>();
        for (int ordinal = 0; ordinal < candidates.size(); ordinal++) {
            ResolvedCallSite candidate = candidates.get(ordinal);
            boolean lineMatches = edge.callSiteLine() == null
                    || edge.callSiteLine() == candidate.callSite().lineNumber();
            boolean ordinalMatches = edge.callSiteOrdinal() == null
                    || edge.callSiteOrdinal() == ordinal;
            if (lineMatches && ordinalMatches) narrowed.add(candidate);
        }
        return narrowed;
    }

    private static boolean matches(MethodSignature callee,
                                   String targetClass,
                                   String targetMethod,
                                   String targetDesc,
                                   ClassRepository callGraph) {
        if (!callee.getMethodName().equals(targetMethod)
                || !callee.getDescriptor().equals(targetDesc)) {
            return false;
        }
        String calleeClass = callee.getClassName();
        return calleeClass.equals(targetClass) || callGraph.isSubtypeOf(calleeClass, targetClass);
    }
}
