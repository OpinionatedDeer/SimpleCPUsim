package sim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Builds a whole CPU from one YAML document (what the web UI edits):
 * <pre>
 * name: Counter            # optional, for display
 * description: ...         # optional, for display
 * cpu:                     # optional
 *   endianness: BIG        # BIG (default) or LITTLE
 *   ir: IR                 # instruction register (default IR)
 *   pc: PC                 # optional, for display: the register holding an instruction's address
 *   spaces: {2: Memory, 1: I/O ports}   # optional: address widths in bytes, with display names
 * registers: [...]         # required (RegisterLoader)
 * flags: [...]             # optional (FlagLoader)
 * microcode: {...}         # required (MicroCodeLoader)
 * memory: [...]            # optional (MemoryLoader)
 * assembler: {...}         # optional (AssemblerLoader)
 * </pre>
 * Errors keep each loader's prefix ("Register load failed: ..."); problems that span sections
 * read "Machine load failed: ...". Unknown top-level keys are rejected.
 */
public class MachineLoader {

    static final List<String> TOP_KEYS =
            List.of("name", "description", "cpu", "registers", "flags", "microcode", "memory", "assembler");
    private static final List<String> CPU_KEYS = List.of("endianness", "ir", "pc", "spaces");

    /** Load a machine file. */
    public static CPU load(String filePath) {
        if (filePath == null) {
            throw new IllegalArgumentException("File path cannot be null");
        }
        String text;
        try {
            text = Files.readString(Paths.get(filePath));
        } catch (NoSuchFileException e) {
            throw new RuntimeException("Machine load failed: file not found: " + filePath, e);
        } catch (IOException e) {
            throw new RuntimeException("Machine load failed: cannot read file " + filePath + ": " + e, e);
        }
        return loadText(text);
    }

    /** Load a machine from YAML text; on any error nothing is returned. */
    public static CPU loadText(String yamlText) {
        if (yamlText == null) {
            throw new IllegalArgumentException("YAML text cannot be null");
        }

        Map<?, ?> top;
        Endianness endianness;
        String ir;
        String pc = null;
        Map<Integer, String> spaces = null;
        try {
            Object data = YamlUtil.parseText(yamlText);
            if (!(data instanceof Map<?, ?> m)) {
                throw new RuntimeException("top level must be a map with 'registers' and 'microcode' sections"
                        + (data == null ? " (the document is empty)" : ""));
            }
            top = m;
            YamlUtil.rejectUnknownKeys(top, TOP_KEYS, "top level");
            for (String key : List.of("name", "description")) {
                if (top.containsKey(key) && !(top.get(key) instanceof String)) {
                    throw new RuntimeException("'" + key + "' must be a string");
                }
            }

            endianness = Endianness.BIG;
            ir = "IR";
            Object cpuObj = top.get("cpu");
            if (cpuObj != null) {
                if (!(cpuObj instanceof Map<?, ?> cpu)) {
                    throw new RuntimeException("'cpu' must be a map {endianness, ir}");
                }
                YamlUtil.rejectUnknownKeys(cpu, CPU_KEYS, "cpu");
                if (cpu.containsKey("endianness")) {
                    String e = YamlUtil.requireString(cpu, "endianness", "cpu");
                    try {
                        endianness = Endianness.valueOf(e.toUpperCase(Locale.ROOT));
                    } catch (IllegalArgumentException ex) {
                        throw new RuntimeException("cpu: endianness must be BIG or LITTLE, got '" + e + "'");
                    }
                }
                if (cpu.containsKey("ir")) {
                    ir = YamlUtil.requireString(cpu, "ir", "cpu");
                }
                if (cpu.containsKey("pc")) {
                    pc = YamlUtil.requireString(cpu, "pc", "cpu");
                }
                if (cpu.containsKey("spaces")) {
                    spaces = parseSpaces(cpu.get("spaces"));
                }
            }
        } catch (RuntimeException e) {
            throw new RuntimeException("Machine load failed: " + e.getMessage(), e);
        }

        Registers regs = RegisterLoader.loadText(yamlText);
        Flags flags = top.containsKey("flags") ? FlagLoader.loadText(yamlText, regs) : new Flags();
        ControlUnit cu = MicroCodeLoader.loadText(yamlText, flags, regs);
        Memory memory = top.containsKey("memory") ? MemoryLoader.loadText(yamlText, endianness) : new Memory();
        Assembler assembler = top.containsKey("assembler") ? AssemblerLoader.loadText(yamlText) : null;

        try {
            if (!regs.has(ir)) {
                throw new RuntimeException("cpu: instruction register '" + ir + "' is not a declared register");
            }
            if (pc != null && !regs.has(pc)) {
                throw new RuntimeException("cpu: pc register '" + pc + "' is not a declared register");
            }
            checkAddressWidths(memory, cu, regs, spaces);
            if (assembler != null && spaces != null && !spaces.containsKey(assembler.space)) {
                throw new RuntimeException("assembler: space " + assembler.space + " is not one of cpu.spaces "
                        + spaces.keySet());
            }
        } catch (RuntimeException e) {
            throw new RuntimeException("Machine load failed: " + e.getMessage(), e);
        }

        CPU cpu = new CPU(memory, regs, cu, flags, endianness);
        cpu.setInstructionRegister(ir);
        return cpu;
    }

