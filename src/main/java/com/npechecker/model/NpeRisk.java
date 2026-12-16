package com.npechecker.model;

import org.apache.bcel.generic.InstructionHandle;

import java.util.List;

/**
 * 识别出的空指针风险及逆向追踪结论。
 */
public record NpeRisk(
        MethodSignature method,
        String sourceFileName,
        InstructionHandle derefHandle,
        int lineNumber,
        String derefInstruction,
        NullState initialState,
        RiskVerdict verdict,
        List<String> traceChain,
        boolean unconditionalDeref,
        int pathComplexity,
        boolean weakEvidence,
        String redundancyKind,
        String contractKind
) {
    public NpeRisk(MethodSignature method,
                   String sourceFileName,
                   InstructionHandle derefHandle,
                   int lineNumber,
                   String derefInstruction,
                   NullState initialState,
                   RiskVerdict verdict,
                   List<String> traceChain) {
        this(method, sourceFileName, derefHandle, lineNumber, derefInstruction,
                initialState, verdict, traceChain, false, 0, false, null, null);
    }

    public NpeRisk(MethodSignature method,
                   InstructionHandle derefHandle,
                   int lineNumber,
                   String derefInstruction,
                   NullState initialState,
                   RiskVerdict verdict,
                   List<String> traceChain) {
        this(method, null, derefHandle, lineNumber, derefInstruction, initialState, verdict, traceChain);
    }

    public NpeRisk(MethodSignature method,
                   InstructionHandle derefHandle,
                   int lineNumber,
                   String derefInstruction,
                   NullState initialState,
                   RiskVerdict verdict,
                   List<String> traceChain,
                   boolean unconditionalDeref,
                   int pathComplexity,
                   boolean weakEvidence) {
        this(method, null, derefHandle, lineNumber, derefInstruction, initialState, verdict, traceChain,
                unconditionalDeref, pathComplexity, weakEvidence, null, null);
    }

    public NpeRisk(MethodSignature method,
                   String sourceFileName,
                   InstructionHandle handle,
                   int lineNumber,
                   String instructionText,
                   RiskVerdict verdict,
                   String redundancyKind) {
        this(method, sourceFileName, handle, lineNumber, instructionText,
                NullState.UNKNOWN, verdict, List.of(), false, 0, false, redundancyKind, null);
    }

    public NpeRisk(MethodSignature method,
                   String sourceFileName,
                   InstructionHandle handle,
                   int lineNumber,
                   String instructionText,
                   RiskVerdict verdict,
                   String redundancyKind,
                   String contractKind) {
        this(method, sourceFileName, handle, lineNumber, instructionText,
                NullState.UNKNOWN, verdict, List.of(), false, 0, false, redundancyKind, contractKind);
    }

    public NpeRisk(MethodSignature method,
                   String sourceFileName,
                   InstructionHandle handle,
                   int lineNumber,
                   String instructionText,
                   RiskVerdict verdict) {
        this(method, sourceFileName, handle, lineNumber, instructionText,
                NullState.UNKNOWN, verdict, List.of(), false, 0, false, null, null);
    }

    public enum RiskVerdict {
        CONFIRMED_NPE,
        POTENTIAL_NPE,
        UNVALIDATED_INPUT,
        REDUNDANT_NULL_CHECK,
        CONTRACT_VIOLATION,
        SAFE
    }
}
