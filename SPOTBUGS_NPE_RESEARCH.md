# SpotBugs 空指针检测原理与技术方案

> 研究对象：SpotBugs（FindBugs 后继）空指针相关检测器，重点为 `FindNullDeref`、`IsNullValueAnalysis`、`NullDerefAndRedundantComparisonFinder`、`BuildUnconditionalParamDerefDatabase` 及官方 `NP_*` / `RCN_*` bug pattern。
>
> 研究目的：为当前 `bcel-npe-checker` 项目提供可落地的增量 NPE 检测方案，而不是简单复刻 SpotBugs 全量分析器。
>
> 资料基线：SpotBugs `master` 源码与 SpotBugs 4.10.5 官方文档，检索日期 2026-12-17。SpotBugs 行为随版本会有差异，本文以该基线为准。

---

## 1. 结论摘要

它的核心思路是：

1. 将 Java 字节码转换成控制流图（CFG）。
2. 对方法内的变量、操作数栈和对象引用进行抽象状态建模。
3. 沿着控制流传播变量的空值状态。
4. 在方法调用、字段访问、数组访问等可能发生 NPE 的位置检查空值状态。
5. 结合分支条件、异常处理、方法参数注解等信息判断空指针是否可能发生。
6. 根据路径可达性、分析置信度和缺陷模式生成 Bug Pattern。

SpotBugs 的空指针检测不是“看到 `getField()` 就报 NPE”，而是一套分层机制：

1. **方法内空值数据流**：`IsNullValueAnalysis` 在 CFG 上计算每个局部变量/栈槽的 `IsNullValue`。
2. **值身份追踪**：`ValueNumberDataflow` 回答“不同位置的槽位是不是同一个值”。
3. **必然解引用分析**：`UnconditionalValueDerefDataflow` 回答“某个值之后是否在所有正常路径上必然被解引用”。
4. **跨过程摘要库**：`BuildUnconditionalParamDerefDatabase` 把“参数会被无条件解引用”编码成位掩码，供调用点检查 `null` 实参。
5. **空性契约数据库**：JSR-305/JSpecify/JetBrains 等注解被归一化为 `NullnessAnnotation`，驱动返回值、字段、参数的可空性建模。
6. **证据驱动的告警分级**：通过异常路径、catch 块、重复判空、不可行边、测试代码、私有不可达方法等 `WarningProperty` 降低置信度或抑制报告。

最核心的判定可概括为三元组：

```text
空性事实：IsNullValue      -> 这个值是不是 null / NSP / non-null
值身份：ValueNumber        -> 后续 deref 的是不是同一个值
解引用必然性：UVD / CFG    -> 后续是否必然 deref，路径是否可达
```

对应到本项目：

- `DefiniteNull` + 解引用：直接产生核心 finding。
- `MaybeNull` + 可验证 provenance + 所有正常路径必然到达解引用点：允许升级为核心 finding。
- 仅凭 `@Nullable`、无法定位根因、或存在 SAFE 竞争路径：保持 `POTENTIAL_NPE`。
- 输出必须保持“一条核心 finding = 一个 dereference 点 + 一个 rootCause 点”。

---

## 2. SpotBugs 检测器架构

### 2.1 总体流水线

```text
.class / .jar
  -> ClassContext / 类层次结构 / 注解数据库
  -> CFG、ValueNumberDataflow、TypeDataflow、IsNullValueDataflow
  -> FindNullDeref（Detector）
  -> NullDerefAndRedundantComparisonFinder（worker）
  -> NullDerefAndRedundantComparisonCollector 回调
  -> BugInstance + WarningPropertySet
  -> BugReporter（过滤、排序、输出）
```

官方 `detectors.html` 将 `FindNullDeref` 列为标准检测器，并标注为 slow detector。Detector 负责识别问题，`BugInstance` 是标准化结果，`BugReporter` 负责过滤、排序和输出。

### 2.2 `FindNullDeref` 的入口流程

`FindNullDeref.visitClassContext()` 按调用顺序遍历类方法，并跳过：

- `abstract` / `native` / 无 `Code` 的方法；
- bridge 方法；
- JUnit 4 `@Test(expected = NullPointerException.class)` 方法。

对每个方法：

1. 取得 `MethodGen` 和 `XMethod`。
2. 取得 `methodAnnotation`，用于 `@Nonnull` 返回值检查。
3. 用 `findPreviouslyDeadBlocks()` 记录数据流分析前已经死亡的 CFG 块，避免把已有死代码误判为“由空值分析造成”。
4. 取得 `IsNullValueDataflow`、`ValueNumberDataflow`。
5. 创建 `NullDerefAndRedundantComparisonFinder`，由它回调 `foundNullDeref` / `foundGuaranteedNullDeref` / `foundRedundantNullCheck`。
6. 调用 `checkCallSitesAndReturnInstructions()`，处理：
   - 调用点实参为 `null`；
   - `@Nonnull` 方法返回 `null`；
   - 向 `@Nonnull` 字段写入 `null`。

### 2.3 依赖组件

