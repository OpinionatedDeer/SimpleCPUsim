package sim;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

public class RegisterLoader {

    private static final List<String> KEYS = List.of("name", "size", "init");

    /** Load registers from YAML into a new Registers; on any error nothing is returned. */
    public static Registers load(String filePath) {
        if (filePath == null) {
            throw new IllegalArgumentException("File path cannot be null");
        }
        return build(() -> YamlUtil.loadSection(filePath, "registers"));
    }

    /** Like load, from YAML text instead of a file. */
    public static Registers loadText(String yamlText) {
        if (yamlText == null) {
            throw new IllegalArgumentException("YAML text cannot be null");
        }
        return build(() -> YamlUtil.textSection(yamlText, "registers"));
    }

    private static Registers build(Supplier<Object> section) {
        Registers registers = new Registers();
        try {
            Object regsObj = section.get();
            if (!(regsObj instanceof List)) {
                throw new RuntimeException("'registers' must be a list");
            }

            List<?> rawRegs = (List<?>) regsObj;

            if (rawRegs.isEmpty()) {
                throw new RuntimeException("No registers defined in YAML");
            }

            for (int i = 0; i < rawRegs.size(); i++) {
                Object obj = rawRegs.get(i);
                String ctx = "register #" + (i + 1);

                if (!(obj instanceof Map)) {
                    throw new RuntimeException(ctx + ": invalid register entry format");
                }
                Map<?, ?> reg = (Map<?, ?>) obj;

                // Keys first, so a typo such as 'nmae' is reported as one, not as a missing 'name'
                Object nameObj = reg.get("name");
                YamlUtil.rejectUnknownKeys(reg, KEYS,
                        nameObj instanceof String s && !s.isEmpty() ? "register " + s : ctx);
                String name = YamlUtil.requireString(reg, "name", ctx);
                ctx = "register " + name;
                int size = YamlUtil.requireInt(reg, "size", ctx);

                try {
                    registers.addReg(name, size);
                } catch (RuntimeException e) {
                    throw new RuntimeException(ctx + ": " + e.getMessage(), e);
                }

                if (reg.containsKey("init")) {
                    Object initObj = reg.get("init");

                    if (!(initObj instanceof List)) {
                        throw new RuntimeException(ctx + ": init must be a list");
                    }

                    Buffer initVal = parseBuffer((List<?>) initObj, ctx);

                    if (initVal.getSize() != size) {
                        throw new RuntimeException(ctx + ": init has " + initVal.getSize()
                                + " bytes, size is " + size);
                    }

                    registers.write(name, initVal);
                }
            }

        } catch (Exception e) {
            throw new RuntimeException("Register load failed: " + e.getMessage(), e);
        }
        return registers;
    }

    private static Buffer parseBuffer(List<?> list, String ctx) {
        byte[] data = new byte[list.size()];

        for (int i = 0; i < list.size(); i++) {
            data[i] = YamlUtil.parseByte(list.get(i), ctx + " init");
        }

        return new Buffer(data);
    }
}
