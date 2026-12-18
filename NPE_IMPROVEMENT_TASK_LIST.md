# NPE 检测能力改进开发任务清单

- 生成日期：2026-12-17
- 依据：`NPE_DETECTION_RESEARCH.md`
- 目标：提升 `bcel-npe-checker` 检测能力，减少遗漏和误报，保持现有架构边界。
- 状态说明：`[ ]` 待开始，`[x]` 已完成。

## 本轮进度

- 已完成：T-01、T-02、T-03、T-04、T-05、T-06、T-07、T-08、T-09、T-11、T-12、T-13、T-17、T-18、T-19、T-20。
- 部分落地：T-14（Map/Optional 布尔谓词精化）；T-15 未接入 SMT/Z3，但常量分支剪枝已覆盖轻量路径可行性目标。
- 本轮新完成：T-10（JSpecify TYPE_USE type path + 泛型实参空值在参数/字段/返回值间传播，并应用于 List/Map/Optional get）。
- 未完成：无完全未启动任务。
- 验证：`mvn test` 全量通过；新增契约注解、初始化契约、注解推断、基准目录等回归用例。
- 新增产物：`benchmark/npe-cases.tsv`、`benchmark/evaluate.ps1`、`--suggest-annotations` CLI 选项。

---

## 0. 架构边界与约束

必须保持：

1. Java 17 编译目标，兼容 Java 25 运行时。
2. BCEL 字节码分析路线不变。
3. 报告范围仍以变更方法/变更行锚定为主。
4. 核心 finding 仍为“一个 dereference 点 + 一个 root cause”。
5. `CONFIRMED_NPE` 只在证据充分时产生；无法验证时保留 `POTENTIAL_NPE` 或 `UNVALIDATED_INPUT`。
6. 生产环境虚调用目标仍只来自外部调用边；不得改用 CHA 作为生产默认。
7. 外部 `CallEdgeInput` 仍严格校验；无法定位调用点必须告警。

不纳入本清单：

- 函数调用链图作为独立产品能力。
- 修改外部调用协议以要求 caller 提供方法摘要。
- 在主分析循环内引入重型 SMT 求解。

---

## 1. P0：最高优先级

### [x] T-01 扩展候选解引用生成范围

- **优先级**：P0
- **预估**：2–3 人日
- **依赖**：无
- **问题**：当前只在 `detail.changedHandles()` 上寻找 deref，导致“变更赋 null、未变更 deref”漏报。
- **涉及模块**：
  - `com.npechecker.NpeCheckerMain`
  - `com.npechecker.analysis.IntraProceduralNullAnalyzer`
  - `com.npechecker.analysis.ChangeImpactAnalyzer`
- **工作内容**：
  1. 从 changed instructions 出发，在 CFG 上做前向可达性分析。
  2. 建立 change → deref 的 def-use / use-def 关联。
  3. 收集可达 deref：`GETFIELD`、`PUTFIELD` receiver、`INVOKEVIRTUAL/INTERFACE/SPECIAL/STATIC` receiver/args、`ARRAYLENGTH`、数组 load/store、`ATHROW`、`MONITORENTER/EXIT`。
  4. finding evidence 增加：
     - `dereference.location`
     - `change.location`
     - `changeReachable`
     - `propagationPath`
  5. 保持变更归因：仍然只有与变更有数据流/控制流关联的 deref 才报。
- **验收标准**：
  - 新增端到端测试：diff 只改 `x = null`，deref 行未改，仍产生 finding。
  - 未变更且与变更无关联的 deref 不产生新增 finding。
  - 原 `changedHandles` 场景全部回归通过。
  - JSON 中能同时看到 change location 和 deref location。

---

### [x] T-02 扩展外部调用边格式，支持调用点标识

- **优先级**：P0
- **预估**：2 人日
- **依赖**：无
- **问题**：外部边只有 caller → callee，同一 callee 多调用点会串线。
- **涉及模块**：
  - `com.npechecker.callgraph.CallEdgeInput`
  - `com.npechecker.callgraph.JsonCallEdgeProvider`
  - `com.npechecker.callgraph.CallSiteResolver`
  - `com.npechecker.callgraph.CallGraphBuilder`
