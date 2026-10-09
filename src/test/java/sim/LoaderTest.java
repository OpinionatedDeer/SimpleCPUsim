package sim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static sim.Check.*;

public class LoaderTest {

    private static Path dir;

    private static String yaml(String name, String content) {
        try {
            Path p = dir.resolve(name);
            Files.writeString(p, content);
            return p.toString();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static String regError(String content) {
        String path = yaml("regs.yaml", content);
        return errorOf(() -> RegisterLoader.loadRegistersFromYaml(path, new Registers()));
    }

    private static String mcError(String content) {
        String path = yaml("mc.yaml", content);
        return errorOf(() -> MicroCodeLoader.load(path, new ControlUnit()));
    }

    public static void main(String[] args) throws IOException {
        System.out.println("=== LoaderTest ===");
        dir = Files.createTempDirectory("simloader");

        // --- Registers ---
        Registers ok = new Registers();
        RegisterLoader.loadRegistersFromYaml(yaml("ok.yaml",
                "registers:\n  - name: A\n    size: 2\n    init: [0xFF, 255]\n"), ok);
        check("init accepts 0xFF and 255", ok.read("A").equals(buf(0xFF, 0xFF)));

        String m;
        m = regError("registers:\n  - name: A\n    size: \"2\"\n");
        check("string size rejected with register name", m != null && m.contains("register A") && m.contains("'size'"));

        m = regError("registers:\n  - name: A\n    size: 1\n    init: [0x1FF]\n");
        check("init 0x1FF out of range", m != null && m.contains("out of range"));

        m = regError("registers:\n  - name: A\n    size: 1\n    init: [-1]\n");
        check("init -1 out of range", m != null && m.contains("out of range"));

        m = regError("registers:\n  - name: A\n    size: 1\n    init: [zz]\n");
        check("init non-number rejected", m != null && m.contains("invalid byte"));

        m = regError("registers:\n  - size: 1\n");
        check("missing name rejected with index", m != null && m.contains("register #1") && m.contains("'name'"));

        // --- Microcode ---
        m = mcError("microcode:\n  0x01:\n    - type: IncReg\n");
        check("missing field names instruction, op and field",
                m != null && m.contains("instruction 1") && m.contains("micro-op #1") && m.contains("'reg'"));

        m = mcError("microcode:\n  0x100:\n    - type: End\n");
        check("opcode 0x100 out of range", m != null && m.contains("out of range"));

        m = mcError("microcode:\n  0x01:\n    - type: Bogus\n");
        check("unknown type rejected", m != null && m.contains("unknown micro-op"));

        m = mcError("microcode:\n  0x01:\n    - reg: A\n");
        check("missing type rejected", m != null && m.contains("'type'"));

        check("missing file reported", throwsOn(() ->
                MicroCodeLoader.load(dir.resolve("nope.yaml").toString(), new ControlUnit())));

        finish("LOADER");
    }
}
