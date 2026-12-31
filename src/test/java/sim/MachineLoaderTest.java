package sim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static sim.Check.*;

/** MemoryLoader ('memory' section) and MachineLoader (a whole CPU from one document). */
public class MachineLoaderTest {

    private static final Endianness BIG = Endianness.BIG, LITTLE = Endianness.LITTLE;

    // A complete counter machine: 01 INC A, 02 DEC A, FF HALT; Z flag in F bit 0
    private static final String REGS = """
            registers:
              - {name: PC, size: 1}
              - {name: IR, size: 0}
              - {name: A, size: 1}
              - {name: F, size: 1}
            """;
    private static final String FLAGS = """
            flags:
              - {name: Z, expr: "!(A.0 | A.1 | A.2 | A.3 | A.4 | A.5 | A.6 | A.7)", target: {reg: F, bit: 0}}
            """;
    private static final String MICROCODE = """
            microcode:
              []: [{type: FetchNext, pc: PC, ir: IR}]
              0x01: [{type: IncReg, reg: A}, {type: Flag, name: Z}, {type: ClearIR, ir: IR}]
              0x02: [{type: DecReg, reg: A}, {type: Flag, name: Z}, {type: ClearIR, ir: IR}]
              0xFF: [{type: ClearIR, ir: IR}, {type: End}]
            """;
    private static final String MEMORY = """
            memory:
              - at: 0x00
                cells: [0x01, 0x01, 0x02, 0x02, 0xFF]
            """;
    private static final String MACHINE = "name: Counter\ndescription: INC and DEC\n" + REGS + FLAGS + MICROCODE + MEMORY;

    private static String memError(String text, Endianness e) {
        return errorOf(() -> MemoryLoader.loadText(text, e));
    }

    private static boolean has(String m, String... parts) {
        if (m == null) return false;
        for (String p : parts) if (!m.contains(p)) return false;
        return true;
    }

    private static CPU runToHalt(CPU cpu, int limit) {
        for (int i = 0; i < limit && !cpu.isHalted(); i++) cpu.step();
        return cpu;
    }

    public static void main(String[] args) throws IOException {
        System.out.println("=== MachineLoaderTest ===");
        memoryLoader();
        machineLoader();
        finish("MACHINELOADER");
    }

    private static void memoryLoader() {
        // --- MemoryLoader ---
        Memory m = MemoryLoader.loadText("memory:\n  - at: 0x10\n    cells: [1, 0x02, [0xED, 0x10]]\n", BIG);
        check("cells go to consecutive addresses; a list is one multi-byte cell",
                m.read(buf(0x10)).equals(buf(0x01)) && m.read(buf(0x11)).equals(buf(0x02))
                        && m.read(buf(0x12)).equals(buf(0xED, 0x10)) && m.getMemoryMap().size() == 3);

        Memory big = MemoryLoader.loadText("memory:\n  - at: [0x00, 0xFF]\n    cells: [1, 2]\n", BIG);
        Memory little = MemoryLoader.loadText("memory:\n  - at: [0xFF, 0x00]\n    cells: [1, 2]\n", LITTLE);
        check("addresses advance like the PC: BIG 00FF -> 0100, LITTLE FF00 -> 0001 (carry into the next byte)",
                big.read(buf(0x01, 0x00)).equals(buf(0x02)) && little.read(buf(0x00, 0x01)).equals(buf(0x02)));

        Memory wrap = MemoryLoader.loadText("memory:\n  - at: 0xFF\n    cells: [1, 2]\n", BIG);
        check("an address past the top wraps to 00, like the PC", wrap.read(buf(0x00)).equals(buf(0x02)));

        Memory two = MemoryLoader.loadText("memory:\n  - {at: 0x00, cells: [1]}\n  - {at: 0x80, cells: [2]}\n", BIG);
        check("several blocks", two.read(buf(0x00)).equals(buf(1)) && two.read(buf(0x80)).equals(buf(2)));

        check("an empty 'memory:' section loads an empty memory",
                MemoryLoader.loadText("memory:\n", BIG).getMemoryMap().isEmpty());

        String e;
        e = memError("memory:\n  - {at: 0x00, cells: [1, 2]}\n  - {at: 0x01, cells: [3]}\n", BIG);
        check("overlapping blocks are rejected, naming both blocks and the address",
                has(e, "Memory load failed: ", "block #2", "cell #1", "01H", "block #1"));
        e = memError("memory:\n  - {at: 0xFF, cells: [1, 2, 3]}\n  - {at: 0x00, cells: [4]}\n", BIG);
        check("a block that wraps onto another is rejected too", has(e, "block #2", "already written", "block #1"));
        e = memError("memory:\n  - {at: 0x00, cells: [1, [], 3]}\n", BIG);
        check("an empty cell is rejected with its position", has(e, "block #1", "cell #2", "01H", "at least one byte"));
        e = memError("memory:\n  - {at: [], cells: [1]}\n", BIG);
        check("an empty address is rejected", has(e, "block #1", "'at'", "at least one byte"));
        e = memError("memory:\n  - {at: 0x00, cell: [1]}\n", BIG);
        check("unknown key with a typo hint", has(e, "block #1", "unknown key 'cell'", "did you mean 'cells'"));
        e = memError("memory:\n  - {cells: [1]}\n", BIG);
        check("missing 'at'", has(e, "block #1", "missing 'at'"));
        e = memError("memory:\n  - {at: 0}\n", BIG);
        check("missing 'cells'", has(e, "block #1", "missing 'cells'"));
        e = memError("memory:\n  - {at: 0, cells: 5}\n", BIG);
        check("'cells' must be a list", has(e, "block #1", "'cells' must be a list"));
        e = memError("memory:\n  - {at: 0, cells: [0x100]}\n", BIG);
        check("a byte out of range names the cell", has(e, "block #1", "cell #1", "out of range"));
        e = memError("memory:\n  at: 0\n", BIG);
        check("'memory' must be a list", has(e, "'memory' must be a list"));
        e = memError("memory:\n  - 5\n", BIG);
        check("a block must be a map", has(e, "block #1", "must be a map"));
        check("null arguments are rejected", throwsOn(() -> MemoryLoader.loadText(null, BIG))
                && throwsOn(() -> MemoryLoader.loadText("memory:\n", null)));
    }

