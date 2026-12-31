# Monta a ponte com o compilador que ja vem no Windows (sem instalar nada).
$ErrorActionPreference='Stop'; Set-Location $PSScriptRoot
$f="$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"; New-Item -ItemType Directory -Force saida | Out-Null
$m="$env:WINDIR\System32\WinMetadata"; $w="/r:$m\Windows.UI.winmd","/r:$m\Windows.Data.winmd","/r:$m\Windows.Foundation.winmd","/r:$m\Windows.ApplicationModel.winmd","/r:$f\System.Runtime.WindowsRuntime.dll","/r:$f\System.Runtime.dll","/r:$f\System.Runtime.InteropServices.WindowsRuntime.dll"
& "$f\csc.exe" /nologo /optimize /platform:x64 /out:saida\ponte.exe "/r:$f\System.Web.Extensions.dll" "/r:$f\WPF\UIAutomationClient.dll" "/r:$f\WPF\UIAutomationTypes.dll" "/r:$f\WPF\WindowsBase.dll" $w Ponte.cs
& "$f\csc.exe" /nologo /platform:x64 /out:saida\avisos-de-mentira.exe "/r:$m\Windows.UI.winmd" "/r:$m\Windows.Data.winmd" "/r:$m\Windows.Foundation.winmd" "/r:$f\System.Runtime.WindowsRuntime.dll" "/r:$f\System.Runtime.dll" "/r:$f\System.Runtime.InteropServices.WindowsRuntime.dll" "/r:$f\System.Web.Extensions.dll" teste\Avisos.cs
