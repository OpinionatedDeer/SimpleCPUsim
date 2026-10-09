package sim;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import static sim.Check.*;

public class BufferTest {

    private static final Endianness LE = Endianness.LITTLE, BE = Endianness.BIG;

    /** Unsigned value of b, reading bytes from most to least significant per endianness. */
    private static BigInteger value(Buffer b, Endianness e) {
        byte[] d = b.getData();
        byte[] be = new byte[d.length + 1];         // leading 0 keeps the BigInteger non-negative
        for (int i = 0; i < d.length; i++) be[i + 1] = d[e == BE ? i : d.length - 1 - i];
        return new BigInteger(be);
    }

    private static String printed(Buffer b) {
        PrintStream old = System.out;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out));
        try { b.print(); } finally { System.setOut(old); }
        return out.toString().trim();
    }

    private static Buffer bitSet(int size, int bit, Endianness e) {
        Buffer b = new Buffer(size);
        b.setBit(bit, true, e);
        return b;
    }

    private static boolean contains(String msg, String part) {
        return msg != null && msg.contains(part);
    }

    /** Bit Integer.MAX_VALUE of a 256 MiB buffer (2^31 bits); null if the JVM can't allocate it. */
    private static Boolean hugeBufferLastBit() {
        Buffer h;
        try {
            h = new Buffer(1 << 28);
        } catch (OutOfMemoryError oom) {
            System.out.println("     (skipped 256 MiB buffer check: " + oom + ")");
            return null;
        }
        try {
            int last = h.getSize() - 1;
            boolean ok = !h.getBit(0, LE) && !h.getBit(0, BE);
            h.setBit(Integer.MAX_VALUE, true, LE);
            ok &= h.getByte(last) == (byte) 0x80 && h.getByte(0) == 0 && h.getBit(Integer.MAX_VALUE, LE);
            h.setBit(Integer.MAX_VALUE, true, BE);
            return ok && h.getByte(0) == (byte) 0x80 && h.getBit(Integer.MAX_VALUE, BE);
        } catch (IndexOutOfBoundsException e) {
            System.out.println("     (thrown: " + e + ")");
            return false;
        }
    }

    public static void main(String[] args) {
        System.out.println("=== BufferTest ===");

        // --- setByte / append / print ---
        Buffer b = new Buffer(2);
        check("new Buffer(2) is two zero bytes", b.equals(buf(0x00, 0x00)) && b.isZero());
        b.setByte((byte) 0x12, 0);
        b.setByte((byte) 0x34, 1);
        check("setByte writes by index", b.equals(buf(0x12, 0x34)) && b.getByte(1) == 0x34);
        b.append((byte) 0x56);
        check("append grows by one byte at the end", b.getSize() == 3 && b.equals(buf(0x12, 0x34, 0x56)));
        check("print shows hex bytes in storage order", printed(b).equals("12 34 56"));

        Buffer grow = new Buffer(0);
        grow.append((byte) 0xFE);
        check("append on empty buffer", grow.equals(buf(0xFE)));
        grow.clear();
        check("clear empties the buffer", grow.getSize() == 0);
        grow.append((byte) 0x01);
        check("append after clear", grow.equals(buf(0x01)));

        Buffer z = buf(0x00, 0x80);
        check("isZero false if any byte set", !z.isZero() && !buf(0x01, 0x00).isZero());
        z.setZero();
        check("setZero zeroes and keeps size", z.equals(buf(0x00, 0x00)));
        check("empty buffer isZero", new Buffer(0).isZero());

        // --- Byte bounds ---
        Buffer bb = buf(0x0A, 0x0B);
        check("getByte(-1) / getByte(size) throw IndexOutOfBounds",
                thrown(() -> bb.getByte(-1)) instanceof IndexOutOfBoundsException
                        && thrown(() -> bb.getByte(2)) instanceof IndexOutOfBoundsException);
        check("setByte out of range throws",
                thrown(() -> bb.setByte((byte) 1, -1)) instanceof IndexOutOfBoundsException
                        && thrown(() -> bb.setByte((byte) 1, 2)) instanceof IndexOutOfBoundsException);
        check("failed setByte leaves buffer unchanged", bb.equals(buf(0x0A, 0x0B)));
        check("negative size rejected", thrown(() -> new Buffer(-1)) instanceof IllegalArgumentException);
        check("null byte[] / null Buffer rejected",
                thrown(() -> new Buffer((byte[]) null)) instanceof IllegalArgumentException
                        && thrown(() -> new Buffer((Buffer) null)) instanceof IllegalArgumentException);

        // --- Bit bounds, both endiannesses, no side effects ---
        Buffer two = buf(0x80, 0x01);
        for (Endianness e : Endianness.values()) {
            check(e + " getBit(-1) / getBit(16) on 2 bytes throw IndexOutOfBounds",
                    thrown(() -> two.getBit(-1, e)) instanceof IndexOutOfBoundsException
                            && thrown(() -> two.getBit(16, e)) instanceof IndexOutOfBoundsException);
            check(e + " setBit(-1) / setBit(16) on 2 bytes throw IndexOutOfBounds",
                    thrown(() -> two.setBit(-1, true, e)) instanceof IndexOutOfBoundsException
                            && thrown(() -> two.setBit(16, false, e)) instanceof IndexOutOfBoundsException);
            check(e + " bit bounds error names the bit index",
                    contains(errorOf(() -> two.getBit(16, e)), "16") && contains(errorOf(() -> two.setBit(16, true, e)), "16"));
            check(e + " empty buffer has no bit 0",
                    thrown(() -> new Buffer(0).getBit(0, e)) instanceof IndexOutOfBoundsException
                            && thrown(() -> new Buffer(0).setBit(0, true, e)) instanceof IndexOutOfBoundsException);
        }
        for (Endianness e : Endianness.values()) {
            check(e + " getBit/setBit at Integer.MAX_VALUE / MIN_VALUE throw IndexOutOfBounds",
                    thrown(() -> two.getBit(Integer.MAX_VALUE, e)) instanceof IndexOutOfBoundsException
                            && thrown(() -> two.setBit(Integer.MAX_VALUE, true, e)) instanceof IndexOutOfBoundsException
                            && thrown(() -> two.getBit(Integer.MIN_VALUE, e)) instanceof IndexOutOfBoundsException);
        }
        check("failed bit access leaves buffer unchanged", two.equals(buf(0x80, 0x01)));
        check("null endianness rejected",
                thrown(() -> two.getBit(0, null)) instanceof IllegalArgumentException
                        && thrown(() -> two.setBit(0, true, null)) instanceof IllegalArgumentException);
        check("failed null-endianness setBit leaves buffer unchanged", two.equals(buf(0x80, 0x01)));

        // --- 256 MiB buffer: 2^31 bits don't overflow the int bounds check ---
        Boolean huge = hugeBufferLastBit();
        if (huge != null) {
            check("256 MiB buffer: bit Integer.MAX_VALUE is the MSB of the last (LE) / first (BE) byte", huge);
        }

        // --- Bit numbering: bit 0 is the LSB, its byte follows endianness ---
        check("BE bit 0 is in the last byte", bitSet(3, 0, BE).equals(buf(0x00, 0x00, 0x01)));
        check("LE bit 0 is in the first byte", bitSet(3, 0, LE).equals(buf(0x01, 0x00, 0x00)));
        check("bit 7 is 0x80 of the LSB byte",
                bitSet(2, 7, BE).equals(buf(0x00, 0x80)) && bitSet(2, 7, LE).equals(buf(0x80, 0x00)));
        check("BE/LE bit 9 of 3 bytes is the middle byte",
                bitSet(3, 9, BE).equals(buf(0x00, 0x02, 0x00)) && bitSet(3, 9, LE).equals(buf(0x00, 0x02, 0x00)));
        check("BE bit 17 is in the first byte", bitSet(3, 17, BE).equals(buf(0x02, 0x00, 0x00)));
        check("LE bit 17 is in the last byte", bitSet(3, 17, LE).equals(buf(0x00, 0x00, 0x02)));
        check("BE bit 23 is the MSB of the first byte", bitSet(3, 23, BE).equals(buf(0x80, 0x00, 0x00)));
        check("LE bit 23 is the MSB of the last byte", bitSet(3, 23, LE).equals(buf(0x00, 0x00, 0x80)));

        // --- getBit / setBit agree with a BigInteger reference (1..3 bytes, both endiannesses) ---
        Random rnd = new Random(1);
        for (Endianness e : Endianness.values()) {
            for (int n = 1; n <= 3; n++) {
                boolean getOk = true, setOk = true;
                for (int iter = 0; iter < 200; iter++) {
                    byte[] raw = new byte[n];
                    rnd.nextBytes(raw);
                    Buffer r = new Buffer(raw);
                    BigInteger v = value(r, e);
                    for (int i = 0; i < 8 * n; i++) {
                        if (r.getBit(i, e) != v.testBit(i)) getOk = false;
                    }
                    int bit = rnd.nextInt(8 * n);
                    boolean val = rnd.nextBoolean();
                    Buffer s = new Buffer(r);
                    s.setBit(bit, val, e);
                    BigInteger expect = val ? v.setBit(bit) : v.clearBit(bit);
                    if (!value(s, e).equals(expect) || !r.equals(new Buffer(raw))) setOk = false;
                }
                check(e + " " + n + "-byte getBit matches BigInteger.testBit", getOk);
                check(e + " " + n + "-byte setBit changes only that bit (BigInteger set/clearBit)", setOk);
            }
        }

        // --- Copies: constructors, getData, setData and slice never alias ---
        byte[] src = {5, 6};
        Buffer c = new Buffer(src);
        src[0] = 0;
        check("Buffer(byte[]) copies the array", c.equals(buf(5, 6)));
        c.getData()[1] = 0;
        check("getData returns a copy", c.equals(buf(5, 6)));
        Buffer cc = new Buffer(c);
        cc.setByte((byte) 0x77, 0);
        check("copy constructor is independent", c.equals(buf(5, 6)) && cc.equals(buf(0x77, 6)));
        Buffer s = buf(1, 2);
        byte[] sd = {9, 9};
        s.setData(sd);
        sd[0] = 0;
        check("setData copies the array", s.equals(buf(9, 9)));
        check("setData with a different length throws", throwsOn(() -> s.setData(new byte[]{1})));
        check("setData(null) rejected", thrown(() -> s.setData(null)) instanceof IllegalArgumentException);
        check("failed setData leaves buffer unchanged", s.equals(buf(9, 9)));
        Buffer bitCopy = new Buffer(s);
        s.setBit(0, false, LE);
        check("setBit does not affect an earlier copy", bitCopy.equals(buf(9, 9)) && s.equals(buf(8, 9)));

        // --- slice ---
        Buffer sl = buf(1, 2, 3);
        check("slice(0) is an equal copy", sl.slice(0).equals(sl) && sl.slice(0) != sl);
        check("slice(1) drops the first byte", sl.slice(1).equals(buf(2, 3)));
        check("slice(size) is empty", sl.slice(3).getSize() == 0);
        check("slice past the end is empty", sl.slice(100).getSize() == 0);
        check("slice(-1) rejected", thrown(() -> sl.slice(-1)) instanceof IllegalArgumentException);
        sl.slice(1).setByte((byte) 0x55, 0);
        check("slice is independent of the original", sl.equals(buf(1, 2, 3)));

        // --- Hex / binary strings ---
        Buffer neg = buf(0x80, 0xFF, 0x00, 0x7F);
        check("toHexString of bytes >= 0x80 is unsigned, storage order", neg.toHexString().equals("80FF007FH"));
        check("toBinString pads each byte to 8 bits",
                neg.toBinString().equals("10000000111111110000000001111111B"));
        check("toHexString pads single digits", buf(0x0A, 0x01).toHexString().equals("0A01H"));
        check("empty buffer strings are just the suffix",
                new Buffer(0).toHexString().equals("H") && new Buffer(0).toBinString().equals("B"));

        // --- equals / hashCode by content ---
        check("equal content is equal with equal hash",
                buf(1, 2).equals(buf(1, 2)) && buf(1, 2).hashCode() == buf(1, 2).hashCode());
        check("empty buffers are equal", new Buffer(0).equals(new Buffer(0))
                && new Buffer(0).hashCode() == new Buffer(0).hashCode());
        check("[00] != [00 00] (width matters)", !buf(0).equals(buf(0, 0)) && !buf(0, 0).equals(buf(0)));
        check("[01 02] != [02 01] (order matters)", !buf(1, 2).equals(buf(2, 1)));
        check("not equal to null or a byte[]", !buf(0).equals(null) && !buf(0).equals((Object) new byte[]{0}));
        Map<Buffer, String> map = new HashMap<>();
        map.put(buf(0x80, 0x50), "x");
        check("works as a map key by content", "x".equals(map.get(buf(0x80, 0x50))) && map.get(buf(0x80)) == null);

        finish("BUFFER");
    }
}
