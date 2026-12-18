# SpotBugs NPE 细节机制的落地差距与改进任务

> 依据文件：`SPOTBUGS_NPE_DETAIL.md`（2026-12-17 阅读版本）。
>
> 对照基线：`SPOTBUGS_ALIGNMENT_PLAN.md` 中 P0-1 ~ P2-3 已全部标记「已完成」，`SPOTBUGS_NPE_RESEARCH.md` 已覆盖抽象域、值号、must-deref、根因与证据分级等主体方案。本文**不重复**这些已完成项，只提取 `SPOTBUGS_NPE_DETAIL.md` 中尚未落地、且不突破项目边界的机制，形成可执行任务。
>
> 项目边界保持不变：Java 17 编译 / Java 25 运行、BCEL 只读新版本 class、生产阶段虚调用目标只来自外部 `caller -> callee` 边、报告范围仅限变更方法的解引用点、核心 finding = 一个 `dereference` + 一个 `rootCause`、JSON / SARIF / 文本向后兼容。

---

## 一、适用性判定

| `SPOTBUGS_NPE_DETAIL.md` 技术点 | 当前实现状态 | 是否应用 | 结论 |
| --- | --- | --- | --- |
| 字节码 → CFG → 抽象解释 → 空值数据流 | `IntraProceduralNullAnalyzer.runDataflow()` 已实现隐式 CFG 与 worklist 迭代 | 不重复 | 已具备 |
| `ValueNumberDataflow` 别名/引用身份 | `canonicalValueId()` / union-find `phiAliases` / `valueFacts` 已具备 | 不重复 | 已具备 |
| `IsNullValueDataflow` 状态模型 | `NullState` sealed interface 含 Checked*/Infeasible/ExceptionValue/NCP2/NCP3 | 不重复 | 已具备 |
| `IFNULL`/`IFNONNULL`/`IF_ACMPEQ`/`IF_ACMPNE` 分支精化 | `refineLocal()` / `refineComparedNull()` + 不可行边剪枝已具备 | 不重复 | 已具备 |
| 解引用指令集合（GETFIELD/PUTFIELD/INVOKE*/ARRAYLENGTH/AALOAD/MONITOR*/ATHROW） | `dereferencedSlot()` 已覆盖 | 不重复 | 已具备 |
| 异常 CFG 与异常路径传播 | `propagateExceptionHandlers()` + `EXCEPTION_PATH` 弱证据已具备 | 不重复 | 已具备 |
| 跨方法返回值/字段/参数传播、结构化根因 | `MethodEffectSummary` / `RootCauseHint` / `InterProceduralBackwardTracer` 已具备 | 不重复 | 已具备 |
| 链式解引用区分多个 receiver（`user.getAccount().getName()`） | 操作数栈逐指令建模，返回值 provenance 已具备 | 不重复 | 已具备 |
| `WarningProperty` / rank / RCN / 抑制 | `WarningProperty` 枚举与 `SuppressionChecker` 已具备 | 不重复 | 已具备 |
| 注解契约（@Nonnull/@CheckForNull/@Nullable/NullMarked） | `NullnessAnnotations` 已覆盖主流注解 | 部分应用 | 补 `@UnknownNullness` 与 `@CheckForNull`/`@Nullable` 分级（P2-1） |
| 非短路 `&` / `\|` 布尔求值导致的 NPE（3.3 节 `FindNullDerefsInvolvingNonShortCircuitEvaluation`） | 无专门识别；`&&` 靠 CFG 自然剪枝 | 应用 | 新增 P1-2 |
| `INVALIDATED` 状态：判空结论因副作用失效（9.2、10.3 节） | 仅清除字段/数组事实，无显式状态，CheckedNonNull 可能被跨调用沿用 | 应用 | 新增 P1-1 |
| 类型分析模块（1.1 节 Type Analysis） | 无轻量类型格；`instanceof` 剪枝已有但无统一类型帧 | 应用 | 新增 P1-3（受外部边约束） |
| 变更点字节码分类：识别空值相关指令、变更变量/字段（10.1 节第一阶段） | 仅做行号 → `InstructionHandle` 映射 | 应用 | 新增 P0-3 |
| 从变更点正向 + 从解引用点反向的双向汇合（11 节） | 分析从方法入口正向、从 deref 跨过程反向，但未以变更点锚定 | 应用 | 新增 P0-1 |
| 变更前/后差异归因 `Risk = NewRisk - ExistingRisk`（12 节 L3） | 只分析新版本，无基线对比 | 应用 | 新增 P0-2（可选输入） |
| 风险证据：传播路径、调用链、触发条件、置信度（10.1 节第五阶段） | 已有 trace / 三集合证据 / confidence，但无结构化触发条件 | 部分应用 | 新增 P2-2 |

