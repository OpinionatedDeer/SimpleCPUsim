; Interrupts through the vector table at physical 00000H: entry n is at n * 4
; (offset, then segment). INT 21H pushes FLAGS, CS and IP and jumps to the handler;
; IRET pops them back. Dividing by zero is INT 0, with the pushed IP pointing
; after the DIV, so the handler returns to the next instruction.
        ORG 100H
        MOV SP, 1000H
        MOV WORD PTR [84H], DOUBLE   ; vector 21H (21H * 4 = 84H): offset
        MOV WORD PTR [86H], 0        ;   and segment
        MOV WORD PTR [0], DIVERR     ; vector 0 (divide error)
        MOV WORD PTR [2], 0
        MOV AX, 21
        INT 21H            ; AX = 42
        MOV CL, 0
        DIV CL             ; divide error: INT 0
        HLT

DOUBLE: ADD AX, AX
        IRET
DIVERR: MOV BX, 0DEADH
        IRET

;! AX=002AH BX=0DEADH SP=1000H [84H]=25H [85H]=01H halted
