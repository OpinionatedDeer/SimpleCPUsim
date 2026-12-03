package sim;

import org.teavm.jso.JSExport;

public class WebMain {
    public static void main(String[] args) {
    }

    @JSExport
    public static String spike(String yaml) {
        try {
            Registers r = RegisterLoader.loadText(yaml);
            Flags f = FlagLoader.loadText(yaml, r);
            ControlUnit cu = MicroCodeLoader.loadText(yaml, f, r);
            CPU cpu = new CPU(new Memory(), r, cu, f, Endianness.BIG);
            cpu.step();
            cpu.step();
            return "A=" + cpu.reg.read("A").toHexString() + " " + cpu.reg.read("A").toBinString();
        } catch (RuntimeException e) {
            return "error: " + e.getMessage();
        }
    }
}
