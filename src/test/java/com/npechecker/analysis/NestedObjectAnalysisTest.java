package com.npechecker.analysis;

import com.npechecker.analysis.IntraProceduralNullAnalyzer.DerefCandidate;
import com.npechecker.callgraph.BytecodeCallEdgeExtractor;
import com.npechecker.callgraph.CallGraphBuilder;
import com.npechecker.model.MethodSignature.MethodContext;
import com.npechecker.model.NpeRisk;
import com.npechecker.model.NpeRisk.RiskVerdict;
import org.apache.bcel.generic.GETFIELD;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InvokeInstruction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NestedObjectAnalysisTest {

    private static CallGraphBuilder callGraph;
    private static IntraProceduralNullAnalyzer analyzer;
    private static InterProceduralBackwardTracer tracer;

    @BeforeAll
    static void setUp() throws Exception {
        Path testClasses = Path.of(NestedObjectAnalysisTest.class
                .getProtectionDomain().getCodeSource().getLocation().toURI());
        callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        analyzer = new IntraProceduralNullAnalyzer(callGraph);
        tracer = new InterProceduralBackwardTracer(callGraph, analyzer, 8);
    }

    @Test
    void nestedFieldsInitializedToNonNullValuesAreSafe() {
        MethodContext method = method("readInitialized");
        List<NpeRisk> risks = traceAllCandidates(method);

        assertFalse(risks.isEmpty(), "expected nested dereferences to be analyzed");
        assertTrue(risks.stream().allMatch(risk -> risk.verdict() == RiskVerdict.SAFE), risks.toString());
    }

    @Test
    void missingNestedFieldInitializationIsReportedAsUnvalidatedRisk() {
        MethodContext method = method("readUninitialized");
        DerefCandidate nestedFieldAccess = candidateForField(method, "leaf");

        NpeRisk risk = tracer.traceRisk(method, nestedFieldAccess);

        assertEquals(RiskVerdict.UNVALIDATED_INPUT, risk.verdict());
        assertTrue(risk.traceChain().stream().anyMatch(step -> step.contains("child")));
    }

    @Test
    void constructorThatLeavesNestedFieldUnsetDoesNotProduceSafeVerdict() {
        MethodContext method = method("readPartiallyInitialized");
        DerefCandidate nestedFieldAccess = candidateForField(method, "value");

        NpeRisk risk = tracer.traceRisk(method, nestedFieldAccess);

        assertEquals(RiskVerdict.UNVALIDATED_INPUT, risk.verdict());
    }

    @Test
    void nullableSetterPreventsFieldFromBeingReportedSafe() {
        MethodContext method = method("readMutableRoot");
        DerefCandidate nestedFieldAccess = candidateForField(method, "leaf");

        NpeRisk risk = tracer.traceRisk(method, nestedFieldAccess);

        assertEquals(RiskVerdict.UNVALIDATED_INPUT, risk.verdict());
    }

    @Test
    void fieldNullCheckRefinesRepeatedNestedFieldRead() {
        MethodContext method = method("readGuardedField");
        InstructionHandle leafRead = fieldAccess(method, "leaf");
        IntraProceduralNullAnalyzer.FrameState frame = analyzer.analyze(method).get(leafRead);

        assertTrue(frame.peek(0).state().isDefinitelyNonNull());
    }

    @Test
    void fieldFactsAreInvalidatedWhenMutatingMethodIsCalled() {
        MethodContext method = method("mutateAfterGuard");
        InstructionHandle leafRead = fieldAccess(method, "leaf");
        IntraProceduralNullAnalyzer.FrameState frame = analyzer.analyze(method).get(leafRead);

        assertTrue(frame.peek(0).state() instanceof com.npechecker.model.NullState.FromField);
    }

    @Test
    void returnedParameterIsMappedBackToCallSiteArgument() {
        MethodContext method = method("dereferenceIdentityResult");
        DerefCandidate candidate = analyzer.findDereferenceRisks(method,
                        new LinkedHashSet<>(Arrays.asList(method.getInstructionList().getInstructionHandles())))
                .stream()
                .filter(risk -> risk.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(method.getCpg()).equals("length"))
                .findFirst()
                .orElseThrow();

        assertEquals(RiskVerdict.CONFIRMED_NPE, tracer.traceRisk(method, candidate).verdict());
    }

    @Test
    void staticFieldInitializationIsAnalyzedSeparately() {
        MethodContext initializedMethod = method("readInitializedStatic");
        NpeRisk initializedRisk = tracer.traceRisk(initializedMethod, methodCallCandidate(initializedMethod, "length"));
        MethodContext nullMethod = method("readNullStatic");
        NpeRisk nullRisk = tracer.traceRisk(nullMethod, methodCallCandidate(nullMethod, "length"));

        assertEquals(RiskVerdict.SAFE, initializedRisk.verdict());
        assertEquals(RiskVerdict.CONFIRMED_NPE, nullRisk.verdict());
        assertEquals("FIELD_SET_TO_NULL", nullRisk.rootCause().kind());
    }

    @Test
    void nullPassedByCallerIsTracedThroughNestedParameter() {
        MethodContext method = method("readNullRoot");
        DerefCandidate firstFieldAccess = candidateForField(method, "child");

        NpeRisk risk = tracer.traceRisk(method, firstFieldAccess);

        assertEquals(RiskVerdict.CONFIRMED_NPE, risk.verdict());
        assertTrue(risk.traceChain().stream().anyMatch(step -> step.contains("DEFINITE_NULL")));
    }

    @Test
    void conditionalNullRootIsReportedAsPotentialRisk() {
        MethodContext method = method("readMaybeNullRoot");
        DerefCandidate firstFieldAccess = candidateForField(method, "child");

        NpeRisk risk = tracer.traceRisk(method, firstFieldAccess);

        assertEquals(RiskVerdict.POTENTIAL_NPE, risk.verdict());
        assertTrue(risk.initialState().toString().contains("MAYBE_NULL"));
    }

    @Test
    void parameterWithoutKnownCallersRemainsUnvalidated() {
        MethodContext method = method("readUnknownRoot");
        DerefCandidate firstFieldAccess = candidateForField(method, "child");

        NpeRisk risk = tracer.traceRisk(method, firstFieldAccess);

        assertEquals(RiskVerdict.UNVALIDATED_INPUT, risk.verdict());
    }

    @Test
    void mixedNullAndNonNullCallersChooseFirstDefiniteNullCaller() {
        MethodContext method = method("readMixedCallerValue");
        DerefCandidate candidate = analyzer.findDereferenceRisks(method,
                        new LinkedHashSet<>(Arrays.asList(method.getInstructionList().getInstructionHandles())))
                .stream()
                .filter(risk -> risk.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(method.getCpg()).equals("length"))
                .findFirst()
                .orElseThrow();

        NpeRisk risk = tracer.traceRisk(method, candidate);
        assertEquals(RiskVerdict.CONFIRMED_NPE, risk.verdict());
        assertEquals("NULL_ARGUMENT_FROM_CALLER", risk.rootCause().kind());
    }

    @Test
    void virtualCallSummaryCombinesAllKnownImplementations() {
        MethodContext method = method("readThroughProvider");
        DerefCandidate candidate = analyzer.findDereferenceRisks(method,
                        new LinkedHashSet<>(Arrays.asList(method.getInstructionList().getInstructionHandles())))
                .stream()
                .filter(risk -> risk.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(method.getCpg()).equals("length"))
                .findFirst()
                .orElseThrow();

        assertEquals(RiskVerdict.POTENTIAL_NPE, tracer.traceRisk(method, candidate).verdict());
    }

    @Test
    void virtualCallWithoutExternalEdgesIsNotExpandedByLocalCha() throws Exception {
        Path testClasses = Path.of(NestedObjectAnalysisTest.class
                .getProtectionDomain().getCodeSource().getLocation().toURI());
        CallGraphBuilder localOnly = new CallGraphBuilder();
        localOnly.scanPath(testClasses);
        IntraProceduralNullAnalyzer localAnalyzer = new IntraProceduralNullAnalyzer(localOnly);
        InterProceduralBackwardTracer localTracer =
                new InterProceduralBackwardTracer(localOnly, localAnalyzer, 8);
        MethodContext method = localOnly.getMethodContext(method("readThroughProvider").getSignature());

        DerefCandidate candidate = localAnalyzer.findDereferenceRisks(method,
                        new LinkedHashSet<>(Arrays.asList(method.getInstructionList().getInstructionHandles())))
                .stream()
                .filter(risk -> risk.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(method.getCpg()).equals("length"))
                .findFirst()
                .orElseThrow();
        NpeRisk risk = localTracer.traceRisk(method, candidate);

        assertEquals(RiskVerdict.UNVALIDATED_INPUT, risk.verdict());
        assertFalse(risk.traceChain().stream().anyMatch(step -> step.contains("CHA 目标")));
    }

    @Test
    void recursiveCallCycleDoesNotProduceSafeVerdict() {
        MethodContext method = method("consumeRecursiveParameter");
        DerefCandidate dereference = analyzer.findDereferenceRisks(method,
                        new LinkedHashSet<>(Arrays.asList(method.getInstructionList().getInstructionHandles())))
                .stream()
                .findFirst()
                .orElseThrow();

        NpeRisk risk = tracer.traceRisk(method, dereference);

        assertEquals(RiskVerdict.UNVALIDATED_INPUT, risk.verdict());
    }

    private static List<NpeRisk> traceAllCandidates(MethodContext method) {
        Set<InstructionHandle> handles = new LinkedHashSet<>(
                Arrays.asList(method.getInstructionList().getInstructionHandles()));
        return analyzer.findDereferenceRisks(method, handles).stream()
                .map(candidate -> tracer.traceRisk(method, candidate))
                .toList();
    }

    private static DerefCandidate candidateForField(MethodContext method, String fieldName) {
        Set<InstructionHandle> handles = new LinkedHashSet<>(
                Arrays.asList(method.getInstructionList().getInstructionHandles()));
        DerefCandidate candidate = analyzer.findDereferenceRisks(method, handles).stream()
                .filter(risk -> risk.handle().getInstruction() instanceof GETFIELD field
                        && field.getFieldName(method.getCpg()).equals(fieldName))
                .findFirst()
                .orElse(null);
        assertNotNull(candidate, "expected a risky GETFIELD for " + fieldName);
        return candidate;
    }

    private static InstructionHandle fieldAccess(MethodContext method, String fieldName) {
        return Arrays.stream(method.getInstructionList().getInstructionHandles())
                .filter(handle -> handle.getInstruction() instanceof GETFIELD field
                        && field.getFieldName(method.getCpg()).equals(fieldName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing GETFIELD: " + fieldName));
    }

    private static DerefCandidate methodCallCandidate(MethodContext method, String methodName) {
        Set<InstructionHandle> handles = new LinkedHashSet<>(
                Arrays.asList(method.getInstructionList().getInstructionHandles()));
        return analyzer.findDereferenceRisks(method, handles).stream()
                .filter(candidate -> candidate.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(method.getCpg()).equals(methodName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing call: " + methodName));
    }

    private static MethodContext method(String name) {
        return callGraph.getMethodsInClass(Fixture.class.getName()).stream()
                .filter(context -> context.getSignature().getMethodName().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing fixture method: " + name));
    }

    static class Fixture {

        static int readInitialized(InitializedRoot root) {
            return root.child.leaf.value.length();
        }

        static int safeEntry() {
            return readInitialized(new InitializedRoot());
        }

        static int readUninitialized(UninitializedRoot root) {
            return root.child.leaf.value.length();
        }

        static int entryWithNonNullUninitializedRoot() {
            return readUninitialized(new UninitializedRoot());
        }

        static int readNullRoot(InitializedRoot root) {
            return root.child.leaf.value.length();
        }

        static int entryWithNullRoot() {
            return readNullRoot(null);
        }

        static int readMaybeNullRoot(boolean choose) {
            InitializedRoot root = choose ? new InitializedRoot() : null;
            return root.child.leaf.value.length();
        }

        static int readUnknownRoot(InitializedRoot root) {
            return root.child.leaf.value.length();
        }

        static int readPartiallyInitialized(PartiallyInitializedRoot root) {
            return root.child.value.length();
        }

        static int readMutableRoot(MutableRoot root) {
            return root.child.leaf.value.length();
        }

        static int readGuardedField(InitializedRoot root) {
            if (root.child == null) return 0;
            return root.child.leaf.value.length();
        }

        static int mutateAfterGuard(MutableRoot root, InitializedChild child) {
            if (root.child == null) return 0;
            root.setChild(child);
            return root.child.leaf.value.length();
        }

        static String identity(String value) {
            return value;
        }

        static int dereferenceIdentityResult() {
            return identity(null).length();
        }

        static int readInitializedStatic() {
            return NestedObjectAnalysisTest.MutableRoot.StaticHolder.value.length();
        }

        static int readNullStatic() {
            return NestedObjectAnalysisTest.MutableRoot.NullStaticHolder.value.length();
        }

        static int recursiveParameter(String value, int depth) {
            if (depth == 0) {
                return consumeRecursiveParameter(value);
            }
            return recursiveParameter(value, depth - 1);
        }

        static int consumeRecursiveParameter(String value) {
            return value.length();
        }

        static int readMixedCallerValue(String value) {
            return value.length();
        }

        static int passNullToMixedCaller() {
            return readMixedCallerValue(null);
        }

        static int passNonNullToMixedCaller() {
            return readMixedCallerValue("known");
        }

        static int readThroughProvider(TextProvider provider) {
            return provider.text().length();
        }

        interface TextProvider {
            String text();
        }

        static class NullTextProvider implements TextProvider {
            @Override
            public String text() {
                return null;
            }
        }

        static class NonNullTextProvider implements TextProvider {
            @Override
            public String text() {
                return "known";
            }
        }
    }

    static class InitializedRoot {
        final InitializedChild child;

        InitializedRoot() {
            child = new InitializedChild();
        }
    }

    static class InitializedChild {
        final InitializedLeaf leaf;

        InitializedChild() {
            leaf = new InitializedLeaf();
        }
    }

    static class InitializedLeaf {
        final String value;

        InitializedLeaf() {
            value = "initialized";
        }
    }

    static class UninitializedRoot {
        UninitializedChild child;
    }

    static class UninitializedChild {
        UninitializedLeaf leaf;
    }

    static class UninitializedLeaf {
        String value;
    }

    static class PartiallyInitializedRoot {
        PartiallyInitializedChild child;

        PartiallyInitializedRoot(boolean initialize) {
            if (initialize) {
                child = new PartiallyInitializedChild();
            }
        }

        PartiallyInitializedRoot() {
            this(false);
        }
    }

    static class PartiallyInitializedChild {
        String value = "optional";
    }

    static class MutableRoot {
        InitializedChild child;

        MutableRoot() {
            child = new InitializedChild();
        }

        void setChild(InitializedChild child) {
            this.child = child;
        }

        static class StaticHolder {
            static String value;

            static {
                value = "initialized";
            }
        }

        static class NullStaticHolder {
            static String value;

            static {
                value = null;
            }
        }
    }
}
