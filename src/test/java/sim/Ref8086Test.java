package sim;

import sim.ref.I8086;

import static sim.Check.*;
import static sim.ref.I8086.*;

/**
 * The 8086 reference emulator on its own: hand-worked cases from the rules in Intel's 8086 Family User's Manual
 * (1979, chapter 2 instruction descriptions and table 2-21) and the project contract (docs/cpu/8086-contract.md).
 * The YAML 8086 is compared with this reference by Diff8086Test.
 */
public class Ref8086Test {

    /** A reference CPU with code at 0000:0100, stack at 0000:1000. */
    private static I8086 at(int... code) {
        I8086 r = new I8086();
        r.ip = 0x100;
        r.sp = 0x1000;
        r.pokeAt(0, 0x100, code);
        return r;
    }

    private static I8086 run(int... code) {
        I8086 r = at(code);
        r.step();
        return r;
    }

    /** The bits of FLAGS in mask equal expected. */
    private static boolean fl(I8086 r, int mask, int expected) {
        return (r.flags & mask) == expected;
    }

    private static boolean bad(int... code) {
        I8086 r = at(code);
        try {
            r.step();
            return false;
        } catch (I8086.BadOpcode e) {
            return r.ip == 0x100;
        }
    }

    private static String dis(int ip, int... code) {
        return I8086.disasm(code, ip);
    }