---

## 二、改进任务

### P0-1 变更点锚定的双向影响分析

**依据**：`SPOTBUGS_NPE_DETAIL.md` 第十一章「从变更点反向和正向分析」；以 `update(user)` 变更为例，只有变更产生的空值传播到解引用点且中间无有效保护时才形成候选缺陷。

**差距**：当前正向数据流从方法入口开始，反向追踪从 deref 点开始，两者都覆盖整方法；`changedHandles` 仅用于最后过滤报告，不参与空值传播的可达性判定。因此无法排除「变更点与空值链无关」的历史风险。

**实施**：

- 新增 `analysis/ChangeImpactAnalyzer`，输入 `MethodContext` + `ChangedMethodDetail`：
  - 正向：以 `changedHandles()` 为种子，复用 `IntraProceduralNullAnalyzer` 的 transfer 与不可行边集合，计算 `reachableFromChange: Set<InstructionHandle>` 及变更指令产生的空值事实。
  - 反向：从候选 deref handle 出发，沿 `UnconditionalDerefAnalyzer.normalSuccessors()` 的反向图求切片 `backwardSlice`。
  - 汇合：候选 deref 必须属于 `reachableFromChange ∩ backwardSlice`，且 null 源是变更指令本身或由变更指令影响的字段/调用返回值。
- 为 `DerefCandidate` 增加 `changeAnchored: boolean`；`NpeRisk` JSON 增加可选 `changeAnchored` 字段。
- 未被锚定的候选保留为 `POTENTIAL_NPE` 或不报，不进入核心 finding。
- 保留现有整方法分析作为 `--no-change-anchor` 回退开关，避免行为突变。

**验收**：

- `update(user)` 场景（判空后变更方法可能改字段，后续 deref）产生核心 finding 或明确的高风险 `POTENTIAL_NPE`。
- 变更点与 deref 无数据流关联的用例不再产生核心 finding。
- 既有 13 项复杂场景测试与 `mvn test` 通过。

### P0-2 变更前/后差异归因（Risk = NewRisk - ExistingRisk）

**依据**：第十二章 L3 层建议——比较变更前后的分析结果，只把新增风险归因于本次变更；原来已存在的 NPE 路径属于历史缺陷。

**差距**：工具只读取新版本 class，无法区分「本次引入」与「历史存在」。

**实施**：

- CLI 增加可选 `--baseline <dir|jar>`：指向变更前编译产物。未提供时行为完全不变。
- 新增 `diff/RiskDiffer`：用同一套分析流程分别产出 `newRisks` / `oldRisks`，按 `(method signature, deref 字节码位置或映射源码行, rootCause.kind + rootCause.location)` 做匹配。
- 匹配规则：
  - 新有旧无 → `changeIntroduced=true`，可进入核心 finding；
  - 新旧都有且路径等价 → 降为 `POTENTIAL_NPE` 并标记 `preExisting`；
  - 旧有新无 → 标记 `riskReduced`，仅输出统计，不生成 finding。
- 实现时按「具体缺陷路径与可达性」比较，而不是对风险分数做减法（遵循文档第十二章注释）。
- JSON 增加可选 `changeIntroduced` / `preExisting` 字段；SARIF 与文本保持兼容。

**验收**：