| 组件 | 作用 |
|---|---|
| `IsNullValueDataflow` | 计算空值抽象状态 |
| `ValueNumberDataflow` | 计算值等价类，关联 null 赋值点与 deref 点 |
| `TypeDataflow` | 解析虚调用目标、判断 `instanceof` 含义 |
| `ReturnPathTypeDataflow` | 判断位置是否还能正常返回，用于 doomed code / dead code 识别 |
| `UnconditionalValueDerefDataflow` | 判断值是否后续必然解引用 |
| `UsagesRequiringNonNullValues` | 判断 deref 是返回值、非 null 字段、非 null 参数等契约使用 |
| `UnconditionalDerefParamDatabase` | 跨过程记录“哪些参数会被无条件解引用” |
| `NullnessAnnotationDatabase` | 归一化参数/返回值/字段空性注解 |
| `AssertionMethods` | 识别 `Objects.requireNonNull` 等断言方法，抑制后续误报 |

---

## 3. 空值抽象域：`IsNullValue`

### 3.1 基础状态

`IsNullValue` 不用独立 enum，而是用 `kind = baseKind | flags` 编码。核心 base kind 如下：

| base kind | 语义 | 是否可报告 |
|---|---|---|
| `NULL` | 明确 `null` | 是 |
| `CHECKED_NULL` | 因 null 比较/赋 null 而确定为 `null` | 是 |
| `NN` | Definitely not null | 否 |
| `CHECKED_NN` | 因 null 比较或对象创建而确定为非空 | 否 |
| `NO_KABOOM_NN` | 已成功通过解引用点，若为 null 早应抛 NPE；携带原 deref `Location` | 否，但用于 RCN/KaBoom 证据 |
| `NSP` | Null on simple path，至多一次分支后的可能空值 | 是 |
| `NN_UNKNOWN` | 未知值，假定非空且不报告 | 否 |
| `NCP2` | Null on complex path，至少两次分支后的可能空值 | 弱证据 |
| `NCP3` | Null on complex path，至少三次分支后的可能空值 | 弱证据 |

关键谓词：

```text
isDefinitelyNull()      = NULL | CHECKED_NULL
isDefinitelyNotNull()   = NN | CHECKED_NN | NO_KABOOM_NN
mightBeNull()           = isDefinitelyNull() || isNullOnSomePath()
isNullOnSomePath()      = NSP（开启 NCP_EXTRA_BRANCH 时也含 NCP2）
isNullOnComplicatedPath = NN_UNKNOWN | NCP2 | NCP3
isChecked()             = CHECKED_NULL | CHECKED_NN
wouldHaveBeenAKaboom()  = NO_KABOOM_NN
```

`NN_UNKNOWN` 是 SpotBugs 控制误报的关键：未知引用默认不报告为可空，等价于本项目中的 `UNVALIDATED_INPUT` 语义。

### 3.2 Provenance flags

| flag | 语义 |
|---|---|
| `EXCEPTION` | 值沿异常路径传播 |
| `PARAM` | 值来自方法参数 |
| `RETURN_VAL` | 值来自方法返回值 |
| `FIELD_VAL` | 值来自字段 |
| `READLINE_VAL` | 值来自 `readLine()`，隐含 `RETURN_VAL` |
| `CHECK_FOR_NULL_VAL` | 值来自 `@CheckForNull` 方法返回值，隐含 `RETURN_VAL` |

这些 flag 是根因分类的依据。例如：

- `NSP | RETURN_VAL` 可产生 `NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE`；
- `NSP | READLINE_VAL` 可产生 `NP_DEREFERENCE_OF_READLINE_VALUE`；
- `NSP | FIELD_VAL` 可参与字段来源的 guaranteed deref 判定；
- `EXCEPTION` 会影响 pattern 与优先级。

### 3.3 Join 规则

`IsNullValue.merge(a, b)` 使用矩阵合并，并保守降级：

- 相同值直接保留；
- 普通 flag 按位与：只有两边都有才保留；
- `EXCEPTION` 有特殊保留逻辑；
- `NN + NULL -> NSP`；
- `NN + NCP2 -> NCP2`；
- `NULL + NCP2 -> NSP`；
- `NSP + 任意非 definitely-null -> NSP`；
- `NO_KABOOM_NN` 合并时保留其 deref location。

控制流分叉时，`downgradeOnControlSplit()` 将 `NSP -> NCP2 -> NCP3`，表示路径越复杂、证据越弱。这对应本项目的 `MaybeNullOnComplexPath(depth)` 和 `weakEvidenceReason`。

---

## 4. 帧模型与值身份

### 4.1 `IsNullValueFrame`

`IsNullValueFrame` 保存：

- 局部变量和操作数栈 slot 的 `IsNullValue`；
- 可选的 `knownValueMap: ValueNumber -> IsNullValue`；
- 当前 null 条件分支的 `decision`。

`knownValueMap` 让 SpotBugs 能记住“某个值号已知为 null”，即使它出现在多个槽位或稍后被重新加载。

### 4.2 `ValueNumberFrame` 的必要性

`IsNullValueFrame` 只回答“是不是 null”，不回答“是不是同一个值”。`ValueNumberFrame` 回答身份问题：

```text
IsNullValueFrame：nullness 维度
ValueNumberFrame：identity 维度
UnconditionalValueDerefSet：must-deref 维度
```

`NullDerefAndRedundantComparisonFinder` 中按 slot 对齐两个 frame：

```text
IsNullValue isNullValue = invFrame.getValue(j);
ValueNumber valueNumber = vnaFrame.getValue(j);
```

只有三者同时满足，才能可靠关联：

- null 在哪里产生（`assignedNullLocationSet`）；
- 在哪些位置已知 null 且注定 deref（`doomedLocations`）；
- 实际 deref 点在哪里（`derefLocationSet`）。

