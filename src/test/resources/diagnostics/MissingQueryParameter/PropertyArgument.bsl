Procedure Run(Options)
    If Options.Level > 1 Then Return; EndIf;
    Helper(Options);
EndProcedure

Procedure Helper(InputOptions)
    Q = New Query("SELECT &P AS X");
    If InputOptions.Level > 1 Then Q.Execute(); EndIf;
EndProcedure
