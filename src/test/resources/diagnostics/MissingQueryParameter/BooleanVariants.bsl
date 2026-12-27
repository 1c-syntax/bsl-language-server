Procedure Run(A, B, C, D, Flag)
    Q = New Query("SELECT &P AS X");
    Variants(A, B, C, D, X1, X2, X3, X4);
    Prepare(Q, Flag);
    Q.Execute();
EndProcedure

Procedure Variants(A, B, C, D, X1, X2, X3, X4)
    If A Then X1 = True; EndIf;
    If B Then X2 = True; EndIf;
    If C Then X3 = True; EndIf;
    If D Then X4 = True; EndIf;
EndProcedure

Procedure Prepare(Q, Flag)
    If Flag Then
        Q.Text = "SELECT 1 AS X";
    EndIf;
EndProcedure
