# BCEL NPE Checker

基于 **Apache BCEL 6.10.0** 和 **Java 17**（已在 Temurin JDK 25.0.5.1 上验证 `mvn test` 通过）实现的增量空指针（NPE）静态分析工具，完整落地四步分析流程：

1. **索引 class 并加载外部调用边 (`ClassRepository` / `CallGraphBuilder` / `CallEdgeProvider`)**：扫描目录或 JAR 包中的 `.class` 字节码，建立只读 class/方法/继承/字段索引；调用关系由外部 `caller -> callee` 边提供，`CallSiteResolver` 在 caller 字节码中定位调用点，分析阶段不再用本地 CHA 展开虚调用目标。
2. **映射变更函数 (`GitDiffParser` / `ChangedMethodResolver`)**：解析 `git diff`（或显式 `Class:lines` 参数），通过 `LineNumberTable` 将源码变更行映射到 BCEL `MethodContext` 与 `InstructionHandle`；纯删除行按完整方法签名匹配，新增文件按整类展开，无 `LineNumberTable` 时退化为方法级报告。
3. **变更点局部数据流分析 (`IntraProceduralNullAnalyzer`)**：按 JVM 值建模操作数栈与局部变量，处理 category-2 值及 `DUP*` 操作；支持 `IFNULL`/`IFNONNULL`、`IF_ACMP*`、`instanceof` 路径精化（包括已知 null 时剪除不可能的匹配分支）、局部别名空值传播、`Objects.isNull/nonNull` 保护识别，以及在已知无副作用的 `Objects` 空值检查后保留堆事实；异常处理器边按可解析的异常类型筛选，并追踪常量下标的引用数组元素读写。无法确定引用空值状态时会保留为待验证候选，而不是按安全处理。
4. **跨过程逆向追踪 (`InterProceduralBackwardTracer`)**：根据形参、实例/静态字段、子调用返回值等来源沿调用关系回溯；缓存方法内状态和返回摘要、检查构造函数初始化及调用环，并识别常见已知全名的参数、方法和字段 `@NonNull`/`@Nullable` 契约及其继承关系，以及方法/类/包级 `@NullMarked` 默认值、`@NullUnmarked` 覆盖和参数级 `@ParametersAreNonnullByDefault`/`@NonNullApi` 默认值。也会解析 BCEL 6.10 保留为未知属性的 type-use 注解，仅将顶层类型位置的注解用于值契约，不会把泛型实参注解误当成容器本身的契约。显式 Nullable 契约优先于非空默认值；未识别的同名注解不会被擅自当作空值契约。

`mvn clean verify` 会编译主代码和测试代码，并运行覆盖分支及别名精化、`Objects.isNull/nonNull` 与 `instanceof` 保护识别及不可行路径剪枝、纯空值检查后的堆事实保留、异常边类型筛选、数组元素状态、嵌套对象字段初始化、空值注解及方法/包级默认契约和继承、跨过程回溯、Diff 删除行映射及 CLI/SARIF 输出的回归测试。`--help` 可查看命令用法。

CI 中可添加 `--fail-on-risk`：存在 `CONFIRMED_NPE` 或 `POTENTIAL_NPE` 时退出码为 `2`，变更行未映射到方法时为 `3`；无风险时返回 `0`。`UNVALIDATED_INPUT` 对齐 FindBugs 的“非报告未知”语义，默认不导致失败；如需将其纳入失败条件，可追加 `--fail-on-unvalidated`。命令行参数错误返回 `1`。