- 提供 baseline 时，历史缺陷不再计入本次变更的核心 finding。
- 不提供 baseline 时，现有输出与退出码不变。
- `mvn test` 通过，新增 baseline 对比测试。

### P0-3 变更点指令分类与空值影响识别

**依据**：第十章 10.1 第一阶段——识别新增/删除/修改的字节码指令，提取变更涉及的局部变量和字段，识别新增方法调用和返回值，定位可能影响空值状态的指令。

**差距**：`ChangedMethodResolver` 只返回 `InstructionHandle` 集合与源码行，不区分指令是否影响空值。

**实施**：

- 扩展 `ChangedMethodDetail`，为每个变更 handle 附加 `ChangedInstructionKind`：
  - `NULL_LITERAL`（ACONST_NULL + ASTORE）
  - `NEW_OBJECT`（NEW / 数组创建）
  - `REF_RETURN_CALL`（调用后写入引用局部变量）
  - `FIELD_WRITE`（PUTFIELD / PUTSTATIC）
  - `DEREF`（现有解引用指令集合）
  - `OTHER`
- 提取变更涉及的局部槽位（结合 `LocalVariableTable`）与字段名（GET/PUTFIELD、GET/PUTSTATIC）。
- 分类结果供 P0-1 判定「变更是否可能影响空值」；`DEREF` 类变更直接进入解引用候选。
- JSON 增加可选 `changedInstructions: [{kind, line, instruction}]` 摘要，扩展 finding 可不带。

**验收**：

- `new file mode` 与无 `LineNumberTable` 场景仍按原规则纳入。
- 仅修改无关算术指令的方法不产生 NPE 候选。
- `mvn test` 通过。

### P1-1 显式 INVALIDATED 状态与判空结论失效

**依据**：9.2 节字段别名/方法副作用、10.3 节「特别建议增加 INVALIDATED 机制」——`if (x != null) { refresh(); x.f(); }` 中若 `refresh()` 可能修改共享对象状态，不能无条件沿用判空结论。文档明确说明 `INVALIDATED` 是建议增加的工程状态，非 SpotBugs 原生状态。

**差距**：`invalidateValuePath()` / `invalidateReceiverFields()` 会清除字段事实，但没有显式状态，且 `CheckedNonNull` 等判空结论可能跨未知副作用的调用继续生效。

**实施**：

- 在 `NullState` 增加 `record Invalidated(NullState previous, String cause)`：
  - `isDefinitelyNull/NonNull/isChecked()` 返回 false；
  - `isPotentiallyRisky()` 仅在 `previous` 可报告时为 true；
  - `join(Invalidated, X)` 先对 `previous` 与 `X` 做既有 `join`，再保留弱证据 `INVALIDATED_BY_CALL`。
- 在 `IntraProceduralNullAnalyzer` 处理 `INVOKE*` 时：
  - 有 `MethodEffectSummary` 且字段写入集合可判定：只失效相关字段/静态/数组路径（保持现有精度）；
  - 无摘要或副作用未知：对 receiver 的字段/静态字段事实写 `Invalidated`，同时失效对应的 `Checked*` 判空事实。
- `WarningProperty.fromWeakReason()` 增加 `INVALIDATED_BY_CALL`；rank 按弱核心结论处理。
- 核心 finding 升级规则（`finalizeVerdict()`）要求 provenance 对应的状态不是 `Invalidated`。

**验收**：

- 既有 `fieldFactsAreInvalidatedWhenMutatingMethodIsCalled` 与别名测试不回归。
- 新增用例：`this.user` 判空后调用未知副作用方法再解引用，结论为 `POTENTIAL_NPE`（弱证据），不是 `SAFE` 或核心 `CONFIRMED_NPE`。
- `mvn test` 通过。

### P1-2 非短路布尔求值导致的解引用识别

**依据**：3.3 节——`if (user != null & user.isActive())` 使用非短路 `&`，`user.isActive()` 可能在 `user == null` 时执行；SpotBugs 有 `FindNullDerefsInvolvingNonShortCircuitEvaluation`。

