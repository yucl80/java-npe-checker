package com.npechecker.analysis;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/** 基于路径约束矛盾的轻量可行性检查。 */
public final class PathFeasibilityChecker {

    private static final String NULL_CHECK_PREFIX = "null-check|";

    private PathFeasibilityChecker() {}

    public static boolean isFeasible(Collection<PathConstraint> constraints) {
        Map<String, Boolean> assumed = new HashMap<>();
        for (PathConstraint constraint : constraints) {
            Normalized normalized = normalize(constraint);
            Boolean previous = assumed.putIfAbsent(normalized.key(), normalized.value());
            if (previous != null && previous != normalized.value()) return false;
        }
        return true;
    }

    private static Normalized normalize(PathConstraint constraint) {
        String id = constraint.predicateId();
        if (id.startsWith(NULL_CHECK_PREFIX)) {
            int separator = id.indexOf('|', NULL_CHECK_PREFIX.length());
            if (separator > 0) {
                boolean trueMeansNull = id.substring(NULL_CHECK_PREFIX.length(), separator)
                        .equals("null");
                boolean isNull = constraint.truthValue() == trueMeansNull;
                return new Normalized("nullness|" + id.substring(separator + 1), isNull);
            }
        }
        return new Normalized(id, constraint.truthValue());
    }

    private record Normalized(String key, boolean value) {}
}
