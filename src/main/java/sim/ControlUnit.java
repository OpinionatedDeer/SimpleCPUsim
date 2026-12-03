package sim;

import java.util.*;

enum CUState {
    FETCH,
    EXECUTE,
    HALT
}

public class ControlUnit {

    private CUState state = CUState.FETCH;

    private Map<Buffer, List<MicroOp>> microcodeMap = new HashMap<>();

    private List<MicroOp> currentOps = null;
    private int opIndex = 0;
    private boolean instructionDone = false;

    public CUState getState() { return state; }

    public boolean isInstructionDone() { return instructionDone; }

    public void resetInstruction() {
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

        microcodeMap.put(new Buffer(instruction), ops);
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
                opIndex = 0;
                instructionDone = false;
            }

            try {
                MicroOp op = currentOps.get(opIndex++);
                state = (op instanceof FetchNext) ? CUState.FETCH : CUState.EXECUTE;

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
            currentOps = null;
            state = CUState.HALT;
            throw t;
        }

        if (opIndex >= currentOps.size()) {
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
        clone.currentOps = this.currentOps;
        clone.opIndex = this.opIndex;
        clone.instructionDone = this.instructionDone;
        return clone;
    }

    public MicroOp getCurrentOp() {
    	if (currentOps != null && opIndex > 0 && opIndex <= currentOps.size()){
	    return currentOps.get(opIndex-1);
	}
	return null;
    }
}
