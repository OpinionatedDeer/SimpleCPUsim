package sim;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A table-driven assembler with no CPU knowledge: every instruction comes from rules in the machine's
 * {@code assembler:} section (see AssemblerLoader and docs/yaml-format.md).
 *
 * <pre>
 * rules:
 *   - "MOV {d:r},{s:r} => 0b01 d`3 s`3"     # pattern => encoding
 *   - "JMP {a} => 0xC3 le(a`16)"             # {a}: any expression; le(): bytes little-endian
 * classes:
 *   r: {B: 0, C: 1, ..., A: 7}               # a name class: one word, its number
 *   rm:                                      # an alternative class: sub-patterns yielding fields
 *     - {match: "[BX+{d}]", fields: {mod: 2, rm: 7}, tail: "le(d`16)"}
 * </pre>
 *
 * Each source line is matched against the rules in order (and each alternative class in order); the first
 * candidate whose values fit its bit fields is used. Labels are resolved by repeated passes; a line never
 * goes back to an earlier candidate, so the passes end (short jumps grow into long ones, not back).
 */
public final class Assembler {

    // ---------------------------------------------------------------- tokens

    enum T { WORD, NUM, STR, PUNCT, HOLE, END }

    record Tok(T type, String text, int col) {
        String upper() { return text.toUpperCase(Locale.ROOT); }
    }

    /** Thrown for a problem in the source; line is 1-based (0 if not tied to a line). */
    public static final class AsmError extends RuntimeException {
        final int line, col;

        AsmError(String message, int line, int col) {
            super(message);
            this.line = line;
            this.col = col;
        }

        public int line() { return line; }

        public int column() { return col; }
    }

    private static boolean wordStart(char c) {
        return Character.isLetter(c) || c == '_' || c == '?' || c == '@' || c == '.';
    }

