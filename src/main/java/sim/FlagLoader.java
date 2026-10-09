package sim;

import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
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

        try (InputStream input = Files.newInputStream(Paths.get(filePath))) {
            Yaml yaml = new Yaml();
            Map<String, Object> data = yaml.load(input);

            if (data == null || !data.containsKey("flags")) {
                throw new RuntimeException("Missing 'flags' section in YAML");
            }

            Object flagsObj = data.get("flags");
            if (!(flagsObj instanceof List)) {
                throw new RuntimeException("'flags' must be a list");
            }

            for (Object obj : (List<?>) flagsObj) {

                if (!(obj instanceof Map)) {
                    throw new RuntimeException("Invalid flag entry format");
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> flag = (Map<String, Object>) obj;

                Object nameObj = flag.get("name");
                if (!(nameObj instanceof String) || ((String) nameObj).isEmpty()) {
                    throw new RuntimeException("Flag missing valid name");
                }
                String name = (String) nameObj;

                Object exprObj = flag.get("expr");
                if (exprObj == null) {
                    throw new RuntimeException("Flag expression missing for: " + name);
                }

                Object targetObj = flag.get("target");
                if (!(targetObj instanceof Map)) {
                    throw new RuntimeException("Flag target must be a map {reg, bit} for: " + name);
                }
                Map<?, ?> target = (Map<?, ?>) targetObj;

                Object regObj = target.get("reg");
                Object bitObj = target.get("bit");
                if (!(regObj instanceof String)) {
                    throw new RuntimeException("Flag target reg missing for: " + name);
                }
                if (!(bitObj instanceof Integer)) {
                    throw new RuntimeException("Flag target bit must be an integer for: " + name);
                }

                FlagDefinition def;
                try {
                    def = new FlagDefinition(name, exprObj.toString(), (String) regObj, (Integer) bitObj);
                } catch (RuntimeException e) {
                    throw new RuntimeException("Flag " + name + ": " + e.getMessage(), e);
                }
                def.validate(registers);
                flags.define(def);

                System.out.println("Added flag: " + name + " -> " + regObj + "." + bitObj);
            }

        } catch (Exception e) {
            throw new RuntimeException("Flag loading failed: " + e.getMessage(), e);
        }
    }
}