### 4.3 分支精化

`IsNullValueAnalysis.meetInto()` 在 CFG 边上做路径精化：

- `IFNULL` / `IFNONNULL`：根据 `IsNullConditionDecision` 更新 tested value；
- `IF_ACMPEQ` / `IF_ACMPNE`：结合 null/non-null 判断分支可行性；
- 不可能边：目标块起始 fact 置 `TOP`；
- null 检查的 fall-through：若值确定 null，边不可行；否则写 `NO_KABOOM_NN`；
- 异常边：清空栈、压入非 null 异常对象、把已有值转为 `EXCEPTION` 变体；
- switch default 可配置为异常路径；
- 控制流分叉时降级 `NSP`；
- phi-node/load 值号变化时迁移已知事实。

这对本项目的启示是：**只在指令 transfer 上做判空不够，必须在 CFG 边上携带分支事实**，否则 `if (x != null) x.f()` 与 `if (x == null) return; x.f();` 无法可靠区分。

### 4.4 指令级 transfer

`IsNullValueFrameModelingVisitor` 的关键规则：

| 指令/场景 | 建模 |
|---|---|
| `ACONST_NULL` | `NULL` |
| `NEW` / 数组创建 / `LDC` / 类字面量 | `NN` |
| `GETFIELD` / `GETSTATIC` | 依字段注解：`@Nonnull -> NN`，`@CheckForNull -> NSP|FIELD_VAL`，否则 `NN_UNKNOWN` |
| `PUTFIELD` | 在启用 VNA 跟踪时建立 `AvailableLoad(object, field)`，让后续同对象同字段 load 复用写入值 |
| `INVOKE*` | 检查被调用方法的无条件解引用参数；已知 null 实参导致 `TOP`，否则写 `NO_KABOOM_NN` |
| 返回值 | 依方法注解/返回值属性库/`Hierarchy2` 解析目标集合并 merge |
| `readLine` | 通过 `READLINE_VAL` 标记，归为 return value |
| `CHECKCAST` / `INSTANCEOF` | 不改变 nullness，但 `instanceof` 在分支分析中可被利用 |
| assertion 方法 | `AssertionMethods` 识别后，把 null/NSP 统一改为 non-reporting |

注意：SpotBugs visitor 中普通 `@Nullable` 映射为 `nonReportingNotNullValue()`，但注解解析层把大量常见框架的 `@Nullable` 识别为 `CHECK_FOR_NULL`，后者才产生可报告的 `NSP | RETURN_VAL`。因此“`@Nullable` 是否报警”取决于注解是否被识别为 `CHECK_FOR_NULL`。

---

## 5. 解引用点发现与报告

### 5.1 直接解引用

`BasicBlock.isNullCheck()` 标识包含隐式 NPE 指令的块。`NullDerefAndRedundantComparisonFinder.analyzeNullCheck()`：

1. 取 `basicBlock.getExceptionThrower()`；
2. 从 `IsNullValueFrame` 取 receiver 的 `IsNullValue`；
3. 仅当 `isDefinitelyNull()` 时调用 `foundNullDeref()`；
4. 从 `ValueNumberFrame` 取 receiver 的 `ValueNumber`；
5. 检查 cloned null-check 的一致性，避免编译器复制 finally/inlined 块造成重复误报。

典型隐式 NPE 指令包括：

- `GETFIELD` / `PUTFIELD`
- `ARRAYLENGTH`
- 引用数组读写 `*ALOAD` / `*ASTORE`
- `INVOKEVIRTUAL` / `INVOKESPECIAL` / `INVOKEINTERFACE`
- `MONITORENTER` / `MONITOREXIT`

不计入 receiver 解引用的情况：

- `INVOKESTATIC`：无 receiver；
- `GETSTATIC` / `PUTSTATIC`：无 receiver；
- `CHECKCAST` / `INSTANCEOF`：null 不会抛 NPE。

### 5.2 `foundNullDeref()` 到 bug pattern

| 条件 | pattern |
|---|---|
| `refValue.isDefinitelyNull()`，正常路径 | `NP_ALWAYS_NULL`，高优先级 |
| 异常路径 | `NP_ALWAYS_NULL_EXCEPTION` |
| 对 null 调 `close()` | `NP_CLOSING_NULL` |
| cloned / inlined finally 重复 | `NP_NULL_ON_SOME_PATH` |
| `mightBeNull() && isParamValue()` | `NP_ARGUMENT_MIGHT_BE_NULL` |
| `equals(Object)` 直接解引用参数 | `NP_EQUALS_SHOULD_HANDLE_NULL_ARGUMENT` |

### 5.3 Guaranteed null deref

比直接 deref 更强的是“已知 null 的值之后必然被解引用”。核心条件在 `NullDerefAndRedundantComparisonFinder.checkForUnconditionallyDereferencedNullValues()`：

```text
(isNullValue.isDefinitelyNull()
 || (isNullValue.isNullOnSomePath() && isNullValue.isReturnValue())
 || (isNullValue.isNullOnSomePath() && isNullValue.isFieldValue()))
&& derefSet.isUnconditionallyDereferenced(valueNumber)
```

随后：

- `assignedNullLocationSet`：值变成 null 的位置；
- `derefLocationSet`：`UnconditionalValueDerefSet` 给出的 deref 位置集合；
- `doomedLocations`：已知 null 且注定 deref 的位置；
- 用 dominator / post-dominator 去掉冗余位置；
- 再决定 source line 是 deref 点、null 赋值点，还是调用返回点。

