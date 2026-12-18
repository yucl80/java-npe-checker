package com.npechecker.analysis;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.npechecker.analysis.IntraProceduralNullAnalyzer.DerefCandidate;
import com.npechecker.analysis.IntraProceduralNullAnalyzer.RedundantCheckCandidate;
import com.npechecker.callgraph.BytecodeCallEdgeExtractor;
import com.npechecker.callgraph.CallEdge;
import com.npechecker.callgraph.CallEdgeInput;
import com.npechecker.callgraph.CallGraphBuilder;
import com.npechecker.model.MethodSignature;
import com.npechecker.model.MethodSignature.CallSite;
import com.npechecker.model.MethodSignature.MethodContext;
import com.npechecker.model.NpeRisk;
import com.npechecker.model.NpeRisk.RiskVerdict;
import com.npechecker.model.NullState;
import com.npechecker.report.NpeRiskReporter;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InvokeInstruction;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FindBugsAlignedAnalysisTest {

    @Test
    void complexPathLatticeMatchesMergeAndDowngradeRules() {
        assertEquals(NullState.MAYBE_NULL, NullState.join(NullState.NCP2, NullState.DEFINITE_NULL));
        assertEquals(NullState.NCP2, NullState.join(NullState.NCP2, NullState.DEFINITE_NON_NULL));
        assertEquals(NullState.NCP3, NullState.downgradeOnControlSplit(NullState.NCP2));
        assertTrue(NullState.NCP2.toString().contains("MAYBE_NULL"));
    }

    @Test
    void dereferenceOnAllNormalPathsIsMarkedAsGuaranteed() throws Exception {
        MethodContext method = method("conditionalNullThenDeref");
        DerefCandidate candidate = candidateAtInvoke(method, "length");

        assertTrue(candidate.unconditionalDeref());
        assertEquals(1, candidate.pathComplexity());
    }

    @Test
    void dereferenceBehindEarlyReturnIsNotGuaranteed() throws Exception {
        MethodContext method = method("derefOnlyOnOneBranch");
        DerefCandidate candidate = candidateAtInvoke(method, "length");

        assertFalse(candidate.unconditionalDeref());
    }

    @Test
    void provenanceNullReturnWithGuaranteedDerefBecomesCoreFinding() throws Exception {
        Path testClasses = Path.of(FindBugsAlignmentFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer(callGraph);
        InterProceduralBackwardTracer tracer = new InterProceduralBackwardTracer(callGraph, analyzer, 8);
        MethodContext method = method(callGraph, "derefMaybeNullReturn");

        DerefCandidate candidate = analyzer.findDereferenceRisks(method, allHandles(method)).stream()
                .filter(c -> c.handle().getInstruction() instanceof InvokeInstruction)
                .findFirst()
                .orElseThrow();
        NpeRisk risk = tracer.traceRisk(method, candidate);

        assertEquals(RiskVerdict.CONFIRMED_NPE, risk.verdict());
        assertEquals("NULL_RETURN_FROM_CALLEE", risk.rootCause().kind());
        assertTrue(risk.rootCause().description().startsWith("方法 "));
        assertNotNull(risk.rootCause().location().line());
        assertTrue(risk.rootCause().location().method().contains("maybeNullReturn"));
        assertTrue(risk.traceChain().stream().anyMatch(step -> step.contains("保证解引用")));
    }

    @Test
    void valueLevelMustDerefUpgradesWhenDerefIsNotPostDominatedByEntry() throws Exception {
        Path testClasses = Path.of(FindBugsAlignmentFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer(callGraph);
        InterProceduralBackwardTracer tracer = new InterProceduralBackwardTracer(callGraph, analyzer, 8);
        MethodContext method = method(callGraph, "maybeNullInsideBranchThenDeref");
        DerefCandidate candidate = candidateAtInvoke(method, "length");

        assertFalse(candidate.unconditionalDeref());
        assertTrue(candidate.valueUnconditionallyDereferenced());
        assertEquals(RiskVerdict.CONFIRMED_NPE, tracer.traceRisk(method, candidate).verdict());
    }

    @Test
    void generatedTryWithResourcesNullCheckIsNotReportedAsRedundant() throws Exception {
        Path testClasses = Path.of(FindBugsAlignmentFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer(callGraph);
        MethodContext method = method(callGraph, "tryWithResourcesClose");

        assertTrue(analyzer.findRedundantNullChecks(method, allHandles(method)).stream()
                .noneMatch(check -> check.instructionText().contains("ifnull")
                        || check.instructionText().contains("ifnonnull")));
    }

    @Test
    void requireNonNullSuppressesFollowingDeref() throws Exception {
        Path testClasses = Path.of(FindBugsAlignmentFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer(callGraph);
        MethodContext method = method(callGraph, "derefAfterRequireNonNull");

        assertFalse(analyzer.findDereferenceRisks(method, allHandles(method)).stream()
                .anyMatch(candidate -> candidate.instructionText().contains("length")));
    }

    @Test
    void nullFieldWithGuaranteedDerefBecomesCoreFinding() throws Exception {
        Path testClasses = Path.of(FindBugsAlignmentFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer(callGraph);
        InterProceduralBackwardTracer tracer = new InterProceduralBackwardTracer(callGraph, analyzer, 8);
        MethodContext method = method(callGraph, "derefNullField");

        DerefCandidate candidate = analyzer.findDereferenceRisks(method, allHandles(method)).stream()
                .filter(c -> c.handle().getInstruction() instanceof InvokeInstruction)
                .findFirst()
                .orElseThrow();
        NpeRisk risk = tracer.traceRisk(method, candidate);

        assertEquals(RiskVerdict.CONFIRMED_NPE, risk.verdict());
        assertEquals("FIELD_SET_TO_NULL", risk.rootCause().kind());
        assertTrue(risk.rootCause().description().startsWith("字段 "));
        assertNotNull(risk.rootCause().location().line());
    }

    @Test
    void firstDefiniteNullCallSiteIsChosenByBytecodeOrder() throws Exception {
        Path testClasses = Path.of(FindBugsAlignmentFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = new CallGraphBuilder();
        callGraph.scanPath(testClasses);
        String owner = FindBugsAlignmentFixture.class.getName();
        CallEdge edge = new CallEdge(owner, "callsCalleeTwice", "()I",
                owner, "alwaysDerefParam", "(Ljava/lang/String;)I");
        callGraph.applyCallEdges(new CallEdgeInput(List.of(edge)));
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer(callGraph);
        InterProceduralBackwardTracer tracer = new InterProceduralBackwardTracer(callGraph, analyzer, 8);
        MethodContext callee = callGraph.getMethodContext(edge.callee());

        DerefCandidate candidate = analyzer.findDereferenceRisks(callee, allHandles(callee)).stream()
                .filter(c -> c.targetState() instanceof NullState.FromParam)
                .findFirst()
                .orElseThrow();
        NpeRisk risk = tracer.traceRisk(callee, candidate);
        int firstCallLine = callGraph.getCallers(edge.callee()).stream()
                .min(java.util.Comparator.comparingInt(site -> site.invokeHandle().getPosition()))
                .map(CallSite::lineNumber)
                .orElseThrow();

        assertEquals(RiskVerdict.CONFIRMED_NPE, risk.verdict());
        assertEquals("NULL_ARGUMENT_FROM_CALLER", risk.rootCause().kind());
        assertEquals(firstCallLine, risk.rootCause().location().line());
        assertTrue(risk.traceChain().stream().anyMatch(step -> step.contains("选中首个确定为空的调用点")));
    }

    @Test
    void methodEffectSummaryCarriesStructuredNullOrigins() throws Exception {
        Path testClasses = Path.of(FindBugsAlignmentFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer(callGraph);
        MethodEffectAnalyzer effects = new MethodEffectAnalyzer(analyzer);

        MethodEffectAnalyzer.MethodEffectSummary returnSummary =
                effects.summarize(method(callGraph, "maybeNullReturn"));
        List<MethodEffectAnalyzer.RootCauseHint> returnHints =
                returnSummary.originLocations().getOrDefault("RETURN", List.of());
        assertEquals(1, returnHints.size());
        assertEquals("NULL_RETURN_FROM_CALLEE", returnHints.get(0).kind());
        assertNotNull(returnHints.get(0).location().line());

        MethodEffectAnalyzer.MethodEffectSummary fieldSummary =
                effects.summarize(method(callGraph, "<clinit>"));
        assertTrue(fieldSummary.fieldWrites().stream()
                .anyMatch(write -> "nullField".equals(write.fieldName())
                        && write.writtenValue() instanceof com.npechecker.model.NullState.DefiniteNull));
        List<MethodEffectAnalyzer.RootCauseHint> fieldHints = fieldSummary.originLocations().entrySet().stream()
                .filter(entry -> entry.getKey().endsWith(".nullField"))
                .flatMap(entry -> entry.getValue().stream())
                .toList();
        assertEquals(1, fieldHints.size());
        assertEquals("FIELD_SET_TO_NULL", fieldHints.get(0).kind());
        assertNotNull(fieldHints.get(0).location().line());
    }

    @Test
    void summaryDatabaseLearnsNullableReturnsAndAlwaysDereferencedParameters() throws Exception {
        Path testClasses = Path.of(FindBugsAlignmentFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        IntraProceduralNullAnalyzer intra = new IntraProceduralNullAnalyzer(callGraph);
        NullnessSummaryDatabase summaries = new NullnessSummaryDatabase(callGraph, intra);

        MethodContext nullableReturn = method(callGraph, "maybeNullReturn");
        MethodContext alwaysDeref = method(callGraph, "alwaysDerefParam");

        assertTrue(summaries.canReturnNull(nullableReturn.getSignature()));
        assertTrue(summaries.isAlwaysDereferencedParam(alwaysDeref.getSignature(), 0));
    }

    @Test
    void reporterExposesGuaranteedDereferenceEvidence() {
        NpeRisk risk = new NpeRisk(
                new MethodSignature("com.example.Sample", "check", "()V"),
                null, 12, "invokevirtual java.lang.String.length",
                NullState.MAYBE_NULL, RiskVerdict.POTENTIAL_NPE, List.of(),
                true, 2, false);

        String json = NpeRiskReporter.renderJson(List.of(risk));
        assertTrue(json.contains("\"unconditionalDeref\":true"));
        assertTrue(json.contains("\"pathComplexity\":2"));

        String sarif = NpeRiskReporter.renderSarif(List.of(risk));
        assertTrue(sarif.contains("NP_GUARANTEED_DEREF"));
        assertTrue(sarif.contains("\"rank\":4"));
        assertTrue(sarif.contains("\"warningProperties\":[\"COMPLEX_PATH\"]"));
    }

    @Test
    void successfulDereferenceProducesKaBoomState() throws Exception {
        MethodContext method = method("kaboomThenCheck");
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer();
        InstructionHandle nullCheck = Arrays.stream(method.getInstructionList().getInstructionHandles())
                .filter(handle -> handle.getInstruction() instanceof org.apache.bcel.generic.IFNULL
                        || handle.getInstruction() instanceof org.apache.bcel.generic.IFNONNULL)
                .findFirst()
                .orElseThrow();

        NullState state = analyzer.analyze(method).get(nullCheck).peek(0).state();

        assertTrue(state instanceof NullState.NonNullAfterDeref);
        assertTrue(state.wouldHaveBeenAKaboom());
    }

    @Test
    void detectsRedundantNullChecksIncludingKaBoomCase() throws Exception {
        MethodContext method = method("kaboomThenCheck");
        Set<InstructionHandle> handles = new LinkedHashSet<>(
                Arrays.asList(method.getInstructionList().getInstructionHandles()));

        assertTrue(new IntraProceduralNullAnalyzer()
                .findRedundantNullChecks(method, handles).stream()
                .anyMatch(check -> "WOULD_HAVE_BEEN_A_NPE".equals(check.kind())));

        MethodContext guarded = method("redundantCheckAfterGuard");
        Set<InstructionHandle> guardedHandles = new LinkedHashSet<>(
                Arrays.asList(guarded.getInstructionList().getInstructionHandles()));
        assertTrue(new IntraProceduralNullAnalyzer()
                .findRedundantNullChecks(guarded, guardedHandles).stream()
                .anyMatch(check -> "NONNULL_VALUE".equals(check.kind())));
    }

    @Test
    void detectsNullArgumentToAlwaysDereferencedParameterAndClassifiesReturnSource() throws Exception {
        Path testClasses = Path.of(FindBugsAlignmentFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer(callGraph);
        NullnessSummaryDatabase summaries = new NullnessSummaryDatabase(callGraph, analyzer);

        MethodContext caller = method(callGraph, "passNullToAlwaysDeref");
        assertTrue(analyzer.findNullParamDerefs(caller, allHandles(caller), summaries)
                .stream().anyMatch(v -> "NULL_PARAM_DEREF_NONVIRTUAL".equals(v.kind())));

        NpeRisk returnRisk = new NpeRisk(new MethodSignature("com.example.X", "m", "()V"),
                null, 5, "invokevirtual", new NullState.FromCall(
                        new MethodSignature("com.example.Y", "get", "()Ljava/lang/Object;"),
                        List.of(), false),
                RiskVerdict.POTENTIAL_NPE, List.of());
        assertEquals("NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE", NpeRiskReporter.ruleId(returnRisk));
    }

    @Test
    void modelsNullableLibraryReturnsAndEqualsNullArgument() throws Exception {
        MethodContext readLine = method("readThenDeref");
        assertTrue(candidateAtInvoke(readLine, "length").targetState()
                instanceof NullState.FromLibraryNullable);

        Path testClasses = Path.of(FindBugsAlignmentFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer(callGraph);
        MethodContext equals = method(callGraph, BadEquals.class, "equals");
        assertTrue(analyzer.findEqualsNullHandlingIssues(equals, allHandles(equals))
                .stream().anyMatch(v -> "EQUALS_SHOULD_HANDLE_NULL_ARGUMENT".equals(v.kind())));
    }

    @Test
    void detectsOverrideContractMismatches() throws Exception {
        Path testClasses = Path.of(FindBugsAlignmentFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer(callGraph);

        MethodContext tightened = method(callGraph, OverrideChild.class, "lookup");
        assertTrue(analyzer.findOverrideContractMismatches(tightened, allHandles(tightened))
                .stream().anyMatch(v -> "METHOD_PARAMETER_TIGHTENS_ANNOTATION".equals(v.kind())));

        MethodContext relaxedReturn = method(callGraph, OverrideChild.class, "nonNullReturn");
        assertTrue(analyzer.findOverrideContractMismatches(relaxedReturn, allHandles(relaxedReturn))
                .stream().anyMatch(v -> "METHOD_RETURN_RELAXES_ANNOTATION".equals(v.kind())));
    }

    private static MethodContext method(CallGraphBuilder callGraph, Class<?> owner, String name) {
        return callGraph.getMethodsInClass(owner.getName()).stream()
                .filter(context -> context.getSignature().getMethodName().equals(name))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void suppressionAnnotationsFilterFindings() throws Exception {
        NpeRisk risk = new NpeRisk(new MethodSignature("com.example.X", "m", "()V"),
                null, 10, "invoke", NullState.MAYBE_NULL, RiskVerdict.POTENTIAL_NPE, List.of());

        assertTrue(SuppressionChecker.isSuppressed(method("suppressedDeref"), risk));
        assertFalse(SuppressionChecker.isSuppressed(method("conditionalNullThenDeref"), risk));
    }

    @Test
    void detectsParameterAnnotationMismatchAndUnwrittenField() throws Exception {
        Path testClasses = Path.of(FindBugsAlignmentFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        IntraProceduralNullAnalyzer analyzer = new IntraProceduralNullAnalyzer(callGraph);
        NullnessSummaryDatabase summaries = new NullnessSummaryDatabase(callGraph, analyzer);

        MethodContext mismatch = method(callGraph, "nullableButRequired");
        assertTrue(analyzer.findParameterAnnotationMismatches(mismatch, allHandles(mismatch), summaries)
                .stream().anyMatch(v -> "PARAM_MUST_BE_NONNULL_BUT_MARKED_NULLABLE".equals(v.kind())));

        MethodContext unwritten = method(callGraph, "readNeverWrittenField");
        assertTrue(analyzer.findUnwrittenFieldReads(unwritten, allHandles(unwritten), summaries)
                .stream().anyMatch(v -> "UNWRITTEN_FIELD".equals(v.kind())));
    }

    private static Set<InstructionHandle> allHandles(MethodContext method) {
        return new LinkedHashSet<>(Arrays.asList(method.getInstructionList().getInstructionHandles()));
    }

    @Test
    void detectsAnnotationContractViolations() throws Exception {
        assertContractKind("violateParamContract", "NONNULL_PARAM_VIOLATION");
        assertContractKind("violateReturnContract", "NONNULL_RETURN_VIOLATION");
        assertContractKind("violateFieldContract", "STORE_INTO_NONNULL_FIELD");
        assertContractKind("booleanReturnNull", "BOOLEAN_RETURN_NULL");
    }

    private static void assertContractKind(String methodName, String expectedKind) throws Exception {
        Path testClasses = Path.of(FindBugsAlignmentFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        MethodContext method = method(callGraph, methodName);
        Set<InstructionHandle> handles = new LinkedHashSet<>(
                Arrays.asList(method.getInstructionList().getInstructionHandles()));
        assertTrue(new IntraProceduralNullAnalyzer(callGraph)
                .findContractViolations(method, handles).stream()
                .anyMatch(violation -> expectedKind.equals(violation.kind())),
                "expected contract violation " + expectedKind + " in " + methodName);
    }

    @Test
    void dereferenceInsideNullCatchIsMarkedAsWeakEvidence() throws Exception {
        MethodContext method = method("derefInsideNullCatch");

        DerefCandidate candidate = candidateAtInvoke(method, "length");
        assertTrue(candidate.weakEvidence());
        assertEquals("NULL_CATCH", candidate.weakEvidenceReason());

        NpeRisk exceptionRisk = new NpeRisk(new MethodSignature("com.example.X", "m", "()V"),
                null, null, 9, "invoke", NullState.DEFINITE_NULL, RiskVerdict.CONFIRMED_NPE,
                List.of(), false, 0, true, null, "EXCEPTION_PATH");
        assertEquals("NP_ALWAYS_NULL_EXCEPTION", NpeRiskReporter.ruleId(exceptionRisk));

        NpeRisk infeasibleRisk = new NpeRisk(new MethodSignature("com.example.X", "m", "()V"),
                null, null, 9, "invoke", NullState.MAYBE_NULL, RiskVerdict.POTENTIAL_NPE,
                List.of(), false, 0, true, null, "MANY_NULL_TESTS");
        assertEquals("NP_NULL_ON_SOME_PATH_MIGHT_BE_INFEASIBLE",
                NpeRiskReporter.ruleId(infeasibleRisk));
    }

    private static DerefCandidate candidateAtInvoke(MethodContext method, String methodName) {
        Set<InstructionHandle> handles = new LinkedHashSet<>(
                Arrays.asList(method.getInstructionList().getInstructionHandles()));
        InstructionHandle target = handles.stream()
                .filter(handle -> handle.getInstruction() instanceof InvokeInstruction invoke
                        && methodName.equals(invoke.getMethodName(method.getCpg())))
                .findFirst()
                .orElseThrow();
        return new IntraProceduralNullAnalyzer().findDereferenceRisks(method, handles).stream()
                .filter(candidate -> candidate.handle().equals(target))
                .findFirst()
                .orElseThrow();
    }

    private static MethodContext method(String name) throws Exception {
        Path testClasses = Path.of(FindBugsAlignmentFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        return method(callGraph, name);
    }

    private static MethodContext method(CallGraphBuilder callGraph, String name) {
        return callGraph.getMethodsInClass(FindBugsAlignmentFixture.class.getName()).stream()
                .filter(context -> context.getSignature().getMethodName().equals(name))
                .findFirst()
                .orElseThrow();
    }
}

class FindBugsAlignmentFixture {

    @Nonnull
    static String requiredField = "";

    static String neverWrittenField;

    @SuppressFBWarnings("NP")
    static int suppressedDeref(boolean flag) {
        String value = flag ? null : "ok";
        return value.length();
    }

    static int nullableButRequired(@Nullable String value) {
        return value.length();
    }

    static int readNeverWrittenField() {
        return neverWrittenField.length();
    }

    static int requireNonNullParameter(@Nonnull String value) {
        return value.length();
    }

    static int violateParamContract() {
        return requireNonNullParameter(null);
    }

    @Nonnull
    static String violateReturnContract() {
        return null;
    }

    static void violateFieldContract() {
        requiredField = null;
    }

    static Boolean booleanReturnNull() {
        return null;
    }

    static int conditionalNullThenDeref(boolean flag) {
        String value = flag ? null : "ok";
        return value.length();
    }

    static int derefOnlyOnOneBranch(boolean flag, String value) {
        if (flag) {
            return value.length();
        }
        return 0;
    }

    static int derefAfterRequireNonNull(String value) {
        java.util.Objects.requireNonNull(value);
        return value.length();
    }

    static void tryWithResourcesClose(AutoCloseable resource) throws Exception {
        try (AutoCloseable ignored = resource) {
            // no-op
        }
    }

    static String nullField = null;

    static String maybeNullReturn(boolean flag) {
        if (flag) {
            return null;
        }
        return "ok";
    }

    static int derefMaybeNullReturn(boolean flag) {
        return maybeNullReturn(flag).length();
    }

    static int maybeNullInsideBranchThenDeref(boolean flag) {
        if (!flag) {
            return 0;
        }
        String value = maybeNullReturn(flag);
        return value.length();
    }

    static int derefNullField() {
        return nullField.length();
    }

    static int alwaysDerefParam(String value) {
        return value.length();
    }

    static int callsCalleeTwice() {
        alwaysDerefParam(null);
        return alwaysDerefParam("ok");
    }

    static int kaboomThenCheck(String value) {
        int length = value.length();
        if (value == null) {
            return -1;
        }
        return length;
    }

    static int redundantCheckAfterGuard(String value) {
        if (value != null) {
            if (value == null) {
                return -1;
            }
            return value.length();
        }
        return 0;
    }

    static void derefParamAlways(String value) {
        value.length();
    }

    static void passNullToAlwaysDeref() {
        derefParamAlways(null);
    }

    static int readThenDeref(BufferedReader reader) throws IOException {
        String line = reader.readLine();
        return line.length();
    }

    static int derefInsideNullCatch(String value) {
        try {
            return value.length();
        } catch (NullPointerException ignored) {
            return 0;
        }
    }
}

class OverrideBase {
    @Nullable
    String lookup(@Nullable String key) {
        return key;
    }

    @Nonnull
    String nonNullReturn() {
        return "";
    }
}

class BadEquals {
    @Override
    public boolean equals(Object other) {
        return this.hashCode() == other.hashCode();
    }
}

class OverrideChild extends OverrideBase {
    @Override
    String lookup(@Nonnull String key) {
        return key;
    }

    @Override
    @Nullable
    String nonNullReturn() {
        return null;
    }
}
