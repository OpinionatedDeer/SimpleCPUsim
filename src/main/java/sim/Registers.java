package sim;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public class Registers {
    /** Largest register in bytes; every non-Flag micro-op copies all registers for prev. */
    public static final int MAX_SIZE = 1 << 20;

    private Map<String, Buffer> regs;   // in declaration order
    // Size given at addReg; a register like IR may grow past it via appendToReg
    private Map<String, Integer> declaredSizes;
    // Display-only: registers the programmer can't see (hidden), and names of single bits
    private Set<String> hidden = new HashSet<>();
    private Map<String, Map<Integer, String>> bitNames = new HashMap<>();

    public Registers() {
        this.regs = new LinkedHashMap<>();
        this.declaredSizes = new HashMap<>();
    }

    public void addReg(String name, int size) {
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("Register name cannot be null or empty");
        }
        if (size < 0) {
            throw new IllegalArgumentException("Register size cannot be negative: " + size);
        }
        if (size > MAX_SIZE) {
            throw new IllegalArgumentException("Register size " + size + " exceeds the maximum of "
                    + MAX_SIZE + " bytes");
        }
        if (regs.containsKey(name)) {
            throw new RuntimeException("Register already exists: " + name);
        }

        regs.put(name, new Buffer(size));
        declaredSizes.put(name, size);
    }

    public Buffer read(String name) {
        Buffer b = regs.get(name);
        if (b == null) {
            throw new RuntimeException("Register not found: " + name);
        }
        return new Buffer(b);
    }

    public void write(String name, Buffer value) {
        if (value == null) {
            throw new IllegalArgumentException("Cannot write null buffer to register");
        }

        Buffer target = regs.get(name);
        if (target == null) {
            throw new RuntimeException("Register not found: " + name);
        }

        if (target.getSize() != value.getSize()) {
            throw new RuntimeException("Register size mismatch for " + name);
        }

        regs.put(name, new Buffer(value));
    }

    public void transfer(String from, String to, int fromIdx, int toIdx, int length) {
        Buffer src = regs.get(from);
        Buffer dst = regs.get(to);

        if (src == null) {
            throw new RuntimeException("Register not found: " + from);
        }
        if (dst == null) {
            throw new RuntimeException("Register not found: " + to);
        }

        // Subtract rather than add: fromIdx + length can overflow int
        if (fromIdx < 0 || toIdx < 0 || length < 0 ||
            length > src.getSize() - fromIdx ||
            length > dst.getSize() - toIdx) {
            throw new RuntimeException("Out of bounds transfer: " + length + " bytes from " + from + "[" + fromIdx
                    + "] (" + src.getSize() + " bytes) to " + to + "[" + toIdx + "] (" + dst.getSize() + " bytes)");
        }

        // getData() is a copy, so a transfer within one register behaves like memmove
        byte[] bytes = src.getData();
        for (int i = 0; i < length; i++) {
            dst.setByte(bytes[fromIdx + i], toIdx + i);
        }
    }

    public void printRegisters() {
        for (Map.Entry<String, Buffer> entry : regs.entrySet()) {
            System.out.print("Register: " + entry.getKey() + " -> ");
            entry.getValue().print();
        }
    }

    public void appendToReg(String name, byte value) {
        Buffer b = regs.get(name);
        if (b == null) {
            throw new RuntimeException("Register not found: " + name);
        }
        if (b.getSize() >= MAX_SIZE) {
            throw new RuntimeException("Register " + name + " cannot grow past " + MAX_SIZE + " bytes");
        }

        Buffer copy = new Buffer(b);
        copy.append(value);
        regs.put(name, copy);
    }

    /** Replace the whole value of a register declared with size 0 (it may hold any length). */
    public void replace(String name, Buffer value) {
        if (value == null) {
            throw new IllegalArgumentException("Cannot write null buffer to register");
        }
        Integer declared = declaredSizes.get(name);
        if (declared == null) {
            throw new RuntimeException("Register not found: " + name);
        }
        if (declared != 0) {
            throw new RuntimeException("Only a register declared with size 0 can change size: " + name
                    + " is " + declared + " byte(s)");
        }
        if (value.getSize() > MAX_SIZE) {
            throw new RuntimeException("Register " + name + " cannot grow past " + MAX_SIZE + " bytes");
        }
        regs.put(name, new Buffer(value));
    }

    public Registers copy() {
        Registers clone = new Registers();
        for (Map.Entry<String, Buffer> entry : this.regs.entrySet()) {
            clone.regs.put(entry.getKey(), new Buffer(entry.getValue()));
        }
        clone.declaredSizes.putAll(this.declaredSizes);
        clone.hidden = this.hidden;       // never changed after loading, so shared
        clone.bitNames = this.bitNames;
        return clone;
    }

    /** Reset to the declared size, all zero (an IR declared with size 0 becomes empty). */
    public void clearReg(String name) {
        Buffer b = regs.get(name);
        if (b == null) {
            throw new RuntimeException("Register not found: " + name);
        }

        regs.put(name, new Buffer(declaredSizes.get(name)));
    }

    /** Size given at addReg; the current size may be larger after appendToReg. */
    public int getDeclaredSize(String name) {
        Integer size = declaredSizes.get(name);
        if (size == null) {
            throw new RuntimeException("Register not found: " + name);
        }
        return size;
    }

    /** Mark a register as internal: shown by the UI, but not part of the programmer's model. */
    public void setHidden(String name, boolean value) {
        if (!regs.containsKey(name)) throw new RuntimeException("Register not found: " + name);
        Set<String> copy = new HashSet<>(hidden);
        if (value) copy.add(name); else copy.remove(name);
        hidden = copy;
    }

    public boolean isHidden(String name) {
        return hidden.contains(name);
    }

    /** Display names for single bits of a register (e.g. flag letters); read-only, sorted by bit. */
    public void setBitNames(String name, Map<Integer, String> names) {
        if (!regs.containsKey(name)) throw new RuntimeException("Register not found: " + name);
        Map<String, Map<Integer, String>> copy = new HashMap<>(bitNames);
        copy.put(name, Collections.unmodifiableMap(new java.util.TreeMap<>(names)));
        bitNames = copy;
    }

    public Map<Integer, String> getBitNames(String name) {
        return bitNames.getOrDefault(name, Map.of());
    }

    public boolean has(String name) {
        return regs.containsKey(name);
    }

    /** Register names in declaration order: a read-only snapshot. */
    public Set<String> getRegisterNames() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(regs.keySet()));
    }
}
