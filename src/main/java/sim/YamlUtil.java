package sim;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.AbstractConstruct;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.representer.Representer;
import org.yaml.snakeyaml.resolver.Resolver;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Shared YAML loading, value parsing and validation for the loaders. */
final class YamlUtil {

    // The only plain scalars that load as integers: decimal (leading zeros allowed, so 010 is ten)
    // or 0x hex. YAML 1.1 octal, 0b binary, 1_000 and 1:30 load as strings instead.
    private static final Pattern DEC_OR_HEX_INT = Pattern.compile("^(?:[-+]?[0-9]+|0x[0-9a-fA-F]+)$");
    // A byte written as text: ASCII decimal or 0x/0X hex (Integer.parseInt alone also takes "0x+1F" or non-ASCII digits)
    private static final Pattern BYTE_LITERAL = Pattern.compile("[-+]?[0-9]+|0[xX][0-9a-fA-F]+");

    private YamlUtil() {}

    /**
     * Load a YAML file whose top level is a map and return the value of its required
     * section (null if the section is present but empty). Duplicate keys are rejected.
     */
    static Object loadSection(String filePath, String section) {
        return section(parseFile(filePath), section);
    }

    /** Like loadSection, for YAML text (e.g. from the web UI's editor). */
    static Object textSection(String yamlText, String section) {
        return section(parse(yamlText), section);
    }

    /** True if the YAML text's top level is a map with the given section (even an empty one). */
    static boolean hasSection(String yamlText, String section) {
        Object data = parse(yamlText);
        return data instanceof Map<?, ?> top && top.containsKey(section);
    }

    private static Yaml newYaml() {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        return new Yaml(new DecOrHexConstructor(options), new Representer(new DumperOptions()),
                new DumperOptions(), options, new DecOrHexResolver());
    }

    /** Parse YAML text with the loaders' rules (decimal/0x ints, no duplicate keys). */
    static Object parseText(String yamlText) {
        return parse(yamlText);
    }

    private static Object parse(String yamlText) {
        if (yamlText == null) {
            throw new IllegalArgumentException("YAML text cannot be null");
        }
        // Through a Reader, so error marks read "in 'reader'" exactly as for files
        return newYaml().load(new StringReader(yamlText));
    }

    private static Object parseFile(String filePath) {
        try (InputStream input = Files.newInputStream(Paths.get(filePath))) {
            return newYaml().load(input);
        } catch (NoSuchFileException e) {
            throw new RuntimeException("file not found: " + filePath, e);
        } catch (IOException e) {
            throw new RuntimeException("cannot read file " + filePath + ": " + e, e);
        } catch (YAMLException e) {
            // SnakeYAML wraps errors while reading (e.g. the path is a directory)
            if (e.getCause() instanceof IOException io) {
                throw new RuntimeException("cannot read file " + filePath + ": " + io, e);
            }
            throw e;
        }
    }

    private static Object section(Object data, String section) {
        if (data == null) {
            throw new RuntimeException("Missing '" + section + "' section in YAML");
        }
        if (!(data instanceof Map)) {
            throw new RuntimeException("top level must be a map with a '" + section + "' section, got "
                    + (data instanceof List ? "a list" : "'" + data + "'"));
        }
        Map<?, ?> top = (Map<?, ?>) data;
        if (!top.containsKey(section)) {
            throw new RuntimeException("Missing '" + section + "' section in YAML");
        }
        return top.get(section);
    }

    /** Parse an unsigned byte (0..255) written as decimal or 0x-prefixed hex. */
    static byte parseByte(Object obj, String context) {
        if (obj == null) {
            throw new RuntimeException(context + ": invalid byte value: null");
        }

        String s = obj.toString().trim();
        if (s.isEmpty()) {
            throw new RuntimeException(context + ": invalid byte value: empty string");
        }

        if (!BYTE_LITERAL.matcher(s).matches()) {
            throw new RuntimeException(context + ": invalid byte value: " + s);
        }

        boolean hex = s.startsWith("0x") || s.startsWith("0X");
        BigInteger value = new BigInteger(hex ? s.substring(2) : s, hex ? 16 : 10);
        if (value.signum() < 0 || value.bitLength() > 8) {
            throw new RuntimeException(context + ": byte value out of range 0..255: " + s);
        }
        return (byte) value.intValue();
    }

