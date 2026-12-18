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

    /** 因 null 比较/保护而确定为 null，对应 FindBugs CHECKED_NULL。 */
    record CheckedNull() implements NullState {
        @Override public String toString() { return "CHECKED_NULL"; }
    }

    /** 因 null 比较/保护而确定为非空，对应 FindBugs CHECKED_NN。 */
    record CheckedNonNull() implements NullState {
        @Override public String toString() { return "CHECKED_NON_NULL"; }
    }

    /** 不可行路径，对应 FindBugs TOP；在 join 中作为 identity。 */
    record Infeasible() implements NullState {
        @Override public String toString() { return "INFEASIBLE"; }
    }

    /** 沿异常路径传播的值，保留原始 nullness 并附带 EXCEPTION 证据。 */
    record ExceptionValue(NullState delegate) implements NullState {
        public ExceptionValue {
            delegate = delegate == null ? UNKNOWN : delegate;
        }
        @Override public String toString() { return "EXCEPTION(" + delegate + ")"; }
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

    /** 来自 lambda/method reference 捕获值的函数对象。 */
    record FromLambda(MethodSignature implementation,
                      List<NullState> captures) implements NullState {
        public FromLambda {
            captures = List.copyOf(captures);
        }

        @Override public String toString() { return "FROM_LAMBDA(" + implementation + ")"; }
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

    /**
     * 工程扩展状态：原有空值结论因未知副作用的调用而失效。
     * 不是 SpotBugs 原生 IsNullValue 状态，用于避免跨调用沿用判空结论。
     */
    record Invalidated(NullState previous, String cause) implements NullState {
        public Invalidated {
            previous = previous == null ? UNKNOWN : previous;
            cause = cause == null ? "" : cause;
        }
        @Override public String toString() { return "INVALIDATED(" + previous + "|" + cause + ")"; }
    }

    /** 非引用类型占位或未知来源 */
    record Unknown() implements NullState {
        @Override public String toString() { return "UNKNOWN"; }
    }

    DefiniteNull DEFINITE_NULL = new DefiniteNull();
    DefiniteNonNull DEFINITE_NON_NULL = new DefiniteNonNull();
    CheckedNull CHECKED_NULL = new CheckedNull();
    CheckedNonNull CHECKED_NON_NULL = new CheckedNonNull();
    Infeasible INFEASIBLE = new Infeasible();
    MaybeNull MAYBE_NULL = new MaybeNull();
    MaybeNullOnComplexPath NCP2 = new MaybeNullOnComplexPath(2);
    MaybeNullOnComplexPath NCP3 = new MaybeNullOnComplexPath(3);
    Unknown UNKNOWN = new Unknown();

    default boolean isDefinitelyNull() {
        return this instanceof DefiniteNull || this instanceof CheckedNull
                || (this instanceof ExceptionValue exception && exception.delegate().isDefinitelyNull());
    }

    default boolean isDefinitelyNonNull() {
        return this instanceof DefiniteNonNull || this instanceof CheckedNonNull
                || this instanceof NonNullAfterDeref
                || (this instanceof ExceptionValue exception && exception.delegate().isDefinitelyNonNull());
    }

    default boolean isChecked() {
        return this instanceof CheckedNull || this instanceof CheckedNonNull
                || (this instanceof ExceptionValue exception && exception.delegate().isChecked());
    }

    default boolean isUnvalidated() {
        return this instanceof Unknown || this instanceof Infeasible;
    }

    default boolean isPotentiallyRisky() {
        if (isUnvalidated() || isDefinitelyNonNull()) return false;
        if (isDefinitelyNull() || this instanceof MaybeNull || isComplexPath()) return true;
        if (this instanceof FromParam || this instanceof FromField || this instanceof FromStaticField
                || this instanceof FromCall || this instanceof FromLambda
                || this instanceof FromLibraryNullable) return true;
        if (this instanceof Invalidated invalidated) return invalidated.previous().isPotentiallyRisky();
        return this instanceof ExceptionValue exception && exception.delegate().isPotentiallyRisky();
    }

    default boolean isComplexPath() {
        return this instanceof MaybeNullOnComplexPath
                || (this instanceof ExceptionValue exception && exception.delegate().isComplexPath());
    }

    /** 解包 Invalidated 包装，供 join / downgrade 使用。 */
    private static NullState unwrapInvalidated(NullState state) {
        return state instanceof Invalidated invalidated
                ? unwrapInvalidated(invalidated.previous()) : state;
    }

    default boolean wouldHaveBeenAKaboom() {
        return this instanceof NonNullAfterDeref
                || (this instanceof ExceptionValue exception && exception.delegate().wouldHaveBeenAKaboom());
    }

    /**
     * 控制流分叉时对可能空值降级；FindBugs 的 downgradeOnControlSplit 对应实现。
     */
    static NullState downgradeOnControlSplit(NullState state) {
        if (state == null) return null;
        if (state instanceof ExceptionValue exception) {
            return new ExceptionValue(downgradeOnControlSplit(exception.delegate()));
        }
        if (state instanceof Invalidated invalidated) {
            return new Invalidated(downgradeOnControlSplit(invalidated.previous()), invalidated.cause());
        }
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
        if (a instanceof Infeasible) return b;
        if (b instanceof Infeasible) return a;

        boolean exceptionPath = a instanceof ExceptionValue || b instanceof ExceptionValue;
        boolean invalidated = a instanceof Invalidated || b instanceof Invalidated;
        NullState unwrappedLeft = unwrapInvalidated(a);
        NullState unwrappedRight = unwrapInvalidated(b);
        NullState left = unwrappedLeft instanceof ExceptionValue exception ? exception.delegate() : unwrappedLeft;
        NullState right = unwrappedRight instanceof ExceptionValue exception ? exception.delegate() : unwrappedRight;

        NullState joined = joinBase(left, right);
        if (exceptionPath && !(joined instanceof ExceptionValue)) joined = new ExceptionValue(joined);
        if (invalidated && !(joined instanceof Invalidated)) joined = new Invalidated(joined, "MERGE");
        return joined;
    }

    private static NullState joinBase(NullState a, NullState b) {
        if (a.equals(b)) return a;
        boolean leftNull = a instanceof DefiniteNull || a instanceof CheckedNull;
        boolean rightNull = b instanceof DefiniteNull || b instanceof CheckedNull;
        if (leftNull && rightNull) {
            return a instanceof CheckedNull && b instanceof CheckedNull ? CHECKED_NULL : DEFINITE_NULL;
        }

        if (a instanceof NonNullAfterDeref || b instanceof NonNullAfterDeref) {
            NullState kaboom = a instanceof NonNullAfterDeref ? a : b;
            NullState other = kaboom == a ? b : a;
            if (other.isDefinitelyNull() || other instanceof MaybeNull || other.isComplexPath()) {
                return MAYBE_NULL;
            }
            return DEFINITE_NON_NULL;
        }

        if (a instanceof MaybeNull || b instanceof MaybeNull) return MAYBE_NULL;
        if (leftNull || rightNull) return MAYBE_NULL;

        if (a instanceof MaybeNullOnComplexPath || b instanceof MaybeNullOnComplexPath) {
            NullState complex = a instanceof MaybeNullOnComplexPath ? a : b;
            NullState other = complex == a ? b : a;
            if (other instanceof MaybeNullOnComplexPath second) {
                int depth = Math.max(((MaybeNullOnComplexPath) complex).depth(), second.depth());
                return new MaybeNullOnComplexPath(depth);
            }
            return complex;
        }

        boolean leftNonNull = a instanceof DefiniteNonNull || a instanceof CheckedNonNull;
        boolean rightNonNull = b instanceof DefiniteNonNull || b instanceof CheckedNonNull;
        if (leftNonNull && rightNonNull) return DEFINITE_NON_NULL;
        if (leftNonNull) return b;
        if (rightNonNull) return a;

        return MAYBE_NULL;
    }
}
