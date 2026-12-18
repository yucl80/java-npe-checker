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
        String contractKind,
        FindingType findingType,
        RootCause rootCause,
        boolean valueUnconditionallyDereferenced,
        List<String> nullSourceEvidence,
        List<String> doomedEvidence,
        List<String> derefEvidence,
        List<WarningProperty> warningProperties,
        int rank,
        RiskEvidence evidence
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
                initialState, verdict, traceChain, false, 0, false, null, null,
                FindingType.EXTENDED, null, false, List.of(), List.of(), List.of(),
                List.of(), 0, RiskEvidence.EMPTY);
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

    public NpeRisk(MethodSignature method,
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
                   String contractKind) {
        this(method, sourceFileName, derefHandle, lineNumber, derefInstruction,
                initialState, verdict, traceChain, unconditionalDeref, pathComplexity, weakEvidence,
                redundancyKind, contractKind, FindingType.EXTENDED, null,
                false, List.of(), List.of(), List.of(), List.of(), 0, RiskEvidence.EMPTY);
    }

    public NpeRisk(MethodSignature method,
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
                   String contractKind,
                   boolean valueUnconditionallyDereferenced,
                   List<String> nullSourceEvidence,
                   List<String> doomedEvidence,
                   List<String> derefEvidence) {
        this(method, sourceFileName, derefHandle, lineNumber, derefInstruction,
                initialState, verdict, traceChain, unconditionalDeref, pathComplexity, weakEvidence,
                redundancyKind, contractKind, FindingType.EXTENDED, null,
                valueUnconditionallyDereferenced, nullSourceEvidence, doomedEvidence, derefEvidence,
                List.of(), 0, RiskEvidence.EMPTY);
    }

    public NpeRisk(MethodSignature method,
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
                   String contractKind,
                   boolean valueUnconditionallyDereferenced,
                   List<String> nullSourceEvidence,
                   List<String> doomedEvidence,
                   List<String> derefEvidence,
                   List<WarningProperty> warningProperties,
                   int rank) {
        this(method, sourceFileName, derefHandle, lineNumber, derefInstruction,
                initialState, verdict, traceChain, unconditionalDeref, pathComplexity, weakEvidence,
                redundancyKind, contractKind, FindingType.EXTENDED, null,
                valueUnconditionallyDereferenced, nullSourceEvidence, doomedEvidence, derefEvidence,
                warningProperties, rank, RiskEvidence.EMPTY);
    }

    public NpeRisk(MethodSignature method,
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
                   String contractKind,
                   FindingType findingType,
                   RootCause rootCause) {
        this(method, sourceFileName, derefHandle, lineNumber, derefInstruction,
                initialState, verdict, traceChain, unconditionalDeref, pathComplexity, weakEvidence,
                redundancyKind, contractKind, findingType, rootCause,
                false, List.of(), List.of(), List.of(), List.of(), 0, RiskEvidence.EMPTY);
    }

    public NpeRisk withRootCause(RootCause rootCause) {
        return new NpeRisk(method, sourceFileName, derefHandle, lineNumber, derefInstruction,
                initialState, verdict, traceChain, unconditionalDeref, pathComplexity, weakEvidence,
                redundancyKind, contractKind, FindingType.DEFINITE_NPE, rootCause,
                valueUnconditionallyDereferenced, nullSourceEvidence, doomedEvidence, derefEvidence,
                warningProperties, rank, evidence);
    }

    public NpeRisk withEvidence(RiskEvidence newEvidence) {
        return new NpeRisk(method, sourceFileName, derefHandle, lineNumber, derefInstruction,
                initialState, verdict, traceChain, unconditionalDeref, pathComplexity, weakEvidence,
                redundancyKind, contractKind, findingType, rootCause,
                valueUnconditionallyDereferenced, nullSourceEvidence, doomedEvidence, derefEvidence,
                warningProperties, rank, newEvidence);
    }

    public NpeRisk {
        nullSourceEvidence = nullSourceEvidence == null ? List.of() : List.copyOf(nullSourceEvidence);
        doomedEvidence = doomedEvidence == null ? List.of() : List.copyOf(doomedEvidence);
        derefEvidence = derefEvidence == null ? List.of() : List.copyOf(derefEvidence);
        warningProperties = warningProperties == null ? List.of() : List.copyOf(warningProperties);
        evidence = evidence == null ? RiskEvidence.EMPTY : evidence;
        if (warningProperties.isEmpty()) {
            warningProperties = WarningProperty.defaults(verdict, weakEvidence, pathComplexity);
        }
        if (rank <= 0) {
            rank = WarningProperty.rank(verdict, weakEvidence, pathComplexity, warningProperties);
        }
    }

    public enum RiskVerdict {
        CONFIRMED_NPE,
        POTENTIAL_NPE,
        UNVALIDATED_INPUT,
        REDUNDANT_NULL_CHECK,
        CONTRACT_VIOLATION,
        SAFE
    }

    public enum FindingType {
        DEFINITE_NPE,
        EXTENDED
    }
}