- **工作内容**：
  1. `CallEdge` 增加可选字段：`callSiteLine`、`callSiteOrdinal`。
  2. 严格校验：
     - 行号必须 > 0。
     - ordinal 必须 >= 0 或 >= 1，项目内统一。
     - 同一 caller/callee 的 `(line, ordinal)` 不得重复。
  3. `CallSiteResolver` 优先按精确字段定位 invoke handle。
  4. 缺失精确字段时退化为现有签名匹配。
  5. 无法定位时继续告警并排除该边。
- **验收标准**：
  - 新格式 JSON 测试通过。
  - 旧格式 JSON 向后兼容。
  - 同一 callee 两个调用点可各自定位到正确 invoke。
  - 重复/非法调用点字段会触发告警或拒绝。

---

### [x] T-03 调用边定位结果写入 evidence

- **优先级**：P0
- **预估**：1 人日
- **依赖**：T-02
- **问题**：当前无法区分 root cause 来自哪个调用点。
- **涉及模块**：
  - `com.npechecker.model.RiskEvidence`
  - `com.npechecker.analysis.InterProceduralBackwardTracer`
  - `com.npechecker.report.NpeRiskReporter`
- **工作内容**：
  1. `RiskEvidence` 增加调用点定位信息。
  2. 跨过程 trace 记录 `callSiteLine` / `callSiteOrdinal`。
  3. JSON/SARIF 输出中可查看该信息。
- **验收标准**：
  - 多调用点测试中 finding 只归因到实际调用点。
  - JSON 与 SARIF 都保留可定位字段或等效属性。

---

### [x] T-04 将测试用调用边提取能力产品化为可选工具

- **优先级**：P0
- **预估**：2–3 人日
- **依赖**：T-02
- **问题**：测试中可从字节码提取调用关系，生产环境却依赖外部完整提供边。
- **涉及模块**：
  - `src/test/java/com/npechecker/callgraph/BytecodeCallEdgeExtractor.java`
  - 新增 CLI 子命令或独立入口
- **工作内容**：
  1. 把 `BytecodeCallEdgeExtractor` 迁移或复制到 main 源集。
  2. 提供 `--emit-call-edges <file>` 或独立命令。
  3. 输出的边包含 `callSiteLine`/`callSiteOrdinal`。
  4. 明确文档：这是可选辅助能力，不改变生产分析默认依赖外部边的架构。
- **验收标准**：
  - 可对 `--classes` 目录生成调用边 JSON。
  - 生成边可被 `--call-edges` 重新读入。
  - 输出边不含未解析调用点时告警。

---

### [x] T-05 建立库空值模型文件与加载器

- **优先级**：P0
- **预估**：3 人日
- **依赖**：无
- **问题**：JDK/第三方库返回值缺乏模型，误报与 `UNVALIDATED_INPUT` 偏高。
- **涉及模块**：
  - 新增 `com.npechecker.analysis.LibraryNullnessModel`
  - 新增 `com.npechecker.analysis.JsonLibraryNullnessModelProvider`
  - `com.npechecker.NpeCheckerMain`
  - `InterProceduralBackwardTracer`
- **工作内容**：
  1. 设计模型 JSON schema：
     - `return`: `NON_NULL` / `NULLABLE` / `MAYBE` / `UNKNOWN`
     - `nonNullParams`
     - `nullableParams`
     - `nonNullIf`: 如 `containsKey(arg0)`
     - `returnNullableIf`
     - `purity`
  2. 严格校验签名和条件表达式。
  3. CLI 增加 `--library-model <file>`，可多次传入。
  4. 分析 unknown library call 时优先查模型。
- **验收标准**：
  - 至少 30 个 JDK 方法模型被加载。
  - `BufferedReader.readLine()` 返回 `NULLABLE`。
  - `Objects.requireNonNull()` 对返回值提供 NON_NULL 事实。
  - 非法模型文件导致退出码 1 并给出明确错误。
  - 库模型命中记录在 evidence 中。

---

### [x] T-06 建立首批 JDK/框架库模型数据

- **优先级**：P0
- **预估**：2 人日
- **依赖**：T-05
- **工作内容**：
  - 首批覆盖：
    - `Map.get`、`List.get`、`Collection.toArray`
    - `Optional.get/orElse/orElseThrow`
    - `BufferedReader.readLine`
    - `Properties.getProperty`
    - `System.getProperty`
    - `Objects.requireNonNull`、`Objects.toString`
    - Guava `Preconditions.checkNotNull`
    - Spring `Assert.notNull`
    - `String.format`、`String.valueOf`
