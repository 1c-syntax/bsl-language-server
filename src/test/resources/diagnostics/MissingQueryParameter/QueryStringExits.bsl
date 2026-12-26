Var MQ;

Procedure Run(Flag) Export
    Prepare(Flag);
    MQ = New Query(MQ);
    MQ.Execute();
EndProcedure

Procedure Prepare(Flag)
    If Flag Then
        MQ = "SELECT &A AS X";
    Else
        MQ = "SELECT &B AS X";
    EndIf;
EndProcedure