    /** cpu.spaces: {width: name}, e.g. {2: Memory, 1: I/O ports}; widths in bytes, at least 1. */
    static Map<Integer, String> parseSpaces(Object obj) {
        if (!(obj instanceof Map<?, ?> map) || map.isEmpty()) {
            throw new RuntimeException("cpu: spaces must be a map of address width (bytes) to a name, e.g. {2: Memory}");
        }
        Map<Integer, String> out = new java.util.TreeMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) {
            if (!(e.getKey() instanceof Integer w) || w < 1) {
                throw new RuntimeException("cpu: spaces: '" + e.getKey() + "' is not an address width of 1 or more bytes");
            }
            if (!(e.getValue() instanceof String name) || name.isEmpty()) {
                throw new RuntimeException("cpu: spaces: width " + w + " needs a name");
            }
            out.put(w, name);
        }
        return out;
    }

    /**
     * Memory matches addresses by exact bytes. Without cpu.spaces every address must be as wide as each
     * register a FetchNext, Load or Store takes its address from. With spaces, each such register and each
     * address must have one of the declared widths (one address space per width, e.g. memory and I/O ports).
     */
    private static void checkAddressWidths(Memory memory, ControlUnit cu, Registers regs, Map<Integer, String> spaces) {
        for (List<MicroOp> ops : cu.getMicrocode().values()) {
            for (MicroOp op : ops) {
                String addr;
                if (op instanceof FetchNext fetch) addr = fetch.pcRegister();
                else if (op instanceof Load load) addr = load.addrRegister();
                else if (op instanceof Store store) addr = store.addrRegister();
                else continue;
                int width = regs.getDeclaredSize(addr);
                if (spaces != null) {
                    if (!spaces.containsKey(width)) {
                        throw new RuntimeException("address register " + addr + " is " + width
                                + " byte(s), but cpu.spaces declares widths " + spaces.keySet());
                    }
                    continue;
                }
                for (Buffer address : memory.getMemoryMap().keySet()) {
                    if (address.getSize() != width) {
                        throw new RuntimeException("memory address " + address.toHexString() + " is "
                                + address.getSize() + " byte(s), but address register " + addr + " is "
                                + width + " byte(s); write 'at' with " + width + " byte(s)");
                    }
                }
            }
        }
        if (spaces != null) {
            for (Buffer address : memory.getMemoryMap().keySet()) {
                if (!spaces.containsKey(address.getSize())) {
                    throw new RuntimeException("memory address " + address.toHexString() + " is "
                            + address.getSize() + " byte(s), but cpu.spaces declares widths " + spaces.keySet());
                }
            }
        }
    }
}
