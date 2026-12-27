Procedure Run()
    First = New Query("SELECT &P AS X");
    Second = New Query("SELECT &R AS X");
    Third = New Query("SELECT &S AS X");
    Try
        First.Execute();
        Second.SetParameter("R", 1);
    Except
        Third.SetParameter("S", 1);
    EndTry;
    Third.Execute();
    Second.Execute();
EndProcedure
