; Segments: a physical address is segment * 16 + offset (20 bits). DS points at
; segment 0300H (physical 3000H), ES at 0400H (physical 4000H). REP MOVSW copies
; words from DS:SI to ES:DI; an ES: prefix makes one operand use ES instead of DS.
        ORG 100H
        MOV AX, 0300H
        MOV DS, AX
        MOV AX, 0400H
        MOV ES, AX
        MOV SI, 0          ; DS:0000 = physical 3000H
        MOV DI, 0010H      ; ES:0010 = physical 4010H
        MOV CX, 2
        CLD
        REP MOVSW          ; two words from 3000H to 4010H
        MOV BX, [0002H]    ; DS:0002 = physical 3002H
        MOV DX, ES:[0010H] ; ES:0010 = physical 4010H
        HLT

        ORG 3000H
        DW 1234H, 5678H
        ORG 4010H
        DS 4

;! [4010H]=34H [4011H]=12H [4012H]=78H [4013H]=56H BX=5678H DX=1234H SI=4 DI=14H halted
