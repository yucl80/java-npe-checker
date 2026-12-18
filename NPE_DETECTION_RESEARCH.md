# NPE 检测技术方案调研报告

- 调研日期：2026-12-17
- 适用工程：`bcel-npe-checker`
- 调研目标：全网调研 Java 空指针静态检测技术，提炼可应用到本工程的方案，提升检测能力、减少遗漏与误报。
- 说明：部分论文 PDF 页面无法完整抓取正文；本报告以官方手册、项目 README、论文摘要/可验证搜索摘要和权威文档为依据。

---

## 1. 结论摘要

当前工程已经具备较完整的 FindBugs/SpotBugs 风格 NPE 静态检查能力：BCEL 栈帧级抽象解释、nullness 状态格、分支精化、跨过程后向溯源、字段/方法摘要、注解契约、外部调用边、git diff 映射、JSON/SARIF 报告与抑制机制。

但现有实现仍以“轻量实现 + 启发式 + 保守未验证”为主。最值得优先补强的方向如下：

1. **修复候选生成范围过窄的漏报**：当前只在 `changedHandles` 上寻找解引用点，导致“变更赋 null、未变更 deref”场景漏报。
2. **调用边升级到调用点粒度**：仍保持虚调用目标只来自外部边，但外部边应携带 `callSiteLine` 或 `callSiteOrdinal`，避免同签名多调用点串线。
3. **引入库空值模型**：借鉴 NullAway Library Models、CodeQL data extensions、Checker Framework stubs。
4. **增强字段/别名/副作用摘要**：借鉴 Wheeljack 的 field tracking 与 invocation analysis，提升多层对象、多函数改值场景准确率。
5. **增加路径可行性与报告分级**：借鉴 Infer Pulse 和 CodeQL Nullness，把 `MaybeNull` 升级为 confirmed 的条件做得更可验证。
6. **建立真实基准与误报语料**：否则优化只能依赖直觉，无法量化收益。

---

## 2. 调研到的技术地图

| 技术/工具 | 核心思想 | 对本工程价值 |
|---|---|---|
| SpotBugs / FindBugs | 基于字节码的 `NP_*` / `RCN_*` 规则，覆盖 guaranteed deref、some path、return value、exception path、redundant check | 已对齐部分规则，可继续补全语义 |
| NullAway | 类型式 null safety + 流敏感 access path 推断；未注解代码默认 non-null；库模型可插拔 | 补 `Map.get + containsKey`、库返回值模型、注解默认契约 |
| Checker Framework Nullness Checker | `@RequiresNonNull`、`@EnsuresNonNull`、`@EnsuresNonNullIf`、初始化检查、Map Key Checker、`@MonotonicNonNull` | 字段初始化、helper 初始化、条件后置条件 |
| JSpecify | `TYPE_USE` 注解，`@NullMarked` 默认非空，精确表达泛型元素/数组组件可空性 | 泛型嵌套路径、数组组件、wildcard 支持 |
| Infer Pulse | 过程间内存安全分析；错误路径条件对所有输入成立才报告；latent issue 延迟到调用点证实 | 强化 `MaybeNull → CONFIRMED_NPE` 条件，降低误报 |
| CodeQL Nullness | `nullExpr → dereference` 数据流，`alwaysNullDeref`/`nullDeref`，assert 假定成立，库模型扩展 | source/sink 与 library model 机制 |
| Wheeljack / SANER 2024 | 不依赖注解；new nullness status abstraction 增强字段跟踪；invocation analysis 捕获返回值变化和副作用 | 与跨函数、多函数改值、多层嵌套对象目标高度契合 |
| Nanda & Sinha ICSE 2009 | 从 deref 出发的需求驱动、路径敏感、上下文敏感后向分析 + 方法摘要 | 现有后向 tracer 的增强方向 |
| Gradual null checking / Graduator | 静态能证明就静态检查，不能证明就运行时检查；第三方库视为未知 | 可作为 `UNVALIDATED_INPUT` 的兜底解释和工程策略 |
| 可空性推断 FSE 2023 | 注解推断建模为约束求解 + 最大熵，欠约束时不武断推荐 | 生成候选注解/库模型，降低人工维护成本 |

