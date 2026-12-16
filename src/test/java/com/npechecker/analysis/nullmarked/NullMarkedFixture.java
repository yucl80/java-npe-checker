package com.npechecker.analysis.nullmarked;

public class NullMarkedFixture {

    public int dereferenceUnannotatedParameter(String value) {
        return value.length();
    }
}