    private static boolean wordPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '?' || c == '@' || c == '.';
    }

    /**
     * Split text into tokens. In patterns, {name} and {name:class} are HOLE tokens. '$' and '$next' are words.
     * Strings take '...' or "..." with no escapes.
     */
    static List<Tok> tokenize(String s, boolean pattern) {
        List<Tok> out = new ArrayList<>();
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\r') { i++; continue; }
            int start = i;
            if (pattern && c == '{') {
                int close = s.indexOf('}', i);
                if (close < 0) throw new RuntimeException("unclosed '{' in pattern: " + s);
                out.add(new Tok(T.HOLE, s.substring(i + 1, close).trim(), start));
                i = close + 1;
            } else if (wordStart(c) || c == '$') {
                i++;
                while (i < n && wordPart(s.charAt(i))) i++;
                out.add(new Tok(T.WORD, s.substring(start, i), start));
            } else if (Character.isDigit(c)) {
                while (i < n && Character.isLetterOrDigit(s.charAt(i))) i++;
                out.add(new Tok(T.NUM, s.substring(start, i), start));
            } else if (c == '\'' || c == '"') {
                int close = s.indexOf(c, i + 1);
                if (close < 0) throw new RuntimeException("unclosed string at column " + (i + 1));
                out.add(new Tok(T.STR, s.substring(i + 1, close), start));
                i = close + 1;
            } else if ((c == '<' || c == '>') && i + 1 < n && s.charAt(i + 1) == c) {
                out.add(new Tok(T.PUNCT, s.substring(i, i + 2), start));
                i += 2;
            } else {
                out.add(new Tok(T.PUNCT, String.valueOf(c), start));
                i++;
            }
        }
        return out;
    }

    /** A number literal: 0x1F, 0b101, 1FH, 101B, 17Q/17O, 12D, or plain decimal. Null if not one. */
    static Long parseNumber(String t) {
        String u = t.toUpperCase(Locale.ROOT);
        try {
            if (u.startsWith("0X") && u.length() > 2) return Long.parseLong(u.substring(2), 16);
            if (u.startsWith("0B") && u.length() > 2 && !u.endsWith("H")) return Long.parseLong(u.substring(2), 2);
            char last = u.charAt(u.length() - 1);
            String body = u.substring(0, u.length() - 1);
            if (last == 'H') return Long.parseLong(body, 16);
            if (last == 'B' && !body.isEmpty()) return Long.parseLong(body, 2);
            if ((last == 'Q' || last == 'O') && !body.isEmpty()) return Long.parseLong(body, 8);
            if (last == 'D' && !body.isEmpty()) return Long.parseLong(body, 10);
            return Long.parseLong(u, 10);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- expressions

    /** A value expression; eval returns null while a symbol is still unknown (early passes). */
    interface Expr {
        Long eval(Env env);
    }

    interface Env {
        /** A symbol's value, null if unknown in this pass; throws if it can never be known. */
        Long lookup(String name);
    }

    static final class ParseFail extends RuntimeException {
        ParseFail(String m) { super(m); }
    }

    /** Recursive-descent parser over tokens, with C precedence: | ^ & << >> + - * / % and unary - ~ +. */
    static final class ExprParser {
        private final List<Tok> toks;
        private int p;
        private final Set<String> reserved;   // upper-case words that are not symbols here

        ExprParser(List<Tok> toks, Set<String> reserved) {
            this.toks = toks;
            this.reserved = reserved;
        }

        /** Parse all tokens as one expression, or throw ParseFail. */
        static Expr parseAll(List<Tok> toks, Set<String> reserved) {
            if (toks.isEmpty()) throw new ParseFail("empty expression");
            ExprParser ps = new ExprParser(toks, reserved);
            Expr e = ps.or();
            if (ps.p != toks.size()) throw new ParseFail("unexpected '" + toks.get(ps.p).text() + "'");
            return e;
        }

        private boolean at(String punct) {
            return p < toks.size() && toks.get(p).type() == T.PUNCT && toks.get(p).text().equals(punct);
        }

        private interface Op { long apply(long a, long b); }

        private Expr bin(Expr a, Expr b, Op op) {
            return env -> {
                Long x = a.eval(env), y = b.eval(env);
                return x == null || y == null ? null : op.apply(x, y);
            };
        }

        private Expr or() {
            Expr e = xor();
            while (at("|")) { p++; e = bin(e, xor(), (a, b) -> a | b); }
            return e;
        }

        private Expr xor() {
            Expr e = and();
            while (at("^")) { p++; e = bin(e, and(), (a, b) -> a ^ b); }
            return e;
        }

        private Expr and() {
            Expr e = shift();
            while (at("&")) { p++; e = bin(e, shift(), (a, b) -> a & b); }
            return e;
        }

        private Expr shift() {
            Expr e = sum();
            while (at("<<") || at(">>")) {
                boolean left = at("<<");
                p++;
                e = left ? bin(e, sum(), (a, b) -> a << b) : bin(e, sum(), (a, b) -> a >> b);
            }
            return e;
        }

        private Expr sum() {
            Expr e = product();
            while (at("+") || at("-")) {
                boolean plus = at("+");
                p++;
                e = plus ? bin(e, product(), Long::sum) : bin(e, product(), (a, b) -> a - b);
            }
            return e;
        }

        private Expr product() {
            Expr e = unary();
            while (at("*") || at("/") || at("%")) {
                String op = toks.get(p++).text();
                Expr r = unary();
                if (op.equals("*")) {
                    e = bin(e, r, (a, b) -> a * b);
                } else {
                    boolean div = op.equals("/");
                    Expr l = e;
                    e = env -> {
                        Long x = l.eval(env), y = r.eval(env);
                        if (x == null || y == null) return null;
                        if (y == 0) throw new ParseFail("division by zero");
                        return div ? x / y : x % y;
                    };
                }
            }
            return e;
        }

        private Expr unary() {
            if (at("-")) { p++; Expr e = unary(); return env -> { Long v = e.eval(env); return v == null ? null : -v; }; }
            if (at("~")) { p++; Expr e = unary(); return env -> { Long v = e.eval(env); return v == null ? null : ~v; }; }
            if (at("+")) { p++; return unary(); }
            return primary();
        }

        private Expr primary() {
            if (p >= toks.size()) throw new ParseFail("expression ends early");
            Tok t = toks.get(p++);
            switch (t.type()) {
                case NUM: {
                    Long v = parseNumber(t.text());
                    if (v == null) throw new ParseFail("bad number '" + t.text() + "'");
                    return env -> v;
                }
                case STR: {
                    if (t.text().length() != 1) throw new ParseFail("a character constant needs one character");
                    long v = t.text().charAt(0);
                    return env -> v;
                }
                case WORD: {
                    if (reserved.contains(t.upper())) throw new ParseFail("'" + t.text() + "' is reserved");
                    String name = t.text();
                    return env -> env.lookup(name);
                }
                case PUNCT:
                    if (t.text().equals("(")) {
                        Expr e = or();
                        if (!at(")")) throw new ParseFail("missing ')'");
                        p++;
                        return e;
                    }
                    // fall through
                default:
                    throw new ParseFail("unexpected '" + t.text() + "'");
            }
        }
    }

    // ---------------------------------------------------------------- encodings

    /** One piece of an encoding: a constant, a value in N bits, le(...), or a sub-pattern's tail. */
    interface Item {
        /** Width in bits; tails depend on which alternative matched. */
        int width(Match m);

        /** Append bits (MSB first); returns false if a value doesn't fit. Unknown values encode as 0. */
        boolean emit(Match m, Env env, List<Boolean> out, boolean strict);
    }

    record Lit(long value, int bits) implements Item {
        public int width(Match m) { return bits; }

        public boolean emit(Match m, Env env, List<Boolean> out, boolean strict) {
            for (int i = bits - 1; i >= 0; i--) out.add(((value >>> i) & 1) != 0);
            return true;
        }
    }

    /** expr`N, expr`Ns (signed range) or expr`Nu (unsigned range); plain N takes either. */
    record Slice(Expr expr, int bits, char mode, String text) implements Item {
        public int width(Match m) { return bits; }

        public boolean emit(Match m, Env env, List<Boolean> out, boolean strict) {
            Long v = expr.eval(env);
            if (v == null) {
                if (strict) throw new ParseFail("value of " + text + " is unknown");
                v = 0L;
            } else if (!fits(v, bits, mode)) {
                return false;
            }
            for (int i = bits - 1; i >= 0; i--) out.add(i < 64 && ((v >>> i) & 1) != 0);
            return true;
        }

        static boolean fits(long v, int bits, char mode) {
            if (bits >= 64) return true;
            long max = (1L << bits) - 1, smin = -(1L << (bits - 1)), smax = (1L << (bits - 1)) - 1;
            return switch (mode) {
                case 's' -> v >= smin && v <= smax;
                case 'u' -> v >= 0 && v <= max;
                default -> v >= smin && v <= max;
            };
        }
    }

    /** le(items): the bytes of items in reverse order (little-endian). */
    record Le(List<Item> items) implements Item {
        public int width(Match m) {
            int w = 0;
            for (Item i : items) w += i.width(m);
            return w;
        }

        public boolean emit(Match m, Env env, List<Boolean> out, boolean strict) {
            List<Boolean> inner = new ArrayList<>();
            for (Item i : items) if (!i.emit(m, env, inner, strict)) return false;
            if (inner.size() % 8 != 0) throw new ParseFail("le() needs whole bytes, got " + inner.size() + " bits");
            for (int b = inner.size() / 8 - 1; b >= 0; b--) out.addAll(inner.subList(b * 8, b * 8 + 8));
            return true;
        }
    }

    /** name.tail: the trailing bits of the alternative bound to name. */
    record Tail(String binding) implements Item {
        public int width(Match m) {
            Match sub = m.subs.get(binding);
            return sub == null || sub.alt.tail == null ? 0 : sub.alt.tail.width(sub);
        }

        public boolean emit(Match m, Env env, List<Boolean> out, boolean strict) {
            Match sub = m.subs.get(binding);
            if (sub == null || sub.alt.tail == null) return true;
            return sub.alt.tail.emit(sub, sub.env(env), out, strict);
        }
    }

    record Enc(List<Item> items) {
        int width(Match m) {
            int w = 0;
            for (Item i : items) w += i.width(m);
            return w;
        }

        boolean emit(Match m, Env env, List<Boolean> out, boolean strict) {
            for (Item i : items) if (!i.emit(m, env, out, strict)) return false;
            return true;
        }
    }

    /** Parse "0b01 d`3 s`3 le(a`16) m.tail" (items separated by spaces, not inside parentheses). */
    static Enc parseEnc(String text) {
        List<Item> items = new ArrayList<>();
        int i = 0, n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (c == ' ' || c == '\t') { i++; continue; }
            int start = i, depth = 0;
            while (i < n) {
                char d = text.charAt(i);
                if (d == '(') depth++;
                else if (d == ')') depth--;
                else if ((d == ' ' || d == '\t') && depth == 0) break;
                i++;
            }
            if (depth != 0) throw new RuntimeException("unbalanced parentheses in encoding '" + text + "'");
            items.add(parseItem(text.substring(start, i).trim()));
        }
        if (items.isEmpty()) throw new RuntimeException("empty encoding");
        return new Enc(items);
    }

    private static Item parseItem(String t) {
        String u = t.toUpperCase(Locale.ROOT);
        if (u.startsWith("LE(") && t.endsWith(")")) {
            return new Le(parseEnc(t.substring(3, t.length() - 1)).items());
        }
        if (u.endsWith(".TAIL")) {
            return new Tail(t.substring(0, t.length() - 5));
        }
        int tick = t.lastIndexOf('`');
        if (tick < 0) {
            if (u.startsWith("0B") && u.length() > 2) {
                String digits = u.substring(2).replace("_", "");
                return new Lit(Long.parseLong(digits, 2), digits.length());
            }
            if (u.startsWith("0X") && u.length() > 2) {
                String digits = u.substring(2).replace("_", "");
                return new Lit(new java.math.BigInteger(digits, 16).longValue(), digits.length() * 4);
            }
            throw new RuntimeException("encoding item '" + t + "' needs a width, e.g. " + t + "`8 (constants: 0b.., 0x..)");
        }
        String w = t.substring(tick + 1);
        char mode = 0;
        if (w.endsWith("s") || w.endsWith("u")) {
            mode = w.charAt(w.length() - 1);
            w = w.substring(0, w.length() - 1);
        }
        int bits;
        try {
            bits = Integer.parseInt(w);
        } catch (NumberFormatException e) {
            throw new RuntimeException("bad width in encoding item '" + t + "'");
        }
        if (bits < 1 || bits > 64) throw new RuntimeException("width of '" + t + "' must be 1..64");
        String exprText = t.substring(0, tick);
        Expr e;
        try {
            e = ExprParser.parseAll(tokenize(exprText, false), Set.of());
        } catch (ParseFail | NumberFormatException ex) {
            throw new RuntimeException("bad expression in encoding item '" + t + "': " + ex.getMessage());
        }
        return new Slice(e, bits, mode, t);
    }

    // ---------------------------------------------------------------- patterns and matches

    /** One alternative of a class: a sub-pattern, fields computed from it, optional tail and prefix bits. */
    record Alt(String source, List<Tok> pattern, Map<String, Expr> fields, Enc tail, Enc prefix) {}

    record Rule(String source, List<Tok> pattern, Enc enc) {}

    /** What a hole matched: an expression, a name class value, or an alternative with its own holes. */
    static final class Match {
        final Alt alt;                       // null for a whole rule
        Rule rule;                           // the rule, for a whole-rule match
        final Map<String, Expr> values = new HashMap<>();
        final Map<String, Long> names = new HashMap<>();
        final Map<String, Match> subs = new LinkedHashMap<>();

        Match(Alt alt) { this.alt = alt; }

        Match copy() {
            Match m = new Match(alt);
            m.rule = rule;
            m.values.putAll(values);
            m.names.putAll(names);
            m.subs.putAll(subs);
            return m;
        }

        /** Holes of this match, then name.field of its sub-matches, then the outer environment. */
        Env env(Env outer) {
            return name -> {
                Long v = names.get(name);
                if (v != null) return v;
                Expr e = values.get(name);
                if (e != null) return e.eval(outer);
                int dot = name.indexOf('.');
                if (dot > 0) {
                    Match sub = subs.get(name.substring(0, dot));
                    if (sub != null) {
                        Expr f = sub.alt.fields().get(name.substring(dot + 1));
                        if (f == null) throw new ParseFail("no field '" + name.substring(dot + 1) + "'");
                        return f.eval(sub.env(outer));
                    }
                }
                return outer.lookup(name);
            };
        }

        /** Width of the prefixes of every sub-match (outermost first). */
        int prefixBits() {
            int w = 0;
            for (Match sub : subs.values()) {
                w += sub.prefixBits();
                if (sub.alt.prefix != null) w += sub.alt.prefix.width(sub);
            }
            return w;
        }

        /** Emit the prefixes of every sub-match, each in its own environment. */
        boolean emitPrefixes(Env env, List<Boolean> out, boolean strict) {
            for (Match sub : subs.values()) {
                Env subEnv = sub.env(env);
                if (!sub.emitPrefixes(subEnv, out, strict)) return false;
                if (sub.alt.prefix != null && !sub.alt.prefix.emit(sub, subEnv, out, strict)) return false;
            }
            return true;
        }
    }

    // ---------------------------------------------------------------- configuration

    final boolean caseInsensitive;
    final int space;              // default address width in bytes
    final int cell;               // bytes per memory cell
    final Map<String, Map<String, Long>> nameClasses;
    final Map<String, List<Alt>> altClasses;
    final List<Rule> rules;
    final Set<String> reserved;   // upper-case words that can't be symbols
    final Map<String, List<String>> byMnemonic = new HashMap<>();

    Assembler(boolean caseInsensitive, int space, int cell, Map<String, Map<String, Long>> nameClasses,
              Map<String, List<Alt>> altClasses, List<Rule> rules) {
        this.caseInsensitive = caseInsensitive;
        this.space = space;
        this.cell = cell;
        this.nameClasses = nameClasses;
        this.altClasses = altClasses;
        this.rules = rules;
        Set<String> res = new HashSet<>();
        for (Map<String, Long> m : nameClasses.values()) res.addAll(m.keySet());
        for (Rule r : rules) addWords(r.pattern, res);
        for (List<Alt> alts : altClasses.values()) for (Alt a : alts) addWords(a.pattern, res);
        this.reserved = res;
        for (Rule r : rules) {
            if (!r.pattern.isEmpty()) {
                String form = r.source.contains("=>") ? r.source.substring(0, r.source.indexOf("=>")).trim() : r.source;
                byMnemonic.computeIfAbsent(r.pattern.get(0).upper(), k -> new ArrayList<>()).add(form);
            }
        }
    }

    private static void addWords(List<Tok> pattern, Set<String> out) {
        for (Tok t : pattern) if (t.type() == T.WORD) out.add(t.upper());
    }

    private boolean same(Tok pat, Tok src) {
        if (pat.type() != src.type()) return false;
        return caseInsensitive ? pat.upper().equals(src.upper()) : pat.text().equals(src.text());
    }

    private Long nameValue(String cls, Tok t) {
        if (t.type() != T.WORD) return null;
        return nameClasses.get(cls).get(caseInsensitive ? t.upper() : t.text());
    }

    /** Every way pat matches src[si..end) exactly, in order (rule order, alternative order, shorter first). */
    private void match(List<Tok> pat, int pi, List<Tok> src, int si, int end, Match m, List<Match> out) {
        if (out.size() > 64) return;   // enough candidates; avoids blow-up on odd input
        if (pi == pat.size()) {
            if (si == end) out.add(m.copy());
            return;
        }
        Tok p = pat.get(pi);
        if (p.type() != T.HOLE) {
            if (si < end && same(p, src.get(si))) match(pat, pi + 1, src, si + 1, end, m, out);
            return;
        }
        String hole = p.text(), name = hole, cls = null;
        int colon = hole.indexOf(':');
        if (colon >= 0) {
            name = hole.substring(0, colon).trim();
            cls = hole.substring(colon + 1).trim();
        }
        if (cls != null && nameClasses.containsKey(cls)) {
            if (si < end) {
                Long v = nameValue(cls, src.get(si));
                if (v != null) {
                    Match next = m.copy();
                    next.names.put(name, v);
                    match(pat, pi + 1, src, si + 1, end, next, out);
                }
            }
            return;
        }
        if (cls != null) {
            for (Alt alt : altClasses.get(cls)) {
                for (int e = si + 1; e <= end; e++) {
                    List<Match> subs = new ArrayList<>();
                    match(alt.pattern(), 0, src, si, e, new Match(alt), subs);
                    for (Match sub : subs) {
                        Match next = m.copy();
                        next.subs.put(name, sub);
                        match(pat, pi + 1, src, e, end, next, out);
                    }
                }
            }
            return;
        }
        for (int e = si + 1; e <= end; e++) {
            Expr ex;
            try {
                ex = ExprParser.parseAll(src.subList(si, e), reserved);
            } catch (ParseFail f) {
                continue;
            }
            Match next = m.copy();
            next.values.put(name, ex);
            match(pat, pi + 1, src, e, end, next, out);
        }
    }

    // ---------------------------------------------------------------- assembling

    /** One emitted memory cell: address width (bytes) of its space, address and bytes. */
    public record Cell(int space, long address, byte[] bytes) {}

    /** A source line that produced bytes: 1-based line, its space, first address and bytes. */
    public record Listing(int line, int space, long address, byte[] bytes) {}

    public record Program(List<Cell> cells, List<Listing> listing, Map<String, Long> symbols) {}

    /** A parsed source line. */
    private static final class Line {
        int number;
        String label;            // label defined here (or EQU name)
        String directive;        // upper-case directive, or null
        List<Tok> args;          // directive arguments or instruction tokens
        Expr equ;
        List<Match> candidates;  // instruction candidates
        int chosen;              // index into candidates
        long address;
        int space;
        int size;                // bytes
    }

    private static final Set<String> DIRECTIVES = Set.of("ORG", "DB", "DW", "DS", "END", "SPACE");

    public Program assemble(String text) {
        List<Line> lines = parseLines(text);
        Map<String, Long> symbols = new HashMap<>();
        Map<String, Long> previous = null;
        boolean changed = true;
        for (int pass = 0; changed; pass++) {
            if (pass > 50) throw new AsmError("label addresses did not settle after 50 passes", 0, 0);
            Map<String, Long> known = previous;
            changed = layout(lines, symbols, known);
            // At least two passes: the first one doesn't know forward labels yet
            if (previous == null || !symbols.equals(previous)) changed = true;
            previous = new HashMap<>(symbols);
        }
        return emit(lines, symbols);
    }

    private List<Line> parseLines(String text) {
        List<Line> out = new ArrayList<>();
        String[] raw = text.split("\n", -1);
        Set<String> labels = new HashSet<>();
        for (int i = 0; i < raw.length; i++) {
            int lineNo = i + 1;
            String src = stripComment(raw[i]);
            List<Tok> toks;
            try {
                toks = tokenize(src, false);
            } catch (RuntimeException e) {
                throw new AsmError(e.getMessage(), lineNo, 1);
            }
            if (toks.isEmpty()) continue;
            Line l = new Line();
            l.number = lineNo;
            int k = 0;
            // label:
            if (toks.size() >= 2 && toks.get(0).type() == T.WORD && toks.get(1).text().equals(":")
                    && !reserved.contains(toks.get(0).upper())) {
                l.label = toks.get(0).text();
                k = 2;
            }
            // NAME EQU expr  /  NAME: EQU expr
            int equAt = l.label == null ? 1 : 2;
            if (toks.size() > equAt && toks.get(equAt).upper().equals("EQU") && toks.get(0).type() == T.WORD) {
                l.label = toks.get(0).text();
                l.directive = "EQU";
                l.args = toks.subList(equAt + 1, toks.size());
                try {
                    l.equ = ExprParser.parseAll(l.args, reserved);
                } catch (ParseFail f) {
                    throw new AsmError("EQU: " + f.getMessage(), lineNo, colOf(toks, equAt));
                }
            } else if (k < toks.size()) {
                Tok first = toks.get(k);
                if (first.type() == T.WORD && DIRECTIVES.contains(first.upper())) {
                    l.directive = first.upper();
                    l.args = toks.subList(k + 1, toks.size());
                } else {
                    l.args = toks.subList(k, toks.size());
                    try {
                        l.candidates = candidates(l.args, lineNo);
                    } catch (AsmError e) {
                        if (k == 0 && toks.size() >= 2 && toks.get(1).text().equals(":") && first.type() == T.WORD) {
                            throw new AsmError("'" + first.text() + "' is a reserved word and can't be a label", lineNo, 1);
                        }
                        throw e;
                    }
                }
            }
            if (l.label != null) {
                if (reserved.contains(l.label.toUpperCase(Locale.ROOT))) {
                    throw new AsmError("'" + l.label + "' is a reserved word and can't be a label", lineNo, 1);
                }
                if (!labels.add(l.label)) throw new AsmError("'" + l.label + "' is defined twice", lineNo, 1);
            }
            out.add(l);
            if ("END".equals(l.directive)) break;
        }
        return out;
    }

    private static int colOf(List<Tok> toks, int i) {
        return i < toks.size() ? toks.get(i).col() + 1 : 1;
    }

    private static String stripComment(String s) {
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == ';') {
                return s.substring(0, i);
            }
        }
        return s;
    }

    private List<Match> candidates(List<Tok> toks, int lineNo) {
        List<Match> out = new ArrayList<>();
        for (Rule r : rules) {
            List<Match> ms = new ArrayList<>();
            match(r.pattern, 0, toks, 0, toks.size(), new Match(null), ms);
            for (Match m : ms) {
                m.rule = r;
                out.add(m);
            }
        }
        if (out.isEmpty()) {
            String mnemonic = toks.get(0).upper();
            List<String> similar = byMnemonic.get(mnemonic);
            String hint = similar == null ? "unknown instruction '" + toks.get(0).text() + "'"
                    : "operands don't match any form of " + mnemonic + ": "
                            + String.join(" | ", similar.subList(0, Math.min(similar.size(), 8)))
                            + (similar.size() > 8 ? " | ..." : "");
            throw new AsmError(hint, lineNo, toks.get(0).col() + 1);
        }
        return out;
    }

    private static Rule ruleOf(Match m) {
        return m.rule;
    }

    private int sizeBits(Match m) {
        return ruleOf(m).enc.width(m) + m.prefixBits();
    }

    /** Lay out every line with the symbols of the last pass; returns true if any choice changed. */
    private boolean layout(List<Line> lines, Map<String, Long> symbols, Map<String, Long> known) {
        boolean changed = false;
        int sp = space;
        long addr = 0;
        Map<String, Long> current = new HashMap<>();
        for (Line l : lines) {
            l.space = sp;
            l.address = addr;
            Env env = env(known, current, l, false);
            if (l.label != null && !"EQU".equals(l.directive)) current.put(l.label, addr);
            l.size = 0;
            if (l.directive != null) {
                switch (l.directive) {
                    case "EQU" -> {
                        Long v = l.equ.eval(env);
                        if (v != null) current.put(l.label, v);
                    }
                    case "ORG" -> {
                        Long v = value(l, env, false);
                        if (v != null) addr = v;
                        l.address = addr;
                        if (l.label != null) current.put(l.label, addr);
                    }
                    case "SPACE" -> {
                        Long v = value(l, env, true);
                        if (v < 1 || v > 8) throw new AsmError("SPACE takes an address width of 1..8 bytes", l.number, 1);
                        sp = (int) (long) v;
                        addr = 0;
                    }
                    case "DS" -> {
                        Long v = value(l, env, false);
                        l.size = v == null ? 0 : (int) (long) v;
                        if (l.size < 0) throw new AsmError("DS needs a size of 0 or more", l.number, 1);
                    }
                    case "DB", "DW" -> l.size = dataBytes(l, env, false).length;
                    default -> { }
                }
            } else if (l.candidates != null) {
                int start = l.chosen;
                int pick = -1;
                for (int i = start; i < l.candidates.size(); i++) {
                    Match m = l.candidates.get(i);
                    int bits = sizeBits(m);
                    l.size = bits / 8;
                    Env e = env(known, current, l, false);
                    if (fits(m, e)) { pick = i; break; }
                }
                if (pick < 0) pick = l.candidates.size() - 1;   // reported precisely in the final pass
                if (pick != l.chosen) changed = true;
                l.chosen = pick;
                l.size = sizeBits(l.candidates.get(pick)) / 8;
            }
            if (l.size % cell != 0) {
                throw new AsmError(l.size + " byte(s) are not whole " + cell + "-byte cells", l.number, 1);
            }
            addr += l.size / cell;
        }
        symbols.clear();
        symbols.putAll(current);
        return changed;
    }

    private boolean fits(Match m, Env env) {
        List<Boolean> bits = new ArrayList<>();
        try {
            Env e = m.env(env);
            return m.emitPrefixes(e, bits, false) && ruleOf(m).enc.emit(m, e, bits, false);
        } catch (ParseFail f) {
            return false;
        }
    }

    /** Symbols: this pass's labels so far, else last pass's; $ and $next. */
    private Env env(Map<String, Long> known, Map<String, Long> current, Line l, boolean strict) {
        return name -> {
            if (name.equals("$")) return l.address;
            if (name.equals("$next")) return l.address + l.size / cell;
            Long v = current.get(name);
            if (v == null && known != null) v = known.get(name);
            if (v == null && strict) throw new AsmError("undefined symbol '" + name + "'", l.number, 1);
            return v;
        };
    }

    private Long value(Line l, Env env, boolean strict) {
        try {
            Long v = ExprParser.parseAll(l.args, reserved).eval(env);
            if (v == null && strict) throw new AsmError(l.directive + " needs a value known at this point", l.number, 1);
            return v;
        } catch (ParseFail f) {
            throw new AsmError(l.directive + ": " + f.getMessage(), l.number, 1);
        }
    }

    /** DB/DW operands: comma-separated expressions and (DB) strings; words are little-endian. */
    private byte[] dataBytes(Line l, Env env, boolean strict) {
        List<Byte> out = new ArrayList<>();
        int i = 0;
        List<Tok> a = l.args;
        if (a.isEmpty()) throw new AsmError(l.directive + " needs at least one value", l.number, 1);
        while (i <= a.size()) {
            int j = i;
            int depth = 0;
            while (j < a.size() && !(depth == 0 && a.get(j).text().equals(",") && a.get(j).type() == T.PUNCT)) {
                if (a.get(j).text().equals("(")) depth++;
                if (a.get(j).text().equals(")")) depth--;
                j++;
            }
            List<Tok> part = a.subList(i, j);
            if (part.isEmpty()) throw new AsmError(l.directive + ": empty value", l.number, colOf(a, i));
            if (l.directive.equals("DB") && part.size() == 1 && part.get(0).type() == T.STR
                    && part.get(0).text().length() != 1) {
                for (char c : part.get(0).text().toCharArray()) out.add((byte) c);
            } else {
                Long v;
                try {
                    v = ExprParser.parseAll(part, reserved).eval(env);
                } catch (ParseFail f) {
                    throw new AsmError(l.directive + ": " + f.getMessage(), l.number, colOf(a, i));
                }
                if (v == null && strict) throw new AsmError("undefined symbol in " + l.directive, l.number, colOf(a, i));
                long x = v == null ? 0 : v;
                int bytes = l.directive.equals("DB") ? 1 : 2;
                if (strict && !Slice.fits(x, bytes * 8, (char) 0)) {
                    throw new AsmError(l.directive + ": " + x + " doesn't fit in " + bytes * 8 + " bits", l.number, colOf(a, i));
                }
                for (int b = 0; b < bytes; b++) out.add((byte) (x >>> (8 * b)));
            }
            i = j + 1;
        }
        byte[] r = new byte[out.size()];
        for (int k = 0; k < r.length; k++) r[k] = out.get(k);
        return r;
    }

    private Program emit(List<Line> lines, Map<String, Long> symbols) {
        Map<String, Cell> cells = new LinkedHashMap<>();
        List<Listing> listing = new ArrayList<>();
        for (Line l : lines) {
            Env env = env(symbols, symbols, l, true);
            byte[] bytes = null;
            if (l.directive != null) {
                switch (l.directive) {
                    case "DB", "DW" -> bytes = dataBytes(l, env, true);
                    case "DS" -> bytes = new byte[l.size];
                    case "EQU" -> l.equ.eval(env);   // reports undefined symbols
                    default -> { }
                }
            } else if (l.candidates != null) {
                Match m = l.candidates.get(l.chosen);
                List<Boolean> bits = new ArrayList<>();
                boolean ok;
                try {
                    Env e = m.env(env);
                    ok = m.emitPrefixes(e, bits, true) && ruleOf(m).enc.emit(m, e, bits, true);
                } catch (ParseFail f) {
                    throw new AsmError(f.getMessage(), l.number, 1);
                }
                if (!ok) {
                    throw new AsmError("a value is out of range for " + ruleOf(m).source, l.number, 1);
                }
                if (bits.size() % 8 != 0) {
                    throw new AsmError("rule '" + ruleOf(m).source + "' encodes " + bits.size()
                            + " bits, not whole bytes", l.number, 1);
                }
                bytes = new byte[bits.size() / 8];
                for (int b = 0; b < bits.size(); b++) {
                    if (bits.get(b)) bytes[b / 8] |= (byte) (0x80 >>> (b % 8));
                }
            }
            if (bytes == null || bytes.length == 0) continue;
            long limit = l.space >= 8 ? Long.MAX_VALUE : (1L << (8 * l.space));
            for (int k = 0; k < bytes.length / cell; k++) {
                long a = l.address + k;
                if (a < 0 || a >= limit) {
                    throw new AsmError("address " + Long.toHexString(a).toUpperCase(Locale.ROOT)
                            + "H is outside the " + l.space + "-byte address space", l.number, 1);
                }
                byte[] c = new byte[cell];
                System.arraycopy(bytes, k * cell, c, 0, cell);
                String key = l.space + ":" + a;
                if (cells.containsKey(key)) {
                    throw new AsmError("address " + Long.toHexString(a).toUpperCase(Locale.ROOT)
                            + "H is written twice", l.number, 1);
                }
                cells.put(key, new Cell(l.space, a, c));
            }
            listing.add(new Listing(l.number, l.space, l.address, bytes));
        }
        return new Program(new ArrayList<>(cells.values()), listing, symbols);
    }
}
