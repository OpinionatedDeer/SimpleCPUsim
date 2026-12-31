package sim;

import java.util.List;

import static sim.Check.*;

/** The generic assembler: rules, classes, expressions, directives, label passes and errors. */
public class AssemblerTest {

    // An 8080-flavoured rule set plus 8086-flavoured alternatives (prefix, tails, short/near jumps)
    private static final String RULES = """
            assembler:
              space: 2
              classes:
                r: {B: 0, C: 1, D: 2, E: 3, H: 4, L: 5, M: 6, A: 7}
                rp: {B: 0, D: 1, H: 2, SP: 3}
                sreg: {ES: 0, CS: 1, SS: 2, DS: 3}
                mem:
                  - {match: "{s:sreg}:[{m:base}]", fields: {rm: m.rm, mod: m.mod}, tail: "m.tail", prefix: "0b001 s`2 0b110"}
                  - {match: "[{m:base}]", fields: {rm: m.rm, mod: m.mod}, tail: "m.tail"}
                base:
                  - {match: "BX", fields: {mod: 0, rm: 7}}
                  - {match: "BX+{d}", fields: {mod: 1, rm: 7}, tail: "d`8s"}
                  - {match: "BX-{d}", fields: {mod: 1, rm: 7}, tail: "(-d)`8s"}
                  - {match: "BX+{d}", fields: {mod: 2, rm: 7}, tail: "le(d`16)"}
                  - {match: "{a}", fields: {mod: 0, rm: 6}, tail: "le(a`16)"}
              rules:
                - "MOV {d:r},{s:r} => 0b01 d`3 s`3"
                - "MVI {d:r},{n} => 0b00 d`3 0b110 n`8"
                - "LXI {p:rp},{n} => 0b00 p`2 0b0001 le(n`16)"
                - "JMP {a} => 0xC3 le(a`16)"
                - "HLT => 0x76"
                - "RST {n} => 0b11 n`3u 0b111"
                - "JR {a} => 0xEB (a - $next)`8s"
                - "JR {a} => 0xE9 le((a - $next)`16)"
                - "LD {m:mem} => 0x8B m.mod`2 0b000 m.rm`3 m.tail"
            """;

    private static Assembler asm() {
        return AssemblerLoader.loadText(RULES);
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02X", x & 0xFF));
        return sb.toString();
    }

    /** All listing bytes in order, as hex. */
    private static String bytes(String src) {
        StringBuilder sb = new StringBuilder();
        for (Assembler.Listing l : asm().assemble(src).listing()) sb.append(hex(l.bytes()));
        return sb.toString();
    }

    private static String asmError(String src) {
        return errorOf(() -> asm().assemble(src));
    }