**差距**：当前对 `&&` 的短路安全依赖 CFG 自然剪枝，但没有专门识别 `&`/`|` 生成的字节码形态，报告中也无区分证据。

**实施**：

- 在 `IntraProceduralNullAnalyzer` 增加非短路模式识别：检测同一表达式中两次独立条件求值经 `IAND`/`IOR`（或等价 `IFNE`/`IFEQ` 合并）汇合，且其中一侧条件为 null 检查、另一侧为 receiver 解引用。
- 对满足模式的 deref 点：
  - 保留其空值状态判定，不假设短路保护；
  - 增加弱证据原因 `NON_SHORT_CIRCUIT` 与 `WarningProperty.NON_SHORT_CIRCUIT`；
  - `ruleId` 使用 `NP_NULL_ON_SOME_PATH`，在文本说明中标注「非短路布尔表达式」。
- 增加测试对照：`&&` 版本不报，`&` 版本报潜在风险。

**验收**：

- `&&` 用例仍为安全，`&` 用例产生带 `NON_SHORT_CIRCUIT` 证据的风险。
- 不影响 `Objects.isNull/nonNull` 与 `instanceof` 谓词识别。
- `mvn test` 通过。

### P1-3 轻量类型分析帧

**依据**：1.1 节核心模块表列出「类型分析：确定变量和对象的类型」；5.3 节指出虚调用目标解析依赖类型数据。

**差距**：当前无统一类型信息来源；`instanceof` 剪枝只处理已知 null 场景，`CHECKCAST` 未参与类型/非空推理。

**实施**：

- 新增 `analysis/TypeFrame`，基于 BCEL 指令与常量池记录局部/栈槽的声明类型与已知运行时类型。
- 用途限定在不突破边界的范围内：
  - `INSTANCEOF` 为 true 的分支可推出 receiver 非空（与现有 null 剪枝互补）；
  - `CHECKCAST` 本身不作为解引用点，但保留类型信息避免误把 cast 后引用当作未知来源；
  - 虚调用目标集合**仍只来自外部边**，类型信息仅用于校验边的 receiver 类型一致性并记录 `TYPE_MISMATCH` 告警，不做本地 CHA 展开。
- 类型信息写入 trace 与可选 JSON `typeEvidence` 字段。

**验收**：

- `instanceof` + 解引用用例结论不弱化。
- 生产模式下未出现本地 CHA 扩展调用目标。
- `mvn test` 通过。

### P2-1 注解语义补全：`@UnknownNullness` 与 `@CheckForNull` 分级

**依据**：5.1 节注解表包含 `@Nonnull`、`@CheckForNull`、`@Nullable`、`@UnknownNullness`；研究文档指出普通 `@Nullable` 与 `@CheckForNull` 在 SpotBugs 中可报告的强度不同。

**差距**：`NullnessAnnotations` 已处理 NullMarked/NullUnmarked 与主流畅注解，但未显式建模 `@UnknownNullness`，也未区分 `@CheckForNull`（可报告的返回值约束）与仅作为兜底的 `@Nullable`。

**实施**：

- 增加 `UNKNOWN_NULLNESS_ANNOTATIONS` 集合（如 `edu.umd.cs.findbugs.annotations.UnknownNullness`、`org.jspecify.annotations.NullUnmarked` 的显式注解形式），命中时返回 `UNKNOWN` → `UNVALIDATED_INPUT`，不进入核心 finding。
- 区分 `CHECK_FOR_NULL_ANNOTATIONS` 与通用 `NULLABLE_ANNOTATIONS`：前者返回值可生成带 provenance 的可报告弱证据，后者保持现有「仅 `@Nullable` 仍为 `POTENTIAL_NPE`」语义不变。
- 保留既有继承/默认注解优先级。

**验收**：

- 仅标注 `@Nullable` 的用例仍为 `POTENTIAL_NPE`（不改核心判定）。
- `@UnknownNullness` 用例为 `UNVALIDATED_INPUT`。
- `mvn test` 通过。

### P2-2 结构化风险证据链：触发条件、传播路径、调用链

