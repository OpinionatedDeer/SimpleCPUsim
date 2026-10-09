package sim;

import static sim.Check.*;

public class MicroOpTest {

    private static CPU cpuWith(Endianness e, Buffer a, Buffer b) {
        Registers regs = new Registers();
        regs.addReg("A", a.getSize());
        regs.addReg("B", b.getSize());
        regs.write("A", a);
        regs.write("B", b);
        return new CPU(new Memory(), regs, new ControlUnit(), e);
    }

    private static Buffer afterOp(MicroOp op, Endianness e, Buffer a, Buffer b) {
        CPU cpu = cpuWith(e, a, b);
        op.execute(cpu);
        return cpu.reg.read("A");
    }

    public static void main(String[] args) {
        System.out.println("=== MicroOpTest ===");

        Endianness LE = Endianness.LITTLE, BE = Endianness.BIG;
        Buffer zero2 = buf(0, 0);

        // --- IncReg / DecReg follow endianness ---
        check("LE INC 00FF -> 0100 (carry into 2nd byte)",
                afterOp(new IncReg("A"), LE, buf(0xFF, 0x00), zero2).equals(buf(0x00, 0x01)));
        check("BE INC 00FF -> 0100 (carry into 1st byte)",
                afterOp(new IncReg("A"), BE, buf(0x00, 0xFF), zero2).equals(buf(0x01, 0x00)));
        check("LE INC 0001 -> 0002 (no carry)",
                afterOp(new IncReg("A"), LE, buf(0x01, 0x00), zero2).equals(buf(0x02, 0x00)));
        check("LE INC FFFF wraps -> 0000",
                afterOp(new IncReg("A"), LE, buf(0xFF, 0xFF), zero2).equals(buf(0x00, 0x00)));
        check("LE DEC 0100 -> 00FF (borrow from 2nd byte)",
                afterOp(new DecReg("A"), LE, buf(0x00, 0x01), zero2).equals(buf(0xFF, 0x00)));
        check("BE DEC 0100 -> 00FF (borrow from 1st byte)",
                afterOp(new DecReg("A"), BE, buf(0x01, 0x00), zero2).equals(buf(0x00, 0xFF)));
        check("BE DEC 0000 wraps -> FFFF",
                afterOp(new DecReg("A"), BE, buf(0x00, 0x00), zero2).equals(buf(0xFF, 0xFF)));

        // --- FetchNext increments a multi-byte PC per endianness ---
        Registers regs = new Registers();
        regs.addReg("PC", 2);
        regs.addReg("IR", 0);
        regs.write("PC", buf(0xFF, 0x00));               // LE address 0x00FF
        Memory mem = new Memory();
        mem.write(buf(0xFF, 0x00), buf(0x42));
        CPU cpu = new CPU(mem, regs, new ControlUnit(), LE);
        new FetchNext("PC", "IR").execute(cpu);
        check("LE FetchNext reads memory at PC", cpu.reg.read("IR").equals(buf(0x42)));
        check("LE FetchNext PC 00FF -> 0100", cpu.reg.read("PC").equals(buf(0x00, 0x01)));

        // Multi-byte memory cell: whole cell is appended to IR, PC advances by one address
        Registers wr = new Registers();
        wr.addReg("PC", 1);
        wr.addReg("IR", 0);
        Memory wmem = new Memory();
        wmem.write(buf(0x00), buf(0x80, 0x50));
        CPU wcpu = new CPU(wmem, wr, new ControlUnit(), LE);
        new FetchNext("PC", "IR").execute(wcpu);
        check("FetchNext appends whole 2-byte cell", wcpu.reg.read("IR").equals(buf(0x80, 0x50)));
        check("FetchNext advances PC by one address", wcpu.reg.read("PC").equals(buf(0x01)));

        // --- Bitwise ops (byte-wise, endianness-independent) ---
        Buffer a = buf(0x0F, 0xF0), b = buf(0x3C, 0x3C);
        check("AndReg", afterOp(new AndReg("A", "B"), LE, a, b).equals(buf(0x0C, 0x30)));
        check("OrReg", afterOp(new OrReg("A", "B"), LE, a, b).equals(buf(0x3F, 0xFC)));
        check("XorReg", afterOp(new XorReg("A", "B"), LE, a, b).equals(buf(0x33, 0xCC)));
        check("AndReg leaves B unchanged", cpuAfterAnd(a, b).reg.read("B").equals(b));

        boolean threw = false;
        try {
            afterOp(new AndReg("A", "B"), LE, buf(0x01), buf(0x01, 0x02));
        } catch (RuntimeException e) {
            threw = true;
        }
        check("AndReg size mismatch throws", threw);

        // --- Bitwise ops loaded from microcode YAML ---
        ControlUnit cu = new ControlUnit();
        MicroCodeLoader.load("src/test/resources/MicroOpTest/microcode.yaml", cu);
        Registers r = new Registers();
        r.addReg("IR", 1);
        r.addReg("A", 1);
        r.addReg("B", 1);
        CPU yamlCpu = new CPU(new Memory(), r, cu, LE);
        yamlCpu.start();

        int[][] cases = {
                {0x01, 0x0F & 0x3C},   // AndReg
                {0x02, 0x0F | 0x3C},   // OrReg
                {0x03, 0x0F ^ 0x3C},   // XorReg
        };
        String[] names = {"AndReg", "OrReg", "XorReg"};
        for (int i = 0; i < cases.length; i++) {
            r.write("IR", buf(cases[i][0]));
            r.write("A", buf(0x0F));
            r.write("B", buf(0x3C));
            cu.step(yamlCpu, "IR");
            check("YAML " + names[i], r.read("A").equals(buf(cases[i][1])));
        }

        finish("MICROOP");
    }

    private static CPU cpuAfterAnd(Buffer a, Buffer b) {
        CPU cpu = cpuWith(Endianness.LITTLE, a, b);
        new AndReg("A", "B").execute(cpu);
        return cpu;
    }
}
