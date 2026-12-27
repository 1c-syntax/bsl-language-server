Procedure Run(Options)
    Q = New Query;
    Q.Text = TextForLevel(Options.Level);
    If Options.Level > 1 Then
        Q.SetParameter("P", 1);
    EndIf;
    Q.Execute();
EndProcedure

Function TextForLevel(Level)
    If Level > 1 Then
        Return "SELECT &P AS P";
    EndIf;
    Return "SELECT 1 AS P";
EndFunction
