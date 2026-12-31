; I/O ports are a separate 2-byte address space. IN reads a port, OUT writes one;
; with DX the port number is 16 bits, and a word goes to ports DX and DX + 1.
; SPACE 2 switches the assembler to the port space to give the input values.
        ORG 100H
        IN AL, 10H         ; AL = 41H
        INC AL
        OUT 11H, AL        ; port 11H = 42H
        MOV DX, 0300H
        IN AX, DX          ; AX = 1234H (ports 300H and 301H)
        NOT AX
        OUT DX, AX         ; ports 300H, 301H = CBH, EDH
        HLT

        SPACE 2
        ORG 10H
        DB 41H
        ORG 0300H
        DB 34H, 12H

;! [11H]@2=42H [0300H]@2=0CBH [0301H]@2=0EDH AX=0EDCBH halted