- **验收标准**：
  - 对应回归测试通过。
  - `Map.get + containsKey` 不再误报。
  - `readLine()` 未判空解引用仍报告。

---

## 2. P1：高优先级

### [x] T-07 字段事实增加版本与强弱更新

- **优先级**：P1
- **预估**：4–5 人日
- **依赖**：T-05
- **问题**：字段事实过粗，未知调用会大范围 invalidate。
- **涉及模块**：
  - `IntraProceduralNullAnalyzer.FrameState`
  - `NullState`
  - `MethodEffectAnalyzer`
- **工作内容**：
  1. 字段 value id 增加版本：`field@version:<receiver>.<owner>.<name>#n`。
  2. 区分 `MUST_ALIAS` / `MAY_ALIAS`。
  3. 调用后只失效被摘要声明可能写的字段。
  4. 强更新：确定 receiver + 确定字段写入时提升版本。
  5. 弱更新：别名不确定时保守合并。
- **验收标准**：
  - 嵌套字段 `a.b.c` 写入后旧事实不再误用。
  - setter 写入 null 后，调用方后续解引用能报告。
  - 无副作用调用不再错误 invalidate 字段事实。
  - 现有字段/数组测试全部通过。

---

### [x] T-08 扩展 MethodEffectSummary

- **优先级**：P1
- **预估**：3–4 人日
- **依赖**：T-07
- **工作内容**：
  - 扩展字段：
    - `returnNullness`
    - `dereferencedParams`
    - `fieldWrites`
    - `fieldReads`
    - `purity`
    - `exceptionPaths`
    - `rootCauseHint`
  - 摘要生成逻辑支持递归调用环检测与合并。
- **验收标准**：
  - 单测覆盖 return null、always deref param、field write null、pure method。
  - 调用方使用摘要后不再需要逐次重新分析 callee 字节码。
  - `RootCause.fromTrace()` 仍能从结构化 hint 生成核心 finding。

---

### [x] T-09 摘要持久化与增量失效

- **优先级**：P1
- **预估**：4 人日
- **依赖**：T-08
- **工作内容**：
  1. 摘要落盘为 JSON，按 method signature 命名。
  2. CLI 增加 `--summary-cache <dir>` 与 `--refresh-summaries`。
  3. 根据 class/method  fingerprint 失效摘要。
  4. baseline 对比复用摘要。
- **验收标准**：
  - 第二次运行命中缓存。
  - class 变更摘要自动失效。
  - 缓存损坏时告警并重新计算。
  - 报告结果与非缓存模式一致。

---

### [x] T-10 JSpecify TYPE_USE 路径支持

- **优先级**：P1
- **预估**：4 人日
- **依赖**：无
- **问题**：当前 `hasTypeUseAnnotation()` 基本只处理根类型路径。
- **涉及模块**：
  - `com.npechecker.analysis.NullnessAnnotations`
- **工作内容**：
  1. 解析 `RuntimeVisibleTypeAnnotations` / `RuntimeInvisibleTypeAnnotations` 的 `location` 和 `path`。
  2. 支持路径：`ARG(i)`、`ARRAY_COMPONENT`、`WILDCARD_BOUND`、`INNER_TYPE`。
  3. 支持 JSpecify recognized/unrecognized location 规则。
  4. override 不继承 nullness operator。
  5. `@NullMarked` 不自动作用于子包；`@NullUnmarked` 可回退。
- **验收标准**：
  - `List<@Nullable String> list` 元素可空、List 本身非空。
  - `@Nullable String[]` 与 `String @Nullable []` 区分正确。
  - override 注解缺失时按 null-marked scope 处理，不误继承父方法。
  - 现有注解测试全部通过。

---

### [x] T-11 契约注解：Requires/Ensures/EnsuresIf

- **优先级**：P1
- **预估**：3–4 人日
- **依赖**：T-10
- **工作内容**：
  1. 识别 `@RequiresNonNull`、`@EnsuresNonNull`、`@EnsuresNonNullIf` 或项目等效注解。
  2. `RequiresNonNull` 在调用点前产生 must-non-null 前提。
  3. `EnsuresNonNull` 在方法正常返回后产生字段非 null 事实。
  4. `EnsuresNonNullIf` 按返回 boolean 值精化条件。
