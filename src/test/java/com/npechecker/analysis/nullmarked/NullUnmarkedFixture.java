package com.npechecker.analysis.nullmarked;

@org.jspecify.annotations.NullUnmarked
public class NullUnmarkedFixture {

    public int dereferenceUnmarkedParameter(String value) {
        return value.length();
    }
}
