package sim;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Loads the 'memory' section: blocks of consecutive cells.
 * <pre>
 * memory:
 *   - at: [0x00, 0x10]            # first address (raw storage order); a scalar is a 1-byte address
 *     cells: [0x01, [0xED, 0x10]] # one entry per address; a list is one multi-byte cell
 * </pre>
 * Each next address is the previous one plus one, as FetchNext advances the PC (endian-aware,
 * wrapping), so a block is laid out exactly as the CPU will fetch it.
 */
public class MemoryLoader {

    private static final List<String> KEYS = List.of("at", "cells");

    /** Load memory from a YAML file into a new Memory; on any error nothing is returned. */
    public static Memory load(String filePath, Endianness endianness) {
        if (filePath == null || endianness == null) {
            throw new IllegalArgumentException("File path and endianness cannot be null");
        }
        return build(() -> YamlUtil.loadSection(filePath, "memory"), endianness);
    }

    /** Like load, from YAML text instead of a file. */
    public static Memory loadText(String yamlText, Endianness endianness) {
        if (yamlText == null || endianness == null) {
            throw new IllegalArgumentException("YAML text and endianness cannot be null");
        }
        return build(() -> YamlUtil.textSection(yamlText, "memory"), endianness);
    }

    private static Memory build(Supplier<Object> section, Endianness endianness) {
        Memory memory = new Memory();
        try {
            Object memObj = section.get();
            if (memObj == null) {
                return memory;   // "memory:" with nothing under it
            }
            if (!(memObj instanceof List)) {
                throw new RuntimeException("'memory' must be a list of blocks {at, cells}");
            }
            List<?> blocks = (List<?>) memObj;

            // Address -> block number that wrote it, to report overlaps
            Map<Buffer, Integer> owner = new HashMap<>();

            for (int i = 0; i < blocks.size(); i++) {
                String ctx = "memory block #" + (i + 1);
                if (!(blocks.get(i) instanceof Map<?, ?> block)) {
                    throw new RuntimeException(ctx + ": must be a map {at, cells}");
                }
                YamlUtil.rejectUnknownKeys(block, KEYS, ctx);

                if (!block.containsKey("at")) {
                    throw new RuntimeException(ctx + ": missing 'at'");
                }
                Buffer address = parseBytes(block.get("at"), ctx + " 'at'");
                if (address.getSize() == 0) {
                    throw new RuntimeException(ctx + ": 'at' must have at least one byte");
                }

                Object cellsObj = block.get("cells");
                if (cellsObj == null) {
                    throw new RuntimeException(ctx + ": missing 'cells'");
                }
                if (!(cellsObj instanceof List<?> cells)) {
                    throw new RuntimeException(ctx + ": 'cells' must be a list");
                }

                for (int c = 0; c < cells.size(); c++) {
                    String cellCtx = ctx + ", cell #" + (c + 1) + " (address " + address.toHexString() + ")";
                    Buffer data = parseBytes(cells.get(c), cellCtx);
                    if (data.getSize() == 0) {
                        throw new RuntimeException(cellCtx + ": a cell must have at least one byte");
                    }
                    Integer prev = owner.put(new Buffer(address), i + 1);
                    if (prev != null) {
                        throw new RuntimeException(cellCtx + ": address already written by memory block #" + prev);
                    }
                    memory.write(address, data);
                    MicroOp.addOne(address, 1, endianness);
                }
            }
        } catch (Exception e) {
            throw new RuntimeException("Memory load failed: " + e.getMessage(), e);
        }
        return memory;
    }

    /** A byte, or a list of bytes, as raw storage-order bytes. */
    private static Buffer parseBytes(Object obj, String ctx) {
        if (obj instanceof List<?> list) {
            byte[] data = new byte[list.size()];
            for (int i = 0; i < list.size(); i++) {
                data[i] = YamlUtil.parseByte(list.get(i), ctx);
            }
            return new Buffer(data);
        }
        return new Buffer(new byte[]{YamlUtil.parseByte(obj, ctx)});
    }
}
