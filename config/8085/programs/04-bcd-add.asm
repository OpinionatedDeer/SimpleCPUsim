; Add two 4-digit BCD numbers: 1234 + 5678 = 6912.
; Each byte holds two decimal digits, low byte first. DAA turns the
; binary sum of two BCD bytes back into BCD and sets CY for the next byte.
        ORG 0000H
        LDA NUM1
        MOV B, A
        LDA NUM2
        ADD B           ; 34H + 78H = 0ACH (binary)
        DAA             ; -> 12H, CY = 1 (decimal 34 + 78 = 112)
        STA SUM
        LDA NUM1+1      ; LDA and MOV leave CY alone
        MOV B, A
        LDA NUM2+1
        ADC B           ; 12H + 56H + CY = 69H
        DAA             ; -> 69H, CY = 0
        STA SUM+1
        HLT

        ORG 2000H
NUM1:   DB 34H, 12H     ; 1234
NUM2:   DB 78H, 56H     ; 5678
SUM:    DS 2            ; 6912

;! A=69H [2004H]=12H [2005H]=69H halted
