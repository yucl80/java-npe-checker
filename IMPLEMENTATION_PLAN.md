# BCEL NPE Checker 现状梳理与实施计划

本文件梳理现有工程的实现情况，并给出基于 `REQUIREMENTS.md` 和 `DESIGN.md` 的实施计划。

> 说明：下文“现有工程/差距”部分保留的是改造前快照。当前实现状态以 `DESIGN.md`、源码与测试为准；`ClassRepository` 接口、外部调用边、diff 映射、provenance 核心判定、结构化根因、多调用点消歧及 JSON schema 均已落地。

## 当前完成状态（2026-12-16）

| 项目 | 状态 |
|---|---|
| Java 17 编译目标 | 已完成（`pom.xml` 设置 `release=17`） |
| 外部 `caller -> callee` 调用边输入与严格校验 | 已完成（含格式错误、缺字段、重复边、无法定位调用点告警） |
| `ClassRepository` / `CallSiteResolver` 分层 | 已完成 |
| 虚调用目标完全来自外部边，不再本地 CHA 展开 | 已完成 |
| git diff 新增文件、纯删除行完整签名匹配、无 LNT 方法级降级 | 已完成并有端到端测试 |
| provenance 限定的核心 finding 升级 | 已完成 |
| `MethodEffectSummary` 结构化根因与 `RootCauseHint` | 已完成 |
| 多调用点按字节码顺序取首个 `DefiniteNull` | 已完成 |
| JSON 核心/扩展 schema、SARIF、文本输出 | 已完成并有回归测试 |
| Java 25 运行时兼容性 | 已验证（Temurin JDK 25.0.5.1 运行 `mvn test` 通过） |

---

## 一、现有工程功能梳理

### 1. 总体状态

现有工程已经具备一套较完整的 NPE 静态分析骨架，主要流程为：

1. 构建调用图；
2. 解析 git diff 并映射变更方法；
3. 方法内数据流/控制流分析；
4. 跨过程回溯；
5. 输出文本 / JSON / SARIF。

但现有实现与确认后的需求仍有几处关键差异：调用图不应由工具自行构建、外部边无 `callSiteLine`、核心 finding 需要 `dereference + rootCause` 双位置、变更方法定位规则不完整、构建目标需要从 Java 25 调整为 Java 17。

### 2. 功能清单

| 功能域 | 现有实现 | 状态 | 与需求关系 |
|---|---|---|---|
| CLI 入口 | `NpeCheckerMain` 支持 `--classes`、`--diff`、`--changes`、`--format`、`--fail-on-risk` 等 | 已实现 | 可复用，需增加外部调用边参数 |
| 调用图构建 | `CallGraphBuilder` 扫描目录/JAR，构建反向调用图，支持 CHA 展开虚调用，索引字段写入点 | 已实现但与需求冲突 | 生产流程应改为消费外部调用边；builder 迁移为测试工具 |
| git diff 解析 | `DiffMapper` 解析 unified diff，提取 hunk 新行号，支持删除行锚定 | 部分实现 | 缺新增文件整类展开、纯删除行按签名匹配、无 `LineNumberTable` 方法级降级 |
| 显式变更行 | 支持 `Class:line1,line2` | 已实现 | 可保留为辅助输入 |
| 方法内数据流 | `IntraProceduralNullAnalyzer` 基于 worklist 分析 BCEL 指令，支持分支精化、异常边、数组元素、嵌套字段、`Objects` 检查、`instanceof` 等 | 已实现 | 可复用，需增加 `Origin` 结构化根因信息 |
| 空值抽象域 | `NullState` 包含确定 null、确定非 null、可能 null、来自参数/字段/调用、KaBoom 等状态 | 已实现 | `DefiniteNull` 产生核心 finding；有明确 provenance 根因且必然解引用时 `MaybeNull` 也可升级 |
| 无条件解引用判定 | `UnconditionalDerefAnalyzer` 使用后向 must 分析与后支配计算 | 已实现 | 与 `FromCall` / `FromField` provenance 共同构成核心 finding 升级条件 |
| 跨函数回溯 | `InterProceduralBackwardTracer` 支持参数、字段、调用返回值回溯，含调用环检测和深度限制 | 已实现但需解耦 | 需改为基于外部调用边，不再依赖自构建调用图 |
| 方法摘要 | `NullnessSummaryDatabase` 预计算可空返回、必然解引用参数、被写字段集合 | 已实现 | 可复用逻辑，需改为按需分析 callee class + 缓存 |
| 注解契约 | `NullnessAnnotations` 识别 `@Nonnull`、`@Nullable`、`@NullMarked` 等 | 已实现 | 作为扩展 finding 继续默认输出 |
| 抑制机制 | `SuppressionChecker` 支持注解抑制 | 已实现 | 可保留 |
| 结果模型 | `NpeRisk` 记录 rule、verdict、位置、trace 等 | 部分实现 | 缺 `findingType`、核心 finding 的 `dereference/rootCause` 双位置结构 |
| 输出格式 | `NpeRiskReporter` 支持文本、JSON、SARIF 2.1.0 | 已实现 | 继续保留；JSON 需扩展 schema，SARIF/文本保持兼容 |
| 结构化输出隔离 | 报告写 stdout，进度写 stderr | 已实现 | 可复用 |
| 退出码 | 支持 `0/1/2/3` | 已实现 | 可复用 |
| 测试 | 覆盖 CLI、diff、分析分支、嵌套对象、注解、跨过程、报告等 | 已实现 | 需补充外部边、新 diff 规则、核心 finding schema 等测试 |