默认输出为可读文本；使用 `--format json` 输出 JSON findings，或使用 `--format sarif` 输出 SARIF 2.1.0。结构化格式只向标准输出写报告，进度信息写入标准错误，便于 CI 工具直接消费。SARIF 仅包含非安全结论。结构化结果携带 `unconditionalDeref`、`pathComplexity`、`weakEvidence`、`redundancyKind` 等证据字段；后向分析判定所有正常路径均到达解引用点时，潜在告警会归类为 `NP_GUARANTEED_DEREF` 并提高 rank，异常/switch default、NPE catch 与连续多次判空的弱证据路径则降低 rank，并分别记录 `weakEvidenceReason`；异常路径会输出 `NP_ALWAYS_NULL_EXCEPTION`/`NP_NULL_ON_SOME_PATH_EXCEPTION`，连续多次判空会输出 `NP_NULL_ON_SOME_PATH_MIGHT_BE_INFEASIBLE`。成功解引用后保留 KaBoom 来源状态，变更点上的冗余 null 比较会输出 `RCN_*` 结论（默认不触发 `--fail-on-risk`）。注解契约违背会输出 `NP_NONNULL_PARAM_VIOLATION`、`NP_NONNULL_RETURN_VIOLATION`、`NP_STORE_INTO_NONNULL_FIELD`、`NP_BOOLEAN_RETURN_NULL`、`NP_OPTIONAL_RETURN_NULL`、`NP_PARAMETER_MUST_BE_NONNULL_BUT_MARKED_AS_NULLABLE`、`NP_UNWRITTEN_FIELD` 等 `CONTRACT_VIOLATION` 结论。向“必然解引用形参”传 null 的调用点会输出 `NP_NULL_PARAM_DEREF`、`NP_NULL_PARAM_DEREF_ALL_TARGETS_DANGEROUS`、`NP_NULL_PARAM_DEREF_NONVIRTUAL`；方法返回值来源的空解引用会归类为 `NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE`。`readLine()/clone()/toString()` 的结果按可能为空建模，可输出 `NP_DEREFERENCE_OF_READLINE_VALUE`、`NP_CLONE_COULD_RETURN_NULL`、`NP_TOSTRING_COULD_RETURN_NULL`；`equals(Object)` 直接解引用参数会输出 `NP_EQUALS_SHOULD_HANDLE_NULL_ARGUMENT`。重写方法的空值契约冲突会输出 `NP_METHOD_PARAMETER_TIGHTENS_ANNOTATION`、`NP_METHOD_PARAMETER_RELAXES_ANNOTATION`、`NP_METHOD_RETURN_TIGHTENS_ANNOTATION`、`NP_METHOD_RETURN_RELAXES_ANNOTATION`。类或方法上的 `@SuppressFBWarnings`/`@SuppressWarnings` 可按完整规则 ID、`NP`/`RCN`/`ALL` 类别或 verdict 名称抑制结论，抑制发生在报告输出之前。

## 构建与运行

```bash
mvn clean verify
```

### 1. 使用显式变更行号运行示例
```bash
mvn test-compile
java -cp "target/classes:$(mvn dependency:build-classpath -Dmdep.outputFile=/dev/stdout -q)" \
  com.npechecker.NpeCheckerMain \
  --classes target/test-classes \
  --call-edges call-edges.json \
  --changes "com.npechecker.demo.SampleTarget:24,28,35,39,40"
```

将输出格式设为 SARIF（JSON 同理替换为 `json`）：
```bash
java -cp "target/classes:$(mvn dependency:build-classpath -Dmdep.outputFile=/dev/stdout -q)" \
  com.npechecker.NpeCheckerMain \
  --classes target/test-classes \
  --call-edges call-edges.json \
  --changes "com.npechecker.demo.SampleTarget:24,28,35,39,40" \
  --format sarif
```

### 2. 使用 Git Diff 运行
```bash
git diff HEAD~1 > changes.diff
java -cp "target/classes:$(mvn dependency:build-classpath -Dmdep.outputFile=/dev/stdout -q)" \
  com.npechecker.NpeCheckerMain \
  --classes /path/to/your/target/classes \
  --call-edges call-edges.json \
  --diff changes.diff
```

`call-edges.json` 由外部调用链模块提供，格式如下：

```json
{
  "edges": [
    {
      "callerClass": "com.example.A",
      "callerMethod": "caller",
      "callerDescriptor": "()V",
      "calleeClass": "com.example.B",
      "calleeMethod": "callee",
      "calleeDescriptor": "()V"
    }
  ]
}
```

测试时可使用 `BytecodeCallEdgeExtractor` 从字节码生成该文件；生产流程不会自行构建调用图。
