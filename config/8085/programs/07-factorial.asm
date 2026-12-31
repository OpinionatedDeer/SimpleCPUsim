; Recursive factorial with CALL, RET and the stack: A = C! (C <= 5 fits a byte).
; FACT saves C with PUSH B, calls itself for C-1, then multiplies by repeated
; addition. Watch SP and the return addresses on the stack.
        ORG 0000H
        LXI SP, 3000H   ; the stack grows down from 3000H
        MVI C, 5
        CALL FACT
        STA RESULT
        HLT

; A = C!  (uses B, D; keeps C)
FACT:   MOV A, C
        CPI 2
        JC ONE          ; C < 2: the answer is 1
        PUSH B          ; save C
        DCR C
        CALL FACT       ; A = (C-1)!
        POP B           ; C is back
        MOV D, A        ; A = D * C by adding D, C times
        MOV B, C
        XRA A
TIMES:  ADD D
        DCR B
        JNZ TIMES
        RET
ONE:    MVI A, 1
        RET

        ORG 2000H
RESULT: DS 1

;! A=78H C=05H SP=3000H [2000H]=78H halted
