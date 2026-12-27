Procedure Run(Name)
    Q = New Query("SELECT &P AS P");
    If Name <> Undefined Then
        Id = Utils.Resolve(Name);
        If Id <> Null Then
            Q.SetParameter("P", Id);
        EndIf;
    EndIf;
    If Name = Undefined Or Id = Null Then
        Q.Text = StrReplace(Q.Text, "&P", "1");
    EndIf;
    Q.Execute();
EndProcedure
