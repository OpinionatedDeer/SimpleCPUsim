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
 * registers: [...]         # required (RegisterLoader)
 * flags: [...]             # optional (FlagLoader)
 * microcode: {...}         # required (MicroCodeLoader)
 * memory: [...]            # optional (MemoryLoader)
 * </pre>
 * Errors keep each loader's prefix ("Register load failed: ..."); problems that span sections
 * read "Machine load failed: ...". Unknown top-level keys are rejected.
 */
public class MachineLoader {

    static final List<String> TOP_KEYS =
            List.of("name", "description", "cpu", "registers", "flags", "microcode", "memory");
    private static final List<String> CPU_KEYS = List.of("endianness", "ir");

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
            }
        } catch (RuntimeException e) {
            throw new RuntimeException("Machine load failed: " + e.getMessage(), e);
        }

        Registers regs = RegisterLoader.loadText(yamlText);
        Flags flags = top.containsKey("flags") ? FlagLoader.loadText(yamlText, regs) : new Flags();
        ControlUnit cu = MicroCodeLoader.loadText(yamlText, flags, regs);
        Memory memory = top.containsKey("memory") ? MemoryLoader.loadText(yamlText, endianness) : new Memory();

        try {
            if (!regs.has(ir)) {
                throw new RuntimeException("cpu: instruction register '" + ir + "' is not a declared register");
            }
            checkAddressWidths(memory, cu, regs);
        } catch (RuntimeException e) {
            throw new RuntimeException("Machine load failed: " + e.getMessage(), e);
        }

        CPU cpu = new CPU(memory, regs, cu, flags, endianness);
        cpu.setInstructionRegister(ir);
        return cpu;
    }

    /** Memory matches addresses by exact bytes, so every address must be as wide as each FetchNext pc. */
    private static void checkAddressWidths(Memory memory, ControlUnit cu, Registers regs) {
        for (List<MicroOp> ops : cu.getMicrocode().values()) {
            for (MicroOp op : ops) {
                if (!(op instanceof FetchNext fetch)) continue;
                String pc = fetch.pcRegister();
                int width = regs.getDeclaredSize(pc);
                for (Buffer address : memory.getMemoryMap().keySet()) {
                    if (address.getSize() != width) {
                        throw new RuntimeException("memory address " + address.toHexString() + " is "
                                + address.getSize() + " byte(s), but FetchNext's pc register " + pc + " is "
                                + width + " byte(s); write 'at' with " + width + " byte(s)");
                    }
                }
            }
        }
    }
}
