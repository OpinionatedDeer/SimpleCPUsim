; Bubble sort N bytes into ascending order. Each pass compares neighbours with
; CMP M and swaps them; D remembers whether a pass swapped anything.
N       EQU 6

        ORG 0000H
        MVI B, N-1      ; at most N-1 passes
PASS:   LXI H, ARRAY
        MVI C, N-1      ; N-1 comparisons per pass
        MVI D, 0        ; nothing swapped yet
CMPNXT: MOV A, M        ; A = this element
        INX H
        CMP M           ; compare with the next one
        JC INORDER      ; A < next: in order
        JZ INORDER      ; equal: in order
        MOV E, M        ; swap the two
        MOV M, A
        DCX H
        MOV M, E
        INX H
        MVI D, 1
INORDER: DCR C
        JNZ CMPNXT
        MOV A, D
        ORA A           ; any swaps in this pass?
        JZ DONE
        DCR B
        JNZ PASS
DONE:   HLT

        ORG 2000H
ARRAY:  DB 45H, 12H, 99H, 03H, 7FH, 12H

;! [2000H]=03H [2001H]=12H [2002H]=12H [2003H]=45H [2004H]=7FH [2005H]=99H halted
