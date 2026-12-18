package com.npechecker.diff;

import com.npechecker.callgraph.ClassRepository;
import com.npechecker.model.MethodSignature.MethodContext;
import org.apache.bcel.classfile.LineNumberTable;
import org.apache.bcel.generic.AALOAD;
import org.apache.bcel.generic.AASTORE;
import org.apache.bcel.generic.ACONST_NULL;
import org.apache.bcel.generic.ANEWARRAY;
import org.apache.bcel.generic.ARRAYLENGTH;
import org.apache.bcel.generic.ATHROW;
import org.apache.bcel.generic.BASTORE;
import org.apache.bcel.generic.BALOAD;
import org.apache.bcel.generic.CALOAD;
import org.apache.bcel.generic.CASTORE;
import org.apache.bcel.generic.ConstantPoolGen;
import org.apache.bcel.generic.DALOAD;
import org.apache.bcel.generic.DASTORE;
import org.apache.bcel.generic.FALOAD;
import org.apache.bcel.generic.FASTORE;
import org.apache.bcel.generic.GETFIELD;
import org.apache.bcel.generic.IALOAD;
import org.apache.bcel.generic.IASTORE;
import org.apache.bcel.generic.INVOKEINTERFACE;
import org.apache.bcel.generic.INVOKESPECIAL;
import org.apache.bcel.generic.INVOKEVIRTUAL;
import org.apache.bcel.generic.Instruction;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InstructionList;
import org.apache.bcel.generic.InvokeInstruction;
import org.apache.bcel.generic.LALOAD;
import org.apache.bcel.generic.LASTORE;
import org.apache.bcel.generic.MONITORENTER;
import org.apache.bcel.generic.MONITOREXIT;
import org.apache.bcel.generic.MULTIANEWARRAY;
import org.apache.bcel.generic.NEW;
import org.apache.bcel.generic.NEWARRAY;
import org.apache.bcel.generic.PUTFIELD;
import org.apache.bcel.generic.PUTSTATIC;
import org.apache.bcel.generic.SALOAD;
import org.apache.bcel.generic.SASTORE;
import org.apache.bcel.generic.Type;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 第 2 步：解析 Git Diff 或显式变更行号，映射到 BCEL 方法及其变更指令集合。
 */
public class DiffMapper {

    private static final Pattern DIFF_FILE_PATTERN = Pattern.compile("^\\+\\+\\+ b/(?:.*/)?src/(?:main|test)/java/(.+)\\.java$");
    private static final Pattern FALLBACK_JAVA_PATTERN = Pattern.compile("^\\+\\+\\+ b/(.+)\\.java$");
    private static final Pattern HUNK_HEADER_PATTERN = Pattern.compile("^@@ -\\d+(?:,\\d+)? \\+(\\d+)(?:,(\\d+))? @@");

    /** 变更指令对空值状态的影响类别。 */
    public enum ChangeInstructionKind {
        NULL_LITERAL,
        NEW_OBJECT,
        REF_RETURN_CALL,
        FIELD_WRITE,
        DEREF,
        OTHER
    }

    public record ChangedMethodDetail(
            MethodContext methodContext,
            Set<InstructionHandle> changedHandles,
            Set<Integer> changedLines,
            boolean methodLevel,
            Map<InstructionHandle, ChangeInstructionKind> instructionKinds) {

        public ChangedMethodDetail(MethodContext methodContext,
                                   Set<InstructionHandle> changedHandles,
                                   Set<Integer> changedLines) {
            this(methodContext, changedHandles, changedLines, false);
        }

        public ChangedMethodDetail(MethodContext methodContext,
                                   Set<InstructionHandle> changedHandles,
                                   Set<Integer> changedLines,
                                   boolean methodLevel) {
            this(methodContext, changedHandles, changedLines, methodLevel, Map.of());
        }

        public ChangedMethodDetail {
            instructionKinds = instructionKinds == null
                    ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(instructionKinds));
        }

        public ChangeInstructionKind kindOf(InstructionHandle handle) {
            return instructionKinds.getOrDefault(handle, ChangeInstructionKind.OTHER);
        }