`FindNullDeref.foundGuaranteedNullDeref()` 映射规则：

| 证据 | pattern |
|---|---|
| return value + `readLine` | `NP_DEREFERENCE_OF_READLINE_VALUE` |
| return value | `NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE` |
| 多个 deref 点 | `NP_GUARANTEED_DEREF` |
| 多个 deref 点且异常路径 | `NP_GUARANTEED_DEREF_ON_EXCEPTION_PATH` |
| 单个 deref 点，正常路径 | `NP_NULL_ON_SOME_PATH` |
| 单个 deref 点，异常路径 | `NP_NULL_ON_SOME_PATH_EXCEPTION` |
| deref 是返回 `@Nonnull` 方法的返回 | `NP_NONNULL_RETURN_VIOLATION` |
| deref 是写入 `@Nonnull` 字段 | `NP_STORE_INTO_NONNULL_FIELD` |
| deref 是传给非 null 参数 | `NP_NULL_PARAM_DEREF` |

### 5.4 弱证据与降级

FindNullDeref 在 guaranteed deref 上继续做证据调整：

- 源到 deref 距离 > 100 字节码：`LONG_RANGE_NULL_SOURCE`；
- 异常路径：`ALWAYS_ON_EXCEPTION_PATH`；
- 前面连续超过 2 次 null 检查：`NP_NULL_ON_SOME_PATH_MIGHT_BE_INFEASIBLE` 或降优先级；
- null source 与 deref 之间被 post-dominator 剪掉的位置不重复报告；
- 如果所有 doomed location 都是 assertion 方法调用，直接抑制。

---

## 6. 跨过程与契约检测

### 6.1 无条件解引用参数数据库

`BuildUnconditionalParamDerefDatabase` 在应用类上训练“方法参数是否无条件解引用”：

1. 取方法入口的 `ValueNumberFrame`；
2. 将参数 local slot 映射到 `ValueNumber`；
3. 查询 `UnconditionalValueDerefDataflow.getResultFact(entry).isUnconditionallyDereferenced(paramVN)`；
4. 若所有 deref 点都被 NPE catch 捕获，跳过；
5. 若参数显式 `@Nonnull(when=ALWAYS)`，写入数据库但不报 bug；
6. 若没有空性注解，写入数据库，作为隐式契约；
7. 若参数被标为可能 null 却无条件 deref，报 `NP_PARAMETER_MUST_BE_NONNULL_BUT_MARKED_AS_NULLABLE`；
8. `equals(Object)` 捕获 NPE 并返回 `false` 的典型写法会特判跳过。

`ParameterNullnessPropertyDatabase` 将结果编码为十进制整数位掩码，例如 `5` 表示参数 0 和 2 会被无条件解引用。

### 6.2 调用点实参检查

`FindNullDeref.examineCallSite()`：

1. 跳过 `equals(Object)` 调用；
2. 从 `IsNullValueFrame` 取实参；
3. 只保留 `mightBeNull() && !isException() && !isReturnValue()` 且同时 `isDefinitelyNull()` 的实参；
4. 清除被调方法参数上 `@Nonnull(when=ALWAYS)` 的位置；
5. 用 `Hierarchy.resolveMethodCallTargets()` 解析虚调用目标；
6. 查询每个目标方法在 `UnconditionalDerefParamDatabase` 中的位掩码；
7. 若 private/static/special 调用：`NP_NULL_PARAM_DEREF_NONVIRTUAL`；
8. 若所有目标都危险：`NP_NULL_PARAM_DEREF_ALL_TARGETS_DANGEROUS`；
9. 若存在安全目标：不报告；
10. 再检查参数契约，报告 `NP_NONNULL_PARAM_VIOLATION`。

这里的“所有危险目标才报告”是重要的误报控制：SpotBugs 不会因为至少一个虚目标会 deref null 就报错。

### 6.3 返回值、字段与注解契约

`checkCallSitesAndReturnInstructions()` 还处理：

- `@Nonnull` 方法返回 `null`：`NP_NONNULL_RETURN_VIOLATION`；
- `clone()` 返回 null：`NP_CLONE_COULD_RETURN_NULL`；
- `toString()` 返回 null：`NP_TOSTRING_COULD_RETURN_NULL`；
- 向 `@Nonnull` 字段写 null：`NP_STORE_INTO_NONNULL_FIELD`；
- 返回 `Boolean` 为 null：`NP_BOOLEAN_RETURN_NULL`；
- 返回 `Optional` 为 null：`NP_OPTIONAL_RETURN_NULL`。

`NullnessAnnotation` 识别的常见语义：

| 内部值 | 含义 |
|---|---|
| `NONNULL` | 明确非空；匹配 `NotNull`、`NonNull`、`NullMarked` 等 |
| `CHECK_FOR_NULL` | 使用前必须判空；匹配大量框架的 `Nullable`、`CheckForNull` 等 |
| `NULLABLE` | 泛化可空兜底分类 |
| `UNKNOWN_NULLNESS` | 显式未知；匹配 `NullUnmarked` 等 |

---

## 7. 冗余 null 检查与 KaBoom

`NullDerefAndRedundantComparisonFinder` 也识别 `IFNULL` / `IFNONNULL` / `IF_ACMPEQ` / `IF_ACMPNE` 上的冗余比较：

