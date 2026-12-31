; First steps: 16-bit registers, their byte halves, an addition and a store.
; AX..DX are 16 bits; AL/AH are the low/high byte of AX (BL/BH of BX, ...).
; Memory is little-endian: a word is stored low byte first. CS = DS = 0 here,
; so an offset is also the physical address.
        ORG 100H
        MOV AX, 1234H
        MOV BL, 0FFH
        MOV BH, 01H        ; BX = 01FFH
        ADD AX, BX         ; AX = 1433H
        MOV [RESULT], AX   ; [200H] = 33H, [201H] = 14H
        INC AH             ; AX = 1533H
        HLT

        ORG 200H
RESULT: DS 2

;! AX=1533H BX=01FFH [200H]=33H [201H]=14H halted
