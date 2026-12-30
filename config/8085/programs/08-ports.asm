; Input and output ports: count the 1 bits of the byte on input port 01H and
; write the count to output port 02H. Ports are a separate 1-byte address
; space; the SPACE directive below sets the value waiting on port 01H.
        ORG 0000H
        IN 01H          ; A = the "switches"
        MVI B, 0        ; B = number of 1 bits
        MVI C, 8
NEXT:   RLC             ; top bit into CY (8 rotates bring A back)
        JNC ZERO
        INR B
ZERO:   DCR C
        JNZ NEXT
        MOV A, B
        OUT 02H         ; show the count
        HLT

        SPACE 1         ; the I/O port address space
        ORG 01H
        DB 0B5H         ; input port 01H holds 10110101B

;! A=05H [02H]@1=05H halted
