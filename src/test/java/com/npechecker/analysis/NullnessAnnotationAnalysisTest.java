package com.npechecker.analysis;

import com.npechecker.analysis.nullmarked.NullMarkedFixture;
import com.npechecker.analysis.nullmarked.NullUnmarkedFixture;
import com.npechecker.analysis.parammarked.ParameterDefaultFixture;
import com.npechecker.analysis.IntraProceduralNullAnalyzer.DerefCandidate;
import com.npechecker.callgraph.BytecodeCallEdgeExtractor;
import com.npechecker.callgraph.CallGraphBuilder;
import com.npechecker.model.MethodSignature.MethodContext;
import com.npechecker.model.NullState;
import com.npechecker.model.NpeRisk.RiskVerdict;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InvokeInstruction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NullnessAnnotationAnalysisTest {

    private static CallGraphBuilder callGraph;
    private static IntraProceduralNullAnalyzer analyzer;
    private static InterProceduralBackwardTracer tracer;

    @BeforeAll
    static void setUp() throws Exception {
        Path testClasses = Path.of(NullnessAnnotationAnalysisTest.class
                .getProtectionDomain().getCodeSource().getLocation().toURI());
        callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        analyzer = new IntraProceduralNullAnalyzer(callGraph);
        tracer = new InterProceduralBackwardTracer(callGraph, analyzer, 8);
    }

    @Test
    void nonNullParameterAnnotationEstablishesAnEntryFact() {
        MethodContext method = method("dereferenceAnnotatedParameter");
        Set<InstructionHandle> handles = new LinkedHashSet<>(
                Arrays.asList(method.getInstructionList().getInstructionHandles()));

        assertTrue(analyzer.findDereferenceRisks(method, handles).isEmpty());
    }

    @Test
    void nonNullReturnAnnotationActsAsMethodContract() {
        MethodContext method = method("useAnnotatedReturn");
        DerefCandidate candidate = analyzer.findDereferenceRisks(method,
                        new LinkedHashSet<>(Arrays.asList(method.getInstructionList().getInstructionHandles())))
                .stream()
                .filter(risk -> risk.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(method.getCpg()).equals("length"))
                .findFirst()
                .orElseThrow();

        assertEquals(RiskVerdict.SAFE, tracer.traceRisk(method, candidate).verdict());
    }

    private static MethodContext fieldContractMethod(String name) {
        return callGraph.getMethodsInClass(FieldContractFixture.class.getName()).stream()
                .filter(context -> context.getSignature().getMethodName().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing field contract method: " + name));
    }

    @Test
    void nullableParameterContractIsReportedWhenThereAreNoKnownCallers() {
        MethodContext method = method("dereferenceNullableParameter");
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
    void unrelatedAnnotationWithNullableSimpleNameDoesNotCreateNullableContract() {
        MethodContext method = method("dereferenceUnrecognizedNullable");
        DerefCandidate candidate = analyzer.findDereferenceRisks(method,
                        new LinkedHashSet<>(Arrays.asList(method.getInstructionList().getInstructionHandles())))
                .stream()
                .filter(risk -> risk.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(method.getCpg()).equals("length"))
                .findFirst()
                .orElseThrow();

        assertEquals(RiskVerdict.UNVALIDATED_INPUT, tracer.traceRisk(method, candidate).verdict());
    }

    @Test
    void nullMarkedClassDefaultsUnannotatedParametersAndReturnsToNonNull() {
        MethodContext parameterMethod = defaultNullnessMethod("dereferenceDefaultParameter");
        Set<InstructionHandle> parameterHandles = new LinkedHashSet<>(
                Arrays.asList(parameterMethod.getInstructionList().getInstructionHandles()));
        assertTrue(analyzer.findDereferenceRisks(parameterMethod, parameterHandles).isEmpty());

        MethodContext returnMethod = defaultNullnessMethod("useDefaultNonNullReturn");
        DerefCandidate returnCandidate = analyzer.findDereferenceRisks(returnMethod,
                        new LinkedHashSet<>(Arrays.asList(returnMethod.getInstructionList().getInstructionHandles())))
                .stream()
                .filter(risk -> risk.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(returnMethod.getCpg()).equals("length"))
                .findFirst()
                .orElseThrow();
        assertEquals(RiskVerdict.SAFE, tracer.traceRisk(returnMethod, returnCandidate).verdict());
    }

    @Test
    void methodNullnessDefaultsCanMarkOrUnmarkAClassScope() {
        MethodContext markedMethod = defaultNullnessMethod("dereferenceMethodMarkedParameter");
        Set<InstructionHandle> markedHandles = new LinkedHashSet<>(
                Arrays.asList(markedMethod.getInstructionList().getInstructionHandles()));
        assertTrue(analyzer.findDereferenceRisks(markedMethod, markedHandles).isEmpty());

        MethodContext unmarkedMethod = defaultNullnessMethod("dereferenceMethodUnmarkedParameter");
        DerefCandidate candidate = analyzer.findDereferenceRisks(unmarkedMethod,
                        new LinkedHashSet<>(Arrays.asList(unmarkedMethod.getInstructionList().getInstructionHandles())))
                .stream()
                .filter(risk -> risk.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(unmarkedMethod.getCpg()).equals("length"))
                .findFirst()
                .orElseThrow();
        assertEquals(RiskVerdict.UNVALIDATED_INPUT, tracer.traceRisk(unmarkedMethod, candidate).verdict());
    }

    @Test
    void nullMarkedPackageDefaultsUnannotatedParametersToNonNull() {
        MethodContext method = callGraph.getMethodsInClass(NullMarkedFixture.class.getName()).stream()
                .filter(context -> context.getSignature().getMethodName()
                        .equals("dereferenceUnannotatedParameter"))
                .findFirst()
                .orElseThrow();
        Set<InstructionHandle> handles = new LinkedHashSet<>(
                Arrays.asList(method.getInstructionList().getInstructionHandles()));

        assertTrue(analyzer.findDereferenceRisks(method, handles).isEmpty());
    }

    @Test
    void parametersAreNonnullByDefaultPackageAnnotationRefinesParameters() {
        MethodContext method = callGraph.getMethodsInClass(ParameterDefaultFixture.class.getName()).stream()
                .filter(context -> context.getSignature().getMethodName().equals("dereferenceDefaultParameter"))
                .findFirst()
                .orElseThrow();
        Set<InstructionHandle> handles = new LinkedHashSet<>(
                Arrays.asList(method.getInstructionList().getInstructionHandles()));

        assertTrue(analyzer.findDereferenceRisks(method, handles).isEmpty());
    }

    @Test
    void nullUnmarkedTypeOverridesMarkedPackageDefault() {
        MethodContext method = callGraph.getMethodsInClass(NullUnmarkedFixture.class.getName()).stream()
                .filter(context -> context.getSignature().getMethodName().equals("dereferenceUnmarkedParameter"))
                .findFirst()
                .orElseThrow();
        DerefCandidate candidate = analyzer.findDereferenceRisks(method,
                        new LinkedHashSet<>(Arrays.asList(method.getInstructionList().getInstructionHandles())))
                .stream()
                .filter(risk -> risk.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(method.getCpg()).equals("length"))
                .findFirst()
                .orElseThrow();

        assertEquals(RiskVerdict.UNVALIDATED_INPUT, tracer.traceRisk(method, candidate).verdict());
    }

    @Test
    void fieldNullnessContractsRefineFieldReads() {
        MethodContext nonNullFieldMethod = fieldContractMethod("dereferenceNonNullField");
        Set<InstructionHandle> nonNullHandles = new LinkedHashSet<>(
                Arrays.asList(nonNullFieldMethod.getInstructionList().getInstructionHandles()));
        assertTrue(analyzer.findDereferenceRisks(nonNullFieldMethod, nonNullHandles).stream()
                .filter(risk -> risk.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(nonNullFieldMethod.getCpg()).equals("length"))
                .allMatch(risk -> tracer.traceRisk(nonNullFieldMethod, risk).verdict() == RiskVerdict.SAFE));

        MethodContext nullableFieldMethod = fieldContractMethod("dereferenceNullableField");
        DerefCandidate nullableFieldCandidate = analyzer.findDereferenceRisks(nullableFieldMethod,
                        new LinkedHashSet<>(Arrays.asList(nullableFieldMethod.getInstructionList().getInstructionHandles())))
                .stream()
                .filter(risk -> risk.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(nullableFieldMethod.getCpg()).equals("length"))
                .findFirst()
                .orElseThrow();
        assertEquals(RiskVerdict.POTENTIAL_NPE, tracer.traceRisk(nullableFieldMethod, nullableFieldCandidate).verdict());
    }

    @Test
    void inheritedMethodContractsAreAppliedToImplementations() {
        MethodContext implementation = callGraph.getMethodsInClass(
                        InheritedContractFixture.NonNullParameterImplementation.class.getName()).stream()
                .filter(context -> context.getSignature().getMethodName().equals("dereference"))
                .findFirst()
                .orElseThrow();
        Set<InstructionHandle> handles = new LinkedHashSet<>(
                Arrays.asList(implementation.getInstructionList().getInstructionHandles()));
        assertTrue(analyzer.findDereferenceRisks(implementation, handles).stream()
                .noneMatch(risk -> risk.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(implementation.getCpg()).equals("length")));

        MethodContext caller = method("dereferenceInheritedNullableReturn");
        DerefCandidate candidate = analyzer.findDereferenceRisks(caller,
                        new LinkedHashSet<>(Arrays.asList(caller.getInstructionList().getInstructionHandles())))
                .stream()
                .filter(risk -> risk.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(caller.getCpg()).equals("length"))
                .findFirst()
                .orElseThrow();
        assertEquals(RiskVerdict.POTENTIAL_NPE, tracer.traceRisk(caller, candidate).verdict());
    }

    @Test
    void nestedGenericNullnessDoesNotChangeContainerNullness() {
        MethodContext method = callGraph.getMethodsInClass(
                        InheritedContractFixture.GenericTypeUseFixture.class.getName()).stream()
                .filter(context -> context.getSignature().getMethodName().equals("dereferenceContainer"))
                .findFirst()
                .orElseThrow();
        InstructionHandle sizeCall = Arrays.stream(method.getInstructionList().getInstructionHandles())
                .filter(handle -> handle.getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(method.getCpg()).equals("size"))
                .findFirst()
                .orElseThrow();

        assertEquals(NullState.DEFINITE_NON_NULL, analyzer.analyze(method).get(sizeCall).peek(0).state());
    }

    @Test
    void nullableReturnContractProducesPotentialRiskForUnprovenReturn() {
        MethodContext method = method("useNullableReturn");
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
    void requireNonNullLibraryContractRefinesItsReturnValue() {
        MethodContext method = method("dereferenceRequireNonNull");
        Set<InstructionHandle> handles = new LinkedHashSet<>(
                Arrays.asList(method.getInstructionList().getInstructionHandles()));

        assertTrue(analyzer.findDereferenceRisks(method, handles).stream()
                .noneMatch(candidate -> candidate.handle().getInstruction() instanceof InvokeInstruction invoke
                        && invoke.getMethodName(method.getCpg()).equals("length")));
    }

    private static MethodContext method(String name) {
        return callGraph.getMethodsInClass(Fixture.class.getName()).stream()
                .filter(context -> context.getSignature().getMethodName().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing fixture method: " + name));
    }

    private static MethodContext defaultNullnessMethod(String name) {
        return callGraph.getMethodsInClass(DefaultNullnessFixture.class.getName()).stream()
                .filter(context -> context.getSignature().getMethodName().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing fixture method: " + name));
    }

    static class Fixture {

        static int dereferenceAnnotatedParameter(@org.jspecify.annotations.NonNull String value) {
            return value.length();
        }

        static int dereferenceNullableParameter(@org.jspecify.annotations.Nullable String value) {
            return value.length();
        }

        static int dereferenceUnrecognizedNullable(@Nullable String value) {
            return value.length();
        }

        static int useAnnotatedReturn() {
            return annotatedNonNull().length();
        }

        static int dereferenceRequireNonNull(String value) {
            return java.util.Objects.requireNonNull(value).length();
        }

        @org.jspecify.annotations.NonNull
        static String annotatedNonNull() {
            return new Holder().value;
        }

        @org.jspecify.annotations.Nullable
        static String nullableReturn() {
            return new Holder().value;
        }

        static int useNullableReturn() {
            return nullableReturn().length();
        }

        static int dereferenceInheritedNullableReturn() {
            return new InheritedContractFixture.NullableReturnImplementation().read().length();
        }
    }

    static class Holder {
        String value;
    }

    @org.jspecify.annotations.NullMarked
    static class DefaultNullnessFixture {
        static int dereferenceDefaultParameter(String value) {
            return value.length();
        }

        static String unmodeledReturn() {
            return new Holder().value;
        }

        static int useDefaultNonNullReturn() {
            return unmodeledReturn().length();
        }

        @org.jspecify.annotations.NullMarked
        static int dereferenceMethodMarkedParameter(String value) {
            return value.length();
        }

        @org.jspecify.annotations.NullUnmarked
        static int dereferenceMethodUnmarkedParameter(String value) {
            return value.length();
        }
    }

    @org.jspecify.annotations.NullMarked
    static class FieldContractFixture {
        @org.jspecify.annotations.NonNull
        String nonNull;
        @org.jspecify.annotations.Nullable
        String nullable;

        int dereferenceNonNullField() {
            return nonNull.length();
        }

        int dereferenceNullableField() {
            return nullable.length();
        }
    }

    static class InheritedContractFixture {
        interface NonNullParameterContract {
            int dereference(@org.jspecify.annotations.NonNull String value);
        }

        static class NonNullParameterImplementation implements NonNullParameterContract {
            @Override
            public int dereference(String value) {
                return value.length();
            }
        }

        interface NullableReturnContract {
            @org.jspecify.annotations.Nullable
            String read();
        }

        static class NullableReturnImplementation implements NullableReturnContract {
            @Override
            public String read() {
                return new Holder().value;
            }
        }

        @org.jspecify.annotations.NullMarked
        static class GenericTypeUseFixture {
            java.util.List<@org.jspecify.annotations.Nullable String> values;

            int dereferenceContainer() {
                return values.size();
            }
        }
    }
}

@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
@java.lang.annotation.Target(java.lang.annotation.ElementType.PARAMETER)
@interface Nullable {}

