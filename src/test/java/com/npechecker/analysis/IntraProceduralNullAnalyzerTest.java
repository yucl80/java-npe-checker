package com.npechecker.analysis;

import com.npechecker.callgraph.BytecodeCallEdgeExtractor;
import com.npechecker.callgraph.CallGraphBuilder;
import com.npechecker.model.MethodSignature.MethodContext;
import com.npechecker.model.NullState;
import org.apache.bcel.generic.CodeExceptionGen;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InvokeInstruction;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IntraProceduralNullAnalyzerTest {

    @Test
    void refinesValueComparedEqualToNull() throws Exception {
        assertReceiverState("nullAfterEqual", NullState.CheckedNull.class);
    }

    @Test
    void refinesValueComparedNotEqualToNull() throws Exception {
        assertReceiverState("nonNullAfterNotEqual", NullState.CheckedNonNull.class);
    }

    @Test
    void refinesAliasesAfterNullGuard() throws Exception {
        assertNoRiskForMethod("dereferenceAliasAfterNullGuard");
    }

    @Test
    void refinesNullnessThroughObjectsNullPredicates() throws Exception {
        assertNoRiskForMethod("dereferenceAfterObjectsIsNullGuard");
        assertNoRiskForMethod("dereferenceAfterObjectsNonNullGuard");
    }

    @Test
    void preservesHeapFactsAcrossKnownNonMutatingNullChecks() throws Exception {
        assertNoRiskForMethod("dereferenceKnownArrayAfterNullCheck");
    }

    @Test
    void refinesValueOnInstanceOfTrueBranch() throws Exception {
        assertNoRiskForMethod("dereferenceAfterInstanceOfGuard");
    }

    @Test
    void prunesTrueInstanceOfBranchForKnownNullValue() throws Exception {
        assertNoRiskForMethod("unreachableDereferenceAfterNullInstanceOf");
    }

    @Test
    void refinesValueComparedEqualToKnownNonNullValue() throws Exception {
        MethodContext context = methodContext("dereferenceComparedEqualToKnownNonNull");
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer();
        InstructionHandle lengthCall = java.util.Arrays.stream(context.getInstructionList().getInstructionHandles())
                .filter(handle -> handle.getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(context.getCpg()).equals("length"))
                .findFirst()
                .orElseThrow();

        assertInstanceOf(NullState.CheckedNonNull.class,
                analyzer.analyze(context).get(lengthCall).peek(0).state());
    }

    @Test
    void rejectsInconsistentOperandStackHeightsAtMerge() {
        IntraProceduralNullAnalyzer.FrameState empty =
                new IntraProceduralNullAnalyzer.FrameState(new ArrayList<>(), new HashMap<>());
        IntraProceduralNullAnalyzer.FrameState nonEmpty =
                new IntraProceduralNullAnalyzer.FrameState(
                        new ArrayList<>(java.util.List.of(
                                IntraProceduralNullAnalyzer.StackSlot.of(NullState.UNKNOWN))),
                        new HashMap<>());

        assertThrows(IllegalStateException.class, () -> empty.mergeFrom(nonEmpty));
    }

    @Test
    void doesNotReportUnknownArrayElementAsPotentialRisk() throws Exception {
        MethodContext context = methodContext("arrayElementCall");
        Set<InstructionHandle> handles = new java.util.LinkedHashSet<>(
                java.util.Arrays.asList(context.getInstructionList().getInstructionHandles()));

        assertFalse(new IntraProceduralNullAnalyzer()
                .findDereferenceRisks(context, handles)
                .stream()
                .anyMatch(candidate -> candidate.handle().getInstruction() instanceof InvokeInstruction
                        && candidate.targetState() instanceof NullState.Unknown));
    }

    @Test
    void tracksArrayElementNullnessForKnownIndex() throws Exception {
        assertInvokeReceiverState("arrayElementAfterNonNullStore", "toString", NullState.DefiniteNonNull.class);
        assertInvokeReceiverState("arrayElementAfterNullStore", "toString", NullState.DefiniteNull.class);
    }

    @Test
    void mergesEquivalentValueNumbersAndPropagatesFacts() {
        IntraProceduralNullAnalyzer.FrameState frame =
                new IntraProceduralNullAnalyzer.FrameState(new ArrayList<>(), new HashMap<>());
        frame.valueFacts.put("a", NullState.DEFINITE_NULL);

        String canonical = frame.unionValueNumbers("a", "b");

        assertEquals(canonical, frame.canonicalValueId("a"));
        assertEquals(canonical, frame.canonicalValueId("b"));
        assertInstanceOf(NullState.DefiniteNull.class, frame.valueFacts.get(canonical));
    }

    @Test
    void reusesFieldValueNumberForSameExpression() {
        IntraProceduralNullAnalyzer.FrameState frame =
                new IntraProceduralNullAnalyzer.FrameState(new ArrayList<>(), new HashMap<>());

        String first = frame.valueNumber("field|v1|Holder|value", "field:v1.Holder.value");
        String second = frame.valueNumber("field|v1|Holder|value", "field:alias.Holder.value");

        assertEquals(first, second);
        assertEquals(first, frame.canonicalValueId("field:v1.Holder.value"));
    }

    @Test
    void recognizesMonitorEnterAsDereferenceAndUsesItAsKaBoom() throws Exception {
        MethodContext context = methodContext("monitorExit");
        Set<InstructionHandle> handles = new java.util.LinkedHashSet<>(
                java.util.Arrays.asList(context.getInstructionList().getInstructionHandles()));

        List<IntraProceduralNullAnalyzer.DerefCandidate> candidates = new IntraProceduralNullAnalyzer()
                .findDereferenceRisks(context, handles);
        assertTrue(candidates.stream().anyMatch(candidate -> {
            org.apache.bcel.generic.Instruction instruction = candidate.handle().getInstruction();
            return instruction instanceof org.apache.bcel.generic.MONITORENTER
                    || instruction instanceof org.apache.bcel.generic.MONITOREXIT;
        }));
    }

    @Test
    void analyzesDereferencesReachableOnlyThroughExceptionHandlers() throws Exception {
        MethodContext context = methodContext("exceptionHandlerCall");
        Set<InstructionHandle> handles = new java.util.LinkedHashSet<>(
                java.util.Arrays.asList(context.getInstructionList().getInstructionHandles()));

        assertTrue(new IntraProceduralNullAnalyzer()
                .findDereferenceRisks(context, handles)
                .stream()
                .anyMatch(candidate -> candidate.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(context.getCpg()).equals("length")));
    }

    @Test
    void doesNotPropagateKnownFieldExceptionsToUnrelatedCatchTypes() throws Exception {
        MethodContext context = methodContext("unrelatedExceptionHandler");
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer();
        CodeExceptionGen handler = context.getMethodGen().getExceptionHandlers()[0];

        assertFalse(analyzer.analyze(context).containsKey(handler.getHandlerPC()));
    }

    @Test
    void propagatesDeclaredCheckedExceptionsFromKnownCallTargets() throws Exception {
        MethodContext context = methodContext("declaredExceptionHandler");
        Path testClasses = Path.of(AnalyzerNullComparisonFixture.class
                .getProtectionDomain().getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer(callGraph);
        CodeExceptionGen handler = context.getMethodGen().getExceptionHandlers()[0];

        assertTrue(analyzer.analyze(context).containsKey(handler.getHandlerPC()));
    }

    @Test
    void resolvesScannedExceptionTypeHierarchyWithoutLoadingProjectClasses() throws Exception {
        Path testClasses = Path.of(AnalyzerNullComparisonFixture.class
                .getProtectionDomain().getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        String base = AnalyzerNullComparisonFixture.BaseException.class.getName();
        String child = AnalyzerNullComparisonFixture.ChildException.class.getName();
        String sibling = AnalyzerNullComparisonFixture.SiblingException.class.getName();

        assertTrue(callGraph.exceptionTypesMayMatch(base, child).orElseThrow());
        assertFalse(callGraph.exceptionTypesMayMatch(sibling, child).orElseThrow());
    }

    @Test
    void extractsReferenceArgumentsAfterCategoryTwoArguments() throws Exception {
        MethodContext caller = methodContext("callWithLongAndNull");
        InstructionHandle invokeHandle = java.util.Arrays.stream(caller.getInstructionList().getInstructionHandles())
                .filter(handle -> handle.getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(caller.getCpg()).equals("acceptLongAndReference"))
                .findFirst()
                .orElseThrow();

        NullState argumentState = new IntraProceduralNullAnalyzer()
                .getArgumentStateAtCall(caller, invokeHandle, 1);

        assertInstanceOf(NullState.DefiniteNull.class, argumentState);
    }

    private void assertReceiverState(String methodName, Class<?> expectedState) throws Exception {
        MethodContext context = methodContext(methodName);
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer();
        IntraProceduralNullAnalyzer.FrameState invokeFrame = null;

        for (InstructionHandle handle : context.getInstructionList().getInstructionHandles()) {
            if (handle.getInstruction() instanceof InvokeInstruction invoke
                    && invoke.getMethodName(context.getCpg()).equals("length")) {
                invokeFrame = analyzer.analyze(context).get(handle);
                break;
            }
        }

        if (invokeFrame == null) {
            throw new AssertionError("Expected String.length() call in " + methodName);
        }
        assertInstanceOf(expectedState, invokeFrame.peek(0).state());
    }

    private void assertInvokeReceiverState(String methodName,
                                           String calledMethod,
                                           Class<?> expectedState) throws Exception {
        MethodContext context = methodContext(methodName);
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer();
        InstructionHandle invokeHandle = java.util.Arrays.stream(context.getInstructionList().getInstructionHandles())
                .filter(handle -> handle.getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(context.getCpg()).equals(calledMethod))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing " + calledMethod + " call in " + methodName));

        assertInstanceOf(expectedState, analyzer.analyze(context).get(invokeHandle).peek(0).state());
    }

    private void assertNoRiskForMethod(String methodName) throws Exception {
        MethodContext context = methodContext(methodName);
        Set<InstructionHandle> handles = new java.util.LinkedHashSet<>(
                java.util.Arrays.asList(context.getInstructionList().getInstructionHandles()));
        assertTrue(new IntraProceduralNullAnalyzer().findDereferenceRisks(context, handles).isEmpty());
    }

    private MethodContext methodContext(String methodName) throws Exception {
        Path testClasses = Path.of(AnalyzerNullComparisonFixture.class
                .getProtectionDomain().getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);

        return callGraph.getMethodsInClass(AnalyzerNullComparisonFixture.class.getName())
                .stream()
                .filter(method -> method.getSignature().getMethodName().equals(methodName))
                .findFirst()
                .orElseThrow();
    }
}

class AnalyzerNullComparisonFixture {

    static class BaseException extends Exception {}

    static class ChildException extends BaseException {}

    static class SiblingException extends Exception {}

    static int dereferenceAliasAfterNullGuard(String value) {
        String alias = value;
        if (value == null) return 0;
        return alias.length();
    }

    static int dereferenceAfterObjectsIsNullGuard(String value) {
        if (java.util.Objects.isNull(value)) return 0;
        return value.length();
    }

    static int dereferenceAfterObjectsNonNullGuard(String value) {
        if (!java.util.Objects.nonNull(value)) return 0;
        return value.length();
    }

    static int dereferenceAfterInstanceOfGuard(Object value) {
        if (value instanceof String text) return text.length();
        return 0;
    }

    static int unreachableDereferenceAfterNullInstanceOf() {
        String value = null;
        if (value instanceof String) return value.length();
        return 0;
    }

    static int dereferenceKnownArrayAfterNullCheck() {
        String[] values = new String[1];
        values[0] = "present";
        java.util.Objects.isNull(values);
        java.util.Objects.requireNonNull(values);
        return values[0].length();
    }

    static int dereferenceComparedEqualToKnownNonNull(String value, String known) {
        if (known != null && value == known) return value.length();
        return 0;
    }

    static int nullAfterEqual(String value) {
        String nullValue = null;
        if (value == nullValue) {
            return value.length();
        }
        return 0;
    }

    static int nonNullAfterNotEqual(String value) {
        String nullValue = null;
        if (value != nullValue) {
            return value.length();
        }
        return 0;
    }

    static String arrayElementCall(Object[] values, int index) {
        return values[index].toString();
    }

    static String arrayElementAfterNonNullStore() {
        String[] values = new String[1];
        values[0] = "present";
        return values[0].toString();
    }

    static String arrayElementAfterNullStore() {
        String[] values = new String[1];
        values[0] = null;
        return values[0].toString();
    }

    static void monitorExit(Object lock) {
        synchronized (lock) {
        }
    }

    static int exceptionHandlerCall(String value) {
        try {
            Integer.parseInt("not a number");
        } catch (NumberFormatException ignored) {
            return value.length();
        }
        return 0;
    }

    static Object unrelatedExceptionHandler(FieldHolder holder) {
        try {
            return holder.value;
        } catch (IllegalArgumentException ignored) {
            return "fallback";
        }
    }

    static int declaredExceptionHandler(String value) {
        try {
            declaresIOException();
        } catch (IOException ignored) {
            return value.length();
        }
        return 0;
    }

    static void declaresIOException() throws IOException {}

    static class FieldHolder {
        Object value;
    }

    static int acceptLongAndReference(long number, String value) {
        return value.length();
    }

    static int callWithLongAndNull() {
        return acceptLongAndReference(7L, null);
    }
}
