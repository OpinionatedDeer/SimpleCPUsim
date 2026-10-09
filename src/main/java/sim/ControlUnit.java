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

        // Paused CPUs keep their current state; only a real halt shows HALT
        if (!cpu.isRunning()) {
            if (cpu.isHalted()) state = CUState.HALT;
            return;
        }

        if (currentOps == null) {
            Buffer ir = cpu.reg.read(irRegName);
            if (ir == null) throw new RuntimeException("IR register is null");

            currentOps = microcodeMap.get(ir);

            if (currentOps == null) {
                cpu.halt();
                state = CUState.HALT;
                String irStr = ir.getSize() == 0 ? "[] (empty)" : ir.toHexString();
                throw new RuntimeException("CPU FAULT: No microcode for IR " + irStr);
            }

            opIndex = 0;
            instructionDone = false;
        }

        MicroOp op = currentOps.get(opIndex++);
        state = (op instanceof FetchNext) ? CUState.FETCH : CUState.EXECUTE;

        try {
            // Flag ops don't advance history, so they can compare against
            // the state before the op that changed the registers.
            if (!(op instanceof FlagOp)) cpu.snapshotPrev();
            op.execute(cpu);
        } catch (Exception e) {
            // A fault is a permanent halt: re-running a half-executed
            // instruction would repeat its side effects.
            cpu.halt();
            currentOps = null;
            state = CUState.HALT;
            throw new RuntimeException("CPU Hardware Fault: " + e.getMessage(), e);
        }

        if (opIndex >= currentOps.size()) {
            currentOps = null;
            instructionDone = true;
        }

        if (cpu.isHalted()) {
            state = CUState.HALT;
        }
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