    public static void main(String[] args) {
        System.out.println("=== AssemblerTest ===");

        check("MOV B,C = 41", bytes("MOV B,C").equals("41"));
        check("case-insensitive mnemonics and registers", bytes("mov a , m").equals("7E"));
        check("MVI A,3Eh", bytes("MVI A, 3Eh").equals("3E3E"));
        check("LXI H,2050H little-endian", bytes("LXI H,2050H").equals("215020"));
        check("LXI SP with an expression", bytes("LXI SP, 0x1000 + 2*8").equals("311010"));
        check("number forms", bytes("DB 10, 0x10, 10H, 101B, 17Q, 'A', -1").equals("0A1010050F41FF"));
        check("DB string and DW", bytes("DB 'Hi'\nDW 1234H").equals("48693412"));
        check("RST 7 = FF", bytes("RST 7").equals("FF"));
        check("RST 8 doesn't fit 3 unsigned bits", asmError("RST 8") != null);

        // Labels, ORG, EQU, $, forward references
        Assembler.Program p = asm().assemble("""
                        ORG 100H
                START:  MVI A, COUNT   ; comment
                        JMP DONE
                COUNT   EQU 5
                DONE:   HLT
                HERE:   DW $
                """);
        check("forward label resolved", hex(p.listing().get(1).bytes()).equals("C30501"));
        check("EQU", hex(p.listing().get(0).bytes()).equals("3E05"));
        check("labels", p.symbols().get("START") == 0x100 && p.symbols().get("DONE") == 0x105
                && p.symbols().get("HERE") == 0x106);
        check("$ is the line's address", hex(p.listing().get(3).bytes()).equals("0601"));
        check("listing has line numbers and addresses",
                p.listing().get(1).line() == 3 && p.listing().get(1).address() == 0x102);
        check("cells: one byte per address", p.cells().size() == 8 && p.cells().get(0).address() == 0x100);

        // Short vs near: relaxation never shrinks back
        check("short jump backwards", bytes("X1: JR X1").equals("EBFE"));
        check("short jump forwards", bytes("JR X1\nX1: HLT").equals("EB0076"));
        String far = "JR X1\nDS 200\nX1: HLT";
        Assembler.Program fp = asm().assemble(far);
        check("near jump when out of short range", hex(fp.listing().get(0).bytes()).equals("E9C800"));
        check("label after a grown jump", fp.symbols().get("X1") == 203);

        // Alternative classes with fields, tails and a prefix
        check("[BX]", bytes("LD [BX]").equals("8B07"));
        check("[BX+5] uses disp8", bytes("LD [BX+5]").equals("8B4705"));
        check("[BX-2] uses signed disp8", bytes("LD [BX-2]").equals("8B47FE"));
        check("[BX+300] uses disp16", bytes("LD [BX+300]").equals("8B872C01"));
        check("[1234H] direct", bytes("LD [1234H]").equals("8B063412"));
        check("ES:[BX] has a segment prefix", bytes("LD ES:[BX]").equals("268B07"));
        check("register names are not symbols", asmError("LD [BX+SI]") != null);

        // DS and SPACE
        Assembler.Program sp = asm().assemble("DB 1\nDS 2\nSPACE 1\nORG 5\nDB 0x77");
        List<Assembler.Cell> cells = sp.cells();
        check("DS reserves zeroed cells", cells.size() == 4 && cells.get(2).bytes()[0] == 0);
        check("SPACE switches to another address width", cells.get(3).space() == 1 && cells.get(3).address() == 5);

        // Errors
        check("unknown mnemonic", has(asmError("FOO A"), "unknown instruction 'FOO'"));
        check("bad operands list forms", has(asmError("MOV A,Q"), "operands don't match any form of MOV: MOV {d:r},{s:r}") && !asmError("MOV A,Q").contains("=>"));
        check("error carries the line", errLine("NOP2\n") == 1 && errLine("HLT\nHLT\nMOV A,\n") == 3);
        check("undefined symbol", has(asmError("JMP NOWHERE"), "undefined symbol 'NOWHERE'"));
        check("duplicate label", has(asmError("A1: HLT\nA1: HLT"), "defined twice"));
        check("reserved word as label", has(asmError("MOV: HLT"), "reserved"));
        check("value out of range", has(asmError("MVI A, 300"), "out of range"));
        check("address outside the space", has(asmError("ORG 0FFFFH\nDW 1"), "outside the 2-byte address space"));
        check("overlapping code", has(asmError("ORG 0\nHLT\nORG 0\nHLT"), "written twice"));

        // Loader errors
        check("rules need =>", has(loadError("assembler: {space: 2, rules: [\"HLT 0x76\"]}"), "missing '=>'"));
        check("unknown class", has(loadError("assembler: {space: 2, rules: [\"MOV {d:q} => d`8\"]}"), "unknown class 'q'"));
        check("item needs a width", has(loadError("assembler: {space: 2, rules: [\"JMP {a} => a\"]}"), "needs a width"));
        check("space is required", has(loadError("assembler: {rules: [\"HLT => 0x76\"]}"), "missing 'space'"));
        check("unknown key", has(loadError("assembler: {space: 2, rule: []}"), "unknown key 'rule'"));

        // Multi-byte cells (a word-addressed machine)
        Assembler words = AssemblerLoader.loadText("assembler: {space: 1, cell: 2, rules: [\"LDA {a} => 0x1 a`12\"]}");
        Assembler.Program wp = words.assemble("LDA 5\nLDA L\nL: LDA 0");
        check("2-byte cells: one address per word", wp.symbols().get("L") == 2 && wp.cells().size() == 3
                && hex(wp.cells().get(1).bytes()).equals("1002"));

        // WebSession: assemble into a machine and run it
        String machine = """
                cpu: {pc: PC, spaces: {2: Memory, 1: Ports}}
                registers:
                  - {name: PC, size: 2}
                  - {name: IR, size: 0}
                  - {name: A, size: 1}
                  - {name: P, size: 1, hidden: true}
                microcode:
                  []: [{type: FetchNext, pc: PC, ir: IR}]
                  0x3C: [{type: IncReg, reg: A}, {type: ClearIR, ir: IR}]
                  0xDB: [{type: Load, addr: PC, dst: P}, {type: IncReg, reg: PC}, {type: Load, addr: P, dst: A},
                         {type: ClearIR, ir: IR}]
                  0x76: [{type: End}]
                assembler:
                  space: 2
                  rules: ["INR A => 0x3C", "IN {p} => 0xDB p`8", "HLT => 0x76"]
                """;
        WebSession s = new WebSession();
        check("machine with an assembler loads", s.load(machine).contains("\"ok\":true")
                && s.state().contains("\"hasAssembler\":true"));
        String res = s.assemble("ORG 0\nIN 7\nINR A\nHLT\nSPACE 1\nORG 7\nDB 41h");
        check("assemble ok with a listing", has(res, "\"ok\":true",
                "{\"line\":2,\"space\":2,\"address\":0,\"bytes\":[219,7]}",
                "{\"line\":7,\"space\":1,\"address\":7,\"bytes\":[65]}"));
        s.step(100);
        check("program ran: IN from port 7, INR", s.state().contains("\"name\":\"A\",\"declared\":1,\"bytes\":[66]"));
        s.reset();
        check("reset keeps the program", s.state().contains("[[0,0],[219]]"));
        check("assemble error: line and column", has(s.assemble("HLT\n  FOO"), "\"ok\":false",
                "unknown instruction 'FOO'", "\"line\":2", "\"column\":3"));
        check("a failed assemble keeps the program", s.state().contains("[[0,0],[219]]"));
        check("a space outside cpu.spaces is rejected", has(s.assemble("SPACE 3\nDB 1"), "3-byte address"));
        check("reassembling replaces the old program", s.assemble("HLT").contains("\"ok\":true")
                && !s.state().contains("[[0,1],[7]]"));
        check("assembler space must be a cpu space", has(errorOf(() -> MachineLoader.loadText(
                machine.replace("space: 2", "space: 3"))), "space 3 is not one of cpu.spaces"));
        WebSession bare = new WebSession();
        bare.load(machine.substring(0, machine.indexOf("assembler:")));
        check("no assembler section", has(bare.assemble("HLT"), "no 'assembler' section"));

        finish("ASSEMBLER");
    }

    private static int errLine(String src) {
        try {
            asm().assemble(src);
            return -1;
        } catch (Assembler.AsmError e) {
            return e.line();
        }
    }

    private static String loadError(String yaml) {
        return errorOf(() -> AssemblerLoader.loadText(yaml));
    }

    private static boolean has(String m, String... parts) {
        if (m == null) return false;
        for (String p : parts) if (!m.contains(p)) return false;
        return true;
    }
}
