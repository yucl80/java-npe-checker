package com.npechecker.callgraph;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * 从 JSON 文件读取外部调用边。
 */
public final class JsonCallEdgeProvider implements CallEdgeProvider {
    private final Path file;

    public JsonCallEdgeProvider(Path file) {
        this.file = Objects.requireNonNull(file, "file");
    }

    @Override
    public CallEdgeInput load() {
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            return CallEdgeInput.fromJson(json);
        } catch (IOException e) {
            throw new IllegalArgumentException("无法读取调用边文件: " + file, e);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("调用边文件格式错误: " + file + " -> " + e.getMessage(), e);
        }
    }
}
