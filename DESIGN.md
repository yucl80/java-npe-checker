# BCEL NPE Checker 方案设计

本文件描述基于 `REQUIREMENTS.md` 的方案设计，作为实施和版本管理的依据。总体策略是**在现有实现上改造**，保留已有分析能力，补齐需求差异。

---

## 1. 设计依据

- 需求文件：`REQUIREMENTS.md`
- 技术基线：Java 17 编译目标，兼容 Java 25 运行时；Apache BCEL。
- 分析对象：标准 git diff + 新版本编译后的 class + 对应源码/源码根目录。
- 报告范围：仅限变更方法；dereference 点必须在变更方法内，根因可在任意方法。
- 调用关系：外部只提供 `caller -> callee` 调用边，不提供方法摘要，也不提供 `callSiteLine`。
- callee 效果：由本工具分析 callee 的 class 得到。

---

## 2. 总体架构

```text
git diff + 源码根目录 + 新版本 class
        │
        ▼
GitDiffParser / ChangedMethodResolver
        │  新增/修改行 -> LineNumberTable -> 变更方法
        │  纯删除行 -> 方法签名匹配或跳过
        │  新增文件 -> 整类所有方法
        ▼
CallEdgeProvider（外部模块提供）
        │  仅 caller -> callee 调用边
        ▼
ClassRepository（新版本 class 索引）
        │
        ├── MethodEffectAnalyzer：按需分析 callee class，生成方法效果摘要
        │
        └── IntraProceduralNullAnalyzer：变更方法内 CFG + 数据流分析
                    │
                    ├── DefiniteNullDereferenceDetector：核心 NPE 结论
                    │
                    └── 既有扩展分析：POTENTIAL_NPE / 契约违背 / 冗余 null 检查等
                    │
                    ▼
            CallSiteResolver + RootCauseTracer
                    │
                    ▼
            Finding 模型
                    │
                    ▼
            JsonReporter / SarifReporter / TextReporter
```

---

## 3. 模块划分

| 模块 | 职责 | 来源 |
|---|---|---|
| `NpeCheckerMain` | CLI 解析、流程编排、退出码 | 改造现有 |
| `GitDiffParser` | 解析标准 git diff，提取新增/修改/删除行、新增文件标记 | 从 `DiffMapper` 拆分 |
| `ChangedMethodResolver` | 将 diff 行号映射到新版本 class 方法 | 新增，复用 `DiffMapper` 逻辑 |
| `CallEdgeProvider` | 加载外部调用边 | 新增接口 |
| `CallEdgeInput` | 外部调用边数据模型 | 新增 |
| `CallSiteResolver` | 无 `callSiteLine` 时从 caller 字节码定位调用指令 | 新增 |
| `ClassRepository` | class 索引、方法查找、继承关系查询 | 从 `CallGraphBuilder` 抽取 |
| `MethodEffectAnalyzer` | 分析 callee class，生成方法效果摘要 | 新增，复用现有摘要逻辑 |
| `IntraProceduralNullAnalyzer` | 方法内控制流/数据流分析 | 复用并增强 |
| `UnconditionalDerefAnalyzer` | 后向 must 分析与后支配计算 | 复用 |
| `DefiniteNullDereferenceDetector` | 只筛选核心确定为空结论 | 新增 |
| `RootCauseTracer` | 回溯根因并输出结构化位置 | 改造现有 tracer |
| `Finding` / `NpeRisk` | 统一结果模型，区分核心与扩展 finding | 改造现有 |
| `JsonReporter` | JSON 结构化输出 | 改造现有 reporter |
| `SarifReporter` / `TextReporter` | 保留既有输出格式 | 复用 |
| `BytecodeCallEdgeExtractor` | 测试用，从字节码生成调用边 | 新增到测试代码 |

---

## 4. 核心流程

1. 解析 CLI，读取 class 路径、diff 文件或显式变更行、外部调用边文件、输出格式。
2. 解析 git diff，得到变更行和新增文件信息。
3. 建立 `ClassRepository`，索引新版本 class。
4. 根据 diff 和 `LineNumberTable` 解析变更方法集合。
5. 从外部 `CallEdgeProvider` 加载调用边，仅建立 caller/callee 关系索引。
6. 对每个变更方法运行方法内数据流分析。
7. 对需要跨函数回溯的值：
   - 用 `CallSiteResolver` 在 caller 字节码中按 callee 签名定位调用指令；
   - 用 `MethodEffectAnalyzer` 分析 callee class 得到效果摘要；
   - 用 `RootCauseTracer` 回溯根因。