### 3. 主要差距

| 差距 | 影响 | 改造方向 |
|---|---|---|
| `pom.xml` 使用 Java 25 | 与“Java 17 编译目标”不一致 | 改为 Java 17，并在 Java 25 上验证兼容性 |
| 生产流程自行构建调用图 | 与“外部提供调用边”冲突 | 引入 `CallEdgeProvider`，生产流程不再使用自构建调用图 |
| 外部边无 `callSiteLine` | 无法直接定位调用点 | 新增 `CallSiteResolver`，按 callee 签名在 caller 字节码中定位 |
| 新增文件未整类展开 | 变更方法集合不完整 | 解析 `new file mode`，展开整类方法 |
| 纯删除行未做签名匹配 | 删除行所在方法可能漏报 | 方法仍存在则按签名匹配；不存在则跳过 |
| 无 `LineNumberTable` 直接跳过 | 无法满足方法级报告 | `Location` 支持 `METHOD` 精度 |
| finding 只有单位置和 `trace` | 根因不具备结构化位置 | 核心 finding 增加 `dereference` 与 `rootCause` |
| 扩展结论默认输出口径 | 需求已确认保留并默认输出 | 保持现状，通过 `findingType` 与核心 finding 区分 |

---

## 二、实施计划

### 阶段 1：构建基线对齐

**目标**：将工程基线调整到 Java 17，并确保 Java 25 运行时兼容。

**任务**：

- 修改 `pom.xml`，将 `maven.compiler.release` 从 `25` 改为 `17`。
- 检查源码是否使用 Java 21+ API 或语法。
- 分别在 Java 17 和 Java 25 上运行 `mvn clean verify`。
- 更新 `README.md` 中的 Java 版本描述。

**完成标准**：

- Java 17 下编译和测试通过。
- Java 25 运行时下已有测试通过。

---

### 阶段 2：外部调用边接入

**目标**：生产流程改为消费外部调用边，不再自行构建调用图。

**任务**：

- 定义 `CallEdgeInput` 数据模型。
- 定义 `CallEdgeProvider` 接口。
- CLI 增加外部调用边输入参数，例如 `--call-edges <file>`。
- `NpeCheckerMain` 改为从 `CallEdgeProvider` 获取调用关系。
- 将 `CallGraphBuilder` 从生产流程移除，迁移或复制为测试用 `BytecodeCallEdgeExtractor`。
- 基于外部边建立 caller/callee 正向与反向索引，供跨过程回溯使用。

**完成标准**：

- 生产分析流程不再调用 `CallGraphBuilder`。
- 测试工具能从字节码生成符合 `CallEdgeInput` 格式的 JSON。

---

### 阶段 3：调用点解析与消歧

**目标**：在没有 `callSiteLine` 的情况下定位调用指令。

**任务**：

- 新增 `CallSiteResolver`。
- 在 caller 字节码中按 callee 类名、方法名、descriptor 扫描匹配调用指令。
- 实现多调用点消歧：
  - 逐一分析匹配调用点；
  - 取第一个能推导出 `DefiniteNull` 的调用点作为根因；
  - 若多个都满足，取字节码指令顺序第一个。
- 增加多调用点场景测试。

**完成标准**：

- 同一 caller 多次调用同一 callee 时，根因定位符合约定策略。

---

### 阶段 4：变更方法定位增强

**目标**：补齐 diff 规则和无 `LineNumberTable` 降级。

**任务**：

- 将 `DiffMapper` 拆分为 `GitDiffParser` 与 `ChangedMethodResolver`。
- `GitDiffParser` 负责解析：
  - 新增行；
  - 修改行；
  - 删除行锚点；
  - 新增文件标记。
- `ChangedMethodResolver` 负责：
  - 新增/修改行通过 `LineNumberTable` 映射方法；
  - 新增文件整类方法纳入；
  - 纯删除行方法仍存在时按签名匹配；
  - 方法已删除时跳过。
- 新增 `Location` 模型，支持 `LINE` 与 `METHOD` 两种精度。
- 无 `LineNumberTable` 时输出方法级报告，不再直接跳过。

**完成标准**：

- `REQUIREMENTS.md` 第 4 节所有规则均有测试覆盖。

---

### 阶段 5：核心 NPE 与根因追踪

**目标**：让核心 finding 具备可定位的根因。

**任务**：

