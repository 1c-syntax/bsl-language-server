Procedure Run(Flag)
    Q = New Query("SELECT &P AS X");
    Name = "";
    ChooseName(Name, Flag);
    Q.SetParameter(Name, 1);
    Q.Execute();
EndProcedure

Procedure ChooseName(OutName, Flag)
    If Flag Then OutName = "P"; Else OutName = "R"; EndIf;
EndProcedure
