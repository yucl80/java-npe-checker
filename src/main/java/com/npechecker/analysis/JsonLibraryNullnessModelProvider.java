package com.npechecker.analysis;

import com.npechecker.model.MethodSignature;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 从 JSON 文件读取库空值模型。 */
public final class JsonLibraryNullnessModelProvider {

    private static final Pattern STRING_FIELD =
            Pattern.compile("\"([^\"]+)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
    private static final Pattern INT_ARRAY_FIELD =
            Pattern.compile("\"([^\"]+)\"\\s*:\\s*\\[([^\\]]*)\\]");

    private final Path file;

    public JsonLibraryNullnessModelProvider(Path file) {
        this.file = Objects.requireNonNull(file, "file");
    }

    public LibraryNullnessModels load() {
        try {
            return fromJson(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalArgumentException("无法读取库空值模型文件: " + file, e);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("库空值模型格式错误: " + file + " -> " + e.getMessage(), e);
        }
    }

    public static LibraryNullnessModels loadDefault() {
        try (InputStream stream = JsonLibraryNullnessModelProvider.class
                .getResourceAsStream("/library-nullness-model.json")) {
            if (stream == null) return LibraryNullnessModels.EMPTY;
            String json = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            return fromJson(json);
        } catch (IOException e) {
            throw new IllegalArgumentException("无法读取内置库空值模型", e);
        }
    }

    public static LibraryNullnessModels fromJson(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("库空值模型 JSON 不能为空");
        }
        String text = json.strip();
        if (!text.startsWith("{") || !text.endsWith("}")) {
            throw new IllegalArgumentException("库空值模型 JSON 必须是单个对象");
        }
        int methodsKey = text.indexOf("\"methods\"");
        if (methodsKey < 0) {
            throw new IllegalArgumentException("库空值模型缺少 methods 字段");
        }
        int colon = text.indexOf(':', methodsKey + 9);
        int arrayStart = text.indexOf('[', colon + 1);
        int arrayEnd = matchingBracket(text, arrayStart);
        if (colon < 0 || arrayStart < 0 || arrayEnd < 0) {
            throw new IllegalArgumentException("库空值模型 methods 字段必须是数组");
        }
        Map<MethodSignature, LibraryNullnessModels.MethodRule> rules = new LinkedHashMap<>();
        for (String element : splitTopLevel(text.substring(arrayStart + 1, arrayEnd))) {
            String object = element.strip();
            if (object.isEmpty()) continue;
            if (!object.startsWith("{") || !object.endsWith("}")) {
                throw new IllegalArgumentException("库空值模型方法项必须是 JSON 对象: " + object);
            }
            Map<String, String> fields = new LinkedHashMap<>();
            Matcher matcher = STRING_FIELD.matcher(object);
            while (matcher.find()) fields.put(matcher.group(1), unescape(matcher.group(2)));
            String signatureText = fields.get("signature");
            if (signatureText == null || signatureText.isBlank()) {
                throw new IllegalArgumentException("库空值模型方法项缺少 signature: " + object);
            }
            int ownerSeparator = signatureText.indexOf(':');
            int descriptorStart = signatureText.indexOf('(', ownerSeparator + 1);
            if (ownerSeparator <= 0 || descriptorStart <= ownerSeparator + 1) {
                throw new IllegalArgumentException(
                        "库空值模型 signature 应为 owner:name(descriptor): " + signatureText);
            }
            String owner = signatureText.substring(0, ownerSeparator);
            String methodName = signatureText.substring(ownerSeparator + 1, descriptorStart);
            String descriptor = signatureText.substring(descriptorStart);
            MethodSignature signature = new MethodSignature(owner, methodName, descriptor);
            LibraryNullnessModels.ReturnNullness returnNullness;
            try {
                returnNullness = LibraryNullnessModels.ReturnNullness.valueOf(
                        fields.getOrDefault("return", "UNKNOWN").trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("库空值模型 return 值非法: " + signatureText, e);
            }
            Set<Integer> nonNullParams = parseIntArray(object, "nonNullParams");
            rules.put(signature, new LibraryNullnessModels.MethodRule(
                    signature, returnNullness, nonNullParams));
        }
        return new LibraryNullnessModels(rules);
    }

    private static Set<Integer> parseIntArray(String object, String field) {
        Matcher matcher = INT_ARRAY_FIELD.matcher(object);
        Set<Integer> result = new LinkedHashSet<>();
        while (matcher.find()) {
            if (!field.equals(matcher.group(1))) continue;
            String body = matcher.group(2).strip();
            if (body.isEmpty()) return result;
            for (String part : body.split(",", -1)) {
                try {
                    result.add(Integer.valueOf(part.strip()));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("库空值模型 " + field + " 必须为整数数组", e);
                }
            }
        }
        return result;
    }

    private static int matchingBracket(String text, int start) {
        if (start < 0) return -1;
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
