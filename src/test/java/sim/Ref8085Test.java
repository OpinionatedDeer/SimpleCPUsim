package sim;

import sim.ref.I8085;

import static sim.Check.*;

/**
 * The 8085 reference emulator on its own, against worked examples of the Intel 8080/8085 Assembly Language
 * Programming Manual's instruction descriptions (recalled, not copied: check them against a scan, see
 * docs/cpu/8085.md) and hand-worked flag cases. The YAML 8085 is compared with this reference by Diff8085Test.
 */
public class Ref8085Test {

    /** A reference CPU with the program at 0 and the given A, flags. */
    private static I8085 run(int a, int f, int... program) {
        I8085 r = new I8085();
        for (int i = 0; i < program.length; i++) r.mem[i] = program[i];
        r.a = a;
        r.f = f;
        r.step();
        return r;
    }

    private static boolean flags(I8085 r, int expected, int mask) {
        return (r.f & mask) == expected;
    }

    private static final int SZAPC = I8085.S | I8085.Z | I8085.AC | I8085.P | I8085.CY;

    public static void main(String[] args) {
        System.out.println("=== Ref8085Test ===");

        // ADD D: 6CH + 2EH = 9AH; S=1 Z=0 AC=1 P=1 CY=0
        I8085 r = new I8085();
        r.mem[0] = 0x82;
        r.a = 0x6C;
        r.d = 0x2E;
        r.step();
        check("ADD D: 6C + 2E = 9A", r.a == 0x9A && flags(r, I8085.S | I8085.AC | I8085.P, SZAPC));

        // SUB A clears A: Z=1 P=1 CY=0 AC=1 (no borrow from bit 3)
        r = run(0x3E, 0, 0x97);
        check("SUB A: 0, Z P AC set, CY clear", r.a == 0 && flags(r, I8085.Z | I8085.P | I8085.AC, SZAPC));

        // SBB L: 04 - 02 - 1 = 01, CY=0, AC=1, P=0
        r = new I8085();
        r.mem[0] = 0x9D;
        r.a = 0x04;
        r.l = 0x02;
        r.f = I8085.CY;
        r.step();
        check("SBB L: 04 - 02 - 1 = 01", r.a == 0x01 && flags(r, I8085.AC, SZAPC));

        // CMP E: 0A vs 05 -> CY=0 Z=0; 02 vs 05 -> CY=1; E5 vs 05 -> CY=0
        r = new I8085();
        r.mem[0] = 0xBB;
        r.a = 0x0A;
        r.e = 0x05;
        r.step();
        check("CMP E: 0A > 05, CY 0, A unchanged", r.a == 0x0A && (r.f & (I8085.CY | I8085.Z)) == 0);
        r = new I8085();
        r.mem[0] = 0xBB;
        r.a = 0x02;
        r.e = 0x05;
        r.step();
        check("CMP E: 02 < 05, CY 1", (r.f & I8085.CY) != 0);
        r = new I8085();
        r.mem[0] = 0xBB;
        r.a = 0xE5;
        r.e = 0x05;
        r.step();
        check("CMP E: E5 vs 05 unsigned, CY 0", (r.f & I8085.CY) == 0);

        // DAA: 9BH -> 01H with CY=1 AC=1
        r = run(0x9B, 0, 0x27);
        check("DAA 9B -> 01, CY AC", r.a == 0x01 && flags(r, I8085.CY | I8085.AC, I8085.CY | I8085.AC));
        // BCD add 38 + 45 = 83: ADD gives 7D, DAA gives 83
        r = new I8085();
        r.mem[0] = 0x80;     // ADD B
        r.mem[1] = 0x27;     // DAA
        r.a = 0x38;
        r.b = 0x45;
        r.step();
        r.step();
        check("BCD 38 + 45 = 83", r.a == 0x83 && (r.f & I8085.CY) == 0);
        // 99 + 01: ADD gives 9A, DAA gives 00 with CY
        r = new I8085();
        r.mem[0] = 0xC6;     // ADI 01
        r.mem[1] = 0x01;
        r.mem[2] = 0x27;
        r.a = 0x99;
        r.step();
        r.step();
        check("BCD 99 + 01 = 00 carry 1", r.a == 0x00 && (r.f & (I8085.CY | I8085.Z)) == (I8085.CY | I8085.Z));

        // Rotates
        r = run(0xF2, 0, 0x07);
        check("RLC F2 -> E5, CY 1", r.a == 0xE5 && (r.f & I8085.CY) != 0);
        r = run(0xF2, 0, 0x0F);
        check("RRC F2 -> 79, CY 0", r.a == 0x79 && (r.f & I8085.CY) == 0);
        r = run(0xB5, 0, 0x17);
        check("RAL B5 (CY 0) -> 6A, CY 1", r.a == 0x6A && (r.f & I8085.CY) != 0);
        r = run(0x6A, I8085.CY, 0x1F);
        check("RAR 6A (CY 1) -> B5, CY 0", r.a == 0xB5 && (r.f & I8085.CY) == 0);
        check("rotates change only CY", run(0x00, 0xFE, 0x07).f == 0xFE);

        // Logic
        r = new I8085();
        r.mem[0] = 0xA1;     // ANA C
        r.a = 0xFC;
        r.c = 0x0F;
        r.f = I8085.CY;
        r.step();
        check("ANA C: FC & 0F = 0C, CY 0, AC 1 (8085)", r.a == 0x0C && flags(r, I8085.AC | I8085.P, SZAPC));
        r = new I8085();
        r.mem[0] = 0xB1;     // ORA C
        r.a = 0x33;
        r.c = 0x0F;
        r.step();
        check("ORA C: 33 | 0F = 3F, P (6 ones)", r.a == 0x3F && flags(r, I8085.P, SZAPC));
        r = run(0x5C, I8085.AC | I8085.CY, 0xAF);   // XRA A
        check("XRA A: 0, Z P, CY AC clear", r.a == 0 && flags(r, I8085.Z | I8085.P, SZAPC));

        // INR / DCR: CY untouched, AC from bit 3
        r = new I8085();
        r.mem[0] = 0x0C;     // INR C
        r.c = 0x99;
        r.f = I8085.CY;
        r.step();
        check("INR C: 99 -> 9A, CY kept", r.c == 0x9A && (r.f & I8085.CY) != 0 && (r.f & I8085.AC) == 0);
        r = new I8085();
        r.mem[0] = 0x0C;
        r.c = 0x0F;
        r.step();
        check("INR C: 0F -> 10, AC", r.c == 0x10 && (r.f & I8085.AC) != 0);
        r = new I8085();
        r.mem[0] = 0x0D;     // DCR C
        r.c = 0x10;
        r.step();
        check("DCR C: 10 -> 0F, borrow from bit 4: AC 0", r.c == 0x0F && (r.f & I8085.AC) == 0);
        r = new I8085();
        r.mem[0] = 0x0D;
        r.c = 0x01;
        r.step();
        check("DCR C: 01 -> 00, Z, AC 1", r.c == 0 && (r.f & (I8085.Z | I8085.AC)) == (I8085.Z | I8085.AC));

        // DAD B: A17B + 339F = D51A, CY 0
        r = new I8085();
        r.mem[0] = 0x09;
        r.b = 0x33;
        r.c = 0x9F;
        r.h = 0xA1;
        r.l = 0x7B;
        r.step();
        check("DAD B: A17B + 339F = D51A", r.hl() == 0xD51A && (r.f & I8085.CY) == 0);

        // XTHL: SP=10AD, HL=0B3C, [10AD]=F0 [10AE]=0D -> HL=0DF0, [10AD]=3C [10AE]=0B
        r = new I8085();
        r.mem[0] = 0xE3;
        r.sp = 0x10AD;
        r.h = 0x0B;
        r.l = 0x3C;
        r.mem[0x10AD] = 0xF0;
        r.mem[0x10AE] = 0x0D;
        r.step();
        check("XTHL", r.hl() == 0x0DF0 && r.mem[0x10AD] == 0x3C && r.mem[0x10AE] == 0x0B);

        // CALL / RET / PUSH PSW / POP PSW / RST
        r = new I8085();
        int[] prog = {0x31, 0x00, 0x20,   // LXI SP,2000H
                      0xCD, 0x10, 0x00,   // CALL 0010H
                      0x76};              // HLT
        for (int i = 0; i < prog.length; i++) r.mem[i] = prog[i];
        r.mem[0x10] = 0xF5;                // PUSH PSW
        r.mem[0x11] = 0xF1;                // POP PSW
        r.mem[0x12] = 0xC9;                // RET
        r.a = 0x1F;
        r.f = 0xD7;
        for (int i = 0; i < 6 && !r.halted; i++) r.step();
        check("CALL pushes the return address", r.mem[0x1FFF] == 0x00 && r.mem[0x1FFE] == 0x06);
        check("PUSH PSW stores A then F", r.mem[0x1FFD] == 0x1F && r.mem[0x1FFC] == 0xD7);
        check("POP PSW, RET, HLT", r.a == 0x1F && r.f == 0xD7 && r.sp == 0x2000 && r.halted && r.pc == 7);
        r = new I8085();
        r.mem[0] = 0xEF;    // RST 5
        r.sp = 0x100;
        r.step();
        check("RST 5 jumps to 28H", r.pc == 0x28 && r.mem[0xFE] == 0x01 && r.mem[0xFF] == 0x00);

        // Conditional jumps
        r = new I8085();
        r.mem[0] = 0xCA;    // JZ 1234H
        r.mem[1] = 0x34;
        r.mem[2] = 0x12;
        r.f = I8085.Z;
        r.step();
        check("JZ taken", r.pc == 0x1234);
        r = new I8085();
        r.mem[0] = 0xCA;
        r.mem[1] = 0x34;
        r.mem[2] = 0x12;
        r.step();
        check("JZ not taken", r.pc == 3);

        // RIM / SIM
        r = new I8085();
        r.mem[0] = 0x30;    // SIM
        r.mem[1] = 0xFB;    // EI
        r.mem[2] = 0x20;    // RIM
        r.a = 0xCD;         // SOD 1, SDE 1, MSE 1, masks 101
        r.step();
        r.step();
        r.step();
        check("SIM sets masks and SOD; RIM reads IE and masks", r.mask == 5 && r.sod == 1 && r.a == 0x0D);

        // Faults
        check("undocumented opcode is refused", throwsOn(() -> run(0, 0, 0x08)));
        check("reading unset memory is refused", throwsOn(() -> run(0, 0, 0x3A, 0x34, 0x12)));
        check("IN from an unset port is refused", throwsOn(() -> run(0, 0, 0xDB, 0x05)));

        finish("REF8085");
    }
}