    static String requireString(Map<?, ?> map, String key, String context) {
        Object v = map.get(key);
        if (v == null) {
            throw new RuntimeException(context + ": missing '" + key + "'");
        }
        if (!(v instanceof String)) {
            throw new RuntimeException(context + ": '" + key + "' must be a string, got '" + v + "'");
        }
        if (((String) v).isEmpty()) {
            throw new RuntimeException(context + ": '" + key + "' must not be empty");
        }
        return (String) v;
    }

    /**
     * Reject any key not in allowed (a typo such as 'inti' would otherwise be silently ignored).
     * A key within two edits of an allowed one is reported as a likely typo of it.
     */
    static void rejectUnknownKeys(Map<?, ?> map, List<String> allowed, String context) {
        for (Object k : map.keySet()) {
            if (k instanceof String s && allowed.contains(s)) continue;
            String key = String.valueOf(k);
            String close = closest(key, allowed);
            throw new RuntimeException(context + ": unknown key '" + key + "'" + (close != null
                    ? " (did you mean '" + close + "'?)"
                    : " (allowed: " + String.join(", ", allowed) + ")"));
        }
    }

    /** The allowed key closest to key, if within two edits (and not a total rewrite of a short key). */
    static String closest(String key, List<String> allowed) {
        String best = null;
        int bestDist = Integer.MAX_VALUE;
        for (String a : allowed) {
            int d = editDistance(key.toLowerCase(), a);
            if (d < bestDist) {
                best = a;
                bestDist = d;
            }
        }
        return bestDist <= 2 && bestDist < key.length() ? best : null;
    }

    private static int editDistance(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int sub = prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                cur[j] = Math.min(sub, Math.min(prev[j], cur[j - 1]) + 1);
            }
            int[] t = prev; prev = cur; cur = t;
        }
        return prev[b.length()];
    }

    static int requireInt(Map<?, ?> map, String key, String context) {
        Object v = map.get(key);
        if (v == null) {
            throw new RuntimeException(context + ": missing '" + key + "'");
        }
        if (v instanceof Long || v instanceof BigInteger) {
            throw new RuntimeException(context + ": '" + key + "' out of int range: " + v);
        }
        if (!(v instanceof Integer)) {
            throw new RuntimeException(context + ": '" + key + "' must be an integer, got '" + v + "'");
        }
        return (Integer) v;
    }

    /** SnakeYAML's implicit resolvers, except that only DEC_OR_HEX_INT resolves to an int. */
    private static final class DecOrHexResolver extends Resolver {
        // The default resolvers are all added through here, so the others keep their order and limits
        @Override
        public void addImplicitResolver(Tag tag, Pattern regexp, String first, int limit) {
            super.addImplicitResolver(tag, Tag.INT.equals(tag) ? DEC_OR_HEX_INT : regexp, first, limit);
        }
    }

    /** Builds ints as DEC_OR_HEX_INT reads them (010 is ten, not octal 8); explains unknown tags. */
    private static final class DecOrHexConstructor extends SafeConstructor {
        DecOrHexConstructor(LoaderOptions options) {
            super(options);
            yamlConstructors.put(Tag.INT, new AbstractConstruct() {
                @Override
                public Object construct(Node node) {
                    if (!(node instanceof ScalarNode scalar)) {
                        throw new YAMLException("!!int must be a plain scalar" + node.getStartMark());
                    }
                    String s = scalar.getValue();
                    // A plain scalar only gets here if it matches; an explicit !!int tag may not
                    if (!DEC_OR_HEX_INT.matcher(s).matches()) {
                        throw new YAMLException("only decimal or 0x hex integers are allowed, found '"
                                + s + "'" + node.getStartMark());
                    }
                    BigInteger n = s.startsWith("0x") ? new BigInteger(s.substring(2), 16) : new BigInteger(s);
                    // Integer, Long or BigInteger by magnitude, as SnakeYAML does
                    if (n.bitLength() < Integer.SIZE) return n.intValue();
                    if (n.bitLength() < Long.SIZE) return n.longValue();
                    return n;
                }
            });
            // Tags SnakeYAML has no constructor for. Usually an unquoted value starting with '!',
            // such as a negated flag expression, which YAML reads as a tag.
            yamlConstructors.put(null, new AbstractConstruct() {
                @Override
                public Object construct(Node node) {
                    throw new YAMLException("unknown YAML tag " + node.getTag().getValue()
                            + " (quote values that start with '!', e.g. expr: \"!A.0\")" + node.getStartMark());
                }
            });
        }
    }
}
