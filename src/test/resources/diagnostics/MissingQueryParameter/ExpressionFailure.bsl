Procedure Run(Flag)
    Q = New Query("SELECT &P AS X");
    R = New Query("SELECT &R AS X");
    NextQuery = New Query("SELECT &N AS X");
    Try
        Result = ?(Flag, Q.Execute(), False);
    Except
        R.Execute();
    EndTry;
    NextQuery.Execute();
EndProcedure
