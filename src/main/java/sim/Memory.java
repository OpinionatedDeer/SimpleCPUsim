package sim;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

public class Memory {
    private Map<Buffer, Buffer> memory;

    public Memory() {
        this.memory = new HashMap<>();
    }

    public void write(Buffer address, Buffer data) {
        if (address == null) {
            throw new IllegalArgumentException("Address cannot be null");
        }
        if (data == null) {
            throw new IllegalArgumentException("Data cannot be null");
        }
        if (data.getSize() == 0) {
            // A cell is one or more bytes; an empty one would make FetchNext a silent no-op
            throw new IllegalArgumentException("Memory cell at " + address.toHexString() + " cannot be empty");
        }

        memory.put(new Buffer(address), new Buffer(data));
    }

    public Buffer read(Buffer address) {
        if (address == null) {
            throw new IllegalArgumentException("Address cannot be null");
        }

        Buffer data = memory.get(address);

        if (data == null) {
            // Addresses match by exact bytes, so width matters: [05] != [05 00]
            throw new RuntimeException("Memory read error: no data at address "
                    + address.toHexString() + " (" + address.getSize() + "-byte address)");
        }

        return new Buffer(data);
    }

    public boolean contains(Buffer address) {
        if (address == null) {
            throw new IllegalArgumentException("Address cannot be null");
        }
        return memory.containsKey(address);
    }

    public Memory copy() {
        Memory clone = new Memory();
        for (Map.Entry<Buffer, Buffer> entry : this.memory.entrySet()) {
            clone.memory.put(new Buffer(entry.getKey()), new Buffer(entry.getValue()));
        }
        return clone;
    }

    public void clear() {
        memory.clear();
    }

    public void print() {
        for (Map.Entry<Buffer, Buffer> entry : memory.entrySet()) {
            System.out.print("Address: ");
            entry.getKey().print();
            System.out.print(" -> Data: ");
            entry.getValue().print();
        }
    }

    /** Every address and cell, for display: a read-only copy (unordered; sort it for display). */
    public Map<Buffer, Buffer> getMemoryMap() {
        Map<Buffer, Buffer> out = new HashMap<>();
        for (Map.Entry<Buffer, Buffer> entry : memory.entrySet()) {
            out.put(new Buffer(entry.getKey()), new Buffer(entry.getValue()));
        }
        return Collections.unmodifiableMap(out);
    }
}