- 为空值状态增加结构化 `Origin`，记录 null 来源位置。
- 新增 `DefiniteNullDereferenceDetector`，只在 `DefiniteNull` 时产出核心 finding。
- 新增/改造 `MethodEffectAnalyzer`：
  - 按需分析 callee class；
  - 生成返回空值、参数解引用、字段写入等效果；
  - 按 `MethodSignature` 缓存；
  - 检测递归环。
- 改造 `RootCauseTracer`：
  - 从 dereference 点回溯 `Origin`；
  - 支持字段置空、字段未初始化、callee 返回 null、caller 传入 null 等根因；
  - 根因位置带文件、函数、行号；
  - 无 `LineNumberTable` 时退化为方法级位置。

**完成标准**：

- 跨函数调用、多函数修改对象值、多层嵌套对象体场景均能输出核心 finding。
- 核心 finding 的根因位置完整。

---

### 阶段 6：结果模型与报告输出

**目标**：支持核心 finding 与扩展 finding 分层输出。

**任务**：

- `NpeRisk` 增加 `findingType`：
  - `DEFINITE_NPE`
  - `EXTENDED`
- 核心 finding 增加：
  - `dereference`
  - `rootCause`
- 扩展 finding 保留现有字段和 `trace`，继续默认输出。
- `JsonReporter` 按新 schema 输出。
- `SarifReporter` 与文本 Reporter 保持可用。
- 确保结构化输出时报告写 stdout、进度写 stderr。

**完成标准**：

- JSON 输出中核心 finding 与扩展 finding 可明确区分。
- 核心 finding 满足双位置结构。
- 既有 SARIF / 文本输出不回归。

---

### 阶段 7：测试工具与验收用例

**目标**：补齐实施后的回归测试与验收场景。

**任务**：

- 为 `BytecodeCallEdgeExtractor` 增加测试。
- 为 `CallEdgeProvider` 增加加载与格式校验测试。
- 为 `CallSiteResolver` 增加多调用点测试。
- 为 `ChangedMethodResolver` 增加：
  - 新增文件；
  - 纯删除行方法存在；
  - 纯删除行方法已删除；
  - 无 `LineNumberTable` 测试。
- 为核心 finding 增加：
  - 确定为空；
  - 可能为空不产核心 finding；
  - 根因在 callee；
  - 根因在字段写入方法；
  - 多层嵌套字段路径测试。
- 为报告输出增加 JSON schema 测试。

**完成标准**：

- `DESIGN.md` 第 11 节所有测试场景通过。
- `mvn clean verify` 通过。

---

## 三、建议改造顺序

```text
Java 版本对齐
    ↓
外部调用边接口
    ↓
调用点解析
    ↓
变更方法定位
    ↓
根因追踪与分析增强
    ↓
结果模型与报告输出
    ↓
测试工具与验收
```

建议先完成输入边界和变更方法定位，因为这两部分决定分析范围；之后再改造根因和输出，最后补齐测试。

---

## 四、主要文件改造清单

| 文件/类 | 改造类型 |
|---|---|
| `pom.xml` | Java 版本调整 |
| `NpeCheckerMain.java` | 接入外部调用边、调整编排 |
| `DiffMapper.java` | 拆分为 `GitDiffParser` / `ChangedMethodResolver` |
| `CallGraphBuilder.java` | 生产流程移除，迁移为测试工具 |
| `NpeRisk.java` | 增加 `findingType`、核心 finding 双位置结构 |
| `NpeRiskReporter.java` | JSON schema 扩展，SARIF/文本兼容 |
| `InterProceduralBackwardTracer.java` | 基于外部边回溯，输出结构化根因 |
| `IntraProceduralNullAnalyzer.java` | 为空值状态增加 `Origin` |
| `NullnessSummaryDatabase.java` | 保留扩展分析用途，core 摘要改为按需 |
| 新增 `CallEdgeInput.java` | 外部调用边模型 |
| 新增 `CallEdgeProvider.java` | 外部调用边接口 |
| 新增 `CallSiteResolver.java` | 调用点定位与消歧 |
| 新增 `MethodEffectAnalyzer.java` | callee 效果按需分析 |
| 新增 `Location.java` | 文件/函数/行号位置模型，支持方法级精度 |
| 新增 `BytecodeCallEdgeExtractor.java` | 测试用调用边生成工具 |

---

## 五、风险与注意事项

1. **外部调用边完整性**
   - 外部边不完整会导致跨函数根因追踪失败。
   - 需要提供边数据格式校验和错误提示。

2. **无 `callSiteLine` 的歧义**
   - 多次调用同一 callee 时依赖字节码顺序推导。
   - 可能影响根因精度，需通过测试锁定行为。

3. **Java 25 兼容**
   - 编译目标降为 Java 17 后，仍需验证 Java 25 运行时。
   - 不应引入仅在 Java 21+ 可用的 API。

4. **输出兼容性**
   - 扩展 finding 继续默认输出，不能因新增核心 finding schema 破坏现有消费方。
   - 建议通过 `findingType` 做显式区分。

5. **性能**
   - callee 效果分析需缓存，避免重复扫描同一 class。
   - 递归调用需检测调用环。
