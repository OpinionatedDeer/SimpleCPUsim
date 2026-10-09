package sim;

import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;

public class MicroCodeLoader {

    public static void load(String filePath, ControlUnit cu) {
        load(filePath, cu, null);
    }

    /** If flags is non-null, every Flag micro-op must name a defined flag. */
    public static void load(String filePath, ControlUnit cu, Flags flags) {
        if (filePath == null || cu == null) {
            throw new IllegalArgumentException("File path and ControlUnit cannot be null");
        }

        try (InputStream input = Files.newInputStream(Paths.get(filePath))) {
            Yaml yaml = new Yaml();
            @SuppressWarnings("unchecked")
            Map<String, Object> data = yaml.load(input);

            if (data == null || !data.containsKey("microcode")) {
                throw new RuntimeException("Missing 'microcode' section in YAML");
            }

            Object mcObj = data.get("microcode");
            if (!(mcObj instanceof Map)) {
                throw new RuntimeException("'microcode' must be a map");
            }
            @SuppressWarnings("unchecked")
            Map<Object, Object> microcode = (Map<Object, Object>) mcObj;

            for (Map.Entry<Object, Object> entry : microcode.entrySet()) {

                String ctx = "instruction " + entry.getKey();
                Buffer instruction = parseInstruction(entry.getKey(), ctx);

                Object opsObj = entry.getValue();
                if (!(opsObj instanceof List)) {
                    throw new RuntimeException(ctx + ": micro-ops must be a list");
                }

                List<?> rawOps = (List<?>) opsObj;
                if (rawOps.isEmpty()) {
                    throw new RuntimeException(ctx + ": empty micro-op list");
                }

                List<MicroOp> microOps = new ArrayList<>();

                for (int i = 0; i < rawOps.size(); i++) {
                    Object obj = rawOps.get(i);
                    String opCtx = ctx + ", micro-op #" + (i + 1);

                    if (!(obj instanceof Map)) {
                        throw new RuntimeException(opCtx + ": invalid micro-op entry format");
                    }
                    Map<?, ?> opMap = (Map<?, ?>) obj;

                    microOps.add(parseOp(opMap, flags, opCtx));
                }

                cu.register(instruction, microOps);
            }

        } catch (Exception e) {
            throw new RuntimeException("Microcode load failed: " + e.getMessage(), e);
        }
    }

    private static MicroOp parseOp(Map<?, ?> opMap, Flags flags, String ctx) {
        String type = YamlUtil.requireString(opMap, "type", ctx);
        ctx = ctx + " (" + type + ")";

        switch (type) {
            case "FetchNext":
                return new FetchNext(
                        YamlUtil.requireString(opMap, "pc", ctx),
                        YamlUtil.requireString(opMap, "ir", ctx));

            case "IncReg":
                return new IncReg(YamlUtil.requireString(opMap, "reg", ctx));

            case "DecReg":
                return new DecReg(YamlUtil.requireString(opMap, "reg", ctx));

            case "ClearIR":
                return new ClearIR(YamlUtil.requireString(opMap, "ir", ctx));

            case "AndReg":
                return new AndReg(
                        YamlUtil.requireString(opMap, "r1", ctx),
                        YamlUtil.requireString(opMap, "r2", ctx));

            case "OrReg":
                return new OrReg(
                        YamlUtil.requireString(opMap, "r1", ctx),
                        YamlUtil.requireString(opMap, "r2", ctx));

            case "XorReg":
                return new XorReg(
                        YamlUtil.requireString(opMap, "r1", ctx),
                        YamlUtil.requireString(opMap, "r2", ctx));

            case "Flag":
                String flagName = YamlUtil.requireString(opMap, "name", ctx);
                if (flags != null && !flags.has(flagName)) {
                    throw new RuntimeException(ctx + ": flag not defined: " + flagName);
                }
                return new FlagOp(flagName);

            case "End":
                return new End();

            default:
                throw new RuntimeException(ctx + ": unknown micro-op type");
        }
    }

    private static Buffer parseInstruction(Object key, String ctx) {

        if (key == null) {
            throw new RuntimeException("Instruction key cannot be null");
        }

        if (key instanceof List) {
            List<?> list = (List<?>) key;

            byte[] data = new byte[list.size()];

            for (int i = 0; i < list.size(); i++) {
                data[i] = YamlUtil.parseByte(list.get(i), ctx);
            }

            return new Buffer(data);
        }

        return new Buffer(new byte[]{YamlUtil.parseByte(key, ctx)});
    }
}
