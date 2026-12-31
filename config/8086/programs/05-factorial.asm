; Recursive factorial with CALL, RET and the stack: AX = CX! for CX = 6.
; FACT saves CX with PUSH, calls itself for CX - 1, then multiplies. CALL pushes
; the return IP at SS:SP (SP goes down by 2); watch SP and the stack memory.
        ORG 100H
        MOV SP, 1000H      ; stack at SS:1000H (SS = 0), growing down
        MOV CX, 6
        CALL FACT          ; AX = 6! = 720 = 02D0H
        MOV [RESULT], AX
        HLT

; AX = CX! (changes DX; keeps CX)
FACT:   CMP CX, 1
        JA RECURSE
        MOV AX, 1          ; 0! = 1! = 1
        RET
RECURSE:
        PUSH CX
        DEC CX
        CALL FACT          ; AX = (CX - 1)!
        POP CX
        MUL CX             ; DX:AX = AX * CX
        RET

        ORG 200H
RESULT: DS 2

;! AX=02D0H CX=6 SP=1000H [200H]=0D0H [201H]=02H halted
