package com.npechecker;

import com.npechecker.analysis.InterProceduralBackwardTracer;
import com.npechecker.analysis.IntraProceduralNullAnalyzer;
import com.npechecker.analysis.JsonLibraryNullnessModelProvider;
import com.npechecker.analysis.LibraryNullnessModels;
import com.npechecker.analysis.NullnessAnnotationInferrer;
import com.npechecker.analysis.NullnessSummaryCache;
import com.npechecker.analysis.NullnessSummaryDatabase;
import com.npechecker.analysis.SuppressionChecker;
import com.npechecker.analysis.IntraProceduralNullAnalyzer.ContractViolationCandidate;
import com.npechecker.analysis.IntraProceduralNullAnalyzer.DerefCandidate;
import com.npechecker.analysis.IntraProceduralNullAnalyzer.RedundantCheckCandidate;
import com.npechecker.callgraph.CallEdge;
import com.npechecker.callgraph.CallEdgeInput;
import com.npechecker.callgraph.CallGraphBuilder;
import com.npechecker.callgraph.JsonCallEdgeProvider;
import com.npechecker.diff.ChangedMethodResolver;
import com.npechecker.diff.DiffMapper;
import com.npechecker.diff.DiffMapper.ChangedMethodDetail;
import com.npechecker.diff.GitDiffParser;
import com.npechecker.diff.RiskDiffer;
import com.npechecker.model.MethodSignature.MethodContext;
import com.npechecker.model.NpeRisk;
import com.npechecker.model.NpeRisk.RiskVerdict;
import com.npechecker.report.NpeRiskReporter;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * 基于 Apache BCEL 的增量空指针静态检查入口。
 *
 * 用法示例：
 *   java -cp ... com.npechecker.NpeCheckerMain --classes target/classes --diff changes.diff
 *   java -cp ... com.npechecker.NpeCheckerMain --classes target/test-classes --changes com.npechecker.demo.SampleTarget:24,28,35,40
 */
public class NpeCheckerMain {

