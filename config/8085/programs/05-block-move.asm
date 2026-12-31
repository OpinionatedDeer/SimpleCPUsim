; Copy a block of bytes: COUNT bytes from SRC to DST, with HL and DE as
; pointers (MOV A,M reads through HL, STAX D writes through DE).
COUNT   EQU 6

        ORG 0000H
        LXI H, SRC
        LXI D, DST
        MVI C, COUNT
COPY:   MOV A, M
        STAX D
        INX H
        INX D
        DCR C
        JNZ COPY
        HLT

        ORG 2000H
SRC:    DB 'SIM85!'
        ORG 2100H
DST:    DS COUNT

;! C=00H [2100H]=53H [2101H]=49H [2102H]=4DH [2103H]=38H [2104H]=35H [2105H]=21H halted
