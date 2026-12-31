; String instructions: copy with REP MOVSB, fill with REP STOSB, and reverse a
; string with LODSB (DF = 1, walking down) and STOSB (DF = 0, walking up).
; MOVSB copies DS:SI to ES:DI; REP repeats it CX times as one instruction.
        ORG 100H
        CLD
        MOV SI, SRC
        MOV DI, COPY
        MOV CX, 5
        REP MOVSB          ; COPY = "HELLO"
        MOV DI, FILL
        MOV AL, '*'
        MOV CX, 4
        REP STOSB          ; FILL = "****"
        MOV SI, SRC+4      ; the last character
        MOV DI, REV
        MOV CX, 5
BACK:   STD
        LODSB              ; AL = [SI], SI = SI - 1
        CLD
        STOSB              ; [DI] = AL, DI = DI + 1
        LOOP BACK
        HLT

        ORG 200H
SRC:    DB 'HELLO'
COPY:   DS 5
FILL:   DS 4
REV:    DS 5

;! [205H]=48H [209H]=4FH [20AH]=2AH [20DH]=2AH [20EH]=4FH [210H]=4CH [212H]=48H CX=0 halted
