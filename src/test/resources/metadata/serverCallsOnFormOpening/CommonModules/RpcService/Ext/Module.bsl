#If Client Then
Function Lookup()
    Return 0;
EndFunction
#Else
Function Lookup() Export
    Return 1;
EndFunction
#EndIf

#If Server Then
Procedure Fetch() Export
EndProcedure
#Else
Procedure Fetch()
EndProcedure
#EndIf

Procedure Internal()
EndProcedure
