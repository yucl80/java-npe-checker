package com.npechecker.demo;

/**
 * 测试靶标类：覆盖上游传 null、上游赋非空、本地判空、未初始化字段等场景。
 */
public class SampleTarget {

    private String initializedInCtor;
    private String uninitializedField;

    public SampleTarget() {
        this.initializedInCtor = "ready";
    }

    public void entryBadCall() {
        processRiskyParam(null); // 上游明确传入 null
    }

    public void entryGoodCall() {
        processSafeParam("hello"); // 上游传入非空常量
    }

    public int processRiskyParam(String s) {
        return s.length(); // 变更点1：未判空，且上游传入 null -> CONFIRMED_NPE
    }

    public int processRiskyParam(String s, String unused) {
        return s.length();
    }

    public int processSafeParam(String s) {
        return s.length(); // 变更点2：上游传入非空 -> SAFE
    }

    public int processWithGuard(String s) {
        if (s == null) {
            return 0;
        }
        return s.length(); // 变更点3：经 IFNULL 路径精化 -> SAFE
    }

    public int readFields() {
        int a = initializedInCtor.length();  // 变更点4：构造函数已赋值 -> SAFE
        int b = uninitializedField.length(); // 变更点5：未赋值 -> CONFIRMED_NPE
        return a + b;
    }
}
