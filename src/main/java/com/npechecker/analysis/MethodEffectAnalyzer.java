package com.npechecker.analysis;

import com.npechecker.model.Location;
import com.npechecker.model.MethodSignature;
import com.npechecker.model.MethodSignature.MethodContext;
import com.npechecker.model.NullState;
import org.apache.bcel.generic.ARETURN;
import org.apache.bcel.generic.ATHROW;
import org.apache.bcel.generic.FieldInstruction;
import org.apache.bcel.generic.GETFIELD;
import org.apache.bcel.generic.GETSTATIC;
import org.apache.bcel.generic.Instruction;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InstructionList;
import org.apache.bcel.generic.PUTFIELD;
import org.apache.bcel.generic.PUTSTATIC;
import org.apache.bcel.generic.ReferenceType;
import org.apache.bcel.generic.Type;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 按需分析 callee class，生成并缓存方法效果摘要。
 * 外部模块不提供方法摘要。
 */
public final class MethodEffectAnalyzer {

    /** 可直接用于核心 finding 的结构化根因线索。 */
    public record RootCauseHint(String kind, Location location, String description) {}

    /** 方法内一次字段写入的效果。version 为同一字段在方法内的写入序号，从 1 开始。 */
    public record FieldWriteEffect(MethodSignature method,
                                   String ownerClass,
                                   String fieldName,
                                   boolean staticField,
                                   int lineNumber,
                                   int instructionOffset,
                                   int version,
                                   NullState writtenValue) {}

    /** 方法内一次字段读取。 */
    public record FieldReadEffect(MethodSignature method,
                                  String ownerClass,
                                  String fieldName,
                                  boolean staticField,
                                  int lineNumber,
                                  int instructionOffset) {}

    /** 方法副作用纯度。 */
    public enum Purity { PURE, READ_ONLY, MUTATING, UNKNOWN }

    public record MethodEffectSummary(MethodSignature method,
                                      NullState returnState,
                                      Set<Integer> dereferencedParameters,
                                      List<FieldWriteEffect> fieldWrites,
                                      List<FieldReadEffect> fieldReads,
                                      Purity purity,
                                      List<Integer> exceptionLines,
                                      Map<String, List<RootCauseHint>> originLocations) {
        public MethodEffectSummary {
            returnState = returnState == null ? NullState.UNKNOWN : returnState;
            dereferencedParameters = Set.copyOf(dereferencedParameters);
            fieldWrites = List.copyOf(fieldWrites);
            fieldReads = List.copyOf(fieldReads);
            purity = purity == null ? Purity.UNKNOWN : purity;
            exceptionLines = List.copyOf(exceptionLines);
            Map<String, List<RootCauseHint>> origins = new HashMap<>();
            originLocations.forEach((key, value) -> origins.put(key, List.copyOf(value)));
            originLocations = Collections.unmodifiableMap(origins);
        }
    }

    private final IntraProceduralNullAnalyzer intraAnalyzer;
    private final Map<MethodSignature, MethodEffectSummary> cache = new HashMap<>();

    public MethodEffectAnalyzer(IntraProceduralNullAnalyzer intraAnalyzer) {
        this.intraAnalyzer = intraAnalyzer;
    }

    public MethodEffectSummary summarize(MethodContext context) {
        return cache.computeIfAbsent(context.getSignature(), key -> {
            NullState returnState = intraAnalyzer.summarizeReturnState(context);
            Set<Integer> dereferencedParameters = computeDereferencedParameters(context);
            List<FieldWriteEffect> fieldWrites = computeFieldWrites(context);
            List<FieldReadEffect> fieldReads = computeFieldReads(context);
            Purity purity = computePurity(context, fieldWrites, fieldReads);
            List<Integer> exceptionLines = computeExceptionLines(context);
            Map<String, List<RootCauseHint>> originLocations =
                    computeOriginLocations(context, fieldWrites);
            return new MethodEffectSummary(key, returnState, dereferencedParameters,
                    fieldWrites, fieldReads, purity, exceptionLines, originLocations);
        });
    }

    private Set<Integer> computeDereferencedParameters(MethodContext context) {
        Type[] argumentTypes = context.getMethodGen().getArgumentTypes();
        Set<Integer> result = new HashSet<>();
        for (int i = 0; i < argumentTypes.length; i++) {
            if (argumentTypes[i] instanceof ReferenceType
                    && intraAnalyzer.isParameterUnconditionallyDereferenced(context, i)) {
                result.add(i);
            }
        }
        return result;
    }

    private List<FieldWriteEffect> computeFieldWrites(MethodContext context) {
        InstructionList instructions = context.getInstructionList();
        if (instructions == null || instructions.isEmpty()) return List.of();
        Map<InstructionHandle, IntraProceduralNullAnalyzer.FrameState> frames =
                intraAnalyzer.analyze(context);
        List<FieldWriteEffect> writes = new ArrayList<>();
        Map<String, Integer> versions = new HashMap<>();
        for (InstructionHandle handle : instructions.getInstructionHandles()) {
            Instruction instruction = handle.getInstruction();
            if (!(instruction instanceof PUTFIELD) && !(instruction instanceof PUTSTATIC)) continue;
            FieldInstruction field = (FieldInstruction) instruction;
            IntraProceduralNullAnalyzer.FrameState frame = frames.get(handle);
            NullState writtenValue = frame == null ? NullState.UNKNOWN : frame.peek(0).state();
            String owner = field.getClassName(context.getCpg());
            String name = field.getFieldName(context.getCpg());
            boolean staticField = instruction instanceof PUTSTATIC;
            String key = fieldKey(owner, name, staticField);
            int version = versions.merge(key, 1, Integer::sum);
            writes.add(new FieldWriteEffect(
                    context.getSignature(), owner, name, staticField,
                    context.getLineNumber(handle), handle.getPosition(), version, writtenValue));
        }
        return writes;
    }

