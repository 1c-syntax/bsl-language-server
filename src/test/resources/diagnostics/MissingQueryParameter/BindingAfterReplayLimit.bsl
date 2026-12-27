Procedure Run(A, B, C, D, Flag)
    Q = New Query("SELECT &P AS X");
    Try
        Variants(A, B, C, D);
        Prepare(Q, Flag);
    Except
        Q.Execute();
        Return;
    EndTry;
    Q.Execute();
EndProcedure

Function Variants(A, B, C, D)
    S = "";
    If A Then S = S + "a"; EndIf;
    If B Then S = S + "b"; EndIf;
    If C Then S = S + "c"; EndIf;
    If D Then S = S + "d"; EndIf;
    Return S;
EndFunction

Procedure Prepare(Q, Flag)
    If Flag Then
        Q.SetParameter("P", 1);
    EndIf;
EndProcedure
