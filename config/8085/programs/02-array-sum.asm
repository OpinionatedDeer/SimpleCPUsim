; Sum of an array: adds COUNT bytes from DATA into a 16-bit result
; (RESULT = low byte, RESULT+1 = high byte). Shows a loop with JNC/JNZ.
COUNT   EQU 5

        ORG 0000H
        LXI H, DATA     ; HL points at the first byte
        MVI C, COUNT    ; C = bytes left
        MVI B, 00H      ; B = high byte of the sum
        XRA A           ; A = low byte of the sum (and CY = 0)
LOOP:   ADD M           ; A = A + memory[HL]
        JNC NOCARRY
        INR B           ; a carry goes into the high byte
NOCARRY: INX H
        DCR C
        JNZ LOOP
        STA RESULT
        MOV A, B
        STA RESULT+1
        HLT

        ORG 2050H
DATA:   DB 0F0H, 25H, 80H, 11H, 07H
RESULT: DS 2

;! A=01H B=01H [2055H]=0ADH [2056H]=01H halted
