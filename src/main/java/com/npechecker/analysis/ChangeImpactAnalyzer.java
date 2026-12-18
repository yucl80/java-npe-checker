package com.npechecker.analysis;

import com.npechecker.analysis.IntraProceduralNullAnalyzer.DerefCandidate;
import com.npechecker.diff.DiffMapper.ChangeInstructionKind;
import com.npechecker.diff.DiffMapper.ChangedMethodDetail;
import com.npechecker.model.MethodSignature.MethodContext;
import org.apache.bcel.generic.ATHROW;
import org.apache.bcel.generic.BranchInstruction;
import org.apache.bcel.generic.GotoInstruction;
import org.apache.bcel.generic.Instruction;
import org.apache.bcel.generic.InstructionHandle;
import org.apache.bcel.generic.InstructionList;
import org.apache.bcel.generic.ReturnInstruction;
import org.apache.bcel.generic.Select;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 变更点锚定的影响分析：正向从变更指令沿可行 CFG 边传播，反向从解引用点求切片，
 * 只有当变更产生的空值可能到达该解引用点时才认为候选由本次变更引入。
 */
public final class ChangeImpactAnalyzer {

    private final IntraProceduralNullAnalyzer intra;
    private final Map<ChangedMethodDetail, Set<InstructionHandle>> reachableCache = new IdentityHashMap<>();
    private final Map<MethodContext, Map<InstructionHandle, List<InstructionHandle>>> successorCache =
            new IdentityHashMap<>();
    private final Map<MethodContext, Map<InstructionHandle, List<InstructionHandle>>> predecessorCache =
            new IdentityHashMap<>();

    public ChangeImpactAnalyzer(IntraProceduralNullAnalyzer intra) {
        this.intra = intra;
    }

    public boolean isAnchored(MethodContext ctx, ChangedMethodDetail detail, DerefCandidate candidate) {
        if (detail == null || candidate == null) return true;
        if (detail.methodLevel() || detail.changedHandles().isEmpty()) return true;

        InstructionHandle deref = candidate.handle();
        Set<InstructionHandle> reachable = reachableFromChange(ctx, detail);
        boolean derefChanged = detail.kindOf(deref) == ChangeInstructionKind.DEREF;
        if (!reachable.contains(deref) && !derefChanged) return false;

        Set<InstructionHandle> slice = backwardSlice(ctx, deref);
        for (InstructionHandle source : candidate.assignedNullHandles()) {
            if (reachable.contains(source) && slice.contains(source)) return true;
        }
        for (InstructionHandle changed : detail.changedHandles()) {
            ChangeInstructionKind kind = detail.kindOf(changed);
            boolean nullRelevant = kind == ChangeInstructionKind.NULL_LITERAL
                    || kind == ChangeInstructionKind.REF_RETURN_CALL
                    || kind == ChangeInstructionKind.FIELD_WRITE
                    || kind == ChangeInstructionKind.NEW_OBJECT;
            if (nullRelevant && slice.contains(changed)) return true;
        }
        return derefChanged;
    }

    /** 从变更指令出发沿正常可行边可到达的全部指令。 */
    public Set<InstructionHandle> reachableFromChange(MethodContext ctx, ChangedMethodDetail detail) {
        Set<InstructionHandle> cached = reachableCache.get(detail);
        if (cached != null) return cached;

        Map<InstructionHandle, List<InstructionHandle>> successors = successors(ctx);
        Set<InstructionHandle> reachable = new LinkedHashSet<>();
        Deque<InstructionHandle> worklist = new ArrayDeque<>(detail.changedHandles());
        reachable.addAll(detail.changedHandles());
        while (!worklist.isEmpty()) {
            InstructionHandle current = worklist.poll();
            for (InstructionHandle next : successors.getOrDefault(current, List.of())) {
                if (reachable.add(next)) worklist.add(next);
            }
        }
        Set<InstructionHandle> result = Set.copyOf(reachable);
        reachableCache.put(detail, result);
        return result;
    }

    /** 从解引用点反向可达的指令集合（切片）。 */
    public Set<InstructionHandle> backwardSlice(MethodContext ctx, InstructionHandle deref) {
        Map<InstructionHandle, List<InstructionHandle>> predecessors = predecessors(ctx);
        Set<InstructionHandle> slice = new LinkedHashSet<>();
        if (deref == null) return slice;
        Deque<InstructionHandle> worklist = new ArrayDeque<>();
        slice.add(deref);
        worklist.add(deref);
        while (!worklist.isEmpty()) {
            InstructionHandle current = worklist.poll();
            for (InstructionHandle previous : predecessors.getOrDefault(current, List.of())) {
                if (slice.add(previous)) worklist.add(previous);
            }
        }
        return slice;
    }

    private Map<InstructionHandle, List<InstructionHandle>> successors(MethodContext ctx) {
        return successorCache.computeIfAbsent(ctx, key -> {
            InstructionList il = key.getInstructionList();
            Map<InstructionHandle, List<InstructionHandle>> result = new IdentityHashMap<>();
            if (il == null) return result;
            for (InstructionHandle handle : il.getInstructionHandles()) {
                List<InstructionHandle> out = new ArrayList<>();
                Instruction inst = handle.getInstruction();
                if (!(inst instanceof ReturnInstruction) && !(inst instanceof ATHROW)) {
                    if (inst instanceof GotoInstruction gotoInst) {
                        add(out, gotoInst.getTarget());
                    } else if (inst instanceof Select select) {
                        for (InstructionHandle target : select.getTargets()) add(out, target);
                        add(out, select.getTarget());
                    } else if (inst instanceof BranchInstruction branch) {
                        add(out, branch.getTarget());
                        add(out, handle.getNext());
                    } else {
                        add(out, handle.getNext());
                    }
                }
                out.removeIf(next -> !intra.isEdgeFeasible(key, handle, next));
                result.put(handle, List.copyOf(out));
            }
            return result;
        });
    }

    private Map<InstructionHandle, List<InstructionHandle>> predecessors(MethodContext ctx) {
        return predecessorCache.computeIfAbsent(ctx, key -> {
            Map<InstructionHandle, List<InstructionHandle>> result = new IdentityHashMap<>();
            successors(key).forEach((handle, nexts) -> {
                for (InstructionHandle next : nexts) {
                    result.computeIfAbsent(next, ignored -> new ArrayList<>()).add(handle);
                }
            });
            result.replaceAll((handle, list) -> List.copyOf(list));
            return result;
        });
    }

    private static void add(List<InstructionHandle> out, InstructionHandle handle) {
        if (handle != null && !out.contains(handle)) out.add(handle);
    }
}
