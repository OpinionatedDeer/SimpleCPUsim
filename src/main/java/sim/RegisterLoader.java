package sim;

import org.yaml.snakeyaml.Yaml;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

public class RegisterLoader {

    public static void loadRegistersFromYaml(String filePath, Registers registers) {
        if (filePath == null || registers == null) {
            throw new IllegalArgumentException("File path and Registers cannot be null");
        }

        try (InputStream input = Files.newInputStream(Paths.get(filePath))) {
            Yaml yaml = new Yaml();
            Map<String, Object> data = yaml.load(input);

            if (data == null || !data.containsKey("registers")) {
                throw new RuntimeException("Missing 'registers' section in YAML");
            }

            Object regsObj = data.get("registers");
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

                String name = YamlUtil.requireString(reg, "name", ctx);
                ctx = "register " + name;
                int size = YamlUtil.requireInt(reg, "size", ctx);

                registers.addReg(name, size);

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

                System.out.println("Added register: " + name + " size=" + size);
            }

        } catch (Exception e) {
            throw new RuntimeException("Register loading failed: " + e.getMessage(), e);
        }
    }

    private static Buffer parseBuffer(List<?> list, String ctx) {
        byte[] data = new byte[list.size()];

        for (int i = 0; i < list.size(); i++) {
            data[i] = YamlUtil.parseByte(list.get(i), ctx + " init");
        }

        return new Buffer(data);
    }
}