8. 产出两类 finding：
   - 核心 NPE finding：`DefiniteNull` dereference，带 `dereference` 和 `rootCause` 双位置；
   - 扩展 finding：保留现有 `POTENTIAL_NPE`、契约违背、冗余 null 检查等结论。
9. 按选定格式输出 JSON / SARIF / 文本。

---

## 5. 变更方法定位设计

### 5.1 新增/修改行

- 使用标准 git diff 的新文件行号。
- 通过 class 的 `LineNumberTable` 将源码行映射到 `InstructionHandle`。
- 指令所在方法即为变更方法。

### 5.2 纯删除行

- 删除行锚定到当前新文件位置。
- 若该删除行所在方法在新版本中不存在，跳过，不产生报告。
- 若方法仍存在，按**方法签名**匹配到新版本中的同名方法，并纳入变更方法。

### 5.3 新增文件

- 识别 `new file mode` 等 diff 头。
- 新增文件中的类，其所有方法均视为变更方法。

### 5.4 无 `LineNumberTable`

- 不尝试行级映射。
- 若需要报告，输出方法级位置：`line` 为空，`accuracy` 为 `METHOD`。

---

## 6. 外部调用边设计

### 6.1 接口

```java
public interface CallEdgeProvider {
    CallEdgeInput load();
}
```

### 6.2 数据格式

外部只提供调用边，不提供方法摘要或 `callSiteLine`。

```json
{
  "edges": [
    {
      "callerClass": "com.example.A",
      "callerMethod": "changed",
      "callerDescriptor": "()V",
      "calleeClass": "com.example.B",
      "calleeMethod": "setName",
      "calleeDescriptor": "(Ljava/lang/String;)V"
    }
  ]
}
```

### 6.3 调用点解析

由于外部边没有 `callSiteLine`：

1. 在 caller 的字节码中扫描调用指令。
2. 按 callee 类名、方法名、descriptor 匹配。
3. 若存在多个匹配调用点，逐一分析。
4. 取第一个能推导出 `DefiniteNull` 的调用点作为根因。
5. 若多个调用点都能推导出 `DefiniteNull`，取字节码指令顺序第一个。

### 6.4 测试工具

`BytecodeCallEdgeExtractor` 仅用于测试：

- 输入 class 目录或 JAR。
- 扫描 `InvokeInstruction` 生成调用边。
- 虚方法/接口调用可用 CHA 展开。
- 输出 `CallEdgeInput` JSON。
- 不参与生产分析流程。

---

## 7. 数据流与控制流分析设计

### 7.1 抽象域

保留现有 `NullState`，核心判断以 `DefiniteNull` 为主，并对 provenance 明确的部分路径空值做有限升级：

- `DefiniteNull`
- `DefiniteNonNull`
- `MaybeNull` / `Unknown`
- `FromParam`
- `FromField`
- `FromCall`
- `NonNullAfterDeref`
- `KaBoom`

说明：

- `DefiniteNull` 仍是核心 finding 的主要依据。
- 若解引用点在方法内所有正常路径上必然到达，且空值来源是**可验证的**返回值或字段写入（`FromCall` / `FromField` / `FromStaticField`，且回溯轨迹存在明确 `NULL_ROOT`、不存在 `SAFE` 竞争路径），则 `MaybeNull` 也升级为核心 finding。
- 仅凭 `@Nullable` 契约、无法定位的根因或混合安全/危险目标得到的 `MaybeNull` 仍只产生 `POTENTIAL_NPE`。
- `FrameState.valueOrigins` 维护 `ValueId -> FromCall/FromField/FromStaticField` 的 provenance 映射；字段写入会把已知值写入 `valueFacts`，字段读取会保留 provenance。
- 扩展 finding 继续保留 `MaybeNull` / `Unknown` / 复杂路径等结论。

### 7.2 控制流

复用 `IntraProceduralNullAnalyzer` 的 worklist 数据流：

- 基于 BCEL `InstructionHandle` 构建 CFG。
- 处理 `IFNULL`、`IFNONNULL`、`IF_ACMP*`、`instanceof` 分支精化。
- 处理异常处理器边。
- 分支合并使用 `join` 与 `downgradeOnControlSplit`。
- 成功解引用后写入 `NonNullAfterDeref` 事实。

### 7.3 嵌套对象字段路径

使用字段路径建模多层嵌套对象：

