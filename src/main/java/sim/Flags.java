package sim;

import java.util.*;

/**
 * User-defined flags. Each flag evaluates a boolean expression over register
 * bits and writes the result to one bit of a target register.
 *
 * Expression syntax (whitespace optional):
 *   expr    := unary (('&' | '|') unary)*     -- strictly left to right, no precedence
 *   unary   := '!' unary | '(' expr ')' | operand
 *   operand := '0' | '1' | REG '.' BIT | 'prev' '.' REG '.' BIT
 *
 * "prev" reads the register state before the most recent non-flag micro-op.
 * Parentheses nest at most 256 levels deep; chains of operators and runs of
 * '!' may be any length.
 */
public class Flags {

    private final Map<String, FlagDefinition> defs = new LinkedHashMap<>();

    public void define(FlagDefinition def) {
        if (def == null) {
            throw new IllegalArgumentException("Flag definition cannot be null");
        }
        if (defs.containsKey(def.getName())) {
            throw new RuntimeException("Flag already defined: " + def.getName());
        }
        defs.put(def.getName(), def);
    }

    public boolean has(String name) {
        return defs.containsKey(name);
    }

    public FlagDefinition get(String name) {
        return defs.get(name);
    }

    public Set<String> getFlagNames() {
        return Collections.unmodifiableSet(defs.keySet());
    }

    /** Evaluate the named flag and write the result to its target bit. */
    public void evaluate(String name, CPU cpu) {
        if (cpu == null) throw new IllegalArgumentException("CPU cannot be null");

        FlagDefinition def = defs.get(name);
        if (def == null) {
            throw new RuntimeException("Flag not defined: " + name);
        }

        boolean result = def.getExpr().eval(cpu.reg, cpu.getPrevRegisters(), cpu.getEndianness());

        Buffer target = cpu.reg.read(def.getTargetReg());
        target.setBit(def.getTargetBit(), result, cpu.getEndianness());
        cpu.reg.write(def.getTargetReg(), target);
    }
}

class FlagDefinition {
    private final String name;
    private final String source;
    private final FlagExpr expr;
    private final String targetReg;
    private final int targetBit;

    public FlagDefinition(String name, String expression, String targetReg, int targetBit) {
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("Flag name cannot be null or empty");
        }
        if (targetReg == null || targetReg.isEmpty()) {
            throw new IllegalArgumentException("Flag target register cannot be null or empty: " + name);
        }
        if (targetBit < 0) {
            throw new IllegalArgumentException("Flag target bit cannot be negative: " + name);
        }
        this.name = name;
        this.source = expression;
        this.expr = FlagExprParser.parse(expression);
        this.targetReg = targetReg;
        this.targetBit = targetBit;
    }

    public String getName() { return name; }
    public String getSource() { return source; }
    public FlagExpr getExpr() { return expr; }
    public String getTargetReg() { return targetReg; }
    public int getTargetBit() { return targetBit; }

    /**
     * Check that every referenced register exists and every bit index fits its declared size
     * (a register can grow at run time, but ClearIR shrinks it back to the declared size).
     */
    public void validate(Registers regs) {
        List<BitRef> refs = new ArrayList<>();
        expr.collectRefs(refs);
        refs.add(new BitRef(targetReg, targetBit, false));

        for (BitRef ref : refs) {
            if (!regs.getRegisterNames().contains(ref.reg)) {
                throw new RuntimeException("Flag " + name + ": register not found: " + ref.reg);
            }
            long bits = regs.getDeclaredSize(ref.reg) * 8L;   // long: size * 8 can't overflow
            if (ref.bit >= bits) {
                throw new RuntimeException("Flag " + name + ": bit " + ref.bit
                        + " out of range for register " + ref.reg + " (" + bits + " bits)");
            }
        }
    }
}

abstract class FlagExpr {
    abstract boolean eval(Registers cur, Registers prev, Endianness e);

    /** Direct sub-expressions, left to right. */
    List<FlagExpr> children() { return List.of(); }

    /** Add every bit reference, left to right. Iterative, so no expression is too deep for it. */
    void collectRefs(List<BitRef> out) {
        Deque<FlagExpr> todo = new ArrayDeque<>();
        todo.push(this);
        while (!todo.isEmpty()) {
            FlagExpr x = todo.pop();
            if (x instanceof BitRef ref) out.add(ref);
            List<FlagExpr> kids = x.children();
            for (int i = kids.size() - 1; i >= 0; i--) todo.push(kids.get(i));
        }
    }
}

