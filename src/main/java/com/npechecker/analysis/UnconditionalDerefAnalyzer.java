package com.npechecker.analysis;

import com.npechecker.analysis.IntraProceduralNullAnalyzer.FrameState;
import com.npechecker.analysis.IntraProceduralNullAnalyzer.StackSlot;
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
import java.util.BitSet;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 后向 must 数据流：计算每个指令点之前，哪些值号在所有正常路径上必然会被解引用。
 * 这是 FindBugs UnconditionalValueDerefAnalysis 的轻量实现：合并点取交集，
 * 异常边不参与传播，循环按最小不动点保守处理。
 */
final class UnconditionalDerefAnalyzer {

    private final IntraProceduralNullAnalyzer intra;
    private final MethodContext ctx;
    private final Map<InstructionHandle, Set<String>> facts = new IdentityHashMap<>();
    private final Map<InstructionHandle, Boolean> mustReach = new IdentityHashMap<>();
    private final Map<InstructionHandle, BitSet> postDominators = new IdentityHashMap<>();
    private final Map<InstructionHandle, Integer> indexes = new IdentityHashMap<>();

    UnconditionalDerefAnalyzer(IntraProceduralNullAnalyzer intra, MethodContext ctx) {
        this.intra = intra;
        this.ctx = ctx;
        run();
    }

    /** 解引用点是否在方法内所有正常路径上都会到达。 */
    boolean isOnAllPaths(InstructionHandle handle) {
        return Boolean.TRUE.equals(mustReach.get(handle));
    }

    boolean isUnconditionallyDereferenced(InstructionHandle handle, String valueId) {
        if (handle == null || valueId == null) return false;
        Set<String> atPoint = facts.get(handle);
        if (atPoint == null || atPoint.isEmpty()) return false;

        FrameState frame = frameAt(handle);
        String canonical = frame == null ? valueId : frame.canonicalValueId(valueId);
        if (canonical != null && atPoint.contains(canonical)) return true;
        if (frame == null) return false;
        for (Map.Entry<String, String> alias : frame.getPhiAliases().entrySet()) {
            if (canonical != null && canonical.equals(alias.getValue()) && atPoint.contains(alias.getKey())) {
                return true;
            }
        }
        return false;
    }

    private void run() {
        InstructionList il = ctx.getInstructionList();
        if (il == null || il.isEmpty()) return;
        InstructionHandle[] handles = il.getInstructionHandles();

        Map<InstructionHandle, List<InstructionHandle>> successors = new IdentityHashMap<>();
        Map<InstructionHandle, List<InstructionHandle>> predecessors = new IdentityHashMap<>();
        for (InstructionHandle handle : handles) {
            successors.put(handle, normalSuccessors(handle));
            predecessors.put(handle, new ArrayList<>());
        }
        for (InstructionHandle handle : handles) {
            for (InstructionHandle next : successors.get(handle)) {
                predecessors.get(next).add(handle);
            }
            facts.put(handle, new HashSet<>());
        }

        computeMustReach(handles, successors);

        Deque<InstructionHandle> worklist = new ArrayDeque<>(Arrays.asList(handles));
        Set<InstructionHandle> queued = new LinkedHashSet<>(worklist);
        while (!worklist.isEmpty()) {
            InstructionHandle handle = worklist.pollFirst();
            queued.remove(handle);

            Set<String> incoming = new HashSet<>();
            List<InstructionHandle> nextHandles = successors.get(handle);
            boolean first = true;
            for (InstructionHandle next : nextHandles) {
                Set<String> nextFacts = facts.get(next);
                if (nextFacts == null) continue;
                if (first) {
                    incoming.addAll(nextFacts);
                    first = false;
                } else {
                    incoming.retainAll(nextFacts);
                }
            }

            FrameState frame = frameAt(handle);
            if (frame != null && !intra.isInsideNullCatch(ctx, handle)) {
                StackSlot dereferenced = intra.dereferencedSlot(handle.getInstruction(), frame, ctx.getCpg());
                if (dereferenced != null && dereferenced.valueId() != null) {
                    String canonical = frame.canonicalValueId(dereferenced.valueId());
                    if (canonical != null) incoming.add(canonical);
                }
            }

            Set<String> previous = facts.get(handle);
            if (!previous.equals(incoming)) {
                facts.put(handle, incoming);
                for (InstructionHandle predecessor : predecessors.get(handle)) {
                    if (queued.add(predecessor)) worklist.addLast(predecessor);
                }
            }
        }
    }

    private void computeMustReach(InstructionHandle[] handles,
                                  Map<InstructionHandle, List<InstructionHandle>> successors) {
        for (int i = 0; i < handles.length; i++) indexes.put(handles[i], i);

        BitSet allNodes = new BitSet(handles.length);
        allNodes.set(0, handles.length);
        for (InstructionHandle handle : handles) {
            BitSet set = new BitSet(handles.length);
            if (successors.get(handle).isEmpty()) set.set(indexes.get(handle));
            else set.or(allNodes);
            postDominators.put(handle, set);
        }

        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = handles.length - 1; i >= 0; i--) {
                InstructionHandle handle = handles[i];
                List<InstructionHandle> nextHandles = successors.get(handle);
                if (nextHandles.isEmpty()) continue;
                BitSet intersection = null;
                for (InstructionHandle next : nextHandles) {
                    BitSet nextSet = postDominators.get(next);
                    if (intersection == null) intersection = (BitSet) nextSet.clone();
                    else intersection.and(nextSet);
                }
                if (intersection == null) intersection = new BitSet(handles.length);
                intersection.set(indexes.get(handle));
                if (!intersection.equals(postDominators.get(handle))) {
                    postDominators.put(handle, intersection);
                    changed = true;
                }
            }
        }

        BitSet entryPostDominators = postDominators.get(handles[0]);
        for (InstructionHandle handle : handles) {
            if (entryPostDominators.get(indexes.get(handle))) mustReach.put(handle, true);
        }
    }

    /** a 是否被 b 严格后支配（b 到出口的所有路径都经过 a，且 a != b）。 */
    boolean isStrictlyPostDominatedBy(InstructionHandle a, InstructionHandle b) {
        if (a == null || b == null || a == b) return false;
        Integer aIndex = indexes.get(a);
        BitSet bDominators = postDominators.get(b);
        return aIndex != null && bDominators != null && bDominators.get(aIndex);
    }

    private FrameState frameAt(InstructionHandle handle) {
        return intra.analyze(ctx).get(handle);
    }

    private List<InstructionHandle> normalSuccessors(InstructionHandle handle) {
        Instruction inst = handle.getInstruction();
        List<InstructionHandle> out = new ArrayList<>();
        if (inst instanceof ReturnInstruction || inst instanceof ATHROW) return out;
        if (inst instanceof GotoInstruction gotoInst) {
            addIfPresent(out, gotoInst.getTarget());
        } else if (inst instanceof Select select) {
            for (InstructionHandle target : select.getTargets()) addIfPresent(out, target);
            addIfPresent(out, select.getTarget());
        } else if (inst instanceof BranchInstruction branch) {
            addIfPresent(out, branch.getTarget());
            addIfPresent(out, handle.getNext());
        } else {
            addIfPresent(out, handle.getNext());
        }
        out.removeIf(next -> !intra.isEdgeFeasible(ctx, handle, next));
        return out;
    }

    private static void addIfPresent(List<InstructionHandle> out, InstructionHandle handle) {
        if (handle != null && !out.contains(handle)) out.add(handle);
    }
}
