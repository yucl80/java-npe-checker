package com.npechecker.callgraph;

import com.npechecker.model.MethodSignature;

/**
 * 外部提供的一条 caller -> callee 调用边。
 */
public record CallEdge(
        String callerClass,
        String callerMethod,
        String callerDescriptor,
        String calleeClass,
        String calleeMethod,
        String calleeDescriptor,
        Integer callSiteLine,
        Integer callSiteOrdinal
) {
    public CallEdge {
        requireText(callerClass, "callerClass");
        requireText(callerMethod, "callerMethod");
        requireText(callerDescriptor, "callerDescriptor");
        requireText(calleeClass, "calleeClass");
        requireText(calleeMethod, "calleeMethod");
        requireText(calleeDescriptor, "calleeDescriptor");
        if (callSiteLine != null && callSiteLine <= 0) {
            throw new IllegalArgumentException("调用边字段 callSiteLine 必须大于 0");
        }
        if (callSiteOrdinal != null && callSiteOrdinal < 0) {
            throw new IllegalArgumentException("调用边字段 callSiteOrdinal 不能为负数");
        }
    }

    public CallEdge(String callerClass,
                    String callerMethod,
                    String callerDescriptor,
                    String calleeClass,
                    String calleeMethod,
                    String calleeDescriptor) {
        this(callerClass, callerMethod, callerDescriptor,
                calleeClass, calleeMethod, calleeDescriptor, null, null);
    }

    public MethodSignature caller() {
        return new MethodSignature(callerClass, callerMethod, callerDescriptor);
    }

    public MethodSignature callee() {
        return new MethodSignature(calleeClass, calleeMethod, calleeDescriptor);
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("调用边字段不能为空: " + field);
        }
    }
}
