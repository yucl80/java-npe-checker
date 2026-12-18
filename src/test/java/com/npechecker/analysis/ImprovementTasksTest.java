package com.npechecker.analysis;

import com.npechecker.analysis.IntraProceduralNullAnalyzer.DerefCandidate;
import com.npechecker.callgraph.BytecodeCallEdgeExtractor;
import com.npechecker.callgraph.CallGraphBuilder;
import com.npechecker.diff.DiffMapper;
import com.npechecker.diff.DiffMapper.ChangeInstructionKind;
import com.npechecker.diff.DiffMapper.ChangedMethodDetail;
import com.npechecker.diff.RiskDiffer;
import com.npechecker.model.MethodSignature.MethodContext;
import com.npechecker.model.NpeRisk;
import com.npechecker.model.NpeRisk.RiskVerdict;
import com.npechecker.model.NullState;
import com.npechecker.model.MethodSignature;
import org.junit.jupiter.api.io.TempDir;
import edu.umd.cs.findbugs.annotations.UnknownNullness;
import org.checkerframework.checker.nullness.qual.EnsuresNonNull;
import org.checkerframework.checker.nullness.qual.EnsuresNonNullIf;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.checkerframework.checker.nullness.qual.RequiresNonNull;
import org.apache.bcel.generic.ACONST_NULL;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InvokeInstruction;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImprovementTasksTest {

    @Test
    void p03ChangedInstructionsAreClassified() throws Exception {
        MethodContext method = method("changedNullLiteral");
        Set<InstructionHandle> handles = new LinkedHashSet<>(
                Arrays.asList(method.getInstructionList().getInstructionHandles()));
        var kinds = DiffMapper.classify(method, handles);

        assertTrue(handles.stream().filter(h -> kinds.get(h) == ChangeInstructionKind.NULL_LITERAL).count() >= 1);
        assertTrue(handles.stream().filter(h -> kinds.get(h) == ChangeInstructionKind.DEREF).count() >= 1);
    }

    @Test
    void p01CandidateOutsideChangeReachabilityIsNotAnchored() throws Exception {
        MethodContext method = method("twoBranches");
        IntraProceduralNullAnalyzer intra = new IntraProceduralNullAnalyzer();
        Set<InstructionHandle> allHandles = new LinkedHashSet<>(
                Arrays.asList(method.getInstructionList().getInstructionHandles()));
        List<DerefCandidate> candidates = intra.findDereferenceRisks(method, allHandles);
        assertEquals(2, candidates.size());

        InstructionHandle secondNull = allHandles.stream()
                .filter(h -> h.getInstruction() instanceof ACONST_NULL)
                .reduce((first, second) -> second).orElseThrow();
        ChangedMethodDetail detail = new ChangedMethodDetail(method, Set.of(secondNull), Set.of());
        ChangeImpactAnalyzer impact = new ChangeImpactAnalyzer(intra);
        assertTrue(impact.isAnchored(method, detail, candidates.get(1)));
        assertFalse(impact.isAnchored(method, detail, candidates.get(0)));
    }

    @Test
    void p02RiskDifferSeparatesNewAndPreExistingRisks() throws Exception {
        MethodContext method = method("changedNullLiteral");
        InstructionHandle handle = invokes(method).get(0);
        NpeRisk risk = new NpeRisk(method.getSignature(), null, handle,
                method.getLineNumber(handle), "invoke", NullState.DEFINITE_NULL,
                RiskVerdict.CONFIRMED_NPE, List.of());

        RiskDiffer.DiffResult added = RiskDiffer.apply(List.of(risk), List.of());
        assertEquals(1, added.introduced());
        assertTrue(added.risks().get(0).evidence().changeIntroduced());

        RiskDiffer.DiffResult existing = RiskDiffer.apply(List.of(risk), List.of(risk));
        assertEquals(1, existing.preExisting());
        assertEquals(RiskVerdict.POTENTIAL_NPE, existing.risks().get(0).verdict());
        assertTrue(existing.risks().get(0).evidence().preExisting());
    }

    @Test
    void p01AndP02FlagsSurviveRootCauseCopy() throws Exception {
        MethodContext method = method("changedNullLiteral");
        InstructionHandle handle = invokes(method).get(0);
        NpeRisk risk = new NpeRisk(method.getSignature(), null, handle,
                method.getLineNumber(handle), "invoke", NullState.DEFINITE_NULL,
                RiskVerdict.CONFIRMED_NPE, List.of())
                .withEvidence(new com.npechecker.model.RiskEvidence(
                        true, true, false, List.of(), List.of(), List.of(), List.of()));
        assertTrue(risk.withRootCause(null).evidence().changeIntroduced());
    }

    @Test
    void p11InvalidatedStateIsNotDefiniteAndKeepsRisk() {
        NullState invalidated = new NullState.Invalidated(NullState.DEFINITE_NULL, "CALL_SIDE_EFFECT");
        assertFalse(invalidated.isDefinitelyNull());
        assertTrue(invalidated.isPotentiallyRisky());
        assertTrue(NullState.join(invalidated, NullState.DEFINITE_NON_NULL)
                instanceof NullState.Invalidated);
        assertTrue(NullState.downgradeOnControlSplit(invalidated) instanceof NullState.Invalidated);
    }

    @Test
    void p12NonShortCircuitBooleanIsWeakEvidence() throws Exception {
        MethodContext nonShort = method("nonShortCircuit");
        MethodContext shortCircuit = method("shortCircuit");
        IntraProceduralNullAnalyzer intra = new IntraProceduralNullAnalyzer();

        List<DerefCandidate> nonShortCandidates = intra.findDereferenceRisks(nonShort,
                new LinkedHashSet<>(Arrays.asList(nonShort.getInstructionList().getInstructionHandles())));
        assertTrue(nonShortCandidates.stream()
                .anyMatch(c -> "NON_SHORT_CIRCUIT".equals(c.weakEvidenceReason())));

        List<DerefCandidate> shortCandidates = intra.findDereferenceRisks(shortCircuit,
                new LinkedHashSet<>(Arrays.asList(shortCircuit.getInstructionList().getInstructionHandles())));
        assertTrue(shortCandidates.isEmpty());
    }

    @Test
    void p13TypeFrameInfersReceiverType() throws Exception {
        MethodContext method = method("changedNullLiteral");
        TypeFrame frame = TypeFrame.forMethod(method);
        assertNotNull(frame.receiverTypeAt(invokes(method).get(0)));
    }

    @Test
    void p21UnknownNullnessFieldIsRecognized() throws Exception {
        Path testClasses = Path.of(ImprovementFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        var declaration = callGraph.getFieldDeclaration(
                UnknownField.class.getName(), "value", "Ljava/lang/String;").orElseThrow();
        assertTrue(NullnessAnnotations.hasUnknownNullnessFieldContract(declaration.field()));
        assertFalse(NullnessAnnotations.hasNonNullFieldContract(
                declaration.field(), declaration.declaringClass(), declaration.packageNullMarked()));
    }

    @Test
    void p05AndP12LibraryModelsAndPresenceContractsAreApplied() throws Exception {
        LibraryNullnessModels models = JsonLibraryNullnessModelProvider.loadDefault();
        IntraProceduralNullAnalyzer intra = new IntraProceduralNullAnalyzer(null, models);

        MethodContext guardedMap = method("mapGetGuarded");
        assertTrue(intra.findDereferenceRisks(guardedMap, allHandles(guardedMap)).stream()
                .noneMatch(candidate -> candidate.instructionText().contains("length")));

        MethodContext unguardedMap = method("mapGetUnguarded");
        assertTrue(intra.findDereferenceRisks(unguardedMap, allHandles(unguardedMap)).stream()
                .anyMatch(candidate -> candidate.instructionText().contains("length")));

        MethodContext guardedOptional = method("optionalGetGuarded");
        assertTrue(intra.findDereferenceRisks(guardedOptional, allHandles(guardedOptional)).stream()
                .noneMatch(candidate -> candidate.instructionText().contains("length")));

        MethodContext property = method("getPropertyThenDeref");
        assertFalse(intra.findDereferenceRisks(property, allHandles(property)).isEmpty());
    }

    @Test
    void p22StructuredEvidenceIsAttachedToFindings() throws Exception {
        MethodContext method = method("changedNullLiteral");
        IntraProceduralNullAnalyzer intra = new IntraProceduralNullAnalyzer();
        Set<InstructionHandle> handles = new LinkedHashSet<>(
                Arrays.asList(method.getInstructionList().getInstructionHandles()));
        DerefCandidate candidate = intra.findDereferenceRisks(method, handles).get(0);
        NpeRisk risk = new InterProceduralBackwardTracer().traceRisk(method, candidate);

        assertFalse(risk.evidence().propagationPath().isEmpty());
        assertFalse(risk.evidence().triggerConditions().isEmpty());
        assertTrue(risk.evidence().changeAnchored());
    }

    @Test
    void p07AndP08MethodEffectSummaryTracksFieldReadsVersionsAndPurity() throws Exception {
        MethodContext writeTwice = method("writeVersionedFieldTwice");
        MethodEffectAnalyzer analyzer = new MethodEffectAnalyzer(new IntraProceduralNullAnalyzer());
        var summary = analyzer.summarize(writeTwice);

        assertEquals(MethodEffectAnalyzer.Purity.MUTATING, summary.purity());
        int latestVersion = summary.fieldWrites().stream()
                .mapToInt(MethodEffectAnalyzer.FieldWriteEffect::version)
                .max().orElseThrow();
        assertEquals(2, latestVersion);
        assertTrue(summary.fieldWrites().stream()
                .filter(write -> write.version() == latestVersion)
                .allMatch(write -> write.writtenValue() instanceof NullState.DefiniteNonNull));

        MethodContext readOnly = method("readFieldThenReturn");
        var readSummary = analyzer.summarize(readOnly);
        assertFalse(readSummary.fieldReads().isEmpty());
        assertEquals(MethodEffectAnalyzer.Purity.READ_ONLY, readSummary.purity());
    }

    @Test
    void p11ContractAnnotationsAreParsedAndApplied() throws Exception {
        MethodContext required = method("derefRequiredField");
        assertTrue(NullnessAnnotations.requiresNonNullFields(required.getMethod()).contains("value"));
        IntraProceduralNullAnalyzer noGraph = new IntraProceduralNullAnalyzer();
        assertTrue(noGraph.findDereferenceRisks(required, allHandles(required)).stream()
                .noneMatch(candidate -> candidate.instructionText().contains("length")));

        MethodContext conditional = method("fieldPresent");
        var contracts = NullnessAnnotations.ensuresNonNullIf(conditional.getMethod());
        assertEquals(1, contracts.size());
        assertEquals("value", contracts.get(0).expression());
        assertTrue(contracts.get(0).result());

        Path testClasses = Path.of(ImprovementFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        IntraProceduralNullAnalyzer withGraph = new IntraProceduralNullAnalyzer(callGraph);
        MethodContext caller = callGraph.getMethodsInClass(ImprovementFixture.class.getName()).stream()
                .filter(context -> "callInitializeThenDeref".equals(context.getSignature().getMethodName()))
                .findFirst().orElseThrow();
        assertTrue(withGraph.findDereferenceRisks(caller, allHandles(caller)).stream()
                .noneMatch(candidate -> candidate.instructionText().contains("length")));
    }

    @Test
    void p15ContradictoryPathConstraintsAreDetected() throws Exception {
        MethodContext method = method("contradictoryNullChecks");
        IntraProceduralNullAnalyzer intra = new IntraProceduralNullAnalyzer();
        DerefCandidate candidate = intra.findDereferenceRisks(method, allHandles(method)).stream()
                .filter(item -> item.instructionText().contains("length"))
                .findFirst().orElseThrow();
        assertEquals("INFEASIBLE_PATH", candidate.weakEvidenceReason());
    }

    @Test
    void p14EqualsNullPredicatesRefineBranches() throws Exception {
        IntraProceduralNullAnalyzer intra = new IntraProceduralNullAnalyzer();
        for (String name : List.of("guardedByEqualsNull", "guardedByStringEqualsNull")) {
            MethodContext method = method(name);
            assertTrue(intra.findDereferenceRisks(method, allHandles(method)).stream()
                    .noneMatch(candidate -> candidate.instructionText().contains("length")),
                    name);
        }
    }

    @Test
    void p10JSpecifyTypeArgumentNullabilityIsApplied() throws Exception {
        MethodContext method = method("nullableListElement");
        assertTrue(NullnessAnnotations
                .nullableParameterTypeArgumentIndices(method.getMethod(), 0).contains(0));

        IntraProceduralNullAnalyzer intra = new IntraProceduralNullAnalyzer();
        assertTrue(intra.findDereferenceRisks(method, allHandles(method)).stream()
                .anyMatch(candidate -> candidate.instructionText().contains("length")));
    }

    @Test
    void p16LambdaCapturedNullIsTracedToImplementation() throws Exception {
        Path testClasses = Path.of(ImprovementFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        MethodContext method = callGraph.getMethodsInClass(ImprovementFixture.class.getName()).stream()
                .filter(context -> "derefLambdaNull".equals(context.getSignature().getMethodName()))
                .findFirst().orElseThrow();
        IntraProceduralNullAnalyzer intra = new IntraProceduralNullAnalyzer(callGraph);
        DerefCandidate candidate = intra.findDereferenceRisks(method, allHandles(method)).stream()
                .filter(item -> item.instructionText().contains("length"))
                .findFirst().orElseThrow();
        NpeRisk risk = new InterProceduralBackwardTracer(callGraph, intra, 8,
                new NullnessSummaryDatabase(callGraph, intra)).traceRisk(method, candidate);

        assertEquals(RiskVerdict.CONFIRMED_NPE, risk.verdict(),
                () -> String.join("\n", risk.traceChain()));
    }

    @Test
    void p13InitializationContractsAreRecognized() throws Exception {
        Path testClasses = Path.of(ImprovementFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);

        var mono = callGraph.getFieldDeclaration(HelperInitHolder.class.getName(),
                "mono", "Ljava/lang/String;").orElseThrow();
        assertTrue(NullnessAnnotations.hasMonotonicNonNullFieldContract(mono.field()));
        var injected = callGraph.getFieldDeclaration(HelperInitHolder.class.getName(),
                "injected", "Ljava/lang/String;").orElseThrow();
        assertTrue(NullnessAnnotations.hasDependencyInjectionFieldContract(injected.field()));

        MethodContext reader = callGraph.getMethodsInClass(HelperInitHolder.class.getName()).stream()
                .filter(context -> "readHelperInitialized".equals(context.getSignature().getMethodName()))
                .findFirst().orElseThrow();
        IntraProceduralNullAnalyzer intra = new IntraProceduralNullAnalyzer(callGraph);
        DerefCandidate candidate = intra.findDereferenceRisks(reader, allHandles(reader)).stream()
                .filter(item -> item.instructionText().contains("length"))
                .findFirst().orElseThrow();
        NpeRisk risk = new InterProceduralBackwardTracer(callGraph, intra, 8,
                new NullnessSummaryDatabase(callGraph, intra)).traceRisk(reader, candidate);
        assertEquals(RiskVerdict.SAFE, risk.verdict());
    }

    @Test
    void p18AnnotationInferenceWritesSuggestions(@TempDir Path tempDir) throws Exception {
        Path testClasses = Path.of(ImprovementFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        IntraProceduralNullAnalyzer intra = new IntraProceduralNullAnalyzer(callGraph);
        NullnessAnnotationInferrer inferrer = new NullnessAnnotationInferrer(callGraph, intra);

        var suggestions = inferrer.infer();
        assertTrue(suggestions.stream().anyMatch(suggestion ->
                "parameter:0".equals(suggestion.target())
                        && "@NonNull".equals(suggestion.annotation())
                        && "directDeref".equals(suggestion.method().getMethodName())));

        Path output = tempDir.resolve("suggestions.tsv");
        inferrer.write(output, suggestions);
        assertTrue(Files.readString(output).contains("parameter:0"));
    }

    @Test
    void p09SummaryCacheRoundTripsWithFingerprint(@TempDir Path tempDir) throws Exception {
        MethodSignature signature = method("readFieldThenReturn").getSignature();
        NullnessSummaryCache cache = new NullnessSummaryCache("fp-1",
                Set.of(signature),
                Set.of(new NullnessSummaryDatabase.MethodParam(signature, 0)),
                Set.of("VersionedFieldHolder.value:Ljava/lang/String;"));

        cache.save(tempDir);

        assertEquals(cache, NullnessSummaryCache.load(tempDir, "fp-1"));
        assertTrue(NullnessSummaryCache.load(tempDir, "fp-2").nullableReturnMethods().isEmpty());
    }

    private static Set<InstructionHandle> allHandles(MethodContext method) {
        return new LinkedHashSet<>(Arrays.asList(method.getInstructionList().getInstructionHandles()));
    }

    private static List<InstructionHandle> invokes(MethodContext method) {
        return Arrays.stream(method.getInstructionList().getInstructionHandles())
                .filter(h -> h.getInstruction() instanceof InvokeInstruction)
                .toList();
    }

    private static MethodContext method(String name) throws Exception {
        Path testClasses = Path.of(ImprovementFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        CallGraphBuilder callGraph = BytecodeCallEdgeExtractor.builderWithBytecodeCallEdges(testClasses);
        return callGraph.getMethodsInClass(ImprovementFixture.class.getName()).stream()
                .filter(context -> context.getSignature().getMethodName().equals(name))
                .findFirst().orElseThrow();
    }
}

@SuppressWarnings("ConstantConditions")
class ImprovementFixture {
    static void changedNullLiteral() {
        String value = null;
        value.length();
    }

    static void twoBranches(boolean flag) {
        if (flag) {
            String first = null;
            first.length();
        } else {
            String second = null;
            second.length();
        }
    }

    static boolean shortCircuit(String value) {
        return value != null && value.length() > 0;
    }

    static boolean nonShortCircuit(String value) {
        return value != null & value.length() > 0;
    }

    static void readUnknownField() {
        UnknownField holder = new UnknownField();
        holder.value.length();
    }

    static int mapGetGuarded(java.util.Map<String, String> map, String key) {
        if (map.containsKey(key)) {
            return map.get(key).length();
        }
        return 0;
    }

    static int mapGetUnguarded(java.util.Map<String, String> map, String key) {
        return map.get(key).length();
    }

    static int optionalGetGuarded(java.util.Optional<String> value) {
        if (value.isPresent()) {
            return value.get().length();
        }
        return 0;
    }

    static int contradictoryNullChecks(String value, String other) {
        if (java.util.Objects.isNull(other)) {
            if (java.util.Objects.nonNull(other)) {
                return value.length();
            }
        }
        return 0;
    }

    static int guardedByEqualsNull(String value) {
        if (java.util.Objects.equals(null, value)) return 0;
        return value.length();
    }

    static int guardedByStringEqualsNull(String value) {
        if (value.equals(null)) return 0;
        return value.length();
    }

    static int nullableListElement(
            java.util.List<@org.jspecify.annotations.Nullable String> values) {
        return values.get(0).length();
    }

    static java.util.function.Supplier<String> valueSupplier(String value) {
        return () -> value;
    }

    static int derefLambdaNull() {
        return valueSupplier(null).get().length();
    }

    static int directDeref(String value) {
        return value.length();
    }

    static int getPropertyThenDeref(java.util.Properties properties) {
        return properties.getProperty("key").length();
    }

    static void writeVersionedFieldTwice(VersionedFieldHolder holder) {
        holder.value = null;
        holder.value = "safe";
    }

    static String readFieldThenReturn(VersionedFieldHolder holder) {
        return holder.value;
    }

    @RequiresNonNull("value")
    static int derefRequiredField(VersionedFieldHolder holder) {
        return holder.value.length();
    }

    @EnsuresNonNull("value")
    static void initialize(VersionedFieldHolder holder) {
        holder.value = "safe";
    }

    static int callInitializeThenDeref(VersionedFieldHolder holder) {
        initialize(holder);
        return holder.value.length();
    }

    @EnsuresNonNullIf(expression = "value", result = true)
    static boolean fieldPresent(VersionedFieldHolder holder) {
        return holder.value != null;
    }
}

class VersionedFieldHolder {
    String value;
}

class HelperInitHolder {
    @MonotonicNonNull
    String mono;

    @javax.inject.Inject
    String injected;

    String value;

    @EnsuresNonNull("value")
    void init() {
        value = "safe";
    }

    HelperInitHolder() {
        init();
    }

    int readHelperInitialized() {
        return value.length();
    }
}

class UnknownField {
    @UnknownNullness
    String value;
}