- 已知 null 与 null 比较；
- 已知 null 与已知 non-null 比较；
- 已知 non-null 被 null 检查；
- `NO_KABOOM_NN` 表示“若为空早已 NPE”，用于 `RCN_REDUNDANT_NULLCHECK_WOULD_HAVE_BEEN_A_NPE`。

主要 pattern：

| pattern | 含义 |
|---|---|
| `RCN_REDUNDANT_NULLCHECK_OF_NONNULL_VALUE` | 对已知非空值判空 |
| `RCN_REDUNDANT_NULLCHECK_OF_NULL_VALUE` | 对已知 null 值判空 |
| `RCN_REDUNDANT_NULLCHECK_WOULD_HAVE_BEEN_A_NPE` | 若为空，之前已经 NPE |
| `RCN_REDUNDANT_COMPARISON_TWO_NULL_VALUES` | 两个已知 null 比较 |
| `RCN_REDUNDANT_COMPARISON_OF_NULL_AND_NONNULL_VALUE` | null 与 non-null 比较 |

抑制和降级包括：

- 同行同时存在 undetermined branch；
- catch-all / finally 边界附近的编译器生成代码；
- Java 11+ try-with-resources 生成的 null check；
- 局部变量无名称时降低置信度；
- 若不可行边只是抛异常，调整优先级。

---

## 8. 误报控制机制

SpotBugs 不是单纯“报或不报”，而是用 `WarningPropertySet` 给每个发现附加证据，再影响优先级：

| property | 影响 |
|---|---|
| `ON_EXCEPTION_PATH` | 异常路径，降低 |
| `CLOSING_NULL` | 对 null 调 `close()`，改 pattern |
| `DEREFS_ARE_CLONED` | 编译器 cloned 块，可能降级 |
| `DEREFS_ARE_INLINED_FINALLY_BLOCKS` | inline finally，改 pattern/降级 |
| `ALWAYS_ON_EXCEPTION_PATH` | 异常路径，降级 |
| `LONG_RANGE_NULL_SOURCE` | 距 null 源很远，弱证据 |
| `FALSE_POSITIVE` | 明确高误报风险，抑制 |
| `IN_UNCALLABLE_METHOD` | 不可达私有方法，降级 |
| `ALL_DANGEROUS_TARGETS` | 虚调用所有目标危险，提高 |
| `MONOMORPHIC_CALL_SITE` | 单态调用点，提高 |
| `ACTUAL_PARAMETER_GUARANTEED_NULL` | 实参确定 null，提高 |

显式抑制：

- 方法位于 `try { ... } catch (NullPointerException ...)`；
- 间接捕获 `Exception` / `RuntimeException` / `Throwable`，测试类或测试方法尤其保守；
- JUnit 4 `@Test(expected = NullPointerException.class)`；
- assertion 方法；
- try-with-resources 编译器生成代码；
- 连续多次判空，可能说明路径实际上不可行；
- JUnit 测试类/方法名中包含 `Test` 时，catch-null 场景倾向跳过。

SpotBugs 的 priority 数值越小越严重：`HIGH_PRIORITY` < `NORMAL_PRIORITY` < `LOW_PRIORITY`。

---

## 9. SpotBugs 的精度边界

这些边界决定本项目不应盲目追求“SpotBugs 全量复制”：

1. **不是完全路径敏感**：复杂条件相关性、循环不变式、跨分支约束关系只做有限模式识别。
2. **不是完全上下文敏感**：跨过程主要靠位掩码摘要，不做完整 inlining 或调用栈敏感分析。
3. **堆建模有限**：`PUTFIELD` 有 known-value 传播，但 `PUTSTATIC` 和数组元素的传播较弱。
4. **异常边保守**：异常路径上的值统一标记 `EXCEPTION`，单独报告且降级。
5. **注解依赖强**：未识别注解、框架隐式契约、DI 容器生命周期、Lombok 生成代码都可能造成误报/漏报。
6. **虚调用依赖 CHA/类型数据**：SpotBugs 会解析类型层次，但本项目要求生产阶段只使用外部调用边。
7. **编译器产物干扰**：try-with-resources、finally、bridge、lambda/invokedynamic 会引入字节码层噪声。
8. **`@Nullable` 不等于确定可空**：SpotBugs 中普通 nullable 契约多为“可报告弱证据”，不是 `DefiniteNull`。

---

## 10. 对 `bcel-npe-checker` 的技术方案

### 10.1 设计原则

本项目已有 BCEL 分析能力，建议“吸收机制，不复制框架”：

- 保持 Java 17 + Apache BCEL 6.10.0；
- 保持输入边界：生产阶段只读新版本 class 与外部 `caller -> callee` 边；
- 保持报告边界：只包含变更方法中的 dereference 点；
- 保持核心 finding 语义：一个 dereference 点 + 一个 rootCause 点；
- 保留扩展 finding：`POTENTIAL_NPE`、契约违背、冗余 null 检查等。

### 10.2 概念映射

