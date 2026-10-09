package sim;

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

        finish("MEMORY");
    }
}