---

## 3. 当前工程现状与缺口

### 3.1 已具备能力

- `IntraProceduralNullAnalyzer`：worklist 数据流、`NullState`/`FrameState`、valueOrigins、分支精化、数组与嵌套字段路径、异常处理器边。
- `InterProceduralBackwardTracer`：按 null 来源类型分派后向追踪，字段初始化、静态字段初始化、callee 返回值追踪。
- `MethodEffectAnalyzer` / `NullnessSummaryDatabase`：方法效果摘要、返回状态、必然解引用参数、字段写入。
- `NullnessAnnotations`：常见 `@Nullable`/`@NonNull`/JSpecify/package default/type-use 注解。
- `UnconditionalDerefAnalyzer`：must-reach / post-dominator 近似证据。
- `CallGraphBuilder` / `CallSiteResolver`：类索引、外部调用边、字段写入索引。
- `GitDiffParser` / `ChangedMethodResolver` / `DiffMapper` / `RiskDiffer`：diff 映射、变更归因、baseline 对比。
- `NpeRiskReporter`：文本、JSON、SARIF 输出与稳定 ruleId。

### 3.2 关键缺口

1. **候选解引用范围过窄**  
   `NpeCheckerMain.analyzeRisks()` 向 `IntraProceduralNullAnalyzer.findDereferenceRisks()` 传入的是 `detail.changedHandles()`。  
   后果：如果 diff 只改了“对象被赋 null”的那一行，而解引用行未变，则不会产生 finding。

2. **调用边缺乏调用点粒度**  
   `CallEdgeInput` 只有 caller → callee，`CallSiteResolver` 可能把同一 callee 的所有匹配调用点都加入反向图。  
   后果：同一 callee 多调用点场景下根因定位串线。

3. **生产调用图依赖外部提供边**  
   测试用 `BytecodeCallEdgeExtractor` 能力较强，但生产默认不使用。  
   后果：未提供 `--call-edges` 时，大量跨过程场景退化为 `UNVALIDATED_INPUT`。

4. **字段/数组/别名模型简化**  
   字段使用字符串 value id，数组使用近似 index id，未知调用会大范围 invalidate。  
   后果：过度复用事实导致误报，过度失效事实导致漏报。

5. **库方法模型薄弱**  
   目前只特殊处理少量方法，`toString()` 类等规则偏保守。  
   后果：第三方库和 JDK 返回值容易产生误报或无法验证。

6. **契约表达不完整**  
   泛型嵌套 type-use、条件后置条件、`@MonotonicNonNull`、初始化 helper 等还不完整。

---

## 4. 建议补强方案

### P0：最高收益

#### 4.1 从变更影响解引用生成候选

目标：减少漏报。

做法：

- 从 changed instructions 出发，在 CFG 上做前向可达性与 def-use/use-def 分析。
- 收集所有可达的 `GETFIELD`、`INVOKEVIRTUAL/INTERFACE/SPECIAL/STATIC`、`ARRAYLENGTH`、数组读写、`ATHROW`、`MONITORENTER/EXIT` 等 deref。
- 报告同时保留：
  - `dereference.location`：真实解引用位置。
  - `change.location`：触发该风险的变更行。
- evidence 增加 `changeReachable=true` 和从 change 到 deref 的传播路径。

借鉴：Nanda & Sinha 的需求驱动后向分析、CodeQL source → sink 数据流。

收益：直接修复“变更赋 null、未变更 deref”的系统性漏报。

#### 4.2 调用边支持调用点级标识

目标：减少误报和错误根因定位。

建议外部边格式扩展为：

```json
{
  "edges": [
    {
      "caller": "com.example.A:foo()V",
      "callee": "com.example.B:bar()V",
      "callSiteLine": 42,
      "callSiteOrdinal": 1
    }
  ]
}
```

注意：不改变既定架构，生产虚调用目标仍然只来自外部边；只是让外部边更精确。

做法：