class ConstExpr extends FlagExpr {
    private final boolean value;

    ConstExpr(boolean value) { this.value = value; }

    boolean eval(Registers cur, Registers prev, Endianness e) {
        return value;
    }
}

class BitRef extends FlagExpr {
    final String reg;
    final int bit;
    final boolean prev;

    BitRef(String reg, int bit, boolean prev) {
        this.reg = reg;
        this.bit = bit;
        this.prev = prev;
    }

    boolean eval(Registers cur, Registers prevRegs, Endianness e) {
        Registers src = prev ? prevRegs : cur;
        return src.read(reg).getBit(bit, e);
    }
}

class NotExpr extends FlagExpr {
    private final FlagExpr inner;

    NotExpr(FlagExpr inner) { this.inner = inner; }

    boolean eval(Registers cur, Registers prev, Endianness e) {
        return !inner.eval(cur, prev, e);
    }

    List<FlagExpr> children() { return List.of(inner); }
}

/**
 * An operator chain t0 op t1 op t2 ... as one flat node: '&' and '|' applied
 * strictly left to right, in a loop, so a long chain can't overflow the stack.
 */
class ChainExpr extends FlagExpr {
    private final List<FlagExpr> terms;
    private final String ops;   // ops.charAt(i) combines the result so far with terms.get(i + 1)

    ChainExpr(List<FlagExpr> terms, String ops) {
        if (terms.size() != ops.length() + 1) {
            throw new IllegalArgumentException("Chain of " + terms.size() + " terms needs "
                    + (terms.size() - 1) + " operators, got " + ops.length());
        }
        this.terms = List.copyOf(terms);
        this.ops = ops;
    }

    boolean eval(Registers cur, Registers prev, Endianness e) {
        // A chain whose first term is itself a chain ("(a & b) | c", or one built pair by pair
        // with BinaryExpr) just continues it: walk down those first terms iteratively, then
        // apply each level's remaining terms from the innermost chain out.
        Deque<ChainExpr> outer = new ArrayDeque<>();
        ChainExpr c = this;
        while (c.terms.get(0) instanceof ChainExpr first) {
            outer.push(c);
            c = first;
        }
        boolean acc = c.terms.get(0).eval(cur, prev, e);
        while (true) {
            for (int i = 1; i < c.terms.size(); i++) {
                boolean v = c.terms.get(i).eval(cur, prev, e);
                acc = c.ops.charAt(i - 1) == '&' ? (acc & v) : (acc | v);
            }
            if (outer.isEmpty()) return acc;
            c = outer.pop();
        }
    }

    List<FlagExpr> children() { return terms; }
}

/** Two operands joined by '&' or '|'. Left-nested pairs evaluate iteratively; right-nested ones recurse. */
class BinaryExpr extends ChainExpr {
    BinaryExpr(char op, FlagExpr left, FlagExpr right) {
        super(List.of(left, right), String.valueOf(op));
    }
}

class FlagExprParser {

    private enum Kind { NOT, AND, OR, LPAREN, RPAREN, DOT, NUMBER, IDENT, EOF }

    private static class Token {
        final Kind kind;
        final String text;
        final int pos;

        Token(Kind kind, String text, int pos) {
            this.kind = kind;
            this.text = text;
            this.pos = pos;
        }
    }

    /** Deepest parenthesis nesting accepted; bounds parser and evaluator recursion. */
    private static final int MAX_DEPTH = 256;

    private final String src;
    private final List<Token> tokens;
    private int idx = 0;
    private int depth = 0;   // parentheses currently open

    private FlagExprParser(String src) {
        this.src = src;
        this.tokens = tokenize(src);
    }

    public static FlagExpr parse(String expression) {
        if (expression == null || expression.trim().isEmpty()) {
            throw new RuntimeException("Flag expression cannot be null or empty");
        }
        FlagExprParser p = new FlagExprParser(expression);
        FlagExpr e = p.parseExpr();
        if (p.peek().kind != Kind.EOF) {
            throw p.error("Unexpected '" + p.peek().text + "'");
        }
        return e;
    }