| SpotBugs | 本项目 | 建议 |
|---|---|---|
| `ClassContext` | `ClassRepository` / `MethodContext` | 已具备 class 索引和方法上下文 |
| `IsNullValue` | `NullState` | 扩展 flag/provenance，保留现有 sealed records |
| `IsNullValueFrame` | `FrameState` | 增加按值 id 的 known facts，与 `valueOrigins` 对齐 |
| `ValueNumberFrame` | `valueOrigins` / `ValueId` | 显式化值身份，避免只靠变量名/槽位 |
| `UnconditionalValueDerefDataflow` | `UnconditionalDerefAnalyzer` | 增加 must 集合、post-dominator 剪枝 |
| `NullDerefAndRedundantComparisonFinder` | `IntraProceduralNullAnalyzer` + `DefiniteNullDereferenceDetector` | 将 deref 发现、根因关联、RCN 分离 |
| `UsagesRequiringNonNullValues` | `MethodEffectAnalyzer` / `RootCauseTracer` | 为 rootCause 提供结构化位置 |
| `UnconditionalDerefParamDatabase` | `MethodEffectSummary.dereferencedParameters` | 已具备雏形，需与调用点检查联动 |
| `BugInstance` | `NpeRisk` | 增加 evidence 字段，保持 JSON/SARIF 兼容 |
| `BugReporter` | `NpeRiskReporter` | 抑制与抑制注解已在输出前执行 |

### 10.3 抽象域增强

建议将现有 `NullState` 从“单一状态”升级为“状态 + 元数据”：

```text
NullFact {
  base: DefiniteNull | DefiniteNonNull | MaybeNull | NonNullAfterDeref | NCP2 | NCP3 | Unknown
  reportable: boolean
  originKind: PARAM | CALL | FIELD | STATIC_FIELD | NULL_LITERAL | READLINE | ASSERTION
  originId: ValueId
  pathKind: NORMAL | EXCEPTION
  derefPosition: int?       // NonNullAfterDeref 使用
  flags: PARAM | RETURN_VAL | FIELD_VAL | CHECK_FOR_NULL | EXCEPTION
}
```

保留现有 `NullState` 常量以兼容测试与报告，但内部转移使用 `NullFact`：

- `Unknown` / `UNVALIDATED_INPUT` 对齐 `NN_UNKNOWN`：不直接报核心问题；
- `NonNullAfterDeref` 对齐 `NO_KABOOM_NN`：携带 deref position，用于 RCN 与重复判空降级；
- `MaybeNullOnComplexPath(2|3)` 对齐 `NCP2` / `NCP3`：作为弱证据；
- `FromCall` / `FromField` / `FromStaticField` 必须带 `originId`，否则无法验证 provenance。

Join 规则：

1. base 状态按现有 `NullState.join()`；
2. `reportable` 只有两边都可报告才保留；
3. `originId` 只有相等才保留，否则降级为无根因的 MAYBE；
4. `EXCEPTION` 标记按异常边特殊传播；
5. `NonNullAfterDeref` 与普通 non-null 合并时保留 non-null，但与 definite/maybe null 合并时降级为 MAYBE。

### 10.4 CFG 边上的路径精化

在 `IntraProceduralNullAnalyzer` 中显式实现边转移：

- `IFNULL`：跳转边写 `CheckedNull`，fall-through 写 `CheckedNonNull`；
- `IFNONNULL`：跳转边写 `CheckedNonNull`，fall-through 写 `CheckedNull`；
- `IF_ACMPEQ/NE`：若一边已知 null，另一边按比较结果精化；
- `instanceof`：若静态类型是检查类型且 `!instanceof`，可推出 null；
- 解引用后的 fall-through：若 receiver 不是 `DefiniteNull`，写 `NonNullAfterDeref(handle.position)`；
- 不可行边：目标块 entry 置 TOP，避免虚假合并；
- 异常边：已有值标记 exception，栈按异常 handler 重建；
- 控制流分叉：`MaybeNull -> NCP2 -> NCP3`。

这与本项目现有 `Objects.isNull/nonNull` 识别和 `instanceof` 剪枝方向一致，但需要把事实写到边上，而非只写到指令上。

### 10.5 解引用点统一建模

新增内部记录：

```text
DerefSite {
  handle
  opcodeKind: FIELD | ARRAY | INVOKE | MONITOR
  receiverValueId
  sourceLine
  onExceptionPath
  insideExplicitNpeCatch
  insideIndirectCatch
  cloned
}
```

收集规则：

- `GETFIELD` / `PUTFIELD`：receiver 为栈中对象引用；
- `ARRAYLENGTH` / 引用数组 `*ALOAD` / `*ASTORE`：receiver 为 arrayref；
- `INVOKEVIRTUAL` / `INVOKESPECIAL` / `INVOKEINTERFACE`：receiver 为第一个实参位置的对象引用；
- `MONITORENTER` / `MONITOREXIT`：receiver 为对象引用；
- 排除 `INVOKESTATIC` / `GETSTATIC` / `PUTSTATIC` / `CHECKCAST` / `INSTANCEOF`。

对每个 deref site 输出三集合：

```text
assignedNullSites   // 空值产生点
doomedSites         // 已知 null 且注定 deref 的观测点
derefSites          // 实际解引用点
```

### 10.6 必然解引用分析

在 `UnconditionalDerefAnalyzer` 中增加 must 分析：

1. 从每个 deref site 反向传播“该 valueId 在此被解引用”；
2. merge 使用交集：只有所有正常后继都被 deref 才保留；
3. 异常边默认不计入正常路径；
4. 若 deref site 在 NPE catch 中，标记为弱证据并从 must 集合移除；
5. 用 post-dominator 去掉被更近 deref site 后支配的位置；
6. 输出 `ValueId -> Set<InstructionHandle>`。

用于两个地方：

