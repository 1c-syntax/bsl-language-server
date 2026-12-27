Procedure Run(Flag)
    Q = New Query("SELECT &P AS X");
    Original = New Structure("Level", 0);
    Alias = ?(Flag, Original, New Structure("Level", 0));
    If Alias.Level > 1 Then Q.SetParameter("P", 1); EndIf;
    Original.Level = 2;
    If Alias.Level > 1 Then Q.Execute(); EndIf;
EndProcedure