        /** 是否包含可能影响空值状态的变更指令。 */
        public boolean hasNullRelevantChange() {
            return instructionKinds.values().stream()
                    .anyMatch(kind -> kind != ChangeInstructionKind.OTHER);
        }
    }

    /** 按字节码指令识别变更点是否引入 null、新对象、引用返回调用、字段写入或解引用。 */
    public static Map<InstructionHandle, ChangeInstructionKind> classify(
            MethodContext ctx, Set<InstructionHandle> handles) {
        Map<InstructionHandle, ChangeInstructionKind> result = new LinkedHashMap<>();
        ConstantPoolGen cpg = ctx.getCpg();
        for (InstructionHandle handle : handles) {
            Instruction inst = handle.getInstruction();
            ChangeInstructionKind kind;
            if (inst instanceof ACONST_NULL) {
                kind = ChangeInstructionKind.NULL_LITERAL;
            } else if (inst instanceof NEW || inst instanceof NEWARRAY
                    || inst instanceof ANEWARRAY || inst instanceof MULTIANEWARRAY) {
                kind = ChangeInstructionKind.NEW_OBJECT;
            } else if (inst instanceof PUTFIELD || inst instanceof PUTSTATIC) {
                kind = ChangeInstructionKind.FIELD_WRITE;
            } else if (isDereferenceInstruction(inst)) {
                kind = ChangeInstructionKind.DEREF;
            } else if (inst instanceof InvokeInstruction invoke
                    && !Type.VOID.equals(invoke.getReturnType(cpg))) {
                kind = ChangeInstructionKind.REF_RETURN_CALL;
            } else {
                kind = ChangeInstructionKind.OTHER;
            }
            result.put(handle, kind);
        }
        return result;
    }

    private static boolean isDereferenceInstruction(Instruction inst) {
        if (inst instanceof GETFIELD || inst instanceof ARRAYLENGTH || inst instanceof ATHROW
                || inst instanceof MONITORENTER || inst instanceof MONITOREXIT) {
            return true;
        }
        if (inst instanceof AALOAD || inst instanceof BALOAD || inst instanceof CALOAD
                || inst instanceof DALOAD || inst instanceof FALOAD || inst instanceof IALOAD
                || inst instanceof LALOAD || inst instanceof SALOAD) {
            return true;
        }
        if (inst instanceof AASTORE || inst instanceof BASTORE || inst instanceof CASTORE
                || inst instanceof DASTORE || inst instanceof FASTORE || inst instanceof IASTORE
                || inst instanceof LASTORE || inst instanceof SASTORE) {
            return true;
        }
        return inst instanceof INVOKEVIRTUAL || inst instanceof INVOKEINTERFACE
                || inst instanceof INVOKESPECIAL;
    }

    /**
     * 解析标准 unified git diff 文件，返回 ClassName (e.g. com.example.Foo) -> 变更行号集合。
     */
    public Map<String, Set<Integer>> parseUnifiedDiff(Path diffFile) throws IOException {
        List<String> lines = Files.readAllLines(diffFile);
        Map<String, Set<Integer>> result = new LinkedHashMap<>();

        String currentClass = null;
        int currentNewLine = -1;
        boolean inHunk = false;

        for (String line : lines) {
            if (line.startsWith("+++ ")) {
                currentClass = null;
                inHunk = false;
                Matcher fileMatcher = DIFF_FILE_PATTERN.matcher(line);
                if (fileMatcher.matches()) {
                    currentClass = fileMatcher.group(1).replace('/', '.');
                    continue;
                }
                Matcher fallbackMatcher = FALLBACK_JAVA_PATTERN.matcher(line);
                if (fallbackMatcher.matches()) {
                    currentClass = fallbackMatcher.group(1).replace('/', '.');
                }
                continue;
            }

            Matcher hunkMatcher = HUNK_HEADER_PATTERN.matcher(line);
            if (hunkMatcher.matches() && currentClass != null) {
                currentNewLine = Integer.parseInt(hunkMatcher.group(1));
                inHunk = true;
                continue;
            }

            if (!inHunk || currentClass == null) continue;

            if (line.startsWith("+") && !line.startsWith("+++")) {
                result.computeIfAbsent(currentClass, k -> new LinkedHashSet<>()).add(currentNewLine);
                currentNewLine++;
            } else if (line.startsWith("-") && !line.startsWith("---")) {
                result.computeIfAbsent(currentClass, k -> new LinkedHashSet<>()).add(Math.max(1, currentNewLine));
            } else if (line.startsWith(" ")) {
                currentNewLine++;
            }
        }
        return result;
    }

    /**
     * 将 (ClassName -> 变更行号) 映射到具体的 BCEL 方法和指令句柄。
     */
    public List<ChangedMethodDetail> mapChangesToMethods(ClassRepository cg, Map<String, Set<Integer>> changedLinesByClass) {
        List<ChangedMethodDetail> details = new ArrayList<>();

        for (var entry : changedLinesByClass.entrySet()) {
            String className = entry.getKey();
            Set<Integer> changedLines = entry.getValue();

            for (MethodContext ctx : cg.getMethodsInClass(className)) {
                LineNumberTable lnt = ctx.getMethod().getLineNumberTable();
                InstructionList il = ctx.getInstructionList();
                if (lnt == null || il == null) continue;

                Set<InstructionHandle> matchedHandles = new LinkedHashSet<>();
                Set<Integer> matchedLines = new LinkedHashSet<>();

                for (InstructionHandle ih : il.getInstructionHandles()) {
                    int srcLine = lnt.getSourceLine(ih.getPosition());
                    if (changedLines.contains(srcLine)) {
                        matchedHandles.add(ih);
                        matchedLines.add(srcLine);
                    }
                }

                if (!matchedHandles.isEmpty()) {
                    details.add(new ChangedMethodDetail(ctx, matchedHandles, matchedLines, false,
                            classify(ctx, matchedHandles)));
                }
            }
        }
        return details;
    }
}
