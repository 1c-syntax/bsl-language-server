Procedure Run(Flag)
    Q = New Query;
    Prepare(Q, Flag);
    Q.Execute();
EndProcedure

Procedure Prepare(Q, Flag)
    If Flag Then
        Q.Text = "SELECT &P AS X";
    Else
        Q.Text = "SELECT 1 AS X";
    EndIf;
EndProcedure
