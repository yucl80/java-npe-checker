package com.npechecker.analysis;

/** 分支上假定成立的谓词约束。 */
public record PathConstraint(String predicateId, boolean truthValue) {}
