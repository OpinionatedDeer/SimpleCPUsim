package sim;

import java.util.Random;
import java.util.Set;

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
        check("negative size error gives the size", contains(errorOf(() -> r2.addReg("N", -5)), "-5"));

        // --- Register size limit: MAX_SIZE (1 MiB) ---
        check("MAX_SIZE is 1 MiB", Registers.MAX_SIZE == 1048576);
        Registers big = new Registers();
        check("addReg(MAX_SIZE) works, zeroed", !throwsOn(() -> big.addReg("BIG", Registers.MAX_SIZE))
                && big.read("BIG").getSize() == Registers.MAX_SIZE && big.read("BIG").isZero());
        check("addReg(MAX_SIZE + 1) rejected, error gives the size",
                contains(errorOf(() -> big.addReg("HUGE", Registers.MAX_SIZE + 1)), "1048577"));
        Throwable maxInt = thrown(() -> big.addReg("HUGER", Integer.MAX_VALUE));   // not an OutOfMemoryError
        check("addReg(Integer.MAX_VALUE) rejected, error gives the size",
                maxInt instanceof IllegalArgumentException && contains(maxInt.getMessage(), "2147483647"));
        check("rejected oversized registers are not added",
                big.getRegisterNames().equals(Set.of("BIG")) && throwsOn(() -> big.read("HUGE")));
        big.clearReg("BIG");
        check("clearReg keeps a MAX_SIZE register at MAX_SIZE", big.read("BIG").getSize() == Registers.MAX_SIZE);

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
        Registers n = new Registers();
        n.addReg("SRC", 4);
        n.addReg("DST", 2);
        String noFrom = errorOf(() -> n.transfer("NOPE", "DST", 0, 0, 1));
        String noTo = errorOf(() -> n.transfer("SRC", "GONE", 0, 0, 1));
        check("transfer from a missing register names the source", contains(noFrom, "NOPE") && !noFrom.contains("DST"));
        check("transfer to a missing register names the destination", contains(noTo, "GONE") && !noTo.contains("SRC"));
        String oob = errorOf(() -> n.transfer("SRC", "DST", 1, 0, 7));
        check("out-of-bounds transfer error names both registers and the length",
                contains(oob, "SRC") && contains(oob, "DST") && contains(oob, "7"));
        t.transfer("A", "B", 4, 4, 0);
        check("zero-length transfer at the end is a no-op", t.read("B").equals(buf(0, 1, 2, 3)));
        t.addReg("C", 2);
        t.transfer("A", "C", 2, 0, 2);
        check("transfer into a smaller register", t.read("C").equals(buf(3, 4)));
        check("transfer past a smaller register rejected", throwsOn(() -> t.transfer("A", "C", 0, 1, 2)));

        // --- transfer within one register behaves like memmove ---
        Registers s = transferRegs();
        s.transfer("A", "A", 1, 0, 3);
        check("backward overlap within one register", s.read("A").equals(buf(2, 3, 4, 4)));
        s.transfer("A", "A", 0, 0, 4);
        check("self-transfer onto itself is a no-op", s.read("A").equals(buf(2, 3, 4, 4)));
        Registers f = transferRegs();
        Throwable ft = thrown(() -> f.transfer("A", "A", 0, 1, 3));
        check("forward overlap within one register is a memmove (01010203H)",
                ft == null && f.read("A").equals(buf(1, 1, 2, 3)));
        f.write("A", buf(1, 2, 3, 4));
        f.transfer("A", "A", 0, 2, 2);
        check("forward shift by 2 within one register (01020102H)", f.read("A").equals(buf(1, 2, 1, 2)));

        // --- Bounds checks don't overflow int: rejected up front, naming the value, before any write ---
        Registers v = transferRegs();
        String max = String.valueOf(Integer.MAX_VALUE), min = String.valueOf(Integer.MIN_VALUE);
        check("length Integer.MAX_VALUE rejected, error gives the length",
                boundsError(() -> v.transfer("A", "B", 1, 1, Integer.MAX_VALUE), max));
        check("fromIdx + length / toIdx + length overflowing int rejected",
                boundsError(() -> v.transfer("A", "B", 2, 0, Integer.MAX_VALUE), max)
                        && boundsError(() -> v.transfer("A", "B", 0, 2, Integer.MAX_VALUE), max));
        check("fromIdx Integer.MAX_VALUE rejected (length 1 and 0)",
                boundsError(() -> v.transfer("A", "B", Integer.MAX_VALUE, 0, 1), max)
                        && boundsError(() -> v.transfer("A", "B", Integer.MAX_VALUE, 0, 0), max));
        check("toIdx Integer.MAX_VALUE rejected", boundsError(() -> v.transfer("A", "B", 0, Integer.MAX_VALUE, 1), max));
        check("Integer.MIN_VALUE indices rejected",
                boundsError(() -> v.transfer("A", "B", Integer.MIN_VALUE, 0, 1), min)
                        && boundsError(() -> v.transfer("A", "B", 0, Integer.MIN_VALUE, 1), min));
        check("self-transfer with length Integer.MAX_VALUE rejected",
                boundsError(() -> v.transfer("A", "A", 1, 0, Integer.MAX_VALUE), max));
        check("overflowing transfers write nothing",
                v.read("A").equals(buf(1, 2, 3, 4)) && v.read("B").equals(buf(0, 0, 0, 0)));

        // --- Random transfers (including overlap within one register) match System.arraycopy (memmove) ---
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

        // --- Growth via appendToReg is capped at MAX_SIZE too ---
        Registers full = new Registers();
        full.addReg("IR", Registers.MAX_SIZE);
        String grow = errorOf(() -> full.appendToReg("IR", (byte) 1));
        check("appendToReg can't grow a register past MAX_SIZE (names it, size unchanged)",
                grow != null && grow.contains("IR") && grow.contains("1048576") && full.read("IR").getSize() == Registers.MAX_SIZE);

        // --- getRegisterNames() is read-only ---
        Registers ln = new Registers();
        ln.addReg("A", 1);
        boolean removeRejected = throwsOn(() -> ln.getRegisterNames().remove("A"));
        check("getRegisterNames() can't remove a register", removeRejected && ln.read("A").getSize() == 1);
        Registers order = new Registers();
        for (String name : new String[]{"Z", "A", "M", "B"}) order.addReg(name, 1);
        check("getRegisterNames() is in declaration order, and copy() keeps it",
                String.join(",", order.getRegisterNames()).equals("Z,A,M,B")
                        && String.join(",", order.copy().getRegisterNames()).equals("Z,A,M,B"));
        Set<String> snap = order.getRegisterNames();
        order.addReg("C", 1);
        check("getRegisterNames() is a snapshot; has() sees the new register",
                !snap.contains("C") && order.has("C") && !order.has("NOPE"));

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

    /** r fails transfer's own bounds check (not an index error mid-copy) and the message contains part. */
    private static boolean boundsError(Runnable r, String part) {
        Throwable t = thrown(r);
        return t instanceof RuntimeException && !(t instanceof IndexOutOfBoundsException)
                && t.getMessage() != null && t.getMessage().contains(part);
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
