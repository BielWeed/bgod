# Monta a ponte com o compilador que ja vem no Windows (sem instalar nada).
# -Forma venda monta a que atende o WhatsApp sem --so; travado e teste montam a mesma ponte travada (um contato so).
param([string]$Forma = 'travado')
$ErrorActionPreference='Stop'; Set-Location $PSScriptRoot
if ($Forma -cnotin 'travado', 'teste', 'venda') { throw "forma desconhecida '$Forma'" }
$daVenda = @(if ($Forma -ceq 'venda') { '/define:VENDA' })
$f="$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"; New-Item -ItemType Directory -Force saida | Out-Null
$m="$env:WINDIR\System32\WinMetadata"; $w="/r:$m\Windows.UI.winmd","/r:$m\Windows.Data.winmd","/r:$m\Windows.Foundation.winmd","/r:$m\Windows.ApplicationModel.winmd","/r:$f\System.Runtime.WindowsRuntime.dll","/r:$f\System.Runtime.dll","/r:$f\System.Runtime.InteropServices.WindowsRuntime.dll"
& "$f\csc.exe" /nologo /optimize /platform:x64 /out:saida\ponte.exe "/r:$f\System.Web.Extensions.dll" "/r:$f\WPF\UIAutomationClient.dll" "/r:$f\WPF\UIAutomationTypes.dll" "/r:$f\WPF\WindowsBase.dll" "/r:$f\System.Windows.Forms.dll" "/r:$f\System.Drawing.dll" $w $daVenda Ponte.cs
& "$f\csc.exe" /nologo /platform:x64 /out:saida\avisos-de-mentira.exe "/r:$m\Windows.UI.winmd" "/r:$m\Windows.Data.winmd" "/r:$m\Windows.Foundation.winmd" "/r:$f\System.Runtime.WindowsRuntime.dll" "/r:$f\System.Runtime.dll" "/r:$f\System.Runtime.InteropServices.WindowsRuntime.dll" "/r:$f\System.Web.Extensions.dll" teste\Avisos.cs
