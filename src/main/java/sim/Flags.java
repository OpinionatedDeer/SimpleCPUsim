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

    /** Check that every referenced register exists and every bit index fits. */
    public void validate(Registers regs) {
        List<BitRef> refs = new ArrayList<>();
        expr.collectRefs(refs);
        refs.add(new BitRef(targetReg, targetBit, false));

        for (BitRef ref : refs) {
            if (!regs.getRegisterNames().contains(ref.reg)) {
                throw new RuntimeException("Flag " + name + ": register not found: " + ref.reg);
            }
            int bits = regs.read(ref.reg).getSize() * 8;
            if (ref.bit >= bits) {
                throw new RuntimeException("Flag " + name + ": bit " + ref.bit
                        + " out of range for register " + ref.reg + " (" + bits + " bits)");
            }
        }
    }
}

abstract class FlagExpr {
    abstract boolean eval(Registers cur, Registers prev, Endianness e);

    void collectRefs(List<BitRef> out) {}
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

    void collectRefs(List<BitRef> out) {
        out.add(this);
    }
}

class NotExpr extends FlagExpr {
    private final FlagExpr inner;

    NotExpr(FlagExpr inner) { this.inner = inner; }

    boolean eval(Registers cur, Registers prev, Endianness e) {
        return !inner.eval(cur, prev, e);
    }

    void collectRefs(List<BitRef> out) {
        inner.collectRefs(out);
    }
}

class BinaryExpr extends FlagExpr {
    private final char op;
    private final FlagExpr left, right;

    BinaryExpr(char op, FlagExpr left, FlagExpr right) {
        this.op = op;
        this.left = left;
        this.right = right;
    }

    boolean eval(Registers cur, Registers prev, Endianness e) {
        boolean l = left.eval(cur, prev, e);
        boolean r = right.eval(cur, prev, e);
        return op == '&' ? (l & r) : (l | r);
    }

    void collectRefs(List<BitRef> out) {
        left.collectRefs(out);
        right.collectRefs(out);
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

    private final String src;
    private final List<Token> tokens;
    private int idx = 0;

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
        FlagExpr left = parseUnary();
        while (peek().kind == Kind.AND || peek().kind == Kind.OR) {
            char op = next().kind == Kind.AND ? '&' : '|';
            left = new BinaryExpr(op, left, parseUnary());
        }
        return left;
    }

    private FlagExpr parseUnary() {
        Token t = peek();
        switch (t.kind) {
            case NOT:
                next();
                return new NotExpr(parseUnary());
            case LPAREN:
                next();
                FlagExpr inner = parseExpr();
                expect(Kind.RPAREN, "')'");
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
        return new BitRef(reg, Integer.parseInt(bitTok.text), prev);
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
            } else if (Character.isDigit(c)) {
                int start = i;
                while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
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
}
