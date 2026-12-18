package com.npechecker.analysis;

import com.npechecker.model.NpeRisk;
import com.npechecker.model.NpeRisk.FindingType;
import com.npechecker.model.NpeRisk.RiskVerdict;

/**
 * 核心 NPE 结论筛选：只接受确定为空后解引用。
 */
public final class DefiniteNullDereferenceDetector {

    private DefiniteNullDereferenceDetector() {}

    public static boolean isCoreFinding(NpeRisk risk) {
        return risk != null
                && (risk.findingType() == FindingType.DEFINITE_NPE
                || risk.verdict() == RiskVerdict.CONFIRMED_NPE);
    }
}
