Procedure Create(Q)
    Q = New Query("SELECT &P");
EndProcedure
Procedure Run()
    Create(Q);
    Q.Execute();
EndProcedure
