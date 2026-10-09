package sim;

import java.util.Random;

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

        // --- read/write copy by content ---
        Registers r2 = new Registers();
        r2.addReg("A", 1);
        Buffer w = buf(0x10);
        r2.write("A", w);
        w.setByte((byte) 0x20, 0);
        check("write stores a copy", r2.read("A").equals(buf(0x10)));
        r2.read("A").setByte((byte) 0x30, 0);
        check("mutating a read copy does not change the register", r2.read("A").equals(buf(0x10)));
        check("failed size-mismatch write leaves value", throwsOn(() -> r2.write("A", buf(1, 2)))
                && r2.read("A").equals(buf(0x10)));
        check("write(null) rejected", thrown(() -> r2.write("A", null)) instanceof IllegalArgumentException);

        // --- Errors name the register ---
        check("read of unknown register names it", contains(errorOf(() -> r2.read("NOPE")), "NOPE"));
        check("write to unknown register names it", contains(errorOf(() -> r2.write("NOPE", buf(0))), "NOPE"));
        check("append to unknown register names it",
                contains(errorOf(() -> r2.appendToReg("NOPE", (byte) 0)), "NOPE"));
        check("clear of unknown register names it", contains(errorOf(() -> r2.clearReg("NOPE")), "NOPE"));
        r2.addReg("ACC", 1);
        r2.write("ACC", buf(0x42));
        check("duplicate addReg names it", contains(errorOf(() -> r2.addReg("ACC", 2)), "ACC"));
        check("duplicate addReg keeps the original", r2.read("ACC").equals(buf(0x42)));
        check("addReg rejects null / empty name / negative size",
                throwsOn(() -> r2.addReg(null, 1)) && throwsOn(() -> r2.addReg("", 1))
                        && throwsOn(() -> r2.addReg("N", -1)));
        check("rejected negative-size register is not added", throwsOn(() -> r2.read("N")));

        // --- Grown register: write checks the current size, clearReg the declared one ---
        Registers g = new Registers();
        g.addReg("IR", 0);
        g.addReg("A", 1);
        g.appendToReg("IR", (byte) 0x80);
        g.appendToReg("IR", (byte) 0x50);
        check("grown IR accepts a write of its current size", !throwsOn(() -> g.write("IR", buf(0xAA, 0xBB)))
                && g.read("IR").equals(buf(0xAA, 0xBB)));
        check("grown IR rejects a write of its declared size", throwsOn(() -> g.write("IR", new Buffer(0))));
        g.clearReg("IR");
        check("cleared IR accepts an empty write", !throwsOn(() -> g.write("IR", new Buffer(0)))
                && g.read("IR").getSize() == 0);
        g.appendToReg("A", (byte) 0x11);
        check("append grows a sized register at the end", g.read("A").equals(buf(0x00, 0x11)));
        g.clearReg("A");
        check("clearReg shrinks a grown register back to its declared size", g.read("A").equals(buf(0x00)));

        // --- copy() independence for ordinary registers ---
        Registers o = new Registers();
        o.addReg("A", 2);
        o.addReg("B", 2);
        o.write("A", buf(0x01, 0x02));
        Registers oc = o.copy();
        o.write("A", buf(0x09, 0x09));
        o.transfer("A", "B", 0, 0, 2);     // transfer mutates the stored buffer in place
        check("copy unaffected by write and transfer on the original",
                oc.read("A").equals(buf(0x01, 0x02)) && oc.read("B").equals(buf(0x00, 0x00)));
        oc.write("B", buf(0x07, 0x07));
        check("original unaffected by writes to the copy", o.read("B").equals(buf(0x09, 0x09)));
        check("copy has the same register names", oc.getRegisterNames().equals(o.getRegisterNames()));
        oc.addReg("C", 1);
        check("addReg on the copy doesn't reach the original", throwsOn(() -> o.read("C")));
        o.addReg("C", 3);
        oc.clearReg("C");
        check("copy and original keep separate declared sizes", oc.read("C").getSize() == 1 && o.read("C").getSize() == 3);

        // --- transfer between distinct registers, and bounds ---
        Registers t = transferRegs();
        t.transfer("A", "B", 0, 1, 3);
        check("transfer copies a byte range", t.read("B").equals(buf(0, 1, 2, 3)));
        check("transfer leaves the source unchanged", t.read("A").equals(buf(1, 2, 3, 4)));
        check("in-range overrun rejected", throwsOn(() -> t.transfer("A", "B", 1, 0, 4)));
        check("rejected overrun writes nothing", t.read("B").equals(buf(0, 1, 2, 3)));
        check("negative index / length rejected",
                throwsOn(() -> t.transfer("A", "B", -1, 0, 1)) && throwsOn(() -> t.transfer("A", "B", 0, -1, 1))
                        && throwsOn(() -> t.transfer("A", "B", 0, 0, -1)));
        check("destination overrun rejected", throwsOn(() -> t.transfer("A", "B", 0, 2, 3)));
        check("unknown register rejected with a descriptive error (not an NPE)",
                descriptive(thrown(() -> t.transfer("NOPE", "B", 0, 0, 1)))
                        && descriptive(thrown(() -> t.transfer("A", "NOPE", 0, 0, 1))));
        check("rejected transfers write nothing",
                t.read("A").equals(buf(1, 2, 3, 4)) && t.read("B").equals(buf(0, 1, 2, 3)));
        t.transfer("A", "B", 4, 4, 0);
        check("zero-length transfer at the end is a no-op", t.read("B").equals(buf(0, 1, 2, 3)));
        t.addReg("C", 2);
        t.transfer("A", "C", 2, 0, 2);
        check("transfer into a smaller register", t.read("C").equals(buf(3, 4)));
        check("transfer past a smaller register rejected", throwsOn(() -> t.transfer("A", "C", 0, 1, 2)));

        // --- transfer within one register ---
        Registers s = transferRegs();
        s.transfer("A", "A", 1, 0, 3);
        check("backward overlap within one register", s.read("A").equals(buf(2, 3, 4, 4)));
        s.transfer("A", "A", 0, 0, 4);
        check("self-transfer onto itself is a no-op", s.read("A").equals(buf(2, 3, 4, 4)));

        // --- Random transfers match System.arraycopy (memmove) ---
        Random rnd = new Random(3);
        boolean same = true, rejectedClean = true;
        int inRangeCount = 0, outOfRangeCount = 0;
        for (int iter = 0; iter < 500; iter++) {
            int ns = 1 + rnd.nextInt(6), nd = 1 + rnd.nextInt(6);
            boolean self = rnd.nextInt(4) == 0;
            if (self) nd = ns;
            byte[] a = new byte[ns], d = new byte[nd];
            rnd.nextBytes(a);
            rnd.nextBytes(d);
            Registers r = new Registers();
            r.addReg("S", ns);
            r.addReg("D", nd);
            r.write("S", new Buffer(a));
            r.write("D", new Buffer(d));
            String dst = self ? "S" : "D";
            byte[] expect = self ? a.clone() : d.clone();
            int from = rnd.nextInt(ns + 2) - 1, to = rnd.nextInt(nd + 2) - 1, len = rnd.nextInt(ns + 2);
            if (self && from < to) continue;   // forward self-overlap is [B8], checked below
            boolean inRange = from >= 0 && to >= 0 && from + len <= ns && to + len <= nd;
            if (inRange) {
                inRangeCount++;
                System.arraycopy(a, from, expect, to, len);
                r.transfer("S", dst, from, to, len);
                same &= r.read(dst).equals(new Buffer(expect));
                if (!self) same &= r.read("S").equals(new Buffer(a));
            } else {
                outOfRangeCount++;
                rejectedClean &= throwsQuietly(() -> r.transfer("S", dst, from, to, len))
                        && r.read("S").equals(new Buffer(a)) && r.read("D").equals(new Buffer(d));
            }
        }
        check("random in-range transfers match System.arraycopy (" + inRangeCount + " cases)", same && inRangeCount > 50);
        check("random out-of-range transfers are rejected with no write (" + outOfRangeCount + " cases)",
                rejectedClean && outOfRangeCount > 50);

        // --- Known bugs: forward self-overlap and int overflow in the bounds check ---
        Registers f = transferRegs();
        Throwable ft = thrown(() -> f.transfer("A", "A", 0, 1, 3));
        System.out.println("     (forward overlap gives " + f.read("A").toHexString() + ")");
        knownBug("[B8] forward overlap within one register is a memmove (01010203H)",
                ft == null && f.read("A").equals(buf(1, 1, 2, 3)));
        Registers v = transferRegs();
        Throwable vt = thrown(() -> v.transfer("A", "B", 1, 1, Integer.MAX_VALUE));
        System.out.println("     (B after overflowing transfer: " + v.read("B").toHexString() + ")");
        knownBug("[B8] length Integer.MAX_VALUE rejected before any write",
                vt instanceof RuntimeException && v.read("B").equals(buf(0, 0, 0, 0)));

        finish("REGISTERS");
    }

    /** A = [01 02 03 04], B = [00 00 00 00]. */
    private static Registers transferRegs() {
        Registers r = new Registers();
        r.addReg("A", 4);
        r.addReg("B", 4);
        r.write("A", buf(1, 2, 3, 4));
        return r;
    }

    private static boolean contains(String msg, String part) {
        return msg != null && msg.contains(part);
    }

    private static boolean descriptive(Throwable t) {
        return t instanceof RuntimeException && !(t instanceof NullPointerException);
    }

    private static boolean throwsQuietly(Runnable r) {
        try {
            r.run();
            return false;
        } catch (RuntimeException e) {
            return true;
        }
    }
}