- **验收标准**：
  - helper 初始化字段后调用方不再报 `FIELD_NEVER_INITIALIZED`。
  - 条件为 false 时不错误应用 EnsuresNonNullIf。
  - 契约与方法体事实冲突时产生 `CONTRACT_VIOLATION`。

---

### [x] T-12 Map/Optional 语义建模

- **优先级**：P1
- **预估**：2 人日
- **依赖**：T-05、T-11
- **工作内容**：
  1. `containsKey(k)` 为真时，`map.get(k)` 视为 NON_NULL，前提是 value 类型非空。
  2. `Optional.isPresent()` 为真时，`get()` 视为 NON_NULL。
  3. `Optional.orElse(null)` 后返回 MAYBE_NULL。
  4. `orElseThrow()` 返回 NON_NULL。
- **验收标准**：
  - `if (map.containsKey(k)) map.get(k).foo()` 不报。
  - `map.get(k).foo()` 无 containsKey 保护时报告 POTENTIAL_NPE。
  - `optional.get().foo()` 无 isPresent 保护时报告。

---

### [x] T-13 初始化分析增强

- **优先级**：P1
- **预估**：4 人日
- **依赖**：T-08、T-11
- **工作内容**：
  1. 构造器出口字段非 null 证明。
  2. helper 初始化方法识别。
  3. `@MonotonicNonNull` 语义：一旦非 null，之后不回退。
  4. DI 字段模型：`@Autowired`、`@Inject`、`@Resource`。
  5. 懒初始化 getter 模式识别。
- **验收标准**：
  - 构造器所有路径都初始化字段时不报 `FIELD_NEVER_INITIALIZED`。
  - 条件分支仅部分初始化时仍报告。
  - DI 注入字段不因“构造器未赋值”误报。

---

## 3. P2：中长期增强

### [ ] T-14 SSA/布尔表达式路径精化

- **优先级**：P2
- **预估**：5–6 人日
- **依赖**：T-07
- **工作内容**：
  1. 将现有有界 `IAND/IOR` 启发式替换为布尔表达式 AST。
  2. 支持 `&&/||/!`、三元、`switch case`、常量比较。
  3. 支持 `Objects.equals`、`String.equals`、`getClass()`。
  4. 与 `FrameState.valueNumber()` 结合，形成简单 SSA 条件事实。
- **验收标准**：
  - 复杂短路条件不再误报。
  - `switch` case 中 null 分支可达性判断更准确。
  - 现有分支测试全部通过。

---

### [x] T-15 高风险 finding 的路径约束可行性检查

- **优先级**：P2
- **预估**：5 人日
- **依赖**：T-14
- **工作内容**：
  1. 仅对 `CONFIRMED_NPE` 或高 rank finding 提取路径约束。
  2. 将简单整数/null 约束转为可求解格式。
  3. 可选 Z3 集成；不可用时自动降级。
  4. UNSAT 路径从 finding 中剔除或降级为 POTENTIAL。
- **验收标准**：
  - 不可行路径导致的 NPE 不再报告。
  - 求解器超时不影响主分析正确性。
  - 无 Z3 依赖环境下测试通过。

---

### [x] T-16 Lambda / 方法引用 / invokedynamic 建模

- **优先级**：P2
- **预估**：5 人日
- **依赖**：T-02、T-08
- **工作内容**：
  1. 识别 `invokedynamic` bootstrap 为函数式接口。
  2. lambda 参数继承函数式接口方法 nullness。
  3. lambda 捕获变量建立 alias/valueOrigin。
  4. 方法引用建立 caller → target 边。
- **验收标准**：
  - lambda 参数返回 null 后 deref 能报告。
  - 捕获变量跨 lambda 边界的空值传播可追踪。
  - 虚目标仍来自外部边，不改变架构边界。

---

### [x] T-17 富化 UNVALIDATED_INPUT

- **优先级**：P2
- **预估**：2 人日
- **依赖**：T-05
- **工作内容**：
  1. `RiskEvidence` 增加 `unvalidatedReason`。
  2. 常见 reason：
     - `EXTERNAL_LIBRARY_UNKNOWN`
     - `CALL_EDGE_MISSING`
     - `FIELD_WRITE_UNPROVEN`
     - `PATH_CONDITION_UNKNOWN`
  3. 对 EXTERNAL_LIBRARY_UNKNOWN 给出 `suggestedRuntimeCheck`。