- `CallSiteResolver` 优先按 `callSiteLine` / `callSiteOrdinal` 定位。
- 缺失时退化为签名匹配 + 字节码顺序。
- evidence 记录 `callSiteOrdinal`。

#### 4.3 建立库空值模型文件

目标：减少第三方库/JDK 导致的误报和 UNVALIDATED。

借鉴：NullAway Library Models、CodeQL library models、Checker stubs。

示例：

```json
{
  "methods": [
    {
      "signature": "java.util.Map:get(Ljava/lang/Object;)Ljava/lang/Object;",
      "returnNullableIf": "!containsKey(arg0)",
      "nonNullIf": "containsKey(arg0)"
    },
    {
      "signature": "java.util.Optional:orElseThrow()Ljava/lang/Object;",
      "return": "NON_NULL"
    },
    {
      "signature": "java.io.BufferedReader:readLine()Ljava/lang/String;",
      "return": "NULLABLE"
    }
  ]
}
```

优先建模：

- `Map.get`、`List.get`、`Collection.toArray`
- `Optional.get/orElse/orElseThrow`
- `BufferedReader.readLine`
- `Properties.getProperty`
- `System.getProperty`
- `Objects.requireNonNull`
- Guava `Preconditions.checkNotNull`
- Spring `Assert.notNull`
- `String.format`、`String.valueOf`、`Objects.toString`

---

### P1：高收益

#### 4.4 Wheeljack 风格字段状态与调用副作用建模

目标：提升多层对象、多函数改值场景准确率。

建议：

- 字段事实加版本：`field@version`。
- 区分 must-alias / may-alias。
- `MethodEffectSummary` 扩展：

```text
return: NULL / NON_NULL / MAYBE / UNKNOWN
dereferencedParams: [0,2]
fieldWrites: [
  { field: "f", value: NULL, versionDelta: +1 }
]
fieldReads: [...]
purity: PURE / READ_ONLY / MUTATING / UNKNOWN
```

- 调用后只失效摘要声明可能修改的字段，而不是全部字段。

#### 4.5 方法摘要持久化与迭代不动点

摘要缓存内容：返回值 nullness、必然解引用参数、字段读写、异常路径、纯度、根因 hint。

对递归和调用环使用不动点求解；外部库用 stub 摘要。

#### 4.6 JSpecify 全路径 TYPE_USE 支持

支持：

- `ARG(0)`、`ARRAY_COMPONENT`、`WILDCARD_BOUND` 等 type component path。
- `@NullMarked` 不自动作用于子包。
- `@NullUnmarked` 回退。
- override 不继承 nullness operator。
- Kotlin `@Metadata` 默认非 null-marked。

#### 4.7 条件后置与 Map Key 契约

建议支持：

| 契约 | 用途 |
|---|---|
| `@RequiresNonNull("field")` | 调用前字段必须非空 |
| `@EnsuresNonNull("field")` | 方法正常返回后字段非空 |
| `@EnsuresNonNullIf(expr="x", result=true)` | 条件成立时 x 非空 |
| `containsKey(k) ⇒ get(k) != null` | Map 常见模式 |
| `Optional.isPresent() ⇒ get() != null` | Optional 常见模式 |

---

### P2：中长期增强

#### 4.8 路径可行性求解

- 轻量层：SSA/valueNumber + 布尔表达式 AST 化，支持 `&&/||/!`、三元、`switch case`、常量比较、`Objects.equals`、`String.equals`、`getClass()`。
- 重型层：只对高风险 finding 提取路径约束，使用简化 SMT/Z3 判断 UNSAT。

不要把 SMT 放在主循环里，否则性能会失控。

#### 4.9 初始化与构造后非 null 字段推断

新增：

- 构造器出口字段非 null 证明。
- `@MonotonicNonNull` 语义。
- helper 初始化方法识别。
- DI 字段模型：`@Autowired`、`@Inject`、`@Resource`。
- 懒初始化字段识别。

#### 4.10 Lambda、方法引用与 invokedynamic

- 解析 `invokedynamic` bootstrap 方法为函数式接口。
- Lambda 参数继承函数式接口方法 nullness。
- 捕获 lambda 变量绑定关系。
- 方法引用建立 caller → target 边；虚目标仍遵守外部边边界。

