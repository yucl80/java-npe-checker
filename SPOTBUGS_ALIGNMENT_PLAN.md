# SpotBugs 对齐差距实施计划

本计划承接 `SPOTBUGS_NPE_RESEARCH.md` 与上一轮差距分析，按优先级逐项实施。目标是补齐三项 SpotBugs 机制的等价能力：

1. `ValueNumberDataflow`：引用身份与别名；
2. `IsNullValueDataflow`：空值状态传播；
3. `FindNullDeref`：解引用风险识别与证据分级。

---

## 总原则

- 不改变需求边界：仅报告变更方法中的解引用点；根因可来自任意方法。
- 不改变核心 finding 结构：一条 finding = 一个 `dereference` + 一个 `rootCause`。
- 不破坏既有输出：JSON / SARIF / 文本保持向后兼容。
- 每阶段先补测试或锁定行为，再改实现，最后运行 `mvn test`。
- `POTENTIAL_NPE`、契约违背、RCN 等扩展结论继续默认输出。

---

## P0：先修正核心判定语义

### P0-1 基于值号的 must-deref 核心升级

**差距**：当前 `candidate.unconditionalDeref()` 使用 `isOnAllPaths(derefHandle)`，即 deref 点是否被方法入口 post-dominate；SpotBugs 使用 `derefSet.isUnconditionallyDereferenced(valueNumber)`，即从 null 值产生点看是否所有正常路径都会 deref 该值。

**实施**：

- 为 `DerefCandidate` 增加 `valueUnconditionallyDereferenced` 字段。
- 在 `UnconditionalDerefAnalyzer` 中提供基于值号和起始点的查询。
- 在 `findDereferenceRisks()` 中：
  - 计算候选值对应的 null 源指令集合；
  - 若存在源点使该值号被无条件 deref，则设置 `valueUnconditionallyDereferenced=true`。
- `InterProceduralBackwardTracer.finalizeVerdict()` 改用该字段决定是否把 provenance 明确的 `MaybeNull` 升级为 `CONFIRMED_NPE`。
- 保留 `unconditionalDeref` 字段用于既有报告/rank 语义，避免破坏兼容。

**验收**：

- `conditionalNullThenDeref` 仍为无条件。
- `derefOnlyOnOneBranch` 仍不是无条件。
- `derefMaybeNullReturn`、`nullField` 仍产生核心 finding。
- `mvn test` 通过。

### P0-2 三集合证据与 post-dominator 剪枝

**差距**：缺少 SpotBugs 的 `assignedNullLocationSet / doomedLocations / derefLocationSet`。

**实施**：

- 在 `DerefCandidate` 中携带结构化证据：
  - `assignedNullHandles`
  - `doomedHandles`
  - `derefHandles`
- 按 valueId 关联 null 源、已知 null 观测点、deref 点。
- 用 post-dominator 去掉被更近 deref 点后支配的冗余证据点。
- `NpeRisk` / JSON 输出增加可选证据摘要字段，扩展 finding 可不带。

**验收**：

- 核心 finding 可解释 null 从何处产生、在何处已知 null、在何处 deref。
- 同一值多次 deref 时不重复输出等价根因。

### P0-3 must 分析消费 CFG 可行性并移除 NPE catch 目标

**差距**：`UnconditionalDerefAnalyzer.normalSuccessors()` 只看 BCEL 指令结构，不消费 `runDataflow()` 剪掉的不可能边；NPE catch 只产生弱证据，不从 must 集合移除。

**实施**：

- 将 `IntraProceduralNullAnalyzer` 中已判空的不可行边暴露给 must 分析。
- `normalSuccessors()` 过滤不可行边。
- 对位于 `catch(NullPointerException)`、`catch(RuntimeException)`、`catch(Exception)`、`catch(Throwable)` 中的 deref 点，从 must 集合移除或降级。
- 修正无出口循环的 post-dominator 初值，避免全节点误标 mustReach。

**验收**：

- 判空后不会再把不可能路径算入交集。
- NPE catch 包裹的 deref 不产生核心 confirmed finding。

---

## P1：补齐抽象域与身份精度

### P1-1 `IsNullValue` 抽象域对齐

**差距**：缺少 `CHECKED_NULL/CHECKED_NN`、值级 `EXCEPTION`、`TOP`，且 `Unknown` 语义与 SpotBugs `NN_UNKNOWN` 相反。

**实施**：

- 在 `NullState` 中增加：
  - `CheckedNull`
  - `CheckedNonNull`
  - `Infeasible`（对应 TOP）
  - `ExceptionValue` 包装或 flag