```text
a
a.b
a.b.c
```

要求：

- 字段读取时按路径建立事实。
- 字段写入时更新对应路径的事实。
- 调用可能修改对象的方法后，相关字段事实失效。
- 静态字段单独建模。

### 7.4 方法效果摘要

`MethodEffectAnalyzer` 按需分析 callee class，生成：

```java
public record MethodEffectSummary(
    MethodSignature method,
    NullState returnState,
    Set<Integer> dereferencedParameters,
    List<FieldWriteEffect> fieldWrites,
    Map<String, List<RootCauseHint>> originLocations
) {}
```

其中 `FieldWriteEffect` 记录字段写入点、写入值与位置，`RootCauseHint` 是可直接生成核心 finding `rootCause` 的结构化线索；`originLocations` 的键为 `RETURN` 或 `FIELD:<owner>.<field>`。

要点：

- 摘要由本工具分析 class 得到，不从外部读取。
- 摘要按 `MethodSignature` 缓存。
- `RootCause.fromTrace` 优先使用 `RootCauseHint`，仅在无结构化线索时回退到 trace 文本解析。
- 对递归调用检测调用环，避免无限回溯。
- 虚调用按外部边给出的 callee 集合分析，不自行构建完整调用图。

---

## 8. 根因模型

### 8.1 位置模型

```java
public record Location(
    String file,
    String className,
    String method,
    Integer line,
    int instructionOffset,
    LocationAccuracy accuracy
) {}
```

`LocationAccuracy`：

- `LINE`：有具体行号；
- `METHOD`：无 `LineNumberTable`，只有方法级位置。

### 8.2 根因类型

至少支持：

- `NULL_LITERAL_ASSIGNMENT`
- `FIELD_NEVER_INITIALIZED`
- `FIELD_SET_TO_NULL`
- `NULL_RETURN_FROM_CALLEE`
- `NULL_ARGUMENT_FROM_CALLER`

### 8.3 追踪规则

- dereference 点必须在变更方法中。
- 根因可位于任意方法，包括未变更的 callee。
- 从 dereference 点的 `DefiniteNull` 状态反向查找 `Origin`。
- 空值来自字段时，沿字段写入点回溯。
- 空值来自调用返回值时，分析 callee 摘要得到返回 null 的语句位置。
- 空值来自参数时，沿外部调用边回到 caller 的实参来源。
- 根因位置必须带文件、函数、行号；无 `LineNumberTable` 时退化为方法级位置。

---

## 9. 输出设计

### 9.1 输出格式

- JSON：主结构化格式。
- SARIF 2.1.0：保留为可选格式。
- 文本：保留为可选格式。

### 9.2 JSON 结构示例

```json
{
  "findings": [
    {
      "findingType": "DEFINITE_NPE",
      "ruleId": "NP_GUARANTEED_DEREF",
      "canonicalRuleId": "NP_DEFINITE_NULL_DEREFERENCE",
      "uri": "src/main/java/com/example/A.java",
      "file": "src/main/java/com/example/A.java",
      "class": "com.example.A",
      "method": "com.example.A#changed()V",
      "methodName": "changed",
      "line": 42,
      "dereference": {
        "file": "src/main/java/com/example/A.java",
        "class": "com.example.A",
        "method": "changed",
        "line": 42,
        "accuracy": "LINE"
      },
      "rootCause": {
        "kind": "FIELD_SET_TO_NULL",
        "file": "src/main/java/com/example/B.java",
        "class": "com.example.B",
        "method": "reset",
        "line": 18,
        "accuracy": "LINE",
        "description": "field a.b.c is assigned null"
      }
    },
    {
      "findingType": "EXTENDED",
      "ruleId": "NP_NULL_ON_SOME_PATH",
      "verdict": "POTENTIAL_NPE",
      "uri": "src/main/java/com/example/A.java",
      "file": "src/main/java/com/example/A.java",
      "class": "com.example.A",
      "method": "com.example.A#changed()V",
      "methodName": "changed",
      "line": 55,
      "trace": [
        "value may be null at src/main/java/com/example/A.java:30"
      ]
    }
  ]
}
```

### 9.3 输出约束

- 核心 finding 一条对应一个 dereference 点和一个根因。
- 扩展 finding 沿用现有字段和 `trace`，不强制双位置结构。
- 两类 finding 均只针对变更方法产生。
- 结构化输出时进度信息写 stderr，报告写 stdout。

---