#### 4.11 渐进式未知处理

将 `UNVALIDATED_INPUT` 增强为：

```text
UNVALIDATED_INPUT
  reason: EXTERNAL_LIBRARY_UNKNOWN
  suggestedRuntimeCheck: Objects.requireNonNull(x)
  confidence: LOW
  failByDefault: false
```

对第三方未知返回值，不直接报核心 NPE，而是建议加运行时检查或补库模型。

#### 4.12 可空性注解推断

- 被直接 deref 且从未赋 null 的参数/字段 → `@NonNull` 候选。
- 显式与 null 比较、显式赋 null → `@Nullable` 候选。
- 证据不足 → 不推荐。
- 约束冲突 → 作为潜在缺陷或注解错误。

---

## 5. 误报/漏报对应关系

| 目标 | 优先技术 |
|---|---|
| 减少漏报 | 变更影响 deref 候选、调用点级边、字段版本与副作用摘要、lambda/invokedynamic、初始化分析 |
| 减少误报 | 库模型、路径可行性、契约与 Map/Optional 模型、纯度分析、异常路径精化、报告分级 |
| 两者都改善 | 方法摘要不动点、access path、constraint/value numbering、真实基准反馈 |

---

## 6. 评估指标与建议用例

### 指标

- Recall：真实 NPE 中报出的比例。
- Precision：确认 finding 中真问题的比例。
- UNVALIDATED rate：无法验证的 finding 占比。
- Root cause accuracy：根因行/函数是否准确。
- Call-site resolution rate：外部边成功定位调用点比例。
- False positives / KLOC。
- 平均分析耗时。

### 用例

- 跨函数 null 返回。
- 多函数修改同一对象字段。
- 三层嵌套 `a.b.c.d()`。
- `Map.get` + `containsKey`。
- `Optional.get`。
- try/catch/finally 异常路径。
- 构造器 helper 初始化。
- lambda 捕获变量。
- diff 改 setter、未改 deref。
- diff 改 deref、未改 null source。

---

## 7. 参考来源

- [SpotBugs Detectors / FindNullDeref](https://spotbugs.readthedocs.io/en/stable/detectors.html)
- [NullAway: How it works](https://github.com/uber/NullAway/wiki/How-NullAway-Works)
- [NullAway Configuration](https://github.com/apache/nullaway/wiki/Configuration)
- [NullAway FSE 2019 论文](https://arxiv.org/html/1907.02127)
- [Checker Framework Nullness Checker](https://checkerframework.org/manual/manual-Nullness-Checker.html)
- [JSpecify Nullness User Guide](https://jspecify.dev/docs/user-guide/)
- [JSpecify Nullness Specification 1.0](https://jspecify.dev/docs/spec/)
- [Infer Pulse](https://fbinfer.com/docs/checker-pulse)
- [CodeQL Nullness 模块](https://codeql.github.com/codeql-standard-libraries/java/semmle/code/java/dataflow/Nullness.qll/module.Nullness.html)
- [CodeQL Java/Kotlin 库模型定制](https://codeql.github.com/docs/codeql-language-guides/customizing-library-models-for-java-and-kotlin/)
- [WheelJack 项目 README](https://github.com/canliture/WheelJack23.github.io/blob/main/README.md)
- [Wheeljack SANER 2024 论文 PDF](http://chenbihuan.github.io/paper/saner24-xie-wheeljack.pdf)
- [Nanda & Sinha, Accurate Interprocedural Null-Dereference Analysis for Java, ICSE 2009](https://www.cse.iitm.ac.in/~krishna/courses/2015/even-cs6013/NandaSinha09.pdf)
- [Practical Inference of Nullability Types, FSE 2023](https://manu.sridharan.net/files/FSE23Practical.pdf)
- [Gradual Program Analysis for Null Pointers](http://arxiv.org/pdf/2105.06081.pdf)
- [On the Real-World Effectiveness of Static Bug Detectors at Finding NPEs, ASE 2021](https://web.cs.ucdavis.edu/~rubio/includes/ase21.pdf)
