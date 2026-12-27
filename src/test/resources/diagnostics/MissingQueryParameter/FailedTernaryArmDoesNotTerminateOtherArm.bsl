Procedure Run(Flag)
    Q = New Query("SELECT &P AS X");
    Other = New Query("SELECT &R AS X");
    Result = ?(Flag, Q.Execute(), Undefined);
    Other.Execute();
EndProcedure
