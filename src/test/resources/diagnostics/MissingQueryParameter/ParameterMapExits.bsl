Var MQ;

Procedure Run(Flag) Export
    Q1 = New Query("SELECT &P AS X");
    Q2 = New Query("SELECT &P AS X");
    Prepare(Flag, Q1, Q2);
    MQ.P = 1;
    Q1.Execute();
    Q2.Execute();
EndProcedure

Procedure Prepare(Flag, Q1, Q2)
    If Flag Then
        MQ = Q1.Parameters;
    Else
        MQ = Q2.Parameters;
    EndIf;
EndProcedure
