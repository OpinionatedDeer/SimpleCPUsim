; Bubble sort of eight unsigned bytes in place. The outer LOOP counts the passes,
; the inner LOOP compares neighbours and swaps them with XCHG when out of order.
; PUSH/POP keep the outer count while the inner loop reuses CX.
        ORG 100H
        MOV SP, 1000H
        MOV CX, 7          ; 7 passes for 8 bytes
OUTER:  PUSH CX
        MOV SI, DATA
INNER:  MOV AL, [SI]
        CMP AL, [SI+1]
        JBE NOSWAP
        XCHG AL, [SI+1]    ; [SI+1] = the larger byte, AL = the smaller
        MOV [SI], AL
NOSWAP: INC SI
        LOOP INNER         ; this pass: CX comparisons
        POP CX
        LOOP OUTER
        HLT

        ORG 200H
DATA:   DB 5, 3, 8, 1, 9, 2, 7, 4

;! [200H]=1 [201H]=2 [202H]=3 [203H]=4 [204H]=5 [205H]=7 [206H]=8 [207H]=9 halted
