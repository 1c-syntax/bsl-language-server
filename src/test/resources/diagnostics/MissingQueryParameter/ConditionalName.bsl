Procedure Run(Flag)
    Q = New Query("SELECT &P AS X");
    Name = "P";
    Ignored = ?(Flag, Prepare(Q, Name), False);
    Q.SetParameter(Name, 1);
    Q.Execute();
EndProcedure

Function Prepare(Q, Name)
    Q.SetParameter("P", 1);
    Name = "R";
    Return False;
EndFunction
