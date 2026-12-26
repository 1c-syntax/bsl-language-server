Procedure Run()
    Q = New Query("SELECT &Original");
    Prepare(Q);
    Q.Execute();
EndProcedure
Procedure Prepare(Val Q)
    Q = New Query("SELECT &Replacement");
    Q.SetParameter("Replacement", 1);
EndProcedure
