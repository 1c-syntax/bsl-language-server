Procedure Run(A, B, C, D, Flag)
    Q = New Query("SELECT &P AS X");
    Variants(A, B, C, D);
    Prepare(Q, Flag);
    Q.Execute();
EndProcedure

Procedure Variants(A, B, C, D)
    S = "";
    If A Then S = S + "a"; EndIf;
    If B Then S = S + "b"; EndIf;
    If C Then S = S + "c"; EndIf;
    If D Then S = S + "d"; EndIf;
EndProcedure

Procedure Prepare(Q, Flag)
    If Flag Then
        Q.Text = "SELECT 1 AS X";
    EndIf;
EndProcedure
