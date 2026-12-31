package sim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static sim.Check.*;

/** Every machine in config/tutorial/ (shown in the web UI) loads and ends in its documented state. */
public class ExampleTest {

    private static final Path DIR = Path.of("config", "tutorial");

    private static CPU run(String file) {
        CPU cpu = MachineLoader.load(DIR.resolve(file).toString());
        for (int i = 0; i < 10_000 && !cpu.isHalted(); i++) cpu.step();
        return cpu;
    }

    private static void expect(String file, String what, Predicate<CPU> ok) {
        CPU cpu = orNull(() -> run(file));
        check(file + ": " + what, cpu != null && cpu.isHalted() && ok.test(cpu));
    }

    private static boolean reg(CPU cpu, String name, int... bytes) {
        return cpu.reg.read(name).equals(buf(bytes));
    }

    public static void main(String[] args) throws IOException {
        System.out.println("=== ExampleTest ===");

        // --- index.json lists exactly the example files, in order ---
        List<String> listed = new ArrayList<>();
        Matcher m = Pattern.compile("\"([^\"]+)\"").matcher(Files.readString(DIR.resolve("index.json")));
        while (m.find()) listed.add(m.group(1));
        List<String> files;
        try (Stream<Path> s = Files.list(DIR)) {
            files = s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".yaml")).sorted().toList();
        }
        check("index.json lists every example file once, sorted (" + listed + ")", listed.equals(files));

        for (String f : files) {
            String text = Files.readString(DIR.resolve(f));
            check(f + ": has a name and a description",
                    text.lines().anyMatch(l -> l.startsWith("name: ")) && text.lines().anyMatch(l -> l.startsWith("description: ")));
        }

        // --- Final states (keep in sync with the comments in each file) ---
        expect("01-counter.yaml", "A=FF, F=01 (C set, Z clear), PC=06",
                c -> reg(c, "A", 0xFF) && reg(c, "F", 0x01) && reg(c, "PC", 0x06));
        expect("02-multibyte-opcodes.yaml", "A=11, B=10 (3-2=1, then 01^11), PC=08",
                c -> reg(c, "A", 0x11) && reg(c, "B", 0x10) && reg(c, "PC", 0x08));
        expect("03-little-endian.yaml", "A stored 00 01 (0x0100), PC stored 05 00, F=00",
                c -> reg(c, "A", 0x00, 0x01) && reg(c, "PC", 0x05, 0x00) && reg(c, "F", 0x00));
        expect("04-bitwise-flags.yaml", "A=00, B=10, F=44 (Z and P set)",
                c -> reg(c, "A", 0x00) && reg(c, "B", 0x10) && reg(c, "F", 0x44) && reg(c, "PC", 0x06));
        expect("05-wide-cells.yaml", "A=01 (3 INC, then -2), PC=06",
                c -> reg(c, "A", 0x01) && reg(c, "PC", 0x06));

        // The fault example halts by faulting, not with End
        CPU cpu = MachineLoader.load(DIR.resolve("06-decode-fault.yaml").toString());
        Throwable t = null;
        for (int i = 0; i < 100 && !cpu.isHalted(); i++) {
            try {
                cpu.step();
            } catch (CpuFault f) {
                t = f;
            }
        }
        check("06-decode-fault.yaml: DECODE fault on 42H after two INCs (A=02, PC=03)",
                t instanceof CpuFault f && f.getKind() == CpuFault.Kind.DECODE && f.getMessage().contains("42H")
                        && reg(cpu, "A", 0x02) && reg(cpu, "PC", 0x03));

        finish("EXAMPLE");
    }
}
