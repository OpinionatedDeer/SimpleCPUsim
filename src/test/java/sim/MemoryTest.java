package sim;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import static sim.Check.*;

public class MemoryTest {

    public static void main(String[] args) {
        System.out.println("=== MemoryTest ===");

        Memory mem = new Memory();

        mem.write(buf(0x01), buf(0x55));
        Buffer read = mem.read(buf(0x01));

        System.out.print("Read data: ");
        read.print();

        check("read returns written byte", read.equals(buf(0x55)));

        // Cell width is CPU-defined; multi-byte cells are allowed
        mem.write(buf(0x02), buf(0x12, 0x34));
        check("multi-byte cell round-trips", mem.read(buf(0x02)).equals(buf(0x12, 0x34)));

        // Address width matters: [01] and [01 00] are different addresses
        String msg = errorOf(() -> mem.read(buf(0x01, 0x00)));
        check("missing address error names address and width",
                msg != null && msg.contains("0100H") && msg.contains("2-byte"));

        // --- Copies: write copies key and value, read returns a copy ---
        Memory m2 = new Memory();
        Buffer addr = buf(0x01), val = buf(0x55);
        m2.write(addr, val);
        addr.setByte((byte) 0x02, 0);
        val.setByte((byte) 0x66, 0);
        check("write copies the value", m2.read(buf(0x01)).equals(buf(0x55)));
        check("write copies the address", m2.contains(buf(0x01)) && !m2.contains(buf(0x02)));
        m2.read(buf(0x01)).setByte((byte) 0x77, 0);
        check("read returns a copy", m2.read(buf(0x01)).equals(buf(0x55)));

        // --- Overwrite ---
        m2.write(buf(0x01), buf(0x99));
        check("overwrite replaces the cell", m2.read(buf(0x01)).equals(buf(0x99)));
        m2.write(buf(0x01), buf(0xAA, 0xBB));
        check("overwrite may change cell width", m2.read(buf(0x01)).equals(buf(0xAA, 0xBB)));

        // --- contains / missing reads ---
        check("contains written address (equal content, other instance)", m2.contains(buf(0x01)));
        check("contains is false for unwritten address", !m2.contains(buf(0x03)));
        check("contains matches width exactly", !m2.contains(buf(0x01, 0x00)) && !m2.contains(buf(0x00, 0x01)));
        Memory wide = new Memory();
        wide.write(buf(0x05, 0x00), buf(0x42));
        check("2-byte address round-trips", wide.read(buf(0x05, 0x00)).equals(buf(0x42)));
        check("[05] is not [05 00]", !wide.contains(buf(0x05)) && throwsOn(() -> wide.read(buf(0x05))));
        String empty = errorOf(() -> new Memory().read(buf(0xAB)));
        check("read of empty memory names address and width",
                empty != null && empty.contains("ABH") && empty.contains("1-byte"));

        // --- null arguments ---
        check("write/read/contains reject null",
                thrown(() -> m2.write(null, buf(0))) instanceof IllegalArgumentException
                        && thrown(() -> m2.write(buf(0), null)) instanceof IllegalArgumentException
                        && thrown(() -> m2.read(null)) instanceof IllegalArgumentException
                        && thrown(() -> m2.contains(null)) instanceof IllegalArgumentException);
        check("rejected null writes leave memory unchanged", !m2.contains(buf(0)));

        // --- copy() is independent both ways ---
        Memory a = new Memory();
        a.write(buf(0x00), buf(0x01));
        Memory b = a.copy();
        check("copy has the same cells", b.read(buf(0x00)).equals(buf(0x01)));
        b.write(buf(0x00), buf(0x02));
        b.write(buf(0x01), buf(0x03));
        check("writes to the copy don't reach the original",
                a.read(buf(0x00)).equals(buf(0x01)) && !a.contains(buf(0x01)));
        a.write(buf(0x00), buf(0x04));
        a.clear();
        check("changes to the original don't reach the copy",
                b.read(buf(0x00)).equals(buf(0x02)) && b.read(buf(0x01)).equals(buf(0x03)));

        // --- clear ---
        check("clear removes every cell", !a.contains(buf(0x00)) && throwsOn(() -> a.read(buf(0x00))));
        a.write(buf(0x00), buf(0x05));
        check("memory is usable after clear", a.read(buf(0x00)).equals(buf(0x05)));

        // --- Random writes match a HashMap reference (1- and 2-byte addresses) ---
        Random rnd = new Random(7);
        Memory rm = new Memory();
        Map<String, Buffer> ref = new HashMap<>();
        Buffer[] addrs = new Buffer[300];
        for (int i = 0; i < addrs.length; i++) {
            Buffer ad = rnd.nextBoolean() ? buf(rnd.nextInt(16)) : buf(rnd.nextInt(16), rnd.nextInt(2));
            Buffer v = new Buffer(1 + rnd.nextInt(3));
            for (int k = 0; k < v.getSize(); k++) v.setByte((byte) rnd.nextInt(256), k);
            rm.write(ad, v);
            ref.put(ad.toHexString(), v);
            addrs[i] = ad;
        }
        boolean same = true;
        for (Buffer ad : addrs) same &= rm.read(ad).equals(ref.get(ad.toHexString()));
        for (int i = 0; i < 16; i++) {
            Buffer three = buf(i, 0, 0);       // 3-byte addresses were never written
            same &= !rm.contains(three);
        }
        check("300 random writes/overwrites read back like a HashMap", same);
        Memory rc = rm.copy();
        boolean copySame = true;
        for (Buffer ad : addrs) copySame &= rc.read(ad).equals(rm.read(ad));
        check("copy of a populated memory reads back the same", copySame);

        // --- Zero-width cell rejected (README: one or more bytes per address) ---
        Memory zm = new Memory();
        zm.write(buf(0x01), buf(0x42));
        Throwable zt = thrown(() -> zm.write(buf(0x05), new Buffer(0)));
        check("0-byte cell rejected, error names the address",
                zt instanceof IllegalArgumentException && zt.getMessage() != null && zt.getMessage().contains("05H"));
        check("rejected 0-byte cell is not stored", !zm.contains(buf(0x05)) && throwsOn(() -> zm.read(buf(0x05))));
        String zw = errorOf(() -> zm.write(buf(0x80, 0x50), new Buffer(0)));
        check("0-byte cell at a 2-byte address rejected, naming it",
                zw != null && zw.contains("8050H") && !zm.contains(buf(0x80, 0x50)));
        check("0-byte overwrite rejected, old cell kept",
                throwsOn(() -> zm.write(buf(0x01), new Buffer(0))) && zm.read(buf(0x01)).equals(buf(0x42)));
        check("rejected 0-byte writes leave memory unchanged (one cell, copy works)",
                zm.getMemoryMap().size() == 1 && zm.copy().read(buf(0x01)).equals(buf(0x42)));

        // --- getMemoryMap() is a read-only copy: scribbling on it can't corrupt memory ---
        Memory lm = new Memory();
        lm.write(buf(0x01), buf(0x42));
        Map<Buffer, Buffer> view = lm.getMemoryMap();
        Buffer key = view.keySet().iterator().next();
        key.setByte((byte) 0x02, 0);                       // would break the HashMap if it were the stored key
        view.values().iterator().next().setByte((byte) 0x99, 0);
        boolean putRejected = throwsOn(() -> view.put(buf(0x03), new Buffer(0)));   // an empty cell write() rejects
        boolean removeRejected = throwsOn(() -> view.remove(buf(0x01)));
        check("getMemoryMap(): changing a returned address or cell, or putting/removing, leaves memory intact",
                lm.contains(buf(0x01)) && !lm.contains(buf(0x02)) && lm.read(buf(0x01)).equals(buf(0x42))
                        && putRejected && removeRejected && !lm.contains(buf(0x03)));

        finish("MEMORY");
    }
}
