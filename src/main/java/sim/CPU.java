package sim;

import java.math.BigInteger;

enum Endianness {
    LITTLE,
    BIG
}

public class CPU {

    public Registers reg;
    public Memory memory;
    public ControlUnit cu;
    public Flags flags;

    // Register state before the most recent non-flag micro-op ("prev" in flag expressions)
    private Registers prevReg;

    private Endianness endianness;
    private BigInteger iteration;
    private boolean running;
    // Set by End or a hardware fault; start() cannot resume a halted CPU
    private boolean halted;

    private Runnable onStepComplete;

    public CPU(Memory memory, Registers reg, ControlUnit cu, Endianness endianness) {
        this(memory, reg, cu, new Flags(), endianness);
    }

    public CPU(Memory memory, Registers reg, ControlUnit cu, Flags flags, Endianness endianness) {
        if (memory == null || reg == null || cu == null || flags == null || endianness == null) {
            throw new IllegalArgumentException("CPU components cannot be null");
        }

        this.memory = memory;
        this.reg = reg;
        this.cu = cu;
        this.flags = flags;
        this.endianness = endianness;

        this.iteration = BigInteger.ZERO;
        this.running = false;
    }

    public void setEndianness(Endianness e) {
        if (e == null) {
            throw new IllegalArgumentException("Endianness cannot be null");
        }
        this.endianness = e;
    }

    public void setOnStepComplete(Runnable onStepComplete){
    	this.onStepComplete = onStepComplete;
    }

    public void step() {
        if (!running) {
            return;
        }

        cu.step(this, "IR");
        iteration = iteration.add(BigInteger.ONE);
	
	if (onStepComplete != null) {onStepComplete.run();}
    }

    public void run() {
        start();

        while (running) {
            step();
        }
    }

    public void start() {
        if (halted) return;
        running = true;
    }

    /** Pause execution; start() resumes. */
    public void stop() {
        running = false;
    }

    /** Stop permanently (End micro-op or hardware fault). */
    public void halt() {
        running = false;
        halted = true;
    }

    public boolean isRunning() {
        return running;
    }

    public boolean isHalted() {
        return halted;
    }

    public BigInteger getIteration() {
        return iteration;
    }

    public Endianness getEndianness() {
        return endianness;
    }

    public void snapshotPrev() {
        prevReg = reg.copy();
    }

    /** Previous register state; equals the current state before the first step. */
    public Registers getPrevRegisters() {
        return prevReg != null ? prevReg : reg;
    }

    public CPU copy() {
        CPU clone = new CPU(this.memory.copy(), this.reg.copy(), this.cu.copy(), this.flags, this.endianness);
        clone.prevReg = this.prevReg != null ? this.prevReg.copy() : null;
        clone.iteration = this.iteration;
        clone.halted = this.halted;
        clone.running = false; 
        clone.setOnStepComplete(this.onStepComplete);
        return clone;
    }
}
