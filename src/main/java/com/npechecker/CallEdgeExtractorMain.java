package com.npechecker;

import com.npechecker.callgraph.CallEdge;
import com.npechecker.callgraph.CallEdgeInput;
import com.npechecker.callgraph.CallGraphBuilder;
import com.npechecker.model.MethodSignature;
import com.npechecker.model.MethodSignature.MethodContext;
import org.apache.bcel.generic.INVOKEINTERFACE;
import org.apache.bcel.generic.INVOKEVIRTUAL;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InvokeInstruction;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 可选的调用边生成工具：从已编译 class 中生成外部调用边 JSON。
 * 生成结果包含调用点行号与字节码序号，可作为 --call-edges 输入。
 */
public final class CallEdgeExtractorMain {

    private CallEdgeExtractorMain() {}

    public static void main(String[] args) {
        try {
            int exitCode = run(args);
            if (exitCode != 0) System.exit(exitCode);
        } catch (IllegalArgumentException | IOException e) {
            System.err.println("错误: " + e.getMessage());
            System.exit(1);
        }
    }

    static int run(String[] args) throws IOException {
        Path classes = null;
        Path output = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--help", "-h" -> {
                    printUsage();
                    return 0;
                }
                case "--classes" -> classes = Path.of(requireValue(args, ++i, "--classes"));
                case "--out" -> output = Path.of(requireValue(args, ++i, "--out"));
                case "--emit-call-edges" -> output = Path.of(requireValue(args, ++i, "--emit-call-edges"));
                default -> throw new IllegalArgumentException("未知参数: " + args[i]);
            }
        }
        if (classes == null || output == null) {
            printUsage();
            return 1;
        }
        if (!Files.exists(classes)
                || (!Files.isDirectory(classes)
                && !classes.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))) {
            throw new IllegalArgumentException("--classes 必须指向存在的目录或 JAR: " + classes);
        }

        CallGraphBuilder graph = new CallGraphBuilder();
        graph.scanPath(classes);
        CallEdgeInput edges = extract(graph);
        Path parent = output.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.writeString(output, edges.toJson(), StandardCharsets.UTF_8);
        System.err.println("已生成调用边: " + edges.edges().size() + " -> " + output);
        return 0;
    }

    static CallEdgeInput extract(CallGraphBuilder graph) {
        Set<CallEdge> edges = new LinkedHashSet<>();
        for (MethodContext caller : graph.getAllMethods().values()) {
            if (caller.getInstructionList() == null) continue;
            Map<MethodSignature, Integer> ordinals = new LinkedHashMap<>();
            for (InstructionHandle handle : caller.getInstructionList().getInstructionHandles()) {
                if (!(handle.getInstruction() instanceof InvokeInstruction invoke)) continue;
                MethodSignature directCallee = new MethodSignature(
                        invoke.getClassName(caller.getCpg()),
                        invoke.getMethodName(caller.getCpg()),
                        invoke.getSignature(caller.getCpg()));
                int ordinal = ordinals.merge(directCallee, 0, (oldValue, ignored) -> oldValue + 1);
                Integer line = caller.getLineNumber(handle) > 0 ? caller.getLineNumber(handle) : null;
                edges.add(toEdge(caller.getSignature(), directCallee, line, ordinal));

                boolean virtual = handle.getInstruction() instanceof INVOKEVIRTUAL
                        || handle.getInstruction() instanceof INVOKEINTERFACE;
                if (virtual) {
                    for (MethodContext implementation : graph.getPotentialCallees(directCallee)) {
                        edges.add(toEdge(caller.getSignature(), implementation.getSignature(), line, ordinal));
                    }
                }
            }
        }
        return new CallEdgeInput(List.copyOf(edges));
    }

    private static CallEdge toEdge(MethodSignature caller,
                                   MethodSignature callee,
                                   Integer callSiteLine,
                                   Integer callSiteOrdinal) {
        return new CallEdge(caller.getClassName(), caller.getMethodName(), caller.getDescriptor(),
                callee.getClassName(), callee.getMethodName(), callee.getDescriptor(),
                callSiteLine, callSiteOrdinal);
    }

    private static String requireValue(String[] args, int index, String option) {
        if (index >= args.length || args[index].startsWith("--")) {
            throw new IllegalArgumentException("参数 " + option + " 缺少值");
        }
        return args[index];
    }

    private static void printUsage() {
        System.err.println("用法: com.npechecker.CallEdgeExtractorMain --classes <dir|jar> --out <edges.json>");
        System.err.println("别名: --emit-call-edges <edges.json>");
    }
}
