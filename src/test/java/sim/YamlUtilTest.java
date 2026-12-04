package sim;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static sim.Check.*;

public class YamlUtilTest {

    private static final String CTX = "register A init";

    /** parseByte as an unsigned int. */
    private static int pb(Object o) {
        return YamlUtil.parseByte(o, CTX) & 0xFF;
    }

    /** True if parseByte(o) fails with a message naming the context and the bad value (and part, if given). */
    private static boolean rejects(Object o, String shown, String part) {
        String m = errorOf(() -> YamlUtil.parseByte(o, CTX));
        return m != null && m.contains(CTX) && m.contains(shown) && (part == null || m.contains(part));
    }

    private static Map<String, Object> map(String key, Object value) {
        Map<String, Object> m = new HashMap<>();
        m.put(key, value);
        return m;
    }

    private static boolean hasAll(String msg, String... parts) {
        if (msg == null) return false;
        for (String p : parts) if (!msg.contains(p)) return false;
        return true;
    }

    private static Path dir;

    private static String file(String content) {
        try {
            Path p = Files.createTempFile(dir, "y", ".yaml");
            Files.writeString(p, content);
            return p.toString();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /** The value of section v in a file holding content, or null if loading throws. */
    private static Object v(String content) {
        String path = file(content);
        Object[] out = {null};
        return thrown(() -> out[0] = YamlUtil.loadSection(path, "v")) == null ? out[0] : null;
    }

    private static String loadError(String content) {
        String path = file(content);
        return errorOf(() -> YamlUtil.loadSection(path, "v"));
    }

    public static void main(String[] args) throws IOException {
        System.out.println("=== YamlUtilTest ===");

        // --- parseByte: accepted forms ---
        check("decimal 0 / 7 / 128", pb("0") == 0 && pb("7") == 7 && pb("128") == 0x80);
        check("decimal 255 is the upper bound", pb("255") == 255);
        check("0x hex, either digit case", pb("0x00") == 0 && pb("0xFF") == 255 && pb("0xff") == 255 && pb("0x1F") == 31);
        check("0X prefix accepted", pb("0X1f") == 31);
        check("surrounding whitespace ignored", pb(" 12 ") == 12 && pb("\t7\n") == 7 && pb("0x1F ") == 31);
        check("leading zeros are decimal, not octal", pb("010") == 10 && pb("09") == 9 && pb("00000000000255") == 255);
        check("Integer objects (as SnakeYAML gives them)", pb(0) == 0 && pb(200) == 200 && pb(255) == 255);
        check("Long objects", pb(7L) == 7 && pb(255L) == 255);

        // --- parseByte: errors carry context and the bad value ---
        String nul = errorOf(() -> YamlUtil.parseByte(null, CTX));
        check("null rejected with context", hasAll(nul, CTX, "null"));
        String emp = errorOf(() -> YamlUtil.parseByte("", CTX));
        check("empty string rejected with context", hasAll(emp, CTX, "empty"));
        String blank = errorOf(() -> YamlUtil.parseByte("   ", CTX));
        check("whitespace-only rejected as empty", hasAll(blank, CTX, "empty"));
        check("bare 0x prefix rejected", rejects("0x", "0x", "invalid"));
        check("bare 0X prefix rejected", rejects("0X", "0X", null));
        check("non-number zz rejected", rejects("zz", "zz", "invalid"));
        check("exponent 1e2 rejected", rejects("1e2", "1e2", null));
        check("float 5.0 rejected", rejects(5.0, "5.0", null));
        check("boolean rejected", rejects(Boolean.TRUE, "true", null));
        check("hex with inner space / double prefix rejected", rejects("0x 1F", "1F", null) && rejects("0x0x1", "0x0x1", null));
        check("256 out of range", rejects("256", "256", "out of range") && rejects(256, "256", "out of range"));
        check("-1 out of range", rejects("-1", "-1", "out of range") && rejects(-1, "-1", "out of range"));
        check("0x100 out of range", rejects("0x100", "0x100", "out of range"));
        check("Long 300 out of range", rejects(300L, "300", "out of range"));
        check("values beyond int range rejected",
                rejects("99999999999", "99999999999", null) && rejects(99999999999L, "99999999999", null)
                        && rejects("0xFFFFFFFF", "0xFFFFFFFF", null));
        check("negative hex rejected", rejects("0x-1", "0x-1", null));
        check("only ASCII decimal or 0x hex: signs after 0x and non-ASCII digits are invalid",
                rejects("0x+1F", "0x+1F", "invalid") && rejects("+0x1F", "+0x1F", "invalid")
                        && rejects("\u0663", "\u0663", "invalid") && rejects("\uFF11\uFF12", "\uFF11\uFF12", "invalid"));
        check("well-formed but huge numbers are out of range, not invalid",
                rejects("99999999999", "99999999999", "out of range") && rejects("0xFFFFFFFF", "0xFFFFFFFF", "out of range"));

        // --- requireString ---
        check("requireString returns the value", "A".equals(YamlUtil.requireString(map("name", "A"), "name", "register #1")));
        check("missing key names context and key",
                hasAll(errorOf(() -> YamlUtil.requireString(new HashMap<>(), "name", "register #1")), "register #1", "'name'"));
        check("empty string names context and key",
                hasAll(errorOf(() -> YamlUtil.requireString(map("name", ""), "name", "register #1")), "register #1", "'name'"));
        check("null value names context and key",
                hasAll(errorOf(() -> YamlUtil.requireString(map("reg", null), "reg", "instruction 1, micro-op #2")),
                        "instruction 1, micro-op #2", "'reg'"));
        check("non-string (Integer) rejected with context and key",
                hasAll(errorOf(() -> YamlUtil.requireString(map("reg", 5), "reg", "instruction 1, micro-op #2")),
                        "instruction 1, micro-op #2", "'reg'"));
        check("non-string (list) rejected",
                throwsOn(() -> YamlUtil.requireString(map("name", java.util.List.of("A")), "name", "c")));

        // A missing key and a null value both read as missing; any other non-string is a type error
        String sMissing = errorOf(() -> YamlUtil.requireString(new HashMap<>(), "name", "register #1"));
        String sNull = errorOf(() -> YamlUtil.requireString(map("name", null), "name", "register #1"));
        String sType = errorOf(() -> YamlUtil.requireString(map("reg", 5), "reg", "flag Z target"));
        String sEmpty = errorOf(() -> YamlUtil.requireString(map("name", ""), "name", "register #1"));
        check("requireString: missing key and null value say missing",
                hasAll(sMissing, "missing 'name'") && hasAll(sNull, "missing 'name'"));
        check("requireString: wrong type says must be a string and shows the value, not missing",
                hasAll(sType, "flag Z target", "'reg'", "must be a string", "5") && !sType.contains("missing"));
        check("requireString: empty string says must not be empty, not missing",
                hasAll(sEmpty, "'name'", "empty") && !sEmpty.contains("missing"));

        // --- requireInt ---
        check("requireInt returns the value",
                YamlUtil.requireInt(map("size", 2), "size", "register A") == 2
                        && YamlUtil.requireInt(map("size", 0), "size", "register A") == 0);
        check("missing size names context and key",
                hasAll(errorOf(() -> YamlUtil.requireInt(new HashMap<>(), "size", "register A")), "register A", "'size'"));
        check("null size names context and key",
                hasAll(errorOf(() -> YamlUtil.requireInt(map("size", null), "size", "register A")), "register A", "'size'"));
        check("string size names context, key and value",
                hasAll(errorOf(() -> YamlUtil.requireInt(map("size", "two"), "size", "register A")), "register A", "'size'", "two"));
        check("float / boolean size rejected with context",
                hasAll(errorOf(() -> YamlUtil.requireInt(map("size", 2.5), "size", "register A")), "register A", "'size'")
                        && hasAll(errorOf(() -> YamlUtil.requireInt(map("size", true), "size", "register A")), "register A", "'size'"));

        // Missing / null, wrong type and out of int range are three different errors; range checks are the caller's
        String iMissing = errorOf(() -> YamlUtil.requireInt(new HashMap<>(), "size", "register A"));
        String iNull = errorOf(() -> YamlUtil.requireInt(map("size", null), "size", "register A"));
        String iType = errorOf(() -> YamlUtil.requireInt(map("size", "2"), "size", "register A"));
        check("requireInt: missing key and null value say missing",
                hasAll(iMissing, "missing 'size'") && hasAll(iNull, "missing 'size'"));
        check("requireInt: string \"2\" says must be an integer, not missing",
                hasAll(iType, "register A", "'size'", "must be an integer", "2") && !iType.contains("missing"));
        String iLong = errorOf(() -> YamlUtil.requireInt(map("size", 99999999999L), "size", "register A"));
        String iBig = errorOf(() -> YamlUtil.requireInt(map("size", new BigInteger("99999999999999999999")), "size", "register A"));
        check("requireInt: Long / BigInteger say out of int range with the value, not must be an integer",
                hasAll(iLong, "register A", "'size'", "int range", "99999999999") && !iLong.contains("must be")
                        && hasAll(iBig, "register A", "'size'", "int range", "99999999999999999999") && !iBig.contains("must be"));
        check("requireInt returns int extremes and negatives unchanged",
                YamlUtil.requireInt(map("n", Integer.MAX_VALUE), "n", "c") == Integer.MAX_VALUE
                        && YamlUtil.requireInt(map("n", Integer.MIN_VALUE), "n", "c") == Integer.MIN_VALUE
                        && YamlUtil.requireInt(map("n", -1), "n", "c") == -1);

        // --- loadSection: integer resolution ---
        dir = Files.createTempDirectory("simyamlutil");
        check("unquoted 010 is Integer 10, quoted \"010\" stays a string",
                Integer.valueOf(10).equals(v("v: 010\n")) && "010".equals(v("v: \"010\"\n")) && "010".equals(v("v: '010'\n")));
        check("0x hex is an Integer, digits in either case",
                Integer.valueOf(255).equals(v("v: 0xFF\n")) && Integer.valueOf(0xAB).equals(v("v: 0xAb\n"))
                        && Integer.valueOf(0xAB).equals(v("v: 0xaB\n")));
        check("decimal with sign is an Integer", Integer.valueOf(5).equals(v("v: +5\n")) && Integer.valueOf(-7).equals(v("v: -7\n")));
        check("0b101, 1_0, 1:30, 0o10 and 0XAb stay strings",
                "0b101".equals(v("v: 0b101\n")) && "1_0".equals(v("v: 1_0\n")) && "1:30".equals(v("v: 1:30\n"))
                        && "0o10".equals(v("v: 0o10\n")) && "0XAb".equals(v("v: 0XAb\n")));
        check("integers inside a flow list resolve the same way", List.of(10, 16, 171, "0b1").equals(v("v: [010, 0x10, 0xAb, 0b1]\n")));
        check("Integer up to int range, then Long, then BigInteger",
                Integer.valueOf(Integer.MAX_VALUE).equals(v("v: 2147483647\n"))
                        && Integer.valueOf(Integer.MIN_VALUE).equals(v("v: -2147483648\n"))
                        && Long.valueOf(2147483648L).equals(v("v: 2147483648\n"))
                        && Long.valueOf(0xFFFFFFFFL).equals(v("v: 0xFFFFFFFF\n"))
                        && new BigInteger("99999999999999999999").equals(v("v: 99999999999999999999\n")));
        check("other scalar types unchanged: float, bool, null",
                Double.valueOf(1.5).equals(v("v: 1.5\n")) && Boolean.TRUE.equals(v("v: true\n"))
                        && thrown(() -> YamlUtil.loadSection(file("v:\n"), "v")) == null && v("v:\n") == null);
        check("explicit !!int 0b101 rejected", hasAll(loadError("v: !!int 0b101\n"), "0b101", "decimal or 0x hex"));
        check("explicit !!int 010 is decimal 10", Integer.valueOf(10).equals(v("v: !!int 010\n")));

        // --- loadSection: structure ---
        check("duplicate top-level key rejected", hasAll(loadError("v: 1\nv: 2\n"), "duplicate key v"));
        check("duplicate nested key rejected", hasAll(loadError("v: {a: 1, a: 2}\n"), "duplicate key a"));
        check("1 and 0x01 as keys of one map are duplicates", hasAll(loadError("v: {1: a, 0x01: b}\n"), "duplicate key 1"));
        check("merge key << merges, explicit keys override",
                Map.of("x", 1, "y", 2).equals(v("b: &b {x: 1}\nv: {<<: *b, y: 2}\n"))
                        && Map.of("x", 3).equals(v("b: &b {x: 1}\nv: {<<: *b, x: 3}\n")));
        check("alias reuses a node", List.of(1, 2).equals(v("b: &b [1, 2]\nv: *b\n")));
        check("empty file or absent section: missing section",
                hasAll(loadError(""), "Missing 'v' section") && hasAll(loadError("w: 1\n"), "Missing 'v' section"));
        check("top-level list or scalar: top level must be a map with the section",
                hasAll(loadError("- v\n"), "top level must be a map", "'v'", "a list")
                        && hasAll(loadError("v\n"), "top level must be a map", "'v'"));
        String gone = dir.resolve("gone.yaml").toString();
        check("missing file says file not found and names it",
                hasAll(errorOf(() -> YamlUtil.loadSection(gone, "v")), "file not found", "gone.yaml"));
        check("a directory is reported as unreadable and named",
                hasAll(errorOf(() -> YamlUtil.loadSection(dir.toString(), "v")), "cannot read file", dir.toString()));
        String intList = loadError("v: !!int [1]\n");
        check("explicit !!int on a list is a YAML error, not a cast error",
                hasAll(intList, "!!int must be a plain scalar") && !intList.contains("cannot be cast"));

        // --- Unknown tags: an unquoted value starting with '!' (e.g. a negated flag expression) ---
        String scalarTag = loadError("v: !A.0\n");
        String listTag = loadError("v:\n  - 1\n  - !foo [1]\n");
        check("unknown tag on a scalar or a list names the tag and line and says to quote values starting with '!'",
                hasAll(scalarTag, "unknown YAML tag !A.0", "quote", "line 1")
                        && hasAll(listTag, "unknown YAML tag !foo", "quote", "line 3"));
        check("explicit standard tags still work: !!str 5 is a string", "5".equals(v("v: !!str 5\n")));
        check("a quoted value starting with '!' is a string", "!A.0".equals(v("v: \"!A.0\"\n")));

        finish("YAMLUTIL");
    }
}
