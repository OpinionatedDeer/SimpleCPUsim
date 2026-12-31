package sim;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Loads the 'assembler' section of a machine into an Assembler:
 * <pre>
 * assembler:
 *   space: 2                  # address width in bytes of the memory programs go to (required)
 *   cell: 1                   # bytes per memory cell (default 1)
 *   case: insensitive         # or sensitive (default insensitive): mnemonics, registers, class names
 *   classes:
 *     r: {B: 0, C: 1, A: 7}   # a name class
 *     rm:                     # an alternative class
 *       - {match: "[BX+{d}]", fields: {mod: 2, rm: 7}, tail: "le(d`16)", prefix: "0x26"}
 *   rules:
 *     - "MOV {d:r},{s:r} => 0b01 d`3 s`3"
 * </pre>
 */
public class AssemblerLoader {

    private static final List<String> KEYS = List.of("space", "cell", "case", "classes", "rules");
    private static final List<String> ALT_KEYS = List.of("match", "fields", "tail", "prefix");

    /** Like the other loaders, from YAML text; on any error nothing is returned. */
    public static Assembler loadText(String yamlText) {
        if (yamlText == null) throw new IllegalArgumentException("YAML text cannot be null");
        return build(() -> YamlUtil.textSection(yamlText, "assembler"));
    }

    public static Assembler load(String filePath) {
        if (filePath == null) throw new IllegalArgumentException("File path cannot be null");
        return build(() -> YamlUtil.loadSection(filePath, "assembler"));
    }

    private static Assembler build(Supplier<Object> section) {
        try {
            Object obj = section.get();
            if (!(obj instanceof Map<?, ?> top)) throw new RuntimeException("'assembler' must be a map");
            YamlUtil.rejectUnknownKeys(top, KEYS, "assembler");
            int space = YamlUtil.requireInt(top, "space", "assembler");
            if (space < 1 || space > 8) throw new RuntimeException("assembler: space must be 1..8 bytes");
            int cell = top.containsKey("cell") ? YamlUtil.requireInt(top, "cell", "assembler") : 1;
            if (cell < 1 || cell > 64) throw new RuntimeException("assembler: cell must be 1..64 bytes");
            boolean insensitive = true;
            if (top.containsKey("case")) {
                String c = YamlUtil.requireString(top, "case", "assembler");
                if (c.equals("sensitive")) insensitive = false;
                else if (!c.equals("insensitive")) {
                    throw new RuntimeException("assembler: case must be 'sensitive' or 'insensitive'");
                }
            }

            Map<String, Map<String, Long>> names = new LinkedHashMap<>();
            Map<String, List<Assembler.Alt>> alts = new LinkedHashMap<>();
            Object classesObj = top.get("classes");
            if (classesObj != null) {
                if (!(classesObj instanceof Map<?, ?> classes)) throw new RuntimeException("assembler: classes must be a map");
                for (Map.Entry<?, ?> e : classes.entrySet()) {
                    String cls = String.valueOf(e.getKey());
                    String ctx = "assembler: class " + cls;
                    if (e.getValue() instanceof Map<?, ?> m) {
                        Map<String, Long> values = new LinkedHashMap<>();
                        for (Map.Entry<?, ?> v : m.entrySet()) {
                            String word = String.valueOf(v.getKey());
                            if (!(v.getValue() instanceof Integer n)) {
                                throw new RuntimeException(ctx + ": value of " + word + " must be an integer");
                            }
                            values.put(insensitive ? word.toUpperCase(Locale.ROOT) : word, (long) n);
                        }
                        names.put(cls, values);
                    } else if (e.getValue() instanceof List<?> list) {
                        List<Assembler.Alt> out = new ArrayList<>();
                        for (int i = 0; i < list.size(); i++) out.add(alt(list.get(i), ctx + ", alternative #" + (i + 1)));
                        alts.put(cls, out);
                    } else {
                        throw new RuntimeException(ctx + ": must be a map (names) or a list (alternatives)");
                    }
                }
            }

            Object rulesObj = top.get("rules");
            if (!(rulesObj instanceof List<?> rawRules) || rawRules.isEmpty()) {
                throw new RuntimeException("assembler: rules must be a non-empty list");
            }
            List<Assembler.Rule> rules = new ArrayList<>();
            for (int i = 0; i < rawRules.size(); i++) {
                Object r = rawRules.get(i);
                String ctx = "assembler: rule #" + (i + 1);
                if (!(r instanceof String text)) throw new RuntimeException(ctx + ": must be a string 'pattern => encoding'");
                ctx += " '" + text + "'";
                int arrow = text.indexOf("=>");
                if (arrow < 0) throw new RuntimeException(ctx + ": missing '=>'");
                try {
                    List<Assembler.Tok> pattern = Assembler.tokenize(text.substring(0, arrow), true);
                    if (pattern.isEmpty() || pattern.get(0).type() != Assembler.T.WORD) {
                        throw new RuntimeException("a pattern starts with a mnemonic");
                    }
                    rules.add(new Assembler.Rule(text.trim(), pattern, Assembler.parseEnc(text.substring(arrow + 2))));
                } catch (RuntimeException ex) {
                    throw new RuntimeException(ctx + ": " + ex.getMessage(), ex);
                }
            }

            // Every {name:class} names a class
            for (Assembler.Rule r : rules) checkHoles(r.pattern(), names, alts, "assembler: rule '" + r.source() + "'");
            for (Map.Entry<String, List<Assembler.Alt>> e : alts.entrySet()) {
                for (Assembler.Alt a : e.getValue()) {
                    checkHoles(a.pattern(), names, alts, "assembler: class " + e.getKey() + " '" + a.source() + "'");
                }
            }
            return new Assembler(insensitive, space, cell, names, alts, rules);
        } catch (RuntimeException e) {
            throw new RuntimeException("Assembler load failed: " + e.getMessage(), e);
        }
    }

