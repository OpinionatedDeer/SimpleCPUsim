package sim;

import java.util.*;

import static sim.Check.*;

public class ControlUnitTest {

    /** PC=0, IR empty; [] -> FetchNext, given opcode -> given ops. */
    private static CPU build(Memory mem, int opcode, List<MicroOp> ops) {
        Registers regs = new Registers();
        regs.addReg("PC", 1);
        regs.addReg("IR", 0);
        regs.addReg("A", 1);

        ControlUnit cu = new ControlUnit();
        cu.register(new Buffer(0), List.of(new FetchNext("PC", "IR")));
        cu.register(buf(opcode), ops);

        return new CPU(mem, regs, cu, Endianness.LITTLE);
    }

    public static void main(String[] args) {
        System.out.println("=== ControlUnitTest ===");

        // --- FETCH vs EXECUTE state ---
        Memory mem = new Memory();
        mem.write(buf(0x00), buf(0xAA));
        CPU cpu = build(mem, 0xAA, List.of(new IncReg("A"), new ClearIR("IR")));
        cpu.start();

        cpu.cu.step(cpu, "IR");
        check("FetchNext step reports FETCH", cpu.cu.getState() == CUState.FETCH);
        cpu.cu.step(cpu, "IR");
        check("IncReg step reports EXECUTE", cpu.cu.getState() == CUState.EXECUTE);
        cpu.cu.step(cpu, "IR");
        check("ClearIR step reports EXECUTE", cpu.cu.getState() == CUState.EXECUTE);
        check("instruction done after last op", cpu.cu.isInstructionDone());

        // --- Pause is not halt ---
        cpu.stop();
        cpu.cu.step(cpu, "IR");
        check("paused CPU keeps state (not HALT)", cpu.cu.getState() != CUState.HALT);
        cpu.start();
        check("paused CPU can resume", cpu.isRunning());

        // --- End halts permanently ---
        Memory mem2 = new Memory();
        mem2.write(buf(0x00), buf(0xFF));
        mem2.write(buf(0x01), buf(0xAA));
        CPU h = build(mem2, 0xFF, List.of(new ClearIR("IR"), new End()));
        h.start();
        for (int i = 0; i < 3; i++) h.cu.step(h, "IR");
        check("End halts", h.isHalted() && !h.isRunning());
        check("End sets HALT state", h.cu.getState() == CUState.HALT);
        h.start();
        check("start() does not resume a halted CPU", !h.isRunning());
        Buffer pcAfterHalt = h.reg.read("PC");
        h.cu.step(h, "IR");
        check("stepping a halted CPU does nothing", h.reg.read("PC").equals(pcAfterHalt));
        check("copy() keeps halted", h.copy().isHalted());

        // --- Fault halts and does not re-run a half-done instruction ---
        Memory mem3 = new Memory();
        mem3.write(buf(0x00), buf(0xAB));
        CPU f = build(mem3, 0xAB, List.of(new IncReg("A"), new IncReg("NOPE"), new ClearIR("IR")));
        f.start();
        f.cu.step(f, "IR");              // fetch
        f.cu.step(f, "IR");              // IncReg A -> 1
        boolean faulted = throwsOn(() -> f.cu.step(f, "IR"));  // IncReg NOPE
        check("bad register faults", faulted);
        check("fault halts CPU", f.isHalted() && f.cu.getState() == CUState.HALT);
        f.start();
        f.cu.step(f, "IR");
        check("after fault, A incremented exactly once",
                f.reg.read("A").equals(buf(0x01)));

        // --- Missing microcode: message shows IR bytes ---
        Memory mem4 = new Memory();
        mem4.write(buf(0x00), buf(0x42));
        CPU m = build(mem4, 0xAA, List.of(new ClearIR("IR")));
        m.start();
        m.cu.step(m, "IR");              // fetch 0x42
        String msg = errorOf(() -> m.cu.step(m, "IR"));
        check("no-microcode fault names IR value", msg != null && msg.contains("42H"));
        check("no-microcode fault halts", m.isHalted());

        finish("CONTROLUNIT");
    }
}