    private List<FieldReadEffect> computeFieldReads(MethodContext context) {
        InstructionList instructions = context.getInstructionList();
        if (instructions == null || instructions.isEmpty()) return List.of();
        List<FieldReadEffect> reads = new ArrayList<>();
        for (InstructionHandle handle : instructions.getInstructionHandles()) {
            Instruction instruction = handle.getInstruction();
            if (!(instruction instanceof GETFIELD) && !(instruction instanceof GETSTATIC)) continue;
            FieldInstruction field = (FieldInstruction) instruction;
            reads.add(new FieldReadEffect(
                    context.getSignature(),
                    field.getClassName(context.getCpg()),
                    field.getFieldName(context.getCpg()),
                    instruction instanceof GETSTATIC,
                    context.getLineNumber(handle),
                    handle.getPosition()));
        }
        return reads;
    }

    private Purity computePurity(MethodContext context,
                                 List<FieldWriteEffect> fieldWrites,
                                 List<FieldReadEffect> fieldReads) {
        if (!fieldWrites.isEmpty()) return Purity.MUTATING;
        InstructionList instructions = context.getInstructionList();
        if (instructions == null) return Purity.PURE;
        for (InstructionHandle handle : instructions.getInstructionHandles()) {
            Instruction instruction = handle.getInstruction();
            if (instruction instanceof org.apache.bcel.generic.InvokeInstruction invoke) {
                MethodSignature callee = new MethodSignature(
                        invoke.getClassName(context.getCpg()),
                        invoke.getMethodName(context.getCpg()),
                        invoke.getSignature(context.getCpg()));
                if (!intraAnalyzer.isKnownNonMutatingCall(callee)) return Purity.UNKNOWN;
            }
        }
        return fieldReads.isEmpty() ? Purity.PURE : Purity.READ_ONLY;
    }

    private List<Integer> computeExceptionLines(MethodContext context) {
        InstructionList instructions = context.getInstructionList();
        if (instructions == null || instructions.isEmpty()) return List.of();
        List<Integer> lines = new ArrayList<>();
        for (InstructionHandle handle : instructions.getInstructionHandles()) {
            if (handle.getInstruction() instanceof ATHROW) {
                int line = context.getLineNumber(handle);
                if (!lines.contains(line)) lines.add(line);
            }
        }
        return lines;
    }

    private static String fieldKey(String owner, String name, boolean staticField) {
        return (staticField ? "static:" : "instance:") + owner + "." + name;
    }

    private Map<String, List<RootCauseHint>> computeOriginLocations(
            MethodContext context,
            List<FieldWriteEffect> fieldWrites) {
        Map<String, List<RootCauseHint>> origins = new HashMap<>();
        String source = sourceFile(context);
        InstructionList instructions = context.getInstructionList();

        if (instructions != null) {
            Map<InstructionHandle, IntraProceduralNullAnalyzer.FrameState> frames =
                    intraAnalyzer.analyze(context);
            List<RootCauseHint> returnHints = new ArrayList<>();
            for (InstructionHandle handle : instructions.getInstructionHandles()) {
                if (!(handle.getInstruction() instanceof ARETURN)) continue;
                IntraProceduralNullAnalyzer.FrameState frame = frames.get(handle);
                if (frame == null || !(frame.peek(0).state() instanceof NullState.DefiniteNull)) continue;
                returnHints.add(new RootCauseHint(
                        "NULL_RETURN_FROM_CALLEE",
                        location(source, context.getSignature(),
                                context.getLineNumber(handle), handle.getPosition()),
                        "方法 " + context.getSignature() + " 返回 null"));
            }
            if (!returnHints.isEmpty()) origins.put("RETURN", returnHints);
        }

        for (FieldWriteEffect write : fieldWrites) {
            if (!(write.writtenValue() instanceof NullState.DefiniteNull)) continue;
            String key = "FIELD:" + write.ownerClass() + "." + write.fieldName();
            origins.computeIfAbsent(key, ignored -> new ArrayList<>()).add(new RootCauseHint(
                    "FIELD_SET_TO_NULL",
                    location(source, write.method(), write.lineNumber(), write.instructionOffset()),
                    "字段 " + write.ownerClass() + "." + write.fieldName() + " 被赋值为 null"));
        }
        return origins;
    }

    private static Location location(String source, MethodSignature signature, int line, int offset) {
        return line > 0 ? Location.line(source, signature, line, offset) : Location.method(source, signature);
    }

    private static String sourceFile(MethodContext context) {
        String declared = context.getJavaClass().getSourceFileName();
        if (declared != null && !declared.isBlank()) return declared;
        String className = context.getSignature().getClassName();
        String simple = className.substring(className.lastIndexOf('.') + 1);
        int nested = simple.indexOf('$');
        if (nested >= 0) simple = simple.substring(0, nested);
        return simple + ".java";
    }
}
