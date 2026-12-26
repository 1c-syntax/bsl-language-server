Procedure Run()
    Q = New Query("SELECT &P AS X");
    Try
        Prepare(Q);
    Except
        Q.Execute();
    EndTry;
EndProcedure

Procedure Prepare(Q)
    Q.SetParameter("P", 1);
    Raise "stop";
EndProcedure
