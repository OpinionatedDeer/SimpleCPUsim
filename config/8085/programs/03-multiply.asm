; 8-bit x 8-bit = 16-bit multiplication by shift and add.
; HL = MPCAND * MPLIER: for each of the 8 multiplier bits (top bit first)
; double HL, and add the multiplicand when the bit is 1.
        ORG 0000H
        LDA MPCAND
        MOV E, A
        MVI D, 00H      ; DE = multiplicand
        LDA MPLIER      ; A = multiplier
        LXI H, 0000H    ; HL = product
        MVI B, 8        ; 8 bits
NEXT:   DAD H           ; HL = HL * 2
        RAL             ; next multiplier bit into CY
        JNC SKIP
        DAD D           ; bit was 1: HL = HL + multiplicand
SKIP:   DCR B
        JNZ NEXT
        SHLD PRODUCT    ; PRODUCT = L, PRODUCT+1 = H
        HLT

        ORG 2000H
MPCAND: DB 200          ; 200 * 45 = 9000 = 2328H
MPLIER: DB 45
PRODUCT: DS 2

;! H=23H L=28H [2002H]=28H [2003H]=23H halted