    public static void main(String[] args) {
        System.out.println("=== Ref8086Test ===");
        I8086 r;

        // ---- ADD / ADC / SUB / SBB / CMP flags at the boundaries
        r = at(0x04, 0xFF);                     // ADD AL, 0FFH
        r.ax = 0x0001;
        r.step();
        check("ADD AL: 01 + FF = 00, CF ZF AF PF", r.ax == 0 && fl(r, ARITH, CF | ZF | AF | PF) && r.undefined == 0);
        r = at(0x05, 0x01, 0x00);               // ADD AX, 0001H
        r.ax = 0x7FFF;
        r.step();
        check("ADD AX: 7FFF + 1 = 8000, OF SF AF PF", r.ax == 0x8000 && fl(r, ARITH, OF | SF | AF | PF));
        r = at(0x2C, 0x01);                     // SUB AL, 01H
        r.step();
        check("SUB AL: 00 - 1 = FF, CF SF AF PF", r.ax == 0xFF && fl(r, ARITH, CF | SF | AF | PF));
        r = at(0x2C, 0x01);
        r.ax = 0x80;
        r.step();
        check("SUB AL: 80 - 1 = 7F, OF AF (signed overflow)", r.ax == 0x7F && fl(r, ARITH, OF | AF));
        r = at(0x14, 0x00);                     // ADC AL, 0
        r.ax = 0xFF;
        r.flags |= CF;
        r.step();
        check("ADC AL: FF + 0 + CF = 00, CF ZF AF PF", r.ax == 0 && fl(r, ARITH, CF | ZF | AF | PF));
        r = at(0x1D, 0x00, 0x00);               // SBB AX, 0
        r.flags |= CF;
        r.step();
        check("SBB AX: 0000 - 0 - CF = FFFF, CF SF AF PF", r.ax == 0xFFFF && fl(r, ARITH, CF | SF | AF | PF));
        r = at(0x3C, 0x05);                     // CMP AL, 05H
        r.ax = 0x03;
        r.step();
        check("CMP AL: 03 vs 05, CF SF AF, AL kept", r.ax == 3 && fl(r, ARITH, CF | SF | AF));
        r = at(0x39, 0xD8);                     // CMP AX, BX
        r.ax = 0x8000;
        r.bx = 0x0001;
        r.step();
        check("CMP AX, BX: 8000 vs 0001, OF (signed less: SF != OF)", fl(r, ARITH, OF | AF | PF) && r.ax == 0x8000);
        r = at(0x01, 0x07);                     // ADD [BX], AX
        r.bx = 0x200;
        r.ax = 0x0102;
        r.poke(0x200, 0xFF, 0x00);
        r.step();
        check("ADD [BX], AX writes the word low byte first", r.peekWord(0, 0x200) == 0x0201
                && r.writes.contains(0x200) && r.writes.contains(0x201));

        // ---- INC / DEC keep CF, NEG
        r = at(0x40);                           // INC AX
        r.ax = 0xFFFF;
        r.flags |= CF;
        r.step();
        check("INC AX: FFFF -> 0, ZF AF PF, CF kept", r.ax == 0 && fl(r, ARITH, CF | ZF | AF | PF));
        r = at(0x48);                           // DEC AX
        r.ax = 0x8000;
        r.step();
        check("DEC AX: 8000 -> 7FFF, OF AF PF, CF kept clear", r.ax == 0x7FFF && fl(r, ARITH, OF | AF | PF));
        r = at(0xF6, 0xD8);                     // NEG AL
        r.step();
        check("NEG AL: 0 -> 0, CF clear", r.ax == 0 && fl(r, CF | ZF, ZF));
        r = at(0xF6, 0xD8);
        r.ax = 0x80;
        r.step();
        check("NEG AL: 80 -> 80, OF CF", r.ax == 0x80 && fl(r, OF | CF | SF, OF | CF | SF));
        r = at(0xF7, 0xD8);                     // NEG AX
        r.ax = 1;
        r.step();
        check("NEG AX: 1 -> FFFF, CF SF AF", r.ax == 0xFFFF && fl(r, ARITH, CF | SF | AF | PF));

        // ---- logic: CF OF cleared, AF undefined
        r = at(0x24, 0x0F);                     // AND AL, 0FH
        r.ax = 0xF0;
        r.flags |= CF | OF;
        r.step();
        check("AND AL: F0 & 0F = 0, ZF PF, CF OF cleared, AF undefined",
                r.ax == 0 && fl(r, OF | SF | ZF | PF | CF, ZF | PF) && r.undefined == AF);
        r = at(0x85, 0xD9);                     // TEST CX, BX
        r.bx = 0x8000;
        r.cx = 0x8001;
        r.step();
        check("TEST CX, BX: SF, operands kept", fl(r, SF | ZF, SF) && r.cx == 0x8001);

        // ---- decimal adjust (worked by hand from the descriptions)
        r = at(0x04, 0x35, 0x27);               // ADD AL, 35H; DAA
        r.ax = 0x79;
        r.step();
        r.step();
        check("DAA: 79 + 35 = 114 BCD (AL 14, CF AF)", r.ax == 0x14 && fl(r, CF | AF, CF | AF) && r.undefined == OF);
        r = at(0x04, 0x45, 0x27);
        r.ax = 0x38;
        r.step();
        r.step();
        check("DAA: 38 + 45 = 83 BCD, CF clear", r.ax == 0x83 && fl(r, CF, 0));
        r = at(0x2C, 0x38, 0x2F);               // SUB AL, 38H; DAS
        r.ax = 0x83;
        r.step();
        r.step();
        check("DAS: 83 - 38 = 45 BCD, CF clear", r.ax == 0x45 && fl(r, CF | AF, AF) && r.undefined == OF);
        r = at(0x2C, 0x45, 0x2F);
        r.ax = 0x38;
        r.step();
        r.step();
        check("DAS: 38 - 45 = 93 BCD with borrow (CF)", r.ax == 0x93 && fl(r, CF, CF));
        r = at(0x04, 0x35, 0x37);               // ADD AL, '5'; AAA
        r.ax = 0x39;
        r.step();
        r.step();
        check("AAA: '9' + '5' -> AX 0104, CF AF", r.ax == 0x0104 && fl(r, CF | AF, CF | AF)
                && r.undefined == (OF | SF | ZF | PF));
        r = run(0x37);
        check("AAA: no adjustment -> AL high nibble cleared, CF AF clear", r.ax == 0 && fl(r, CF | AF, 0));
        r = at(0x37);
        r.ax = 0x00FA;
        r.step();
        check("AAA (8086): AL FA -> AL 00, AH + 1 without a carry from AL", r.ax == 0x0100);
        r = at(0x2C, 0x35, 0x3F);               // SUB AL, '5'; AAS
        r.ax = 0x33;
        r.step();
        r.step();
        check("AAS: '3' - '5' -> AX FF08, CF AF", r.ax == 0xFF08 && fl(r, CF | AF, CF | AF));
        r = at(0xD4, 0x0A);                     // AAM
        r.ax = 63;
        r.step();
        check("AAM: 63 -> AH 6, AL 3, PF", r.ax == 0x0603 && fl(r, SF | ZF | PF, PF) && r.undefined == (AF | CF | OF));
        r = at(0xD5, 0x0A);                     // AAD
        r.ax = 0x0605;
        r.step();
        check("AAD: 0605 -> AX 0041", r.ax == 0x0041 && fl(r, SF | ZF | PF, PF));
        r = at(0xD4, 0x07);                     // AAM base 7 (any base)
        r.ax = 20;
        r.step();
        check("AAM 07H: 20 -> AH 2, AL 6", r.ax == 0x0206);

        // ---- MUL / IMUL
        r = at(0xF6, 0xE3);                     // MUL BL
        r.ax = 0x80;
        r.bx = 0x02;
        r.step();
        check("MUL BL: 80 * 2 = 0100, CF OF; SF ZF AF PF undefined",
                r.ax == 0x0100 && fl(r, CF | OF, CF | OF) && r.undefined == (SF | ZF | AF | PF));
        r = at(0xF6, 0xE3);
        r.ax = 0x10;
        r.bx = 0x0F;
        r.step();
        check("MUL BL: 10 * 0F = 00F0, CF OF clear", r.ax == 0xF0 && fl(r, CF | OF, 0));
        r = at(0xF7, 0xE1);                     // MUL CX
        r.ax = 0xFFFF;
        r.cx = 0xFFFF;
        r.step();
        check("MUL CX: FFFF * FFFF = FFFE:0001", r.dx == 0xFFFE && r.ax == 0x0001 && fl(r, CF | OF, CF | OF));
        r = at(0xF6, 0xEB);                     // IMUL BL
        r.ax = 0xFE;
        r.bx = 0x03;
        r.step();
        check("IMUL BL: -2 * 3 = -6 (FFFA), fits: CF OF clear", r.ax == 0xFFFA && fl(r, CF | OF, 0));
        r = at(0xF6, 0xEB);
        r.ax = 0x40;
        r.bx = 0x02;
        r.step();
        check("IMUL BL: 64 * 2 = 128 doesn't fit a byte: CF OF", r.ax == 0x0080 && fl(r, CF | OF, CF | OF));
        r = at(0xF7, 0xE9);                     // IMUL CX
        r.ax = 0xFFFF;
        r.cx = 0x8000;
        r.step();
        check("IMUL CX: -1 * -32768 = 32768 = 0000:8000, CF OF", r.dx == 0 && r.ax == 0x8000 && fl(r, CF | OF, CF | OF));
        r = at(0xF7, 0xE9);
        r.ax = 0xFFFF;
        r.cx = 0x0005;
        r.step();
        check("IMUL CX: -1 * 5 = FFFF:FFFB, CF OF clear", r.dx == 0xFFFF && r.ax == 0xFFFB && fl(r, CF | OF, 0));

        // ---- DIV / IDIV and divide errors
        r = at(0xF6, 0xF3);                     // DIV BL
        r.ax = 0x0101;
        r.bx = 0x10;
        r.step();
        check("DIV BL: 0101 / 10 = 10 rem 01, all arithmetic flags undefined",
                r.ax == 0x0110 && r.undefined == ARITH);
        r = at(0xF7, 0xF1);                     // DIV CX
        r.dx = 0x0001;
        r.ax = 0x0000;
        r.cx = 0x0002;
        r.step();
        check("DIV CX: 0001:0000 / 2 = 8000 rem 0", r.ax == 0x8000 && r.dx == 0);
        r = at(0xF6, 0xFB);                     // IDIV BL
        r.ax = 0xFFF9;
        r.bx = 0x02;
        r.step();
        check("IDIV BL: -7 / 2 = -3 rem -1 (truncates toward 0)", r.ax == 0xFFFD);
        r = at(0xF6, 0xFB);
        r.ax = 0xFF02;
        r.bx = 0x02;
        r.step();
        check("IDIV BL: -254 / 2 = -127 is allowed", r.ax == 0x0081 && r.ip == 0x102);
        r = at(0xF7, 0xF9);                     // IDIV CX
        r.poke(0, 0, 0, 0, 0);                  // vector 0 = 0000:0000
        r.dx = 0xFFFF;
        r.ax = 0x0001;
        r.cx = 0xFFFF;
        r.step();
        check("IDIV CX: -65535 / -1 = 65535 is a divide error", r.ip == 0 && r.ax == 0x0001 && r.dx == 0xFFFF);
        r = at(0xF7, 0xF9);
        r.dx = 0x0000;
        r.ax = 0x7FFF;
        r.cx = 0xFFFF;
        r.step();
        check("IDIV CX: 32767 / -1 = -32767 (8001H) rem 0", r.ax == 0x8001 && r.dx == 0 && r.ip == 0x102);

        // Divide error: INT 0, the IP pushed is the next instruction, registers keep their values
        r = at(0x2E, 0xF6, 0x37);               // DIV BYTE PTR CS:[BX]
        r.poke(0, 0x34, 0x12, 0x78, 0x56);      // vector 0 = 5678:1234
        r.ax = 0x1000;
        r.bx = 0x200;
        r.poke(0x200, 0x10);                     // 1000H / 10H = 100H: too big for AL
        r.flags = FIXED | IF | TF | CF;
        r.step();
        check("divide error: CS:IP from vector 0", r.cs == 0x5678 && r.ip == 0x1234);
        check("divide error: pushed IP is after the instruction, then CS, FLAGS",
                r.sp == 0x0FFA && r.peekWord(0, 0xFFA) == 0x0103 && r.peekWord(0, 0xFFC) == 0
                        && r.peekWord(0, 0xFFE) == (FIXED | IF | TF | CF));
        check("divide error: AX kept, IF TF cleared, arithmetic flags undefined (also in the pushed copy)",
                r.ax == 0x1000 && fl(r, IF | TF, 0) && r.undefined == ARITH
                        && r.undefinedBits.get(0xFFE) == (ARITH & 0xFF) && r.undefinedBits.get(0xFFF) == ARITH >> 8);
        r = at(0xF6, 0xF3);                     // DIV BL by 0
        r.poke(0, 0, 0x20, 0, 0);
        r.ax = 0x1234;
        r.step();
        check("DIV BL by 0: divide error, pushed IP 0102", r.ip == 0x2000 && r.peekWord(0, 0xFFA) == 0x102 && r.ax == 0x1234);
        r = at(0xF6, 0xFB);                     // IDIV BL: -256 / 2 = -128
        r.poke(0, 0, 0x20, 0, 0);
        r.ax = 0xFF00;
        r.bx = 0x02;
        r.step();
        check("IDIV BL: quotient -128 is a divide error on the 8086", r.ip == 0x2000 && r.ax == 0xFF00);
        r = at(0xF7, 0xF9);                     // IDIV CX: -65536 / 2 = -32768
        r.poke(0, 0, 0x20, 0, 0);
        r.dx = 0xFFFF;
        r.ax = 0x0000;
        r.cx = 0x0002;
        r.step();
        check("IDIV CX: quotient -32768 is a divide error on the 8086", r.ip == 0x2000 && r.dx == 0xFFFF && r.ax == 0);
        r = at(0xD4, 0x00);                     // AAM 0
        r.poke(0, 0, 0x20, 0, 0);
        r.ax = 0x0042;
        r.step();
        check("AAM base 0: divide error, pushed IP 0102", r.ip == 0x2000 && r.ax == 0x42 && r.peekWord(0, 0xFFA) == 0x102);

        // ---- string instructions with REP
        r = at(0xF3, 0xA4);                     // REP MOVSB
        r.cx = 3;
        r.si = 0x200;
        r.di = 0x300;
        r.poke(0x200, 0x11, 0x22, 0x33);
        r.step();
        check("REP MOVSB: 3 bytes, CX 0, SI DI advanced, one instruction",
                r.cx == 0 && r.si == 0x203 && r.di == 0x303 && r.ip == 0x102
                        && r.peek(0x300) == 0x11 && r.peek(0x301) == 0x22 && r.peek(0x302) == 0x33);
        r = at(0xF3, 0xA4);
        r.si = 0x200;
        r.step();
        check("REP MOVSB with CX 0 does nothing", r.si == 0x200 && r.writes.isEmpty() && r.ip == 0x102);
        r = at(0xFD, 0xF3, 0xA5);               // STD; REP MOVSW
        r.step();
        r.cx = 2;
        r.si = 0x202;
        r.di = 0x302;
        r.poke(0x200, 0xA1, 0xA2, 0xA3, 0xA4);
        r.step();
        check("STD; REP MOVSW: copies backwards by 2", r.si == 0x1FE && r.di == 0x2FE
                && r.peekWord(0, 0x300) == 0xA2A1 && r.peekWord(0, 0x302) == 0xA4A3);
        r = at(0xF3, 0xA6);                     // REPE CMPSB
        r.cx = 4;
        r.si = 0x200;
        r.di = 0x300;
        r.poke(0x200, 'A', 'B', 'C', 'D');
        r.poke(0x300, 'A', 'B', 'X', 'D');
        r.step();
        check("REPE CMPSB: stops after the first difference (CX 1, ZF 0)",
                r.cx == 1 && r.si == 0x203 && r.di == 0x303 && fl(r, ZF, 0));
        check("REPE CMPSB: flags of source - destination ('C' - 'X': CF)", fl(r, CF | SF, CF | SF));
        r = at(0xF2, 0xAE);                     // REPNE SCASB
        r.cx = 5;
        r.ax = 0x33;
        r.di = 0x300;
        r.poke(0x300, 0x11, 0x22, 0x33, 0x44, 0x55);
        r.step();
        check("REPNE SCASB: finds 33 at the third byte (CX 2, DI 303, ZF)", r.cx == 2 && r.di == 0x303 && fl(r, ZF, ZF));
        r = at(0xF3, 0xAE);                     // REPE SCASB over equal bytes
        r.cx = 3;
        r.ax = 0x55;
        r.di = 0x300;
        r.poke(0x300, 0x55, 0x55, 0x55, 0x00);
        r.step();
        check("REPE SCASB: all equal, runs CX down to 0", r.cx == 0 && r.di == 0x303 && fl(r, ZF, ZF));
        r = at(0x26, 0xAC);                     // ES: LODSB
        r.es = 0x0010;
        r.si = 0x0005;
        r.poke(0x105, 0x77);
        r.poke(0x005, 0x66);
        r.step();
        check("ES: LODSB reads ES:SI", r.ax == 0x77 && r.si == 6);
        r = at(0x26, 0xAA);                     // ES: STOSB still writes ES:DI
        r.ds = 0x0020;
        r.es = 0x0010;
        r.di = 0x0001;
        r.ax = 0x99;
        r.step();
        check("STOSB writes ES:DI (an override doesn't change it)", r.peek(0x101) == 0x99 && r.writes.equals(java.util.List.of(0x101)));
        r = at(0xF3, 0xAB);                     // REP STOSW with DI wrapping
        r.cx = 2;
        r.di = 0xFFFF;
        r.ax = 0xBEEF;
        r.step();
        check("REP STOSW: word at offset FFFF wraps within the segment", r.peek(0xFFFF) == 0xEF && r.peek(0x0000) == 0xBE
                && r.peek(0x0001) == 0xEF && r.di == 0x0003);

        // ---- 16-bit offsets wrap within the segment
        r = at(0xA1, 0xFF, 0xFF);               // MOV AX, [0FFFFH]
        r.ds = 0x1000;
        r.poke(0x1FFFF, 0x34);
        r.poke(0x10000, 0x12);
        r.poke(0x20000, 0x99);
        r.step();
        check("word at offset FFFF: high byte from offset 0 of the same segment", r.ax == 0x1234);
        r = at(0x8B, 0x47, 0x01);               // MOV AX, [BX+01H] with BX = FFFE
        r.bx = 0xFFFE;
        r.ds = 0x1000;
        r.poke(0x1FFFF, 0x34);
        r.poke(0x10000, 0x12);
        r.step();
        check("[BX+disp] wraps at 16 bits", r.ax == 0x1234);
        r = new I8086();
        r.cs = 0x0100;
        r.ip = 0xFFFF;
        r.pokeAt(0x0100, 0xFFFF, 0xB0);         // MOV AL, imm8 across the end of the segment
        r.pokeAt(0x0100, 0x0000, 0x5A);
        r.step();
        check("IP wraps within CS", r.ax == 0x5A && r.ip == 0x0001);
        r = at(0x50);                           // PUSH AX with SP = 0001: wraps
        r.sp = 0x0001;
        r.ax = 0xABCD;
        r.ss = 0x2000;
        r.step();
        check("PUSH wraps SP within SS", r.sp == 0xFFFF && r.peek(0x2FFFF) == 0xCD && r.peek(0x20000) == 0xAB);

        // ---- PUSH SP / POP SP
        r = run(0x54);
        check("PUSH SP pushes SP after the decrement", r.sp == 0x0FFE && r.peekWord(0, 0xFFE) == 0x0FFE);
        r = run(0xFF, 0xF4);
        check("PUSH SP via FF /6 the same", r.sp == 0x0FFE && r.peekWord(0, 0xFFE) == 0x0FFE);
        r = at(0x5C);
        r.poke(0x1000, 0x34, 0x12);
        r.step();
        check("POP SP loads the popped word", r.sp == 0x1234);
        r = at(0x8F, 0x06, 0x00, 0x03);         // POP WORD PTR [0300H]
        r.poke(0x1000, 0x34, 0x12);
        r.step();
        check("POP [mem]", r.peekWord(0, 0x300) == 0x1234 && r.sp == 0x1002);
        r = at(0xFF, 0x36, 0x00, 0x03);         // PUSH WORD PTR [0300H]
        r.poke(0x300, 0x78, 0x56);
        r.step();
        check("PUSH [mem]", r.peekWord(0, 0xFFE) == 0x5678 && r.sp == 0xFFE);
        r = at(0x8B, 0x46, 0x02);               // MOV AX, [BP+02H] defaults to SS
        r.bp = 0x10;
        r.ss = 0x0100;
        r.ds = 0x0200;
        r.poke(0x1012, 0x11, 0x22);
        r.poke(0x2012, 0x33, 0x44);
        r.step();
        check("[BP+d] uses SS", r.ax == 0x2211);
        r = at(0x3E, 0x8B, 0x46, 0x02);         // DS: override
        r.bp = 0x10;
        r.ss = 0x0100;
        r.ds = 0x0200;
        r.poke(0x1012, 0x11, 0x22);
        r.poke(0x2012, 0x33, 0x44);
        r.step();
        check("DS:[BP+d] override", r.ax == 0x4433);

        // ---- shifts and rotates by CL (whole CL, count 0 changes nothing)
        r = at(0xD2, 0xE0);                     // SHL AL, CL with CL = 0
        r.ax = 0x81;
        r.flags = FIXED | OF | CF | AF;
        r.step();
        check("SHL AL, CL with CL 0: nothing changes, flags included", r.ax == 0x81 && r.flags == (FIXED | OF | CF | AF)
                && r.undefined == 0);
        r = at(0xD2, 0xE0);
        r.ax = 0xFF;
        r.cx = 8;
        r.step();
        check("SHL AL, 8: 0, CF = old bit 0", r.ax == 0 && fl(r, CF | ZF, CF | ZF) && r.undefined == (OF | AF));
        r = at(0xD2, 0xE0);
        r.ax = 0xFF;
        r.cx = 9;
        r.step();
        check("SHL AL, 9: 0, CF 0 (no masking of CL)", r.ax == 0 && fl(r, CF | ZF, ZF));
        r = at(0xD3, 0xE8);                     // SHR AX, CL
        r.ax = 0x8001;
        r.cx = 16;
        r.step();
        check("SHR AX, 16: 0, CF = old bit 15", r.ax == 0 && fl(r, CF, CF));
        r = at(0xD3, 0xE8);
        r.ax = 0x8001;
        r.cx = 17;
        r.step();
        check("SHR AX, 17: 0, CF 0", r.ax == 0 && fl(r, CF, 0));
        r = at(0xD2, 0xF8);                     // SAR AL, CL
        r.ax = 0x80;
        r.cx = 0x14;
        r.step();
        check("SAR AL, 20: FF, CF 1", r.ax == 0xFF && fl(r, CF | SF, CF | SF));
        r = at(0xD2, 0xC0);                     // ROL AL, CL
        r.ax = 0x81;
        r.cx = 9;
        r.step();
        check("ROL AL, 9: 03, CF 1; only CF and OF change, OF undefined", r.ax == 0x03 && fl(r, CF, CF) && r.undefined == OF);
        r = at(0xD2, 0xD0);                     // RCL AL, CL: 9 bits through CF is the identity
        r.ax = 0x81;
        r.cx = 9;
        r.step();
        check("RCL AL, 9 is the identity", r.ax == 0x81 && fl(r, CF, 0));
        r = at(0xD3, 0xD8);                     // RCR AX, CL by 17
        r.ax = 0x1234;
        r.cx = 17;
        r.flags |= CF;
        r.step();
        check("RCR AX, 17 is the identity", r.ax == 0x1234 && fl(r, CF, CF));
        r = at(0xD0, 0xE0);                     // SHL AL, 1
        r.ax = 0x40;
        r.step();
        check("SHL AL, 1: 40 -> 80, OF (sign changed), AF undefined", r.ax == 0x80 && fl(r, OF | CF | SF, OF | SF)
                && r.undefined == AF);
        r = at(0xD0, 0xE8);                     // SHR AL, 1
        r.ax = 0x80;
        r.step();
        check("SHR AL, 1: 80 -> 40, OF = old sign", r.ax == 0x40 && fl(r, OF | CF, OF));
        r = at(0xD0, 0xF8);                     // SAR AL, 1
        r.ax = 0x81;
        r.step();
        check("SAR AL, 1: 81 -> C0, CF, OF 0", r.ax == 0xC0 && fl(r, OF | CF, CF));
        r = at(0xD0, 0xC8);                     // ROR AL, 1
        r.ax = 0x01;
        r.step();
        check("ROR AL, 1: 01 -> 80, CF, OF", r.ax == 0x80 && fl(r, OF | CF, OF | CF) && r.undefined == 0);
        r = at(0xD1, 0x27);                     // SHL WORD PTR [BX], 1
        r.bx = 0x200;
        r.poke(0x200, 0x01, 0x80);
        r.step();
        check("SHL WORD PTR [BX], 1: 8001 -> 0002, CF, OF", r.peekWord(0, 0x200) == 0x0002 && fl(r, CF | OF, CF | OF));

        // ---- INT / INTO / IRET
        r = at(0xCD, 0x21);                     // INT 21H
        r.poke(0x84, 0x00, 0x50, 0x00, 0x02);   // vector 21H = 0200:5000
        r.cs = 0;
        r.flags = FIXED | IF | TF | ZF;
        r.step();
        check("INT 21H: CS:IP from 84H, pushes FLAGS CS IP, clears IF TF",
                r.cs == 0x0200 && r.ip == 0x5000 && r.sp == 0x0FFA && r.peekWord(0, 0xFFE) == (FIXED | IF | TF | ZF)
                        && r.peekWord(0, 0xFFC) == 0 && r.peekWord(0, 0xFFA) == 0x0102 && r.flags == (FIXED | ZF));
        r.pokeAt(0x0200, 0x5000, 0xCF);         // IRET
        r.step();
        check("IRET restores IP, CS, FLAGS", r.cs == 0 && r.ip == 0x0102 && r.sp == 0x1000 && r.flags == (FIXED | IF | TF | ZF));
        r = at(0xCC);                           // INT 3
        r.poke(0x0C, 0x11, 0x11, 0x22, 0x22);
        r.step();
        check("INT 3 (CC): vector 0CH, pushed IP 0101", r.ip == 0x1111 && r.cs == 0x2222 && r.peekWord(0, 0xFFA) == 0x101);
        r = run(0xCE);
        check("INTO with OF 0 does nothing", r.ip == 0x101 && r.sp == 0x1000);
        r = at(0xCE);
        r.poke(0x10, 0x33, 0x33, 0x44, 0x44);
        r.flags |= OF;
        r.step();
        check("INTO with OF 1: vector 10H", r.ip == 0x3333 && r.cs == 0x4444);

        // ---- far and near CALL / RET
        r = at(0x9A, 0x00, 0x20, 0x00, 0x30);   // CALL 3000H:2000H
        r.step();
        check("CALL far: pushes CS then IP", r.cs == 0x3000 && r.ip == 0x2000 && r.sp == 0x0FFC
                && r.peekWord(0, 0xFFE) == 0 && r.peekWord(0, 0xFFC) == 0x0105);
        r.pokeAt(0x3000, 0x2000, 0xCA, 0x04, 0x00);     // RETF 4
        r.step();
        check("RETF 4: IP, CS, then SP + 4", r.cs == 0 && r.ip == 0x0105 && r.sp == 0x1004);
        r = at(0xE8, 0xFD, 0xFF);               // CALL 0100H (rel -3)
        r.step();
        check("CALL near rel16", r.ip == 0x100 && r.peekWord(0, 0xFFE) == 0x103 && r.sp == 0xFFE);
        r = at(0xC2, 0x02, 0x00);               // RET 2
        r.poke(0x1000, 0x00, 0x04);
        r.step();
        check("RET 2", r.ip == 0x400 && r.sp == 0x1004);
        r = at(0xFF, 0x1F);                     // CALL DWORD PTR [BX]
        r.bx = 0x200;
        r.poke(0x200, 0x34, 0x12, 0x78, 0x56);
        r.step();
        check("CALL DWORD PTR [BX]", r.ip == 0x1234 && r.cs == 0x5678 && r.peekWord(0, 0xFFC) == 0x102);
        r = at(0xFF, 0xE3);                     // JMP BX
        r.bx = 0x4321;
        r.step();
        check("JMP BX", r.ip == 0x4321);
        r = at(0xEA, 0x05, 0x00, 0x34, 0x12);   // JMP 1234H:0005H
        r.step();
        check("JMP far direct", r.ip == 5 && r.cs == 0x1234);
        r = at(0x74, 0xFE);                     // JZ $
        r.flags |= ZF;
        r.step();
        check("JZ -2 taken", r.ip == 0x100);
        r = at(0x7C, 0x10);                     // JL
        r.flags |= OF;
        r.step();
        check("JL taken when SF != OF", r.ip == 0x112);
        r = at(0xE2, 0xFE);                     // LOOP $
        r.cx = 1;
        r.step();
        check("LOOP: CX 1 -> 0, falls through", r.cx == 0 && r.ip == 0x102);
        r = at(0xE1, 0x10);                     // LOOPZ
        r.cx = 5;
        r.step();
        check("LOOPZ with ZF 0 falls through (CX still decremented)", r.cx == 4 && r.ip == 0x102);
        r = at(0xE3, 0x10);                     // JCXZ
        r.step();
        check("JCXZ taken with CX 0", r.ip == 0x112);

        // ---- LDS / LES / LEA / XLAT
        r = at(0xC5, 0x37);                     // LDS SI, [BX]
        r.bx = 0x200;
        r.poke(0x200, 0x34, 0x12, 0x78, 0x56);
        r.step();
        check("LDS SI, [BX]", r.si == 0x1234 && r.ds == 0x5678);
        r = at(0xC4, 0x7F, 0x02);               // LES DI, [BX+02H]
        r.bx = 0x1FE;
        r.poke(0x200, 0x34, 0x12, 0x78, 0x56);
        r.step();
        check("LES DI, [BX+02H]", r.di == 0x1234 && r.es == 0x5678);
        r = at(0xC5, 0x36, 0xFE, 0xFF);         // LDS SI, [0FFFEH]: the segment word wraps to offset 0
        r.ds = 0x1000;
        r.poke(0x1FFFE, 0x34, 0x12);
        r.poke(0x10000, 0x78, 0x56);
        r.step();
        check("LDS at offset FFFE takes the segment from offset 0", r.si == 0x1234 && r.ds == 0x5678);
        r = at(0x8D, 0x70, 0xFF);               // LEA SI, [BX+SI-01H]
        r.bx = 0x10;
        r.si = 0x01;
        r.step();
        check("LEA: offset only", r.si == 0x10);
        r = at(0xD7);                           // XLAT
        r.bx = 0x200;
        r.ax = 0x03;
        r.poke(0x203, 0x99);
        r.step();
        check("XLAT", r.ax == 0x99);
        r = at(0x26, 0xD7);                     // ES: XLAT
        r.es = 0x0010;
        r.bx = 0x200;
        r.ax = 0x03;
        r.poke(0x303, 0x77);
        r.step();
        check("ES: XLAT", r.ax == 0x77);

        // ---- I/O
        r = at(0xE7, 0x40);                     // OUT 40H, AX
        r.ax = 0x1234;
        r.step();
        check("OUT 40H, AX: low byte to 40H, high to 41H", r.port[0x40] == 0x34 && r.port[0x41] == 0x12
                && r.portWrites.equals(java.util.List.of(0x40, 0x41)));
        r = at(0xED);                           // IN AX, DX
        r.dx = 0xFFFF;
        r.port[0xFFFF] = 0xCD;
        r.port[0x0000] = 0xAB;
        r.step();
        check("IN AX, DX at FFFFH: high byte from port 0", r.ax == 0xABCD);
        r = at(0xE4, 0x12);                     // IN AL, 12H
        r.ax = 0xFF00;
        r.port[0x12] = 0x5A;
        r.step();
        check("IN AL, 12H", r.ax == 0xFF5A);
        r = at(0xEE);                           // OUT DX, AL
        r.dx = 0x3F8;
        r.ax = 0x41;
        r.step();
        check("OUT DX, AL to a 16-bit port", r.port[0x3F8] == 0x41);

        // ---- FLAGS fixed bits, POPF / SAHF / LAHF / PUSHF
        r = at(0x9D);                           // POPF 0000
        r.poke(0x1000, 0x00, 0x00);
        r.step();
        check("POPF 0000 -> F002 (fixed bits)", r.flags == 0xF002);
        r = at(0x9D);
        r.poke(0x1000, 0xFF, 0xFF);
        r.step();
        check("POPF FFFF -> FFD7", r.flags == 0xFFD7);
        r = at(0x9E);                           // SAHF
        r.ax = 0xFF00;
        r.step();
        check("SAHF FF: SF ZF AF PF CF set, others kept", r.flags == (FIXED | SF | ZF | AF | PF | CF));
        r = run(0x9F);                          // LAHF
        check("LAHF after reset: AH 02", r.ax == 0x0200);
        r = run(0x9C);                          // PUSHF
        check("PUSHF after reset pushes F002", r.peekWord(0, 0xFFE) == 0xF002);
        r = at(0x86, 0x07);                     // XCHG [BX], AL
        r.bx = 0x200;
        r.ax = 0x11;
        r.poke(0x200, 0x22);
        r.step();
        check("XCHG [BX], AL", r.ax == 0x22 && r.peek(0x200) == 0x11);
        r = at(0x98);                           // CBW
        r.ax = 0x0080;
        r.step();
        check("CBW", r.ax == 0xFF80);
        r = at(0x99);                           // CWD
        r.ax = 0x8000;
        r.step();
        check("CWD", r.dx == 0xFFFF);
        r = at(0x8E, 0xD8);                     // MOV DS, AX
        r.ax = 0x1234;
        r.step();
        check("MOV DS, AX", r.ds == 0x1234);
        r = run(0xF4);
        check("HLT halts with IP after it", r.halted && r.ip == 0x101);
        r = at(0xD8, 0x87, 0x34, 0x12);         // ESC with disp16: decodes, does nothing
        r.step();
        check("ESC decodes its ModR/M and displacement and does nothing", r.ip == 0x104 && r.writes.isEmpty());
        r = run(0xF0, 0x90);
        check("LOCK NOP: one instruction", r.ip == 0x102 && !r.unspecified);
        r = run(0xF3, 0x90);
        check("REP before a non-string instruction is flagged unspecified", r.ip == 0x102 && r.unspecified);

        // ---- 82 and 83 forms (all documented by the contract)
        r = at(0x82, 0xC8, 0x0F);               // OR AL, 0FH via 82
        r.ax = 0xF0;
        r.step();
        check("82 /1: OR AL, 0FH", r.ax == 0xFF);
        r = at(0x83, 0xE0, 0xF0);               // AND AX, 0FFF0H (sign-extended)
        r.ax = 0x1234;
        r.step();
        check("83 /4: AND AX, sign-extended F0 -> FFF0", r.ax == 0x1230);

        // ---- undocumented forms (contract section 3)
        check("0F faults", bad(0x0F));
        check("60, 6F faults", bad(0x60) && bad(0x6F));
        check("C0 C1 C8 C9 D6 F1 fault", bad(0xC0, 0, 0) && bad(0xC1, 0, 0) && bad(0xC8, 0, 0, 0) && bad(0xC9)
                && bad(0xD6) && bad(0xF1));
        check("8C /4, 8E /1 (MOV CS), 8E /4 fault", bad(0x8C, 0xE0) && bad(0x8E, 0xC8) && bad(0x8E, 0xE0));
        check("8F /1, C6 /1, C7 /7 fault", bad(0x8F, 0xC8) && bad(0xC6, 0x08, 0) && bad(0xC7, 0xF8, 0, 0));
        check("D0-D3 /6 fault", bad(0xD0, 0xF0) && bad(0xD1, 0x30) && bad(0xD2, 0xF0) && bad(0xD3, 0x37));
        check("F6 /1, F7 /1, FE /2..7, FF /7 fault", bad(0xF6, 0xC8, 0) && bad(0xF7, 0x0F, 0, 0) && bad(0xFE, 0xD0)
                && bad(0xFE, 0x3F) && bad(0xFF, 0xF8));
        check("FF /3 /5 with mod 11, C4 C5 8D with mod 11 fault", bad(0xFF, 0xD8) && bad(0xFF, 0xE8)
                && bad(0xC4, 0xC0) && bad(0xC5, 0xC0) && bad(0x8D, 0xC0));
        check("a prefix before an undocumented opcode faults too", bad(0x26, 0x0F) && bad(0xF3, 0x66));
        check("an unset read throws UnsetRead without a background", throwsOn(() -> at(0xA0, 0x00, 0x30).step()));

        // ---- disassembly (contract section 4 syntax)
        check("dis ADD AX, BX (01 and 03)", dis(0, 0x01, 0xD8).equals("ADD AX, BX") && dis(0, 0x03, 0xC3).equals("ADD AX, BX"));
        check("dis [BP-02H] from disp8 and disp16", dis(0, 0x8B, 0x46, 0xFE).equals("MOV AX, [BP-02H]")
                && dis(0, 0x8B, 0x86, 0xFE, 0xFF).equals("MOV AX, [BP-02H]"));
        check("dis [BX+1234H], [BP] (disp8 0), [1234H]", dis(0, 0x8B, 0x87, 0x34, 0x12).equals("MOV AX, [BX+1234H]")
                && dis(0, 0x8B, 0x46, 0x00).equals("MOV AX, [BP]") && dis(0, 0x8B, 0x06, 0x34, 0x12).equals("MOV AX, [1234H]"));
        check("dis disp16 8000H and 0FF7FH unsigned", dis(0, 0x8B, 0x87, 0x00, 0x80).equals("MOV AX, [BX+8000H]")
                && dis(0, 0x8B, 0x87, 0x7F, 0xFF).equals("MOV AX, [BX+0FF7FH]") && dis(0, 0x8B, 0x47, 0x80).equals("MOV AX, [BX-80H]"));
        check("dis segment override in the operand", dis(0, 0x26, 0x8B, 0x07).equals("MOV AX, ES:[BX]")
                && dis(0, 0x2E, 0xFE, 0x07).equals("INC BYTE PTR CS:[BX]"));
        check("dis BYTE PTR / WORD PTR", dis(0, 0xC6, 0x07, 0x05).equals("MOV BYTE PTR [BX], 05H")
                && dis(0, 0xC7, 0x07, 0x34, 0x12).equals("MOV WORD PTR [BX], 1234H")
                && dis(0, 0x80, 0x3E, 0x34, 0x12, 0xFF).equals("CMP BYTE PTR [1234H], 0FFH")
                && dis(0, 0x83, 0xC0, 0xFE).equals("ADD AX, 0FFFEH"));
        check("dis indirect jumps and calls", dis(0, 0xFF, 0x26, 0x34, 0x12).equals("JMP WORD PTR [1234H]")
                && dis(0, 0xFF, 0x2F).equals("JMP DWORD PTR [BX]") && dis(0, 0xFF, 0xD3).equals("CALL BX")
                && dis(0, 0xFF, 0x1F).equals("CALL DWORD PTR [BX]"));
        check("dis JMP SHORT / NEAR, CALL, Jcc targets", dis(0x100, 0xEB, 0x03).equals("JMP SHORT 0105H")
                && dis(0x100, 0xE9, 0x02, 0x00).equals("JMP NEAR 0105H") && dis(0x100, 0xE8, 0x02, 0x00).equals("CALL 0105H")
                && dis(0x100, 0x74, 0xFE).equals("JZ 0100H") && dis(0x100, 0xE2, 0xFE).equals("LOOP 0100H"));
        check("dis far direct", dis(0, 0xEA, 0x05, 0x00, 0x34, 0x12).equals("JMP 1234H:0005H")
                && dis(0, 0x9A, 0x00, 0x00, 0x00, 0xF0).equals("CALL 0F000H:0000H"));
        check("dis INT 3 / INT 03H", dis(0, 0xCC).equals("INT 3") && dis(0, 0xCD, 0x03).equals("INT 03H"));
        check("dis REP / REPE / REPNE", dis(0, 0xF3, 0xA4).equals("REP MOVSB") && dis(0, 0xF3, 0xA6).equals("REPE CMPSB")
                && dis(0, 0xF2, 0xAE).equals("REPNE SCASB"));
        check("dis shifts", dis(0, 0xD1, 0xE0).equals("SHL AX, 1") && dis(0, 0xD3, 0x2F).equals("SHR WORD PTR [BX], CL"));
        check("dis I/O", dis(0, 0xE4, 0x12).equals("IN AL, 12H") && dis(0, 0xEF).equals("OUT DX, AX")
                && dis(0, 0xE6, 0xFF).equals("OUT 0FFH, AL"));
        check("dis LDS / LEA", dis(0, 0xC5, 0x37).equals("LDS SI, [BX]") && dis(0, 0x8D, 0x74, 0x04).equals("LEA SI, [SI+04H]"));
        check("dis XCHG / TEST register pairs in a fixed order", dis(0, 0x87, 0xCB).equals("XCHG CX, BX")
                && dis(0, 0x87, 0xD9).equals("XCHG CX, BX") && dis(0, 0x93).equals("XCHG AX, BX")
                && dis(0, 0x85, 0xD9).equals("TEST CX, BX") && dis(0, 0x86, 0x07).equals("XCHG [BX], AL"));
        check("dis AAM / DIV / IDIV / RET n / LOCK", dis(0, 0xD4, 0x0A).equals("AAM") && dis(0, 0xF6, 0xF3).equals("DIV BL")
                && dis(0, 0xF7, 0x3F).equals("IDIV WORD PTR [BX]") && dis(0, 0xC2, 0x04, 0x00).equals("RET 0004H")
                && dis(0, 0xF0, 0x01, 0x07).equals("LOCK ADD [BX], AX"));
        check("dis MOV segment registers", dis(0, 0x8C, 0xD8).equals("MOV AX, DS") && dis(0, 0x8E, 0x07).equals("MOV ES, [BX]")
                && dis(0, 0xA2, 0x34, 0x12).equals("MOV [1234H], AL") && dis(0, 0x26, 0xA1, 0x00, 0x00).equals("MOV AX, ES:[0000H]"));
        check("lengths", I8086.length(new int[]{0x8B, 0x87, 0x34, 0x12, 0, 0}) == 4
                && I8086.length(new int[]{0x26, 0x80, 0x3E, 0x34, 0x12, 0xFF, 0}) == 6
                && I8086.length(new int[]{0xF7, 0x06, 0x34, 0x12, 0x78, 0x56}) == 6
                && I8086.length(new int[]{0x9A, 0, 0, 0, 0}) == 5 && I8086.length(new int[]{0xD8, 0xC0}) == 2);
        check("disasm of an undocumented form throws", throwsOn(() -> I8086.disasm(new int[]{0xFF, 0xF8}, 0))
                && throwsOn(() -> I8086.disasm(new int[]{0x0F}, 0)));

        finish("REF8086");
    }
}
