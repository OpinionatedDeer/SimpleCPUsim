; MUL, DIV, IMUL and IDIV. Word forms use DX:AX: MUL BX gives DX:AX = AX * BX,
; DIV CX divides DX:AX by CX (quotient in AX, remainder in DX). Byte forms use
; AX = AL * r8 and AX / r8 (AL = quotient, AH = remainder). The microcode runs a
; shift-and-add or shift-and-subtract loop: step by micro-op to watch MA, MQ, MP or DN.
        ORG 100H
        MOV AX, 1234H
        MOV BX, 0100H
        MUL BX             ; DX:AX = 0012H:3400H
        MOV [PROD], AX
        MOV [PROD+2], DX
        MOV CX, 1000H
        DIV CX             ; 00123400H / 1000H: AX = 0123H, DX = 0400H
        MOV [QUOT], AX
        MOV [REMD], DX
        MOV AX, -100
        MOV BL, 7
        IDIV BL            ; -100 / 7: AL = -14 (F2H), AH = -2 (FEH)
        MOV [SQR], AX
        MOV AL, -5
        MOV CL, 6
        IMUL CL            ; AX = -30 = FFE2H
        HLT

        ORG 200H
PROD:   DS 4
QUOT:   DS 2
REMD:   DS 2
SQR:    DS 2

;! [200H]=00H [201H]=34H [202H]=12H [203H]=00H [204H]=23H [205H]=01H [206H]=00H [207H]=04H
;! [208H]=0F2H [209H]=0FEH AX=0FFE2H halted
