package com.npechecker.model;

import java.util.List;

/**
 * 空值抽象状态格（Nullness Lattice）。
 */
public sealed interface NullState {

    /** 确定为 null（例如 ACONST_NULL 或经过 IFNULL 跳转分支） */
    record DefiniteNull() implements NullState {
        @Override public String toString() { return "DEFINITE_NULL"; }
    }

    /** 确定非空（例如 NEW, LDC, 非空常量, 或经过 IFNONNULL 分支） */
    record DefiniteNonNull() implements NullState {
        @Override public String toString() { return "DEFINITE_NON_NULL"; }
    }

    /** 已知可能返回 null 的库方法结果（readLine/clone/toString 等） */
    record FromLibraryNullable(String methodName) implements NullState {
        @Override public String toString() { return "FROM_LIBRARY_NULLABLE(" + methodName + ")"; }
    }

    /** 分支合并后可能为空 */
    record MaybeNull() implements NullState {
        @Override public String toString() { return "MAYBE_NULL"; }
    }

    /**
     * 成功解引用之后的值：若为 null 则上一条指令已经抛出 NPE。
     * 对齐 FindBugs 的 NO_KABOOM_NN，携带先前解引用位置用于冗余检查归因。
     */
    record NonNullAfterDeref(int derefPosition) implements NullState {
        @Override public String toString() { return "NO_KABOOM_NON_NULL@" + derefPosition; }
    }

    /** 来自当前方法第 paramIndex 个形参（0-based，不含 this） */
    record FromParam(int paramIndex) implements NullState {
        @Override public String toString() { return "FROM_PARAM(" + paramIndex + ")"; }
    }

    /** 来自类成员变量 */
    record FromField(String ownerClass, String fieldName) implements NullState {
        @Override public String toString() { return "FROM_FIELD(" + ownerClass + "." + fieldName + ")"; }
    }

    record FromStaticField(String ownerClass, String fieldName) implements NullState {
        @Override public String toString() { return "FROM_STATIC_FIELD(" + ownerClass + "." + fieldName + ")"; }
    }

    /** 来自其他方法调用的返回值 */
    record FromCall(MethodSignature callee,
                    List<NullState> arguments,
                    boolean virtualDispatch) implements NullState {
        public FromCall {
            arguments = List.copyOf(arguments);
        }

        public FromCall(MethodSignature callee, List<NullState> arguments) {
            this(callee, arguments, false);
        }

        public FromCall(MethodSignature callee) {
            this(callee, List.of(), false);
        }

        @Override public String toString() { return "FROM_CALL(" + callee + ")"; }
    }

    /**
     * 复杂路径上的可能空值：空值源到当前点之间至少经过 depth 次控制流分叉。
     * 对齐 FindBugs 的 NCP2/NCP3，用于降低长路径、弱证据的告警优先级。
     */
    record MaybeNullOnComplexPath(int depth) implements NullState {
        public MaybeNullOnComplexPath {
            depth = Math.max(2, Math.min(depth, 3));
        }

        @Override public String toString() { return "MAYBE_NULL_ON_COMPLEX_PATH(" + depth + ")"; }
    }

    /** 非引用类型占位或未知来源 */
    record Unknown() implements NullState {
        @Override public String toString() { return "UNKNOWN"; }
    }

    DefiniteNull DEFINITE_NULL = new DefiniteNull();
    DefiniteNonNull DEFINITE_NON_NULL = new DefiniteNonNull();
    MaybeNull MAYBE_NULL = new MaybeNull();
    MaybeNullOnComplexPath NCP2 = new MaybeNullOnComplexPath(2);
    MaybeNullOnComplexPath NCP3 = new MaybeNullOnComplexPath(3);
    Unknown UNKNOWN = new Unknown();

    default boolean isDefinitelyNonNull() {
        return this instanceof DefiniteNonNull || this instanceof NonNullAfterDeref;
    }

    default boolean isPotentiallyRisky() {
        return !isDefinitelyNonNull();
    }

    default boolean isComplexPath() {
        return this instanceof MaybeNullOnComplexPath;
    }

    default boolean wouldHaveBeenAKaboom() {
        return this instanceof NonNullAfterDeref;
    }

    /**
     * 控制流分叉时对可能空值降级；FindBugs 的 downgradeOnControlSplit 对应实现。
     */
    static NullState downgradeOnControlSplit(NullState state) {
        if (state == null) return null;
        if (state instanceof MaybeNull) return NCP2;
        if (state instanceof MaybeNullOnComplexPath complex) {
            return new MaybeNullOnComplexPath(complex.depth() + 1);
        }
        return state;
    }

    /**
     * 控制流汇合点（Join）状态合并规则。
     */
    static NullState join(NullState a, NullState b) {
        if (a == null) return b;
        if (b == null) return a;
        if (a.equals(b)) return a;

        if (a instanceof NonNullAfterDeref || b instanceof NonNullAfterDeref) {
            NullState kaboom = a instanceof NonNullAfterDeref ? a : b;
            NullState other = kaboom == a ? b : a;
            if (other instanceof DefiniteNull || other instanceof MaybeNull || other.isComplexPath()) {
                return MAYBE_NULL;
            }
            return DEFINITE_NON_NULL;
        }

        if (a instanceof MaybeNull || b instanceof MaybeNull) return MAYBE_NULL;
        if (a instanceof DefiniteNull || b instanceof DefiniteNull) return MAYBE_NULL;

        if (a instanceof MaybeNullOnComplexPath || b instanceof MaybeNullOnComplexPath) {
            NullState complex = a instanceof MaybeNullOnComplexPath ? a : b;
            NullState other = complex == a ? b : a;
            if (other instanceof MaybeNullOnComplexPath second) {
                int depth = Math.max(((MaybeNullOnComplexPath) complex).depth(), second.depth());
                return new MaybeNullOnComplexPath(depth);
            }
            return complex;
        }

        if (a instanceof DefiniteNonNull) return b;
        if (b instanceof DefiniteNonNull) return a;

        return MAYBE_NULL;
    }
}
