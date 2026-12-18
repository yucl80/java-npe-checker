package com.npechecker.analysis;

import com.npechecker.callgraph.ClassRepository;
import com.npechecker.model.MethodSignature;
import com.npechecker.model.MethodSignature.MethodContext;
import com.npechecker.model.NullState;
import org.apache.bcel.generic.FieldOrMethod;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InstructionList;
import org.apache.bcel.generic.MethodGen;
import org.apache.bcel.generic.PUTFIELD;
import org.apache.bcel.generic.PUTSTATIC;
import org.apache.bcel.generic.ReferenceType;
import org.apache.bcel.generic.Type;

import java.util.HashSet;
import java.util.Set;

/**
 * 从扫描范围内所有方法学习的空值摘要：可空返回值与必然解引用的形参。
 * 对齐 FindBugs 的 ParameterNullnessPropertyDatabase / ReturnNullness 摘要思路。
 */
public final class NullnessSummaryDatabase {

    public record MethodParam(MethodSignature method, int paramIndex) {}

    private final Set<MethodSignature> nullableReturnMethods = new HashSet<>();
    private final Set<MethodParam> alwaysDereferencedParams = new HashSet<>();
    private final Set<String> writtenFields = new HashSet<>();

    public NullnessSummaryDatabase(ClassRepository callGraph, IntraProceduralNullAnalyzer intra) {
        this(callGraph, intra, NullnessSummaryCache.empty(""), null);
    }

    public NullnessSummaryDatabase(ClassRepository callGraph,
                                   IntraProceduralNullAnalyzer intra,
                                   NullnessSummaryCache cache,
                                   String fingerprint) {
        if (cache != null && fingerprint != null && fingerprint.equals(cache.fingerprint())
                && !cache.nullableReturnMethods().isEmpty()) {
            nullableReturnMethods.addAll(cache.nullableReturnMethods());
            alwaysDereferencedParams.addAll(cache.alwaysDereferencedParams());
            writtenFields.addAll(cache.writtenFields());
            return;
        }
        for (MethodContext context : callGraph.getAllMethods().values()) {
            NullState returnState = intra.summarizeReturnState(context);
            if (returnState instanceof NullState.DefiniteNull
                    || returnState instanceof NullState.MaybeNull
                    || returnState.isComplexPath()
                    || (returnState instanceof NullState.FromCall && returnState.isPotentiallyRisky())) {
                nullableReturnMethods.add(context.getSignature());
            }

            InstructionList instructions = context.getInstructionList();
            if (instructions != null) {
                for (InstructionHandle handle : instructions.getInstructionHandles()) {
                    if (handle.getInstruction() instanceof PUTFIELD
                            || handle.getInstruction() instanceof PUTSTATIC) {
                        FieldOrMethod field = (FieldOrMethod) handle.getInstruction();
                        writtenFields.add(fieldKey(field.getClassName(context.getCpg()),
                                field.getName(context.getCpg()), field.getSignature(context.getCpg())));
                    }
                }
            }

            MethodGen methodGen = context.getMethodGen();
            Type[] argumentTypes = methodGen.getArgumentTypes();
            for (int i = 0; i < argumentTypes.length; i++) {
                if (!(argumentTypes[i] instanceof ReferenceType)) continue;
                if (intra.isParameterUnconditionallyDereferenced(context, i)) {
                    alwaysDereferencedParams.add(new MethodParam(context.getSignature(), i));
                }
            }
        }
    }

    public boolean canReturnNull(MethodSignature method) {
        return nullableReturnMethods.contains(method);
    }

    public boolean isAlwaysDereferencedParam(MethodSignature method, int paramIndex) {
        return alwaysDereferencedParams.contains(new MethodParam(method, paramIndex));
    }

    public int nullableReturnCount() {
        return nullableReturnMethods.size();
    }

    public int alwaysDereferencedParamCount() {
        return alwaysDereferencedParams.size();
    }

    public boolean isFieldWritten(String owner, String name, String descriptor) {
        return writtenFields.contains(fieldKey(owner, name, descriptor));
    }

    public static String fieldKey(String owner, String name, String descriptor) {
        return owner + "." + name + ":" + descriptor;
    }

    public NullnessSummaryCache toCache(String fingerprint) {
        return new NullnessSummaryCache(
                fingerprint, nullableReturnMethods, alwaysDereferencedParams, writtenFields);
    }
}