**依据**：10.1 第五阶段「风险证据生成」要求给出具体变更点、变量空值传播路径、触发 NPE 的指令、相关调用链、触发条件及分析置信度。

**差距**：现有 trace 为字符串，三集合证据只给出 `method@position(line)`，没有结构化的触发条件与传播序列。

**实施**：

- `NpeRisk` 增加可选字段：
  - `triggerConditions: [{kind, handle, line}]`（判空分支、异常路径、非短路表达式等）
  - `propagationPath: [{handle, line, state}]`（null 源 → 中间赋值/字段写 → deref）
  - `callChain: [MethodSignature]`（来自 tracer 的调用链，保持外部边来源说明）
- 核心 finding 必须包含 `propagationPath` 与 `triggerConditions`；扩展 finding 可省略。
- JSON 输出为附加字段；SARIF 通过 `properties` 携带，文本渲染为缩进列表。

**验收**：

- 核心 finding 的 `dereference`、`rootCause`、`propagationPath` 三者位置一致可解释。
- 下游消费现有 JSON/SARIF 字段不受影响。
- `mvn test` 通过。

---

## 三、实施顺序

```text
P0-3 变更点指令分类
  ↓
P0-1 变更点锚定双向分析（消费 P0-3 分类结果）
  ↓
P0-2 变更前后差异归因（可选 baseline）
  ↓
P1-1 INVALIDATED 状态
  ↓
P1-2 非短路布尔求值
  ↓
P1-3 轻量类型帧
  ↓
P2-1 注解语义补全
  ↓
P2-2 结构化证据链
```

说明：P0-3 → P0-1 → P0-2 构成「只报告本次变更引入的 NPE」的完整闭环，应优先完成；P1/P2 为精度与可解释性增强，可在闭环验证后并行推进。每项任务先补测试或锁定行为，再改实现，最后运行 `mvn test`（推荐 Temurin JDK 25.0.5.1 验证 Java 17 目标产物）。

---

## 四、当前状态

| 阶段 | 状态 | 主要落点 |
| --- | --- | --- |
| P0-1 变更点锚定的双向影响分析 | 已完成 | `ChangeImpactAnalyzer`、`DerefCandidate.changeAnchored`、`--no-change-anchor` |
| P0-2 变更前/后差异归因 | 已完成 | `RiskDiffer`、`--baseline`、`RiskEvidence.changeIntroduced/preExisting` |
| P0-3 变更点指令分类与空值影响识别 | 已完成 | `ChangeInstructionKind`、`ChangedMethodDetail.instructionKinds`、`DiffMapper.classify()` |
| P1-1 显式 INVALIDATED 状态与判空结论失效 | 已完成 | `NullState.Invalidated`、`invalidateCheckedFacts()`、`INVALIDATED_BY_CALL` |
| P1-2 非短路布尔求值导致的解引用识别 | 已完成 | `FrameState.nonShortCircuit`、`IAND`/`IOR` 谓词识别、`NON_SHORT_CIRCUIT` |
| P1-3 轻量类型分析帧 | 已完成 | `TypeFrame`、`typeEvidence`、`TYPE_MISMATCH` 告警 |
| P2-1 注解语义补全 | 已完成 | `UNKNOWN_NULLNESS_ANNOTATIONS`、`CHECK_FOR_NULL_ANNOTATIONS`、测试夹具 |
| P2-2 结构化风险证据链 | 已完成 | `RiskEvidence`、`propagationPath`/`triggerConditions`/`callChain`、JSON/SARIF/文本输出 |

实施说明：

- 新增回归测试 `ImprovementTasksTest`，逐项锁定八项任务的关键行为。
- `mvn clean test` 全量通过（111 项测试，0 失败 / 0 错误）。
- 未改变项目边界：Java 17 目标、BCEL 只读新版本 class、虚调用目标仅来自外部边、核心 finding 结构、JSON/SARIF/文本向后兼容。
- `--baseline` 与 `--no-change-anchor` 均为可选参数，不提供时保持原有行为。