- 方法内 guaranteed deref 判定；
- `MethodEffectSummary.dereferencedParameters` 的更精确计算。

### 10.7 根因与跨过程策略

保持项目约束：外部只提供 `caller -> callee` 边，不提供 `callSiteLine`，不提供方法摘要。

建议流程：

1. `CallSiteResolver` 在 caller 字节码中按 callee 类名/方法名/descriptor 扫描调用指令；
2. 多调用点逐一分析，按字节码顺序选择第一个能推导 `DefiniteNull` 的调用点；
3. `MethodEffectAnalyzer.summarize()` 按需分析 callee class，缓存并按调用环检测；
4. 对返回值：若 callee 存在 `ARETURN` 且栈顶为 `DefiniteNull`，生成 `RootCauseHint("NULL_RETURN_FROM_CALLEE", ...)`；
5. 对字段：若 callee 写入 `DefiniteNull` 到目标字段，生成 `FIELD_SET_TO_NULL`；
6. 对参数：若 callee `dereferencedParameters` 含该参数且 caller 实参为 `DefiniteNull`，在调用点生成 `NP_NULL_PARAM_DEREF*`；
7. 虚调用：目标集合完全来自外部边；若存在 SAFE 目标则不升级为核心 finding。

### 10.8 核心与扩展 finding 的判定

核心 finding：

```text
definiteCore =
  deref.receiver.state == DefiniteNull
  && deref 位于变更方法
  && rootCause 可定位（或 NULL_LITERAL_ASSIGNMENT 位于当前方法）

upgradedCore =
  deref.receiver.state == MaybeNull
  && provenanceVerified(FromCall | FromField | FromStaticField)
  && rootCauseKind == NULL_ROOT
  && noSafeCompetingPath
  && allNormalPathsReachDeref

coreFinding = definiteCore || upgradedCore
```

扩展 finding：

- 只存在 `@Nullable` 契约；
- provenance 不明确；
- 存在 SAFE 竞争路径；
- 异常路径弱证据；
- 复杂路径 `NCP2/NCP3`；
- 冗余 null 比较；
- 契约违背。

### 10.9 规则与证据映射

建议保持 `ruleId` 与 SpotBugs 对齐，同时核心 finding 统一 `canonicalRuleId = NP_DEFINITE_NULL_DEREFERENCE`。

| 场景 | ruleId |
|---|---|
| 确定 null 解引用，正常路径 | `NP_ALWAYS_NULL` |
| 确定 null 解引用，异常路径 | `NP_ALWAYS_NULL_EXCEPTION` |
| null 值必然被解引用 | `NP_GUARANTEED_DEREF` |
| 返回值可能为 null 后解引用 | `NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE` |
| 简单路径可能空后解引用 | `NP_NULL_ON_SOME_PATH` |
| `readLine()` 返回值解引用 | `NP_DEREFERENCE_OF_READLINE_VALUE` |
| 传 null 给必然解引用参数 | `NP_NULL_PARAM_DEREF` |
| 非虚调用传 null | `NP_NULL_PARAM_DEREF_NONVIRTUAL` |
| 所有虚目标都危险 | `NP_NULL_PARAM_DEREF_ALL_TARGETS_DANGEROUS` |
| 违反 `@Nonnull` 参数契约 | `NP_NONNULL_PARAM_VIOLATION` |
| `@Nonnull` 方法返回 null | `NP_NONNULL_RETURN_VIOLATION` |
| 向 `@Nonnull` 字段写 null | `NP_STORE_INTO_NONNULL_FIELD` |
| 对 null 调 `close()` | `NP_CLOSING_NULL` |
| 连续多次判空后的弱证据 | `NP_NULL_ON_SOME_PATH_MIGHT_BE_INFEASIBLE` |
| 冗余 null 检查 | `RCN_*` |

已有证据字段继续保留并丰富：

```json
{
  "unconditionalDeref": true,
  "pathComplexity": "NSP|NCP2|NCP3",
  "weakEvidence": true,
  "weakEvidenceReason": "ON_EXCEPTION_PATH|LONG_RANGE_NULL_SOURCE|MANY_PRECEDING_NULL_TESTS|NPE_CATCH",
  "redundancyKind": "RCN_REDUNDANT_NULLCHECK_OF_NONNULL_VALUE"
}
```

### 10.10 误报抑制清单

按优先级移植以下抑制：

1. 解引用点位于显式 `catch (NullPointerException)`；
   - 若同时 catch `Exception` / `RuntimeException` / `Throwable`，仅在测试类/测试方法或明确配置时抑制；
2. JUnit `@Test(expected = NullPointerException.class)`；
3. `Objects.requireNonNull` / `checkNotNull` / `assertNotNull` 等 assertion 方法；
4. Java 11+ try-with-resources 编译器生成的 null check；
5. 连续超过 2 次 null 测试时降为弱证据；
6. null 源到 deref 字节码距离过大时标记 long range；
7. 不可达私有方法降级；
8. 已有 `@SuppressFBWarnings` / `@SuppressWarnings` 抑制逻辑保持输出前执行；
9. 虚调用存在 SAFE 目标时不产生核心 finding；
10. 无法定位 rootCause 时不产生核心 finding。

### 10.11 实施阶段