    private static Assembler.Alt alt(Object obj, String ctx) {
        if (!(obj instanceof Map<?, ?> m)) throw new RuntimeException(ctx + ": must be a map {match, fields, tail, prefix}");
        YamlUtil.rejectUnknownKeys(m, ALT_KEYS, ctx);
        String match = YamlUtil.requireString(m, "match", ctx);
        try {
            List<Assembler.Tok> pattern = Assembler.tokenize(match, true);
            if (pattern.isEmpty()) throw new RuntimeException("empty match");
            Map<String, Assembler.Expr> fields = new LinkedHashMap<>();
            Object f = m.get("fields");
            if (f != null) {
                if (!(f instanceof Map<?, ?> fm)) throw new RuntimeException("fields must be a map of name to value");
                for (Map.Entry<?, ?> e : fm.entrySet()) {
                    String v = String.valueOf(e.getValue());
                    try {
                        fields.put(String.valueOf(e.getKey()),
                                Assembler.ExprParser.parseAll(Assembler.tokenize(v, false), Set.of()));
                    } catch (Assembler.ParseFail pf) {
                        throw new RuntimeException("field " + e.getKey() + ": " + pf.getMessage());
                    }
                }
            }
            Assembler.Enc tail = m.containsKey("tail") ? Assembler.parseEnc(YamlUtil.requireString(m, "tail", ctx)) : null;
            Assembler.Enc prefix = m.containsKey("prefix") ? Assembler.parseEnc(YamlUtil.requireString(m, "prefix", ctx)) : null;
            return new Assembler.Alt(match, pattern, fields, tail, prefix);
        } catch (RuntimeException e) {
            throw new RuntimeException(ctx + " '" + match + "': " + e.getMessage(), e);
        }
    }

    private static void checkHoles(List<Assembler.Tok> pattern, Map<String, Map<String, Long>> names,
                                   Map<String, List<Assembler.Alt>> alts, String ctx) {
        for (Assembler.Tok t : pattern) {
            if (t.type() != Assembler.T.HOLE) continue;
            int colon = t.text().indexOf(':');
            String name = colon < 0 ? t.text() : t.text().substring(0, colon).trim();
            if (name.isEmpty()) throw new RuntimeException(ctx + ": a hole needs a name: {" + t.text() + "}");
            if (colon >= 0) {
                String cls = t.text().substring(colon + 1).trim();
                if (!names.containsKey(cls) && !alts.containsKey(cls)) {
                    throw new RuntimeException(ctx + ": unknown class '" + cls + "'");
                }
            }
        }
    }
}