    public static void main(String[] args) throws Exception {
        int exitCode;
        try {
            exitCode = run(args, System.out, System.err);
        } catch (IllegalArgumentException e) {
            System.err.println("错误: " + e.getMessage());
            exitCode = 1;
        }
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    static int run(String[] args, PrintStream out, PrintStream err) throws Exception {
        Path classesPath = null;
        Path baselinePath = null;
        Path diffFile = null;
        Path callEdgesFile = null;
        Path summaryCachePath = null;
        Path suggestAnnotationsFile = null;
        List<Path> libraryModelFiles = new ArrayList<>();
        boolean failOnRisk = false;
        boolean failOnUnvalidated = false;
        boolean changeAnchor = true;
        String reportFormat = "text";
        Map<String, Set<Integer>> explicitChanges = new LinkedHashMap<>();

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--help", "-h" -> {
                    printUsage(err);
                    return 0;
                }
                case "--classes" -> classesPath = Path.of(requireValue(args, ++i, "--classes"));
                case "--baseline" -> baselinePath = Path.of(requireValue(args, ++i, "--baseline"));
                case "--diff" -> diffFile = Path.of(requireValue(args, ++i, "--diff"));
                case "--call-edges" -> callEdgesFile = Path.of(requireValue(args, ++i, "--call-edges"));
                case "--library-model" -> libraryModelFiles.add(
                        Path.of(requireValue(args, ++i, "--library-model")));
                case "--summary-cache" -> summaryCachePath =
                        Path.of(requireValue(args, ++i, "--summary-cache"));
                case "--suggest-annotations" -> suggestAnnotationsFile =
                        Path.of(requireValue(args, ++i, "--suggest-annotations"));
                case "--changes" -> parseExplicitChanges(
                        requireValue(args, ++i, "--changes"), explicitChanges);
                case "--fail-on-risk" -> failOnRisk = true;
                case "--fail-on-unvalidated" -> failOnUnvalidated = true;
                case "--no-change-anchor" -> changeAnchor = false;
                case "--format" -> reportFormat = parseReportFormat(
                        requireValue(args, ++i, "--format"));
                default -> throw new IllegalArgumentException("未知参数: " + args[i]);
            }
        }

        if (classesPath == null || (diffFile == null && explicitChanges.isEmpty())) {
            printUsage(err);
            return 1;
        }
        if (diffFile != null && !explicitChanges.isEmpty()) {
            throw new IllegalArgumentException("--diff 和 --changes 不能同时使用");
        }
        if (!Files.exists(classesPath)
                || (!Files.isDirectory(classesPath)
                && !classesPath.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))) {
            throw new IllegalArgumentException("--classes 必须指向存在的目录或 JAR 文件: " + classesPath);
        }
        if (diffFile != null && !Files.isRegularFile(diffFile)) {
            throw new IllegalArgumentException("--diff 必须指向存在的文件: " + diffFile);
        }
        if (baselinePath != null && (!Files.exists(baselinePath)
                || (!Files.isDirectory(baselinePath)
                && !baselinePath.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")))) {
            throw new IllegalArgumentException("--baseline 必须指向存在的目录或 JAR 文件: " + baselinePath);
        }
        if (callEdgesFile != null && !Files.isRegularFile(callEdgesFile)) {
            throw new IllegalArgumentException("--call-edges 必须指向存在的文件: " + callEdgesFile);
        }
        for (Path modelFile : libraryModelFiles) {
            if (!Files.isRegularFile(modelFile)) {
                throw new IllegalArgumentException("--library-model 必须指向存在的文件: " + modelFile);
            }
        }

        PrintStream progress = reportFormat.equals("text") ? out : err;

        LibraryNullnessModels libraryModels = JsonLibraryNullnessModelProvider.loadDefault();
        for (Path modelFile : libraryModelFiles) {
            libraryModels = libraryModels.merge(new JsonLibraryNullnessModelProvider(modelFile).load());
        }
        progress.println("[Step 0] 库空值模型加载完成，方法数: " + libraryModels.rules().size());

        // 第 1 步：索引 class，并加载外部调用边
        CallGraphBuilder cg = new CallGraphBuilder();
        cg.scanPath(classesPath);
        CallEdgeInput callEdges = (callEdgesFile != null)
                ? new JsonCallEdgeProvider(callEdgesFile).load()
                : CallEdgeInput.empty();
        if (callEdgesFile == null) {
            err.println("警告: 未提供 --call-edges，跨函数回溯将缺少调用边。");
        }
        int resolvedCallSites = cg.applyCallEdges(callEdges);
        List<CallEdge> unresolvedEdges = cg.getUnresolvedCallEdges();
        if (!unresolvedEdges.isEmpty()) {
            err.println("警告: " + unresolvedEdges.size() + " 条外部调用边未能在 caller 字节码中定位调用点，"
                    + "这些边不会参与反向追踪，例如: " + unresolvedEdges.get(0));
        }
        for (String warning : cg.getTypeMismatchWarnings()) {
            err.println("警告: " + warning);
        }
        progress.println("[Step 1] class 索引完成，已索引方法数: " + cg.getAllMethods().size()
                + "，外部调用边=" + callEdges.edges().size()
                + "，已定位调用点=" + resolvedCallSites
                + "，未定位调用点=" + unresolvedEdges.size());

        if (suggestAnnotationsFile != null) {
            IntraProceduralNullAnalyzer inferenceAnalyzer =
                    new IntraProceduralNullAnalyzer(cg, libraryModels);
            NullnessAnnotationInferrer inferrer =
                    new NullnessAnnotationInferrer(cg, inferenceAnalyzer);
            var suggestions = inferrer.infer();
            inferrer.write(suggestAnnotationsFile, suggestions);
            progress.println("[Step 1.5] 已写入空值注解建议: " + suggestions.size()
                    + " -> " + suggestAnnotationsFile);
        }

        // 第 2 步：获取变更的函数详情
        GitDiffParser.DiffResult diffResult = (diffFile != null)
                ? new GitDiffParser().parse(diffFile)
                : GitDiffParser.DiffResult.fromLines(explicitChanges);
        List<ChangedMethodDetail> changedMethods = ChangedMethodResolver.resolve(cg, diffResult);
        progress.println("[Step 2] 映射到变更函数数: " + changedMethods.size());
        if (changedMethods.isEmpty()) {
            err.println("警告: 没有变更行映射到已扫描的方法，请检查类名、行号及 LineNumberTable。");
            if (failOnRisk) {
                return 3;
            }
        }

        // 第 3 & 4 步：变更点空指针风险识别 + 沿调用链逆向追踪
        List<NpeRisk> allRisks = analyzeRisks(
                cg, classesPath, changedMethods, changeAnchor, progress, libraryModels, summaryCachePath);

        if (baselinePath != null) {
            CallGraphBuilder baselineCg = new CallGraphBuilder();
            baselineCg.scanPath(baselinePath);
            baselineCg.applyCallEdges(callEdges);
            List<ChangedMethodDetail> baselineMethods = allMethodDetails(baselineCg);
            List<NpeRisk> baselineRisks = analyzeRisks(
                    baselineCg, baselinePath, baselineMethods, false, progress, libraryModels, null);
            RiskDiffer.DiffResult diff = RiskDiffer.apply(allRisks, baselineRisks);
            allRisks = new ArrayList<>(diff.risks());
            progress.println("[Step 3.5] 变更归因: 新增=" + diff.introduced()
                    + "，历史存在=" + diff.preExisting() + "，已消除=" + diff.reduced());
        }

        int beforeSuppression = allRisks.size();
        allRisks.removeIf(risk -> {
            MethodContext context = cg.getMethodContext(risk.method());
            return context != null && SuppressionChecker.isSuppressed(context, risk);
        });
        if (allRisks.size() != beforeSuppression) {
            progress.println("[Step 4.5] 注解抑制移除 " + (beforeSuppression - allRisks.size()) + " 条结论");
        }

        if (reportFormat.equals("json")) {
            out.println(NpeRiskReporter.renderJson(allRisks));
        } else if (reportFormat.equals("sarif")) {
            out.println(NpeRiskReporter.renderSarif(allRisks));
        } else {
            out.println("\n================ 检查结果 ================");
            if (allRisks.isEmpty()) {
                out.println("未在变更点发现潜在空指针风险。");
                return 0;
            }
            printTextRisks(allRisks, out);
        }

        boolean finalFailOnUnvalidated = failOnUnvalidated;
        if (failOnRisk && allRisks.stream().anyMatch(risk ->
                risk.verdict() == RiskVerdict.CONFIRMED_NPE
                        || risk.verdict() == RiskVerdict.POTENTIAL_NPE
                        || (finalFailOnUnvalidated && risk.verdict() == RiskVerdict.UNVALIDATED_INPUT))) {
            return 2;
        }
        return 0;
    }

    private static List<NpeRisk> analyzeRisks(CallGraphBuilder cg,
                                              Path classesPath,
                                              List<ChangedMethodDetail> changedMethods,
                                              boolean changeAnchor,
                                              PrintStream progress,
                                              LibraryNullnessModels libraryModels,
                                              Path summaryCachePath) {
        IntraProceduralNullAnalyzer intra = new IntraProceduralNullAnalyzer(cg, libraryModels);
        NullnessSummaryDatabase summaries;
        if (summaryCachePath == null) {
            summaries = new NullnessSummaryDatabase(cg, intra);
        } else {
            String fingerprint = NullnessSummaryCache.fingerprint(classesPath);
            NullnessSummaryCache cache = NullnessSummaryCache.load(summaryCachePath, fingerprint);
            summaries = new NullnessSummaryDatabase(cg, intra, cache, fingerprint);
            summaries.toCache(fingerprint).save(summaryCachePath);
        }
        progress.println("[Step 2.5] 空值摘要库完成，可空返回=" + summaries.nullableReturnCount()
                + "，必然解引用形参=" + summaries.alwaysDereferencedParamCount());
        InterProceduralBackwardTracer tracer =
                new InterProceduralBackwardTracer(cg, intra, 8, summaries);

        List<NpeRisk> allRisks = new ArrayList<>();
        for (ChangedMethodDetail detail : changedMethods) {
            List<DerefCandidate> candidates = changeAnchor
                    ? intra.findDereferenceRisks(detail.methodContext(), detail)
                    : intra.findDereferenceRisks(detail.methodContext(), detail.changedHandles());
            for (DerefCandidate candidate : candidates) {
                allRisks.add(tracer.traceRisk(detail.methodContext(), candidate));
            }
            for (RedundantCheckCandidate check
                    : intra.findRedundantNullChecks(detail.methodContext(), detail.changedHandles())) {
                allRisks.add(new NpeRisk(detail.methodContext().getSignature(),
                        detail.methodContext().getJavaClass().getSourceFileName(),
                        check.handle(), check.lineNumber(), check.instructionText(),
                        RiskVerdict.REDUNDANT_NULL_CHECK, check.kind()));
            }
            for (ContractViolationCandidate violation
                    : intra.findContractViolations(detail.methodContext(), detail.changedHandles())) {
                allRisks.add(new NpeRisk(detail.methodContext().getSignature(),
                        detail.methodContext().getJavaClass().getSourceFileName(),
                        violation.handle(), violation.lineNumber(), violation.instructionText(),
                        RiskVerdict.CONTRACT_VIOLATION, null, violation.kind()));
            }
            for (ContractViolationCandidate mismatch
                    : intra.findParameterAnnotationMismatches(
                            detail.methodContext(), detail.changedHandles(), summaries)) {
                allRisks.add(new NpeRisk(detail.methodContext().getSignature(),
                        detail.methodContext().getJavaClass().getSourceFileName(),
                        mismatch.handle(), mismatch.lineNumber(), mismatch.instructionText(),
                        RiskVerdict.CONTRACT_VIOLATION, null, mismatch.kind()));
            }
            for (ContractViolationCandidate unwritten
                    : intra.findUnwrittenFieldReads(
                            detail.methodContext(), detail.changedHandles(), summaries)) {
                allRisks.add(new NpeRisk(detail.methodContext().getSignature(),
                        detail.methodContext().getJavaClass().getSourceFileName(),
                        unwritten.handle(), unwritten.lineNumber(), unwritten.instructionText(),
                        RiskVerdict.CONTRACT_VIOLATION, null, unwritten.kind()));
            }
            for (ContractViolationCandidate override
                    : intra.findOverrideContractMismatches(
                            detail.methodContext(), detail.changedHandles())) {
                allRisks.add(new NpeRisk(detail.methodContext().getSignature(),
                        detail.methodContext().getJavaClass().getSourceFileName(),
                        override.handle(), override.lineNumber(), override.instructionText(),
                        RiskVerdict.CONTRACT_VIOLATION, null, override.kind()));
            }
            for (ContractViolationCandidate equalsIssue
                    : intra.findEqualsNullHandlingIssues(
                            detail.methodContext(), detail.changedHandles())) {
                allRisks.add(new NpeRisk(detail.methodContext().getSignature(),
                        detail.methodContext().getJavaClass().getSourceFileName(),
                        equalsIssue.handle(), equalsIssue.lineNumber(), equalsIssue.instructionText(),
                        RiskVerdict.CONTRACT_VIOLATION, null, equalsIssue.kind()));
            }
            for (ContractViolationCandidate nullParam
                    : intra.findNullParamDerefs(
                            detail.methodContext(), detail.changedHandles(), summaries)) {
                allRisks.add(new NpeRisk(detail.methodContext().getSignature(),
                        detail.methodContext().getJavaClass().getSourceFileName(),
                        nullParam.handle(), nullParam.lineNumber(), nullParam.instructionText(),
                        RiskVerdict.CONTRACT_VIOLATION, null, nullParam.kind()));
            }
        }
        return allRisks;
    }

    private static List<ChangedMethodDetail> allMethodDetails(CallGraphBuilder cg) {
        List<ChangedMethodDetail> details = new ArrayList<>();
        for (MethodContext method : cg.getAllMethods().values()) {
            Set<org.apache.bcel.generic.InstructionHandle> handles = new LinkedHashSet<>();
            if (method.getInstructionList() != null) {
                handles.addAll(Arrays.asList(method.getInstructionList().getInstructionHandles()));
            }
            if (handles.isEmpty()) continue;
            details.add(new ChangedMethodDetail(method, handles, Set.of(), true,
                    DiffMapper.classify(method, handles)));
        }
        return details;
    }

    private static void printTextRisks(List<NpeRisk> allRisks, PrintStream out) {
        for (NpeRisk risk : allRisks) {
            String location = risk.lineNumber() > 0
                    ? "line " + risk.lineNumber()
                    : "method-level";
            if (risk.verdict() == RiskVerdict.SAFE) {
                out.printf("[SAFE] %s %s (%s) -> 上游已保证非空%n",
                        risk.method(), location, risk.derefInstruction());
            } else {
                out.printf("[%s] %s %s | 指令: %s | 初始状态: %s%n",
                        risk.verdict(), risk.method(), location,
                        risk.derefInstruction(), risk.initialState());
            }
            if (risk.evidence().preExisting()) {
                out.println("    归因: 变更前已存在，不计入本次引入风险");
            } else if (risk.evidence().changeIntroduced()) {
                out.println("    归因: 本次变更引入");
            }
            if (risk.rootCause() != null) {
                var rootLocation = risk.rootCause().location();
                String rootPosition = rootLocation.line() != null
                        ? rootLocation.file() + ":" + rootLocation.line()
                        : rootLocation.file() + ":" + rootLocation.method();
                out.printf("    根因: %s @ %s [%s]%n",
                        risk.rootCause().kind(), rootPosition, rootLocation.accuracy());
            }
            for (String step : risk.traceChain()) {
                out.println("    " + step);
            }
            if (!risk.evidence().propagationPath().isEmpty()) {
                out.println("    传播路径:");
                risk.evidence().propagationPath().forEach(step -> out.println("      - "
                        + step.kind() + " @ " + step.location()
                        + (step.line() == null ? "" : ":" + step.line()) + " [" + step.state() + "]"));
            }
            if (!risk.evidence().triggerConditions().isEmpty()) {
                out.println("    触发条件: " + risk.evidence().triggerConditions().stream()
                        .map(com.npechecker.model.RiskEvidence.Step::kind)
                        .distinct().collect(java.util.stream.Collectors.joining(", ")));
            }
            if (!risk.evidence().callChain().isEmpty()) {
                out.println("    调用链: " + String.join(" -> ", risk.evidence().callChain()));
            }
        }
    }

    static void parseExplicitChanges(String spec, Map<String, Set<Integer>> out) {
        String[] parts = spec.split(":", 2);
        if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            throw new IllegalArgumentException("--changes 格式应为 ClassName:line1,line2");
        }
        Set<Integer> parsedLines = new LinkedHashSet<>();
        for (String num : parts[1].split(",", -1)) {
            try {
                int line = Integer.parseInt(num.trim());
                if (line <= 0) {
                    throw new IllegalArgumentException("变更行号必须大于 0: " + num);
                }
                parsedLines.add(line);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("无效的变更行号: " + num, e);
            }
        }
        out.computeIfAbsent(parts[0].trim(), ignored -> new LinkedHashSet<>()).addAll(parsedLines);
    }

    static String requireValue(String[] args, int index, String option) {
        if (index >= args.length || args[index].startsWith("--")) {
            throw new IllegalArgumentException("参数 " + option + " 缺少值");
        }
        return args[index];
    }

    static String parseReportFormat(String value) {
        String normalized = value.toLowerCase(Locale.ROOT);
        if (!Set.of("text", "json", "sarif").contains(normalized)) {
            throw new IllegalArgumentException("--format 仅支持 text、json 或 sarif: " + value);
        }
        return normalized;
    }

    private static void printUsage(PrintStream err) {
        String text = "用法: --classes <dir|jar> (--diff <git.diff> | --changes <Class:line1,line2>)"
                + " [--call-edges <edges.json>] [--library-model <model.json>]"
                + " [--summary-cache <dir>] [--suggest-annotations <file>] [--baseline <dir|jar>]\n"
                + "选项: --help, -h, --fail-on-risk, --fail-on-unvalidated, --format <text|json|sarif>,\n"
                + "      --no-change-anchor\n";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        err.write(bytes, 0, bytes.length);
        err.flush();
    }
}