| 阶段 | 内容 | 验收 |
|---|---|---|
| P1 | 抽象域增加 provenance flag/reportable/originId | 现有测试不回归 |
| P2 | CFG 边精化与 KaBoom 状态 | `if (x != null)` / `instanceof` 用例通过 |
| P3 | 统一 DerefSite 与 must-deref 后向分析 | guaranteed deref 用例通过 |
| P4 | `MethodEffectSummary` 与调用点检查联动 | 跨函数、多函数写对象值用例通过 |
| P5 | 根因 hint 结构化到 `rootCause` | 核心 finding 双位置完整 |
| P6 | 证据/抑制/rank 完善 | RCN、异常路径、NPE catch、冗余判空用例通过 |
| P7 | JSON/SARIF 契约回归 | 下游可消费，核心与扩展 finding 字段稳定 |

### 10.12 测试矩阵

至少覆盖：

1. 跨函数返回 null 导致 deref；
2. 多函数修改同一对象字段，根因指向真正置空方法；
3. 多层嵌套对象 `a.b.c`；
4. `DefiniteNull` 直接核心 finding；
5. `MaybeNull` + verified provenance + must deref 升级；
6. 仅凭 `@Nullable` 只产生 `POTENTIAL_NPE`；
7. 新增文件整类所有方法纳入；
8. 纯删除行按签名匹配或跳过；
9. 无 `LineNumberTable` 时 `line=null, accuracy=METHOD`；
10. 同一 callee 多次调用，按字节码顺序选首个可证明调用点；
11. 虚调用多目标，存在 SAFE 目标时不升级；
12. NPE catch / assertion / try-with-resources 抑制；
13. Java 17 目标产物在 Java 25 运行。

---

## 11. 与现有 `bcel-npe-checker` 文档的一致性

现有 `DESIGN.md` / `README.md` 已明确：

- Java 17 编译目标，Java 25 运行时验证；
- 外部调用边模型；
- `CallSiteResolver` 从 caller 字节码定位调用点；
- `FrameState.valueOrigins` 维护 provenance；
- `MethodEffectSummary` 由工具自己分析 callee class 得到；
- 核心 finding 带 `dereference` 和 `rootCause`；
- 保留 `POTENTIAL_NPE`、契约违背、冗余 null 检查等扩展结论。

本文方案不推翻上述约束，只补充：

- 更接近 SpotBugs 的状态/flag 模型；
- 显式的 value identity；
- must-deref 与 post-dominator 剪枝；
- 边级路径精化；
- 结构化的弱证据与抑制策略；
- 核心 finding 与扩展 finding 的统一判定公式。

---

## 12. 参考资料

1. SpotBugs 官方文档 — Bug descriptions  
   https://spotbugs.readthedocs.io/en/latest/bugDescriptions.html
2. SpotBugs 官方文档 — Detectors  
   https://spotbugs.readthedocs.io/en/latest/detectors.html
3. `FindNullDeref.java`  
   https://github.com/spotbugs/spotbugs/blob/master/spotbugs/src/main/java/edu/umd/cs/findbugs/detect/FindNullDeref.java
4. `IsNullValue.java`  
   https://github.com/spotbugs/spotbugs/blob/master/spotbugs/src/main/java/edu/umd/cs/findbugs/ba/npe/IsNullValue.java
5. `IsNullValueAnalysis.java`  
   https://github.com/spotbugs/spotbugs/blob/master/spotbugs/src/main/java/edu/umd/cs/findbugs/ba/npe/IsNullValueAnalysis.java
6. `IsNullValueFrame.java`  
   https://github.com/spotbugs/spotbugs/blob/master/spotbugs/src/main/java/edu/umd/cs/findbugs/ba/npe/IsNullValueFrame.java
7. `IsNullValueFrameModelingVisitor.java`  
   https://github.com/spotbugs/spotbugs/blob/master/spotbugs/src/main/java/edu/umd/cs/findbugs/ba/npe/IsNullValueFrameModelingVisitor.java
8. `NullDerefAndRedundantComparisonFinder.java`  
   https://github.com/spotbugs/spotbugs/blob/master/spotbugs/src/main/java/edu/umd/cs/findbugs/ba/npe/NullDerefAndRedundantComparisonFinder.java
9. `NullValueUnconditionalDeref.java`  
   https://github.com/spotbugs/spotbugs/blob/master/spotbugs/src/main/java/edu/umd/cs/findbugs/ba/npe/NullValueUnconditionalDeref.java
10. `BuildUnconditionalParamDerefDatabase.java`  
    https://github.com/spotbugs/spotbugs/blob/master/spotbugs/src/main/java/edu/umd/cs/findbugs/detect/BuildUnconditionalParamDerefDatabase.java
11. `ParameterNullnessPropertyDatabase.java`  
    https://github.com/spotbugs/spotbugs/blob/master/spotbugs/src/main/java/edu/umd/cs/findbugs/ba/npe/ParameterNullnessPropertyDatabase.java
12. `TypeQualifierNullnessAnnotationDatabase.java`  
    https://github.com/spotbugs/spotbugs/blob/master/spotbugs/src/main/java/edu/umd/cs/findbugs/ba/npe/TypeQualifierNullnessAnnotationDatabase.java
13. `NullnessAnnotation.java`  
    https://github.com/spotbugs/spotbugs/blob/master/spotbugs/src/main/java/edu/umd/cs/findbugs/ba/NullnessAnnotation.java
14. `OpcodeStack.java`  
    https://github.com/spotbugs/spotbugs/blob/master/spotbugs/src/main/java/edu/umd/cs/findbugs/OpcodeStack.java
