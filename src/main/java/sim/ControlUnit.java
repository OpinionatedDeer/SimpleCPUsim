package sim;

import java.util.*;

enum CUState {
    FETCH,
    EXECUTE,
    HALT
}

public class ControlUnit {

    private CUState state = CUState.FETCH;

    // In registration (YAML declaration) order, for display
    private Map<Buffer, List<MicroOp>> microcodeMap = new LinkedHashMap<>();

    // IR contents that selected currentOps (null between lists)
    private Buffer currentInstruction = null;
    private List<MicroOp> currentOps = null;
    private int opIndex = 0;
    // The micro-op the last step ran (kept after its list ends; null before the first step)
    private MicroOp lastOp = null;
    private boolean instructionDone = false;

    public CUState getState() { return state; }

    public boolean isInstructionDone() { return instructionDone; }

    public void resetInstruction() {
        currentInstruction = null;
        currentOps = null;
        opIndex = 0;
        instructionDone = false;
    }

    public void register(Buffer instruction, List<MicroOp> ops) {
        if (instruction == null) {
            throw new IllegalArgumentException("Instruction cannot be null");
        }
        if (ops == null || ops.isEmpty()) {
            throw new IllegalArgumentException("MicroOps cannot be null or empty");
        }

        microcodeMap.put(new Buffer(instruction), List.copyOf(ops));
    }

    /** Execute ONE micro-op */
    public void step(CPU cpu, String irRegName) {

        if (cpu == null) throw new IllegalArgumentException("CPU cannot be null");

        // Only a halted CPU refuses to step; a paused (stopped) one steps normally
        if (cpu.isHalted()) {
            state = CUState.HALT;
            return;
        }

        try {
            if (currentOps == null) {
                currentOps = lookupMicrocode(cpu, irRegName);
                currentInstruction = cpu.reg.read(irRegName);
                opIndex = 0;
                instructionDone = false;
            }

            try {
                MicroOp op = currentOps.get(opIndex++);
                state = (op instanceof FetchNext) ? CUState.FETCH : CUState.EXECUTE;
                lastOp = op;

                // Flag ops don't advance history, so they can compare against
                // the state before the op that changed the registers. The first
                // op ever always snapshots, or prev would be the live registers.
                if (!(op instanceof FlagOp) || !cpu.hasPrevSnapshot()) cpu.snapshotPrev();
                op.execute(cpu);
            } catch (Exception e) {
                // Some exceptions (e.g. NullPointerException) may have no message
                String detail = e.getMessage() != null ? e.getMessage() : e.toString();
                throw new CpuFault(CpuFault.Kind.EXECUTE, detail, e);
            }
        } catch (Throwable t) {
            // A fault (a CpuFault, or an Error rethrown as is) is a permanent halt: re-running a
            // half-executed instruction would repeat its side effects.
            cpu.halt();
            currentInstruction = null;
            currentOps = null;
            state = CUState.HALT;
            throw t;
        }

        if (opIndex >= currentOps.size()) {
            currentInstruction = null;
            currentOps = null;
            instructionDone = true;
        }

        if (cpu.isHalted()) {
            state = CUState.HALT;
        }
    }

    /** Microcode for the IR's current contents; a DECODE fault if the IR can't be read or has none. */
    private List<MicroOp> lookupMicrocode(CPU cpu, String irRegName) {
        Buffer ir;
        try {
            ir = cpu.reg.read(irRegName);
        } catch (RuntimeException e) {
            throw new CpuFault(CpuFault.Kind.DECODE, "Cannot read instruction register " + irRegName
                    + ": " + e.getMessage(), e);
        }

        List<MicroOp> ops = microcodeMap.get(ir);
        if (ops == null) {
            String irStr = ir.getSize() == 0 ? "[] (empty)" : ir.toHexString();
            throw new CpuFault(CpuFault.Kind.DECODE, "No microcode for IR " + irStr, null);
        }
        return ops;
    }

    /** Called by CPU.halt(), so an external halt shows HALT without another step. */
    void markHalted() {
        state = CUState.HALT;
    }

    public ControlUnit copy() {
        ControlUnit clone = new ControlUnit();
        clone.state = this.state;
        clone.microcodeMap = this.microcodeMap;
        clone.currentInstruction = this.currentInstruction;
        clone.currentOps = this.currentOps;
        clone.opIndex = this.opIndex;
        clone.instructionDone = this.instructionDone;
        clone.lastOp = this.lastOp;
        return clone;
    }

    /** The micro-op that ran last within the current list, or null between lists. */
    public MicroOp getCurrentOp() {
        if (currentOps != null && opIndex > 0 && opIndex <= currentOps.size()) {
            return currentOps.get(opIndex - 1);
        }
        return null;
    }

    /** The micro-op the most recent step ran (or tried to run, if it faulted); null before any. */
    public MicroOp getLastOp() {
        return lastOp;
    }

    /** IR contents that selected the list in progress (a copy), or null between lists. */
    public Buffer getCurrentInstruction() {
        return currentInstruction != null ? new Buffer(currentInstruction) : null;
    }

    /** Micro-ops of the list in progress (read-only), or null between lists. */
    public List<MicroOp> getCurrentOps() {
        return currentOps;
    }

    /** Index in getCurrentOps() of the micro-op the next step runs (0 between lists). */
    public int getNextOpIndex() {
        return currentOps != null ? opIndex : 0;
    }

    /** Every instruction's micro-ops in registration order: a read-only copy (keys are copies). */
    public Map<Buffer, List<MicroOp>> getMicrocode() {
        Map<Buffer, List<MicroOp>> out = new LinkedHashMap<>();
        for (Map.Entry<Buffer, List<MicroOp>> e : microcodeMap.entrySet()) {
            out.put(new Buffer(e.getKey()), e.getValue());
        }
        return Collections.unmodifiableMap(out);
    }
}
