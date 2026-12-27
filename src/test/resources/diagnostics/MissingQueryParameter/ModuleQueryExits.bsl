Var MQ;

Procedure Run(Flag) Export
    Prepare(Flag);
    MQ.Execute();
EndProcedure

Procedure Prepare(Flag)
    Q1 = New Query("SELECT &P AS X");
    Q2 = New Query("SELECT &P AS X");
    If Flag Then
        MQ = Q1;
    Else
        MQ = Q2;
    EndIf;
EndProcedure
