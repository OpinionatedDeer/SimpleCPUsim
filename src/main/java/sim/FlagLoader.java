package sim;

import java.util.List;
import java.util.Map;

public class FlagLoader {

    /**
     * Load flag definitions from YAML. Registers must already be loaded so
     * every referenced register and bit can be validated up front.
     */
    public static void load(String filePath, Flags flags, Registers registers) {
        if (filePath == null || flags == null || registers == null) {
            throw new IllegalArgumentException("File path, Flags and Registers cannot be null");
        }

        try {
            Object flagsObj = YamlUtil.loadSection(filePath, "flags");
            if (!(flagsObj instanceof List)) {
                throw new RuntimeException("'flags' must be a list");
            }

            List<?> rawFlags = (List<?>) flagsObj;

            for (int i = 0; i < rawFlags.size(); i++) {
                Object obj = rawFlags.get(i);
                String ctx = "flag #" + (i + 1);

                if (!(obj instanceof Map)) {
                    throw new RuntimeException(ctx + ": invalid flag entry format");
                }
                Map<?, ?> flag = (Map<?, ?>) obj;

                String name = YamlUtil.requireString(flag, "name", ctx);
                ctx = "flag " + name + " (#" + (i + 1) + ")";

                Object exprObj = flag.get("expr");
                if (exprObj == null) {
                    throw new RuntimeException(ctx + ": missing 'expr'");
                }

                Object targetObj = flag.get("target");
                if (!(targetObj instanceof Map)) {
                    throw new RuntimeException(ctx + ": 'target' must be a map {reg, bit}");
                }
                Map<?, ?> target = (Map<?, ?>) targetObj;

                String reg = YamlUtil.requireString(target, "reg", ctx + " target");
                int bit = YamlUtil.requireInt(target, "bit", ctx + " target");

                FlagDefinition def;
                try {
                    def = new FlagDefinition(name, exprObj.toString(), reg, bit);
                } catch (RuntimeException e) {
                    throw new RuntimeException(ctx + ": " + e.getMessage(), e);
                }
                def.validate(registers);
                try {
                    flags.define(def);
                } catch (RuntimeException e) {
                    throw new RuntimeException(ctx + ": " + e.getMessage(), e);
                }

                System.out.println("Added flag: " + name + " -> " + reg + "." + bit);
            }

        } catch (Exception e) {
            throw new RuntimeException("Flag load failed: " + e.getMessage(), e);
        }
    }
}