## 10. 与现有实现的改造映射

| 现状 | 目标 | 改造方式 |
|---|---|---|
| `pom.xml` 使用 Java 25 | Java 17 编译目标，兼容 Java 25 运行时 | 调整 `maven.compiler.release` 为 17，补充 Java 25 验证 |
| `CallGraphBuilder` 自行构建调用图 | 外部只提供调用边 | 生产流程改为 `CallEdgeProvider`；原逻辑迁移到测试工具 |
| 外部边无调用点行号 | 按 callee 签名定位调用指令 | 新增 `CallSiteResolver` 与多调用点消歧 |
| `DiffMapper` 无 LNT 时直接跳过 | 退化为方法级报告 | 新增方法级 `Location` |
| 未处理新增文件整类 | 整类所有方法算变更 | 解析新增文件头并按类展开 |
| 纯删除行仅锚定新行号 | 方法签名匹配或跳过 | 增强 `ChangedMethodResolver` |
| finding 只有单位置和 `trace` | 核心 finding 双位置结构 | 重构 `NpeRisk` 与 `JsonReporter` |
| 多种 verdict 默认输出 | 核心 + 扩展 finding 分层 | 通过 `findingType` 区分，扩展能力继续默认输出 |
| 摘要库全量预计算 | callee 效果由本工具分析 class 得到 | 保留摘要思想，改为按需 + 缓存，输入仍来自 class |

---

## 11. 测试方案

| 场景 | 测试目标 |
|---|---|
| 跨函数调用 | dereference 在变更方法，rootCause 在 callee |
| 多函数修改对象值 | 根因指向实际置空方法 |
| 多层嵌套对象 | `a.b.c` 路径追踪正确 |
| 确定为空 | 产生核心 finding |
| 可能为空 | 产生扩展 `POTENTIAL_NPE`，不产生核心 finding |
| 新增文件 | 类中所有方法纳入变更方法 |
| 纯删除行 | 方法存在则签名匹配，方法删除则跳过 |
| 无 `LineNumberTable` | 输出方法级位置 |
| 多次调用同一 callee | 按字节码顺序与 `DefiniteNull` 推导策略消歧 |
| JSON 输出 | 核心 finding 与扩展 finding 字段完整 |
| SARIF / 文本输出 | 既有格式继续可用 |
| Java 25 兼容性 | Java 17 目标产物在 Java 25 上运行通过 |

---

## 12. 实施阶段

1. **构建基线调整**
   - `pom.xml` 调整到 Java 17。
   - 在 Java 17 与 Java 25 上跑通现有测试。

2. **输入模型改造**
   - 定义 `CallEdgeInput` / `CallEdgeProvider`。
   - 将生产流程从自构建调用图切换为外部边。
   - 将 `CallGraphBuilder` 迁移为测试工具。

3. **变更方法定位**
   - 拆分 `GitDiffParser` / `ChangedMethodResolver`。
   - 补齐新增文件、纯删除行、无 LNT 降级。

4. **调用点解析**
   - 实现 `CallSiteResolver`。
   - 实现多次调用消歧策略。

5. **分析结果模型**
   - 引入 `findingType`。
   - 核心 finding 增加 `dereference` 与 `rootCause`。
   - 扩展 finding 保持兼容。

6. **分析能力增强**
   - 为空值状态增加结构化 `Origin`。
   - 增强 `RootCauseTracer`。
   - `MethodEffectAnalyzer` 按需生成 callee 摘要。

7. **输出与验收**
   - 改造 JSON Reporter。
   - 保留 SARIF / 文本 Reporter。
   - 补充验收测试并跑通。

---

## 13. 风险与约束

1. **外部调用边质量**
   - 无 `callSiteLine`，多调用点场景依赖字节码匹配。
   - 若同一 caller 多次调用同一 callee，按设计策略取第一个可推导 `DefiniteNull` 的调用点。

2. **虚调用精度**
   - 生产流程不自行构建调用图，虚调用目标完全依赖外部边。
   - 测试工具可用 CHA 生成边，但生产不依赖该工具。

3. **性能**
   - `MethodEffectAnalyzer` 需缓存摘要，避免重复分析同一 callee。
   - 递归调用需检测环，避免无限回溯。

4. **兼容性**
   - Java 17 编译目标不能使用 Java 21+ API。
   - 需在 Java 25 运行时验证。

5. **输出兼容**
   - 扩展 finding 继续默认输出，需避免核心 finding schema 破坏既有下游消费。
