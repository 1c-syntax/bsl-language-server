Var Flag;

Procedure Run() Export
    If Flag Then
        Q = New Query("SELECT &P AS X");
        Prepare(Q);
        Q.Execute();
    EndIf;
EndProcedure

Procedure Prepare(Q)
    If Flag Then
        Q.SetParameter("P", 1);
    EndIf;
EndProcedure