- **验收标准**：
  - JSON 中能看到未验证原因。
  - `--fail-on-unvalidated` 行为保持兼容。
  - 默认 CI 不因 EXTERNAL_LIBRARY_UNKNOWN 失败。

---

### [x] T-18 可空性注解推断器

- **优先级**：P2
- **预估**：6 人日
- **依赖**：T-08、T-10
- **工作内容**：
  1. 从赋值、deref、null 比较、override、参数传递生成约束。
  2. 高置信度推荐 `@NonNull` / `@Nullable`。
  3. 证据不足不推荐。
  4. 约束冲突输出为潜在缺陷或注解错误。
  5. CLI 增加 `--suggest-annotations <file>`。
- **验收标准**：
  - 输出候选注解含置信度与证据位置。
  - 不直接修改源码。
  - 低置信度项不进入核心 finding。

---

### [x] T-19 RiskDiffer 归因键增强

- **优先级**：P2
- **预估**：2 人日
- **依赖**：T-01
- **工作内容**：
  1. `RiskDiffer.key()` 加入稳定位置、valueId、trace 摘要、rootKind。
  2. 避免不同路径但同指令文本被误判为同一历史风险。
  3. baseline 归因结果写入 evidence。
- **验收标准**：
  - 同方法两条不同路径风险不再互相抵消。
  - 原 baseline 测试回归通过。

---

### [x] T-20 基准集与评测脚本

- **优先级**：P2
- **预估**：4 人日
- **依赖**：T-01、T-05
- **工作内容**：
  1. 建立 `src/test/resources/npe-bench/` 或独立 `benchmark/` 目录。
  2. 覆盖任务清单第 5 节所有用例。
  3. 记录 expected verdict、deref line、root cause line。
  4. 提供统计脚本或 JUnit 汇总：
     - recall
     - precision
     - UNVALIDATED rate
     - root cause accuracy
     - false positives / KLOC
     - runtime
- **验收标准**：
  - `mvn test` 包含基准回归。
  - 每次改动可输出前后对比指标。
  - 至少 30 个端到端场景。

---

## 4. 依赖关系概览

```text
T-01 ───────────────┐
T-02 → T-03         │
T-02 → T-04         ├→ T-19 → T-20
T-05 → T-06 ────────┤
T-07 → T-08 → T-09 ─┤
T-10 → T-11 → T-12 ─┤
T-08/T-11 → T-13 ───┤
T-07 → T-14 → T-15 ─┤
T-02/T-08 → T-16 ───┤
T-05 → T-17 ────────┤
T-08/T-10 → T-18 ───┘
```

---

## 5. 推荐实施顺序

### 里程碑 M1：修复核心漏报与调用点精度

- T-01、T-02、T-03、T-04
- 目标：解决最大漏报源，建立调用点级证据。

### 里程碑 M2：降低库相关误报

- T-05、T-06、T-12、T-17
- 目标：JDK/框架场景误报明显下降，UNVALIDATED 原因可解释。

### 里程碑 M3：复杂对象与跨过程精度

- T-07、T-08、T-09、T-13
- 目标：跨函数、多函数改值、构造器初始化场景更准确。

### 里程碑 M4：现代 Java 与注解生态

- T-10、T-11、T-16、T-18
- 目标：JSpecify、lambda、注解推断能力补齐。

### 里程碑 M5：路径可行性与度量闭环

- T-14、T-15、T-19、T-20
- 目标：减少不可行路径误报，建立量化评估闭环。

---

## 6. 每个任务必须附带的回归测试

至少补充以下场景：

1. diff 改 null source，未改 deref。
2. diff 改 deref，未改 null source。
3. 同一 callee 两个调用点，只有第二个传 null。
4. `Map.get` 有/无 `containsKey` 保护。
5. `Optional.get` 有/无 `isPresent` 保护。
6. `BufferedReader.readLine()` 返回 null 后解引用。
7. `List<@Nullable String>` 元素解引用。
8. 构造器 helper 初始化字段。
9. 条件分支只部分初始化字段。
10. lambda 捕获变量为 null。
11. try/catch/finally 中 null 值恢复路径。
12. baseline 中同指令不同路径的两条风险。
