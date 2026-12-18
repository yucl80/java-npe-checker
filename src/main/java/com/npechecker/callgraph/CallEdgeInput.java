package com.npechecker.callgraph;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 外部调用边输入。只描述 caller -> callee 关系，不包含方法摘要或调用点行号。
 */
public record CallEdgeInput(List<CallEdge> edges) {
    private static final Pattern STRING_FIELD = Pattern.compile("\"([^\"]+)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
    private static final Pattern CALL_SITE_LINE = Pattern.compile("\"callSiteLine\"\\s*:\\s*\"?(-?\\d+)\"?");
    private static final Pattern CALL_SITE_ORDINAL = Pattern.compile("\"callSiteOrdinal\"\\s*:\\s*\"?(-?\\d+)\"?");
    private static final List<String> REQUIRED_FIELDS = List.of(
            "callerClass", "callerMethod", "callerDescriptor",
            "calleeClass", "calleeMethod", "calleeDescriptor");

    public CallEdgeInput {
        edges = List.copyOf(Objects.requireNonNull(edges, "edges"));
    }

    public static CallEdgeInput empty() {
        return new CallEdgeInput(List.of());
    }

    public String toJson() {
        String body = edges.stream()
                .map(CallEdgeInput::renderEdge)
                .collect(Collectors.joining(","));
        return "{\"edges\":[" + body + "]}";
    }

    private static String renderEdge(CallEdge edge) {
        String body = "{\"callerClass\":" + quote(edge.callerClass())
                + ",\"callerMethod\":" + quote(edge.callerMethod())
                + ",\"callerDescriptor\":" + quote(edge.callerDescriptor())
                + ",\"calleeClass\":" + quote(edge.calleeClass())
                + ",\"calleeMethod\":" + quote(edge.calleeMethod())
                + ",\"calleeDescriptor\":" + quote(edge.calleeDescriptor());
        if (edge.callSiteLine() != null) {
            body += ",\"callSiteLine\":" + edge.callSiteLine();
        }
        if (edge.callSiteOrdinal() != null) {
            body += ",\"callSiteOrdinal\":" + edge.callSiteOrdinal();
        }
        return body + "}";
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    public static CallEdgeInput fromJson(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("调用边 JSON 不能为空");
        }
        String text = json.strip();
        if (!text.startsWith("{") || !text.endsWith("}")) {
            throw new IllegalArgumentException("调用边 JSON 必须是单个对象");
        }

        int edgesKey = text.indexOf("\"edges\"");
        if (edgesKey < 0) {
            throw new IllegalArgumentException("调用边 JSON 缺少 edges 字段");
        }
        int colon = text.indexOf(':', edgesKey + 7);
        if (colon < 0) {
            throw new IllegalArgumentException("调用边 JSON 的 edges 字段缺少冒号");
        }
        int arrayStart = text.indexOf('[', colon + 1);
        if (arrayStart < 0 || !text.substring(colon + 1, arrayStart).isBlank()) {
            throw new IllegalArgumentException("调用边 JSON 的 edges 必须是数组");
        }
        int arrayEnd = matchingBracket(text, arrayStart);
        if (arrayEnd < 0) {
            throw new IllegalArgumentException("调用边 JSON 的 edges 数组未闭合");
        }
        String tail = text.substring(arrayEnd + 1).strip();
        if (!tail.isEmpty() && !tail.equals("}")) {
            throw new IllegalArgumentException("调用边 JSON 对象后存在多余内容");
        }

        List<CallEdge> edges = new ArrayList<>();
        for (String element : splitTopLevel(text.substring(arrayStart + 1, arrayEnd))) {
            String object = element.strip();
            if (object.isEmpty()) {
                throw new IllegalArgumentException("调用边数组存在空元素或尾随逗号");
            }
            if (!object.startsWith("{") || !object.endsWith("}")) {
                throw new IllegalArgumentException("调用边必须是 JSON 对象: " + object);
            }
            Map<String, String> fields = new LinkedHashMap<>();
            Matcher matcher = STRING_FIELD.matcher(object);
            while (matcher.find()) {
                fields.put(matcher.group(1), matcher.group(2));
            }
            for (String field : REQUIRED_FIELDS) {
                if (!fields.containsKey(field) || unescape(fields.get(field)).isBlank()) {
                    throw new IllegalArgumentException("调用边缺少或存在空字段: " + field + " -> " + object);
                }
            }
            CallEdge edge = new CallEdge(
                    unescape(fields.get("callerClass")),
                    unescape(fields.get("callerMethod")),
                    unescape(fields.get("callerDescriptor")),
                    unescape(fields.get("calleeClass")),
                    unescape(fields.get("calleeMethod")),
                    unescape(fields.get("calleeDescriptor")),
                    parseOptionalInt(object, "callSiteLine"),
                    parseOptionalInt(object, "callSiteOrdinal"));
            if (edges.contains(edge)) {
                throw new IllegalArgumentException("调用边存在重复条目: " + edge);
            }
            edges.add(edge);
        }
        return new CallEdgeInput(edges);
    }

    private static Integer parseOptionalInt(String object, String field) {
        Pattern present = Pattern.compile("\"" + Pattern.quote(field) + "\"\\s*:");
        if (!present.matcher(object).find()) return null;
        Pattern valuePattern = field.equals("callSiteLine") ? CALL_SITE_LINE : CALL_SITE_ORDINAL;
        Matcher matcher = valuePattern.matcher(object);
        if (!matcher.find()) {
            throw new IllegalArgumentException("调用边字段 " + field + " 必须是整数: " + object);
        }
        try {
            return Integer.valueOf(matcher.group(1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("调用边字段 " + field + " 超出整数范围: " + object, e);
        }
    }

    private static int matchingBracket(String text, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') inString = true;
            else if (c == '[') depth++;
            else if (c == ']') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static List<String> splitTopLevel(String array) {
        if (array.isBlank()) return List.of();
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < array.length(); i++) {
            char c = array.charAt(i);
            if (inString) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') inString = true;
            else if (c == '{' || c == '[') depth++;
            else if (c == '}' || c == ']') depth--;
            else if (c == ',' && depth == 0) {
                parts.add(array.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(array.substring(start));
        return parts;
    }

    private static String unescape(String value) {
        StringBuilder result = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\\' || i + 1 >= value.length()) {
                result.append(c);
                continue;
            }
            char next = value.charAt(++i);
            switch (next) {
                case '"' -> result.append('"');
                case '\\' -> result.append('\\');
                case '/' -> result.append('/');
                case 'b' -> result.append('\b');
                case 'f' -> result.append('\f');
                case 'n' -> result.append('\n');
                case 'r' -> result.append('\r');
                case 't' -> result.append('\t');
                default -> {
                    result.append('\\');
                    result.append(next);
                }
            }
        }
        return result.toString();
    }
}
