package com.npechecker;

import com.npechecker.analysis.InterProceduralBackwardTracer;
import com.npechecker.analysis.IntraProceduralNullAnalyzer;
import com.npechecker.analysis.NullnessSummaryDatabase;
import com.npechecker.analysis.SuppressionChecker;
import com.npechecker.analysis.IntraProceduralNullAnalyzer.ContractViolationCandidate;
import com.npechecker.analysis.IntraProceduralNullAnalyzer.DerefCandidate;
import com.npechecker.analysis.IntraProceduralNullAnalyzer.RedundantCheckCandidate;
import com.npechecker.callgraph.CallGraphBuilder;
import com.npechecker.diff.DiffMapper;
import com.npechecker.diff.DiffMapper.ChangedMethodDetail;
import com.npechecker.model.MethodSignature.MethodContext;
import com.npechecker.model.NpeRisk;
import com.npechecker.model.NpeRisk.RiskVerdict;
import com.npechecker.report.NpeRiskReporter;

import java.io.PrintStream;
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
        Path diffFile = null;
        boolean failOnRisk = false;
        boolean failOnUnvalidated = false;
        String reportFormat = "text";
        Map<String, Set<Integer>> explicitChanges = new LinkedHashMap<>();

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--help", "-h" -> {
                    printUsage(err);
                    return 0;
                }
                case "--classes" -> classesPath = Path.of(requireValue(args, ++i, "--classes"));
                case "--diff" -> diffFile = Path.of(requireValue(args, ++i, "--diff"));
                case "--changes" -> parseExplicitChanges(
                        requireValue(args, ++i, "--changes"), explicitChanges);
                case "--fail-on-risk" -> failOnRisk = true;
                case "--fail-on-unvalidated" -> failOnUnvalidated = true;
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

        PrintStream progress = reportFormat.equals("text") ? out : err;

        // 第 1 步：构建函数调用链
        CallGraphBuilder cg = new CallGraphBuilder();
        cg.scanPath(classesPath);
        progress.println("[Step 1] 调用图构建完成，已索引方法数: " + cg.getAllMethods().size());

        // 第 2 步：获取变更的函数详情
        DiffMapper diffMapper = new DiffMapper();
        Map<String, Set<Integer>> changedLinesByClass = (diffFile != null)
                ? diffMapper.parseUnifiedDiff(diffFile)
                : explicitChanges;
        List<ChangedMethodDetail> changedMethods = diffMapper.mapChangesToMethods(cg, changedLinesByClass);
        progress.println("[Step 2] 映射到变更函数数: " + changedMethods.size());
        if (changedMethods.isEmpty()) {
            err.println("警告: 没有变更行映射到已扫描的方法，请检查类名、行号及 LineNumberTable。");
            if (failOnRisk) {
                return 3;
            }
        }

        // 第 3 & 4 步：变更点空指针风险识别 + 沿调用链逆向追踪
        IntraProceduralNullAnalyzer intra = new IntraProceduralNullAnalyzer(cg);
        NullnessSummaryDatabase summaries = new NullnessSummaryDatabase(cg, intra);
        progress.println("[Step 2.5] 空值摘要库完成，可空返回=" + summaries.nullableReturnCount()
                + "，必然解引用形参=" + summaries.alwaysDereferencedParamCount());
        InterProceduralBackwardTracer tracer =
                new InterProceduralBackwardTracer(cg, intra, 8, summaries);

        List<NpeRisk> allRisks = new ArrayList<>();
        for (ChangedMethodDetail detail : changedMethods) {
            List<DerefCandidate> candidates = intra.findDereferenceRisks(detail.methodContext(), detail.changedHandles());
            for (DerefCandidate candidate : candidates) {
                NpeRisk risk = tracer.traceRisk(detail.methodContext(), candidate);
                allRisks.add(risk);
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

    private static void printTextRisks(List<NpeRisk> allRisks, PrintStream out) {
        for (NpeRisk risk : allRisks) {
            if (risk.verdict() == RiskVerdict.SAFE) {
                out.printf("[SAFE] %s line %d (%s) -> 上游已保证非空%n",
                        risk.method(), risk.lineNumber(), risk.derefInstruction());
            } else {
                out.printf("[%s] %s line %d | 指令: %s | 初始状态: %s%n",
                        risk.verdict(), risk.method(), risk.lineNumber(),
                        risk.derefInstruction(), risk.initialState());
            }
            for (String step : risk.traceChain()) {
                out.println("    " + step);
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
        err.println("用法: --classes <dir|jar> (--diff <git.diff> | --changes <Class:line1,line2>)");
        err.println("选项: --help, -h, --fail-on-risk, --fail-on-unvalidated, --format <text|json|sarif>");
    }
}