    private FlagExpr parseExpr() {
        FlagExpr first = parseUnary();
        if (peek().kind != Kind.AND && peek().kind != Kind.OR) return first;

        // The whole chain becomes one flat node, however long
        List<FlagExpr> terms = new ArrayList<>();
        StringBuilder ops = new StringBuilder();
        terms.add(first);
        while (peek().kind == Kind.AND || peek().kind == Kind.OR) {
            ops.append(next().kind == Kind.AND ? '&' : '|');
            terms.add(parseUnary());
        }
        return new ChainExpr(terms, ops.toString());
    }

    private FlagExpr parseUnary() {
        Token t = peek();
        switch (t.kind) {
            case NOT:
                // A run of '!' collapses to one NotExpr, or to none for an even count
                boolean negate = false;
                while (peek().kind == Kind.NOT) {
                    next();
                    negate = !negate;
                }
                FlagExpr operand = parseUnary();   // starts with no '!', so this recurses once
                return negate ? new NotExpr(operand) : operand;
            case LPAREN:
                if (depth == MAX_DEPTH) {
                    throw error(t, "Expression nested too deeply (max " + MAX_DEPTH + " levels)");
                }
                next();
                depth++;
                FlagExpr inner = parseExpr();
                expect(Kind.RPAREN, "')'");
                depth--;
                return inner;
            case NUMBER:
                next();
                if (t.text.equals("0")) return new ConstExpr(false);
                if (t.text.equals("1")) return new ConstExpr(true);
                throw error(t, "Constant must be 0 or 1, got " + t.text);
            case IDENT:
                return parseBitRef();
            default:
                throw error(t, t.kind == Kind.EOF ? "Unexpected end of expression" : "Unexpected '" + t.text + "'");
        }
    }

    private FlagExpr parseBitRef() {
        Token first = next();
        boolean prev = false;
        String reg = first.text;

        // "prev.REG.BIT" vs "REG.BIT" (a register may itself be named prev)
        if (first.text.equals("prev") && peek(1).kind == Kind.IDENT && peek().kind == Kind.DOT) {
            next();
            prev = true;
            reg = next().text;
        }

        expect(Kind.DOT, "'.' after register " + reg);
        Token bitTok = expect(Kind.NUMBER, "bit index after " + reg + ".");
        int bit;
        try {
            bit = Integer.parseInt(bitTok.text);
        } catch (NumberFormatException e) {   // only digits, so it is beyond int range
            throw error(bitTok, "Bit index too large: " + bitTok.text);
        }
        return new BitRef(reg, bit, prev);
    }

    private Token peek() { return peek(0); }

    private Token peek(int ahead) {
        int i = Math.min(idx + ahead, tokens.size() - 1);
        return tokens.get(i);
    }

    private Token next() {
        Token t = tokens.get(idx);
        if (t.kind != Kind.EOF) idx++;
        return t;
    }

    private Token expect(Kind kind, String what) {
        Token t = peek();
        if (t.kind != kind) {
            throw error(t, "Expected " + what);
        }
        return next();
    }

    private RuntimeException error(String msg) {
        return error(peek(), msg);
    }

    private RuntimeException error(Token t, String msg) {
        return new RuntimeException(msg + " at column " + (t.pos + 1) + " in \"" + src + "\"");
    }

    private static List<Token> tokenize(String s) {
        List<Token> out = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '!') {
                out.add(new Token(Kind.NOT, "!", i++));
            } else if (c == '&') {
                out.add(new Token(Kind.AND, "&", i++));
            } else if (c == '|') {
                out.add(new Token(Kind.OR, "|", i++));
            } else if (c == '(') {
                out.add(new Token(Kind.LPAREN, "(", i++));
            } else if (c == ')') {
                out.add(new Token(Kind.RPAREN, ")", i++));
            } else if (c == '.') {
                out.add(new Token(Kind.DOT, ".", i++));
            } else if (isAsciiDigit(c)) {
                // ASCII only, like YAML byte values: Integer.parseInt would also read other scripts' digits
                int start = i;
                while (i < s.length() && isAsciiDigit(s.charAt(i))) i++;
                out.add(new Token(Kind.NUMBER, s.substring(start, i), start));
            } else if (Character.isLetter(c) || c == '_') {
                int start = i;
                while (i < s.length() && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_')) i++;
                out.add(new Token(Kind.IDENT, s.substring(start, i), start));
            } else {
                throw new RuntimeException("Invalid character '" + c + "' at column " + (i + 1) + " in \"" + s + "\"");
            }
        }
        out.add(new Token(Kind.EOF, "", s.length()));
        return out;
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }
}
