package com.npechecker.diff;

import com.npechecker.model.NpeRisk;
import com.npechecker.model.NpeRisk.RiskVerdict;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 变更前/后差异归因：按「方法 + 解引用指令 + 根因/契约种类」比较新旧风险，
 * 只有新版本新增的路径才计入本次变更引入的风险。
 */
public final class RiskDiffer {

    private RiskDiffer() {}

    public record DiffResult(List<NpeRisk> risks, int introduced, int preExisting, int reduced) {}

    public static DiffResult apply(List<NpeRisk> newRisks, List<NpeRisk> baselineRisks) {
        Set<String> oldKeys = new HashSet<>();
        for (NpeRisk risk : baselineRisks) oldKeys.add(key(risk));

        List<NpeRisk> attributed = new ArrayList<>();
        int introduced = 0;
        int preExisting = 0;
        for (NpeRisk risk : newRisks) {
            boolean existed = oldKeys.contains(key(risk));
            NpeRisk updated = risk.withEvidence(
                    risk.evidence().withAttribution(!existed, existed));
            if (existed) {
                preExisting++;
                if (updated.verdict() == RiskVerdict.CONFIRMED_NPE) {
                    updated = new NpeRisk(
                            updated.method(), updated.sourceFileName(), updated.derefHandle(),
                            updated.lineNumber(), updated.derefInstruction(), updated.initialState(),
                            RiskVerdict.POTENTIAL_NPE, updated.traceChain(),
                            updated.unconditionalDeref(), updated.pathComplexity(), updated.weakEvidence(),
                            updated.redundancyKind(), updated.contractKind(), updated.findingType(),
                            updated.rootCause(), updated.valueUnconditionallyDereferenced(),
                            updated.nullSourceEvidence(), updated.doomedEvidence(), updated.derefEvidence(),
                            updated.warningProperties(), 0, updated.evidence());
                    updated = updated.withEvidence(updated.evidence().withAttribution(false, true));
                }
            } else {
                introduced++;
            }
            attributed.add(updated);
        }

        Set<String> newKeys = new LinkedHashSet<>();
        for (NpeRisk risk : attributed) newKeys.add(key(risk));
        int reduced = 0;
        for (String oldKey : oldKeys) {
            if (!newKeys.contains(oldKey)) reduced++;
        }
        return new DiffResult(List.copyOf(attributed), introduced, preExisting, reduced);
    }

    private static String key(NpeRisk risk) {
        String rootKind = risk.rootCause() != null ? risk.rootCause().kind() : "";
        String rootLocation = risk.rootCause() == null || risk.rootCause().location() == null
                ? "" : risk.rootCause().location().toString();
        String contractKind = risk.contractKind() == null ? "" : risk.contractKind();
        String source = risk.nullSourceEvidence().isEmpty() ? "" : risk.nullSourceEvidence().get(0);
        int position = risk.derefHandle() == null ? -1 : risk.derefHandle().getPosition();
        return risk.method() + "|" + position + "|" + risk.lineNumber() + "|"
                + risk.derefInstruction() + "|" + rootKind + "|" + rootLocation + "|"
                + contractKind + "|" + source;
    }
}
