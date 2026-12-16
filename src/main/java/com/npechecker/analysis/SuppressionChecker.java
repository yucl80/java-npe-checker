package com.npechecker.analysis;

import com.npechecker.model.MethodSignature.MethodContext;
import com.npechecker.model.NpeRisk;
import com.npechecker.report.NpeRiskReporter;
import org.apache.bcel.classfile.AnnotationEntry;
import org.apache.bcel.classfile.ArrayElementValue;
import org.apache.bcel.classfile.ElementValue;
import org.apache.bcel.classfile.ElementValuePair;

import java.util.ArrayList;
import java.util.List;

/**
 * FindBugs 风格抑制：支持方法/类上的 @SuppressFBWarnings 与 @SuppressWarnings。
 * 匹配范围包括完整规则 ID、NP/RCN/ALL 类别和 verdict 名称。
 */
public final class SuppressionChecker {

    private static final String SUPPRESS_FB_WARNINGS =
            "edu.umd.cs.findbugs.annotations.SuppressFBWarnings";
    private static final String SUPPRESS_WARNINGS = "java.lang.SuppressWarnings";

    private SuppressionChecker() {}

    public static boolean isSuppressed(MethodContext context, NpeRisk risk) {
        if (context == null) return false;
        String ruleId = NpeRiskReporter.ruleId(risk);
        return isSuppressedBy(context.getMethod().getAnnotationEntries(), ruleId, risk)
                || isSuppressedBy(context.getJavaClass().getAnnotationEntries(), ruleId, risk);
    }

    private static boolean isSuppressedBy(AnnotationEntry[] entries, String ruleId, NpeRisk risk) {
        for (AnnotationEntry entry : entries) {
            String type = normalizeClassName(entry.getAnnotationType());
            if (!SUPPRESS_FB_WARNINGS.equals(type) && !SUPPRESS_WARNINGS.equals(type)) continue;
            for (ElementValuePair pair : entry.getElementValuePairs()) {
                for (String pattern : stringValues(pair.getValue())) {
                    if (matches(pattern, ruleId, risk)) return true;
                }
            }
        }
        return false;
    }

    private static String normalizeClassName(String descriptor) {
        String name = descriptor.trim();
        if (name.startsWith("L") && name.endsWith(";")) {
            name = name.substring(1, name.length() - 1);
        }
        return name.replace('/', '.');
    }

    private static List<String> stringValues(ElementValue value) {
        List<String> values = new ArrayList<>();
        if (value instanceof ArrayElementValue array) {
            for (ElementValue element : array.getElementValuesArray()) {
                values.add(element.stringifyValue());
            }
        } else {
            values.add(value.stringifyValue());
        }
        return values;
    }

    private static boolean matches(String pattern, String ruleId, NpeRisk risk) {
        if (pattern == null || pattern.isBlank()) return false;
        String trimmed = pattern.trim();
        if (trimmed.equals(ruleId)) return true;
        if (trimmed.equals(risk.verdict().name())) return true;
        if (trimmed.equalsIgnoreCase("ALL")) return true;
        if (trimmed.equalsIgnoreCase("NP") && ruleId.startsWith("NP_")) return true;
        return trimmed.equalsIgnoreCase("RCN") && ruleId.startsWith("RCN_");
    }
}
