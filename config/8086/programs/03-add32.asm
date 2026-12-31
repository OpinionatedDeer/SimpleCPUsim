; 32-bit addition with 16-bit registers: add the low words with ADD, then the high
; words with ADC, which adds the carry (CF) out of the low half.
; 0012F000H + 00011234H = 00140234H. Doublewords are stored low word first.
        ORG 100H
        MOV AX, [NUM1]
        ADD AX, [NUM2]         ; F000H + 1234H = 0234H, CF = 1
        MOV [SUM], AX
        MOV AX, [NUM1+2]
        ADC AX, [NUM2+2]       ; 0012H + 0001H + CF = 0014H
        MOV [SUM+2], AX
        HLT

        ORG 200H
NUM1:   DW 0F000H, 0012H
NUM2:   DW 1234H, 0001H
SUM:    DS 4

;! AX=0014H [208H]=34H [209H]=02H [20AH]=14H [20BH]=00H halted
