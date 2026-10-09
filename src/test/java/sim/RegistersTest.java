package sim;

import static sim.Check.*;

public class RegistersTest {
    public static void main(String[] args) {
        System.out.println("=== RegistersTest ===");

        Registers regs = new Registers();

        regs.addReg("A", 2);
        regs.addReg("B", 2);
        regs.addReg("IR", 0);

        regs.write("A", buf(0x01, 0x02));
        regs.write("B", buf(0x03, 0x04));

        regs.printRegisters();

        check("read returns written value", regs.read("A").equals(buf(0x01, 0x02)));
        check("read returns a copy", regs.read("A") != regs.read("A"));
        check("size mismatch on write throws", throwsOn(() -> regs.write("A", buf(0x01))));

        // clearReg resets to declared size
        regs.clearReg("A");
        check("clearReg keeps fixed size, zeroed", regs.read("A").equals(buf(0x00, 0x00)));
        regs.write("A", buf(0x05, 0x06));
        check("register still writable after clear", regs.read("A").equals(buf(0x05, 0x06)));

        regs.appendToReg("IR", (byte) 0x80);
        regs.appendToReg("IR", (byte) 0x50);
        check("IR grows by append", regs.read("IR").equals(buf(0x80, 0x50)));

        // copy() must remember IR's declared size 0, not its current size 2
        Registers clone = regs.copy();
        clone.clearReg("IR");
        check("copy keeps declared size (IR clears to empty)", clone.read("IR").getSize() == 0);
        check("copy is independent", regs.read("IR").equals(buf(0x80, 0x50)));

        regs.clearReg("IR");
        check("clearReg on IR empties it", regs.read("IR").getSize() == 0);

        finish("REGISTERS");
    }
}
