; First steps: load, add and store. Step it one micro-op at a time to see the
; fetch list, then the instruction's own list, with the hidden registers at work.
        ORG 0000H
        MVI A, 25H      ; A = 25H
        MVI B, 17H      ; B = 17H
        ADD B           ; A = A + B = 3CH (watch TMP and the flags)
        STA 2000H       ; memory[2000H] = A
        INR A           ; A = 3DH
        MOV C, A        ; C = A
        HLT

;! A=3DH B=17H C=3DH [2000H]=3CH halted