- `isPotentiallyRisky()` 不再把纯 `Unknown` 视为风险。
- 判空精化写 `Checked*`，普通赋 null 写 `DefiniteNull`。
- 异常 handler 中保留值级异常标记，而不是清空全部事实。
- 不可行边写 `Infeasible` 并参与 merge。
- monitor 指令参与 KaBoom。

**验收**：

- `Unknown` 只产生 `UNVALIDATED_INPUT`，不进入 `POTENTIAL_NPE`。
- `IFNULL/IFNONNULL` 产生的状态可通过 `isChecked()` 识别。
- 异常路径能独立记录 `EXCEPTION_PATH` 证据。

### P1-2 真实 ValueNumber 与定向字段传播

**差距**：当前 `String valueId` 是语法标识，没有等价类与 `knownValueMap`；字段/静态/数组事实会被调用粗暴清空。

**实施**：

- 引入 `ValueId` 值对象与 `ValueNumberFrame`。
- 用 union-find/phi 节点维护等价类。
- 增加 `knownValueMap: ValueId -> NullState`。
- `PUTFIELD -> GETFIELD` 改为 `AvailableLoad(receiverId, field)` 定向传播。
- 调用导致失效时，只清除被调用方法实际可能修改的字段/静态/数组路径；无摘要时保守失效但记录原因。

**验收**：

- 局部别名和 phi 场景状态保持一致。
- 无副作用调用不再清空无关字段事实。

---

## P2：根因、证据与抑制体系

### P2-1 结构化根因替代 trace 字符串判定

**差距**：`finalizeVerdict()` 依赖 `[NULL_ROOT]`、`[安全]`、`(line ...)` 判断证据。

**实施**：

- 给 `DerefCandidate` 增加结构化 `RootCauseEvidence`：
  - `kind`
  - `location`
  - `originState`
  - `safeCompetingPaths`
- tracer 使用结构化证据，不再解析中文 trace 文本。
- 保留 trace 作为人类可读说明。

**验收**：

- 核心 finding 的 `rootCause.kind()` 和 `location()` 来自结构化 hint。
- 多调用点场景仍按字节码顺序取首个 `DefiniteNull`。

### P2-2 WarningProperty / rank 体系

**差距**：当前只有 `weakEvidence: boolean` 和 `weakEvidenceReason`。

**实施**：

- 增加属性集合：
  - `ON_EXCEPTION_PATH`
  - `SWITCH_DEFAULT`
  - `NPE_CATCH`
  - `MANY_NULL_TESTS`
  - `LONG_RANGE_NULL_SOURCE`
  - `IN_UNCALLABLE_METHOD`
  - `ALL_DANGEROUS_TARGETS`
  - `SAFE_COMPETING_TARGET`
- 输出 `confidence`、`rank`、`evidence[]`。
- 文本/JSON/SARIF 保持兼容，新增字段为附加字段。

**验收**：

- 弱证据结论 rank 降低。
- 所有危险目标场景 rank 提高。

### P2-3 RCN 与抑制清单完善

**差距**：RCN 覆盖窄，缺少 try-with-resources、assertion 链、cloned finally 等抑制。

**实施**：

- 扩展 assertion 方法识别：`Objects.requireNonNull`、`checkNotNull`、`assertNotNull` 等。
- 识别 Java 11+ try-with-resources 生成的 null check。
- 对连续多次判空降级为 `MIGHT_BE_INFEASIBLE`。
- 对编译器 cloned finally 去重。

**验收**：

- 冗余 null 检查不触发 `--fail-on-risk`。
- 判空链后的 deref 不再误报为核心 finding。

---

## 实施顺序

```text
P0-1 值号 must-deref 升级
  ↓
P0-2 三集合证据
  ↓
P0-3 CFG 可行性/NPE catch
  ↓
P1-1 抽象域
  ↓
P1-2 ValueNumber/字段传播
  ↓
P2-1 结构化根因
  ↓
P2-2 WarningProperty/rank
  ↓
P2-3 RCN 抑制
```

---

## 当前状态

| 阶段 | 状态 |
| --- | --- |
| P0-1 基于值号的 must-deref 核心升级 | 已完成 |
| P0-2 三集合证据与 post-dominator 剪枝 | 已完成 |
| P0-3 must 分析消费 CFG 可行性并移除 NPE catch 目标 | 已完成 |
| P1-1 IsNullValue 抽象域对齐 | 已完成 |
| P1-2 真实 ValueNumber 与定向字段传播 | 已完成 |
| P2-1 结构化根因替代 trace 字符串判定 | 已完成 |
| P2-2 WarningProperty / rank 体系 | 已完成 |
| P2-3 RCN 与抑制清单完善 | 已完成 |