    private static void machineLoader() throws IOException {
        // --- MachineLoader ---
        CPU cpu = MachineLoader.loadText(MACHINE);
        check("default endianness BIG and instruction register IR",
                cpu.getEndianness() == BIG && cpu.getInstructionRegister().equals("IR"));
        runToHalt(cpu, 100);
        check("counter program runs to HALT: A=00, Z set, PC=05",
                cpu.isHalted() && cpu.reg.read("A").equals(buf(0x00)) && cpu.reg.read("F").equals(buf(0x01))
                        && cpu.reg.read("PC").equals(buf(0x05)));

        Path file = Files.createTempFile("machine", ".yaml");
        Files.writeString(file, MACHINE);
        CPU fromFile = runToHalt(MachineLoader.load(file.toString()), 100);
        check("load(path) runs the same as loadText", fromFile.isHalted()
                && fromFile.reg.read("PC").equals(buf(0x05)) && fromFile.reg.read("F").equals(buf(0x01)));
        String e = errorOf(() -> MachineLoader.load(file.resolveSibling("no-such-machine.yaml").toString()));
        check("missing file names the file", has(e, "Machine load failed: ", "not found", "no-such-machine.yaml"));
        Files.delete(file);

        CPU little = MachineLoader.loadText("cpu: {endianness: little, ir: INS}\n"
                + REGS.replace("name: IR", "name: INS") + FLAGS + MICROCODE.replace("ir: IR", "ir: INS") + MEMORY.replace("[0x01, 0x01, 0x02, 0x02,", "["));
        check("cpu section sets endianness (any case) and the instruction register",
                little.getEndianness() == LITTLE && little.getInstructionRegister().equals("INS"));
        runToHalt(little, 10);
        check("... and the machine runs with them", little.isHalted() && little.reg.read("PC").equals(buf(0x01)));

        String plainMc = "microcode:\n  []: [{type: FetchNext, pc: PC, ir: IR}]\n";
        CPU noOptional = MachineLoader.loadText(REGS + plainMc);
        check("flags, memory, cpu, name and description are optional",
                noOptional.memory.getMemoryMap().isEmpty() && noOptional.flags.getFlagNames().isEmpty());

        e = errorOf(() -> MachineLoader.loadText(REGS + plainMc + "flgas: []\n"));
        check("unknown top-level key with a typo hint", has(e, "Machine load failed: ", "top level", "'flgas'", "did you mean 'flags'"));
        e = errorOf(() -> MachineLoader.loadText("cpu: {endianness: MIDDLE}\n" + REGS + plainMc));
        check("bad endianness", has(e, "Machine load failed: ", "BIG or LITTLE", "MIDDLE"));
        e = errorOf(() -> MachineLoader.loadText("cpu: {endianess: BIG}\n" + REGS + plainMc));
        check("unknown cpu key with a typo hint", has(e, "cpu", "unknown key 'endianess'", "did you mean 'endianness'"));
        e = errorOf(() -> MachineLoader.loadText("cpu: {ir: NOPE}\n" + REGS + plainMc));
        check("instruction register must be declared", has(e, "Machine load failed: ", "'NOPE'", "not a declared register"));
        e = errorOf(() -> MachineLoader.loadText("cpu: BIG\n" + REGS + plainMc));
        check("'cpu' must be a map", has(e, "'cpu' must be a map"));
        e = errorOf(() -> MachineLoader.loadText("name: 5\n" + REGS + plainMc));
        check("'name' must be a string", has(e, "'name' must be a string"));
        e = errorOf(() -> MachineLoader.loadText(REGS + plainMc + "memory:\n  - {at: [0, 0], cells: [1]}\n"));
        check("memory address width must match the FetchNext pc register",
                has(e, "Machine load failed: ", "0000H", "2 byte(s)", "PC is 1 byte(s)"));
        e = errorOf(() -> MachineLoader.loadText(""));
        check("empty document", has(e, "Machine load failed: ", "empty"));
        e = errorOf(() -> MachineLoader.loadText("registers: [\n"));
        check("YAML syntax error has the machine prefix and a line number", has(e, "Machine load failed: ", "line 2"));
        e = errorOf(() -> MachineLoader.loadText(MICROCODE));
        check("missing registers section uses the register loader's message",
                has(e, "Register load failed: ", "Missing 'registers'"));
        e = errorOf(() -> MachineLoader.loadText(REGS + MICROCODE.replace("name: Z", "name: Q") + FLAGS));
        check("microcode is checked against the flags", has(e, "Microcode load failed: ", "flag not defined: Q"));
        e = errorOf(() -> MachineLoader.loadText(REGS + plainMc + "memory:\n  - {at: 0, cells: [[]]}\n"));
        check("memory errors use the memory loader's prefix", has(e, "Memory load failed: ", "cell #1"));
    }
}
