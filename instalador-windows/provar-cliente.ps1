# Prova como CLIENTE COMUM: cria um usuario sem administrador, com espaco e acento no nome, e roda como ele o
# como-cliente.ps1 (instalar, abrir, gravar, atualizar, desinstalar, pasta longa, ponte). So na maquina descartavel do CI.
param(
    [Parameter(Mandatory)][string]$Instalador,
    [Parameter(Mandatory)][string]$InstaladorAnterior,   # a versao ANTERIOR de verdade, montada do codigo dela
    [Parameter(Mandatory)][string]$Avisos                # o emissor de avisos de mentira (ponte-windows\teste\Avisos.cs)
)
$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true') { throw 'Esta prova cria usuario e instala programa: so roda no CI.' }

$nome = "Jos$([char]0xE9) da Silva"
$senha = 'Aa1!' + [guid]::NewGuid().ToString('N').Substring(0, 12)   # conta descartavel, some com a maquina
$null = New-LocalUser -Name $nome -Password (ConvertTo-SecureString $senha -AsPlainText -Force) -PasswordNeverExpires
Add-LocalGroupMember -SID 'S-1-5-32-545' -Member $nome   # so "Usuarios"
$sid = (Get-LocalUser -Name $nome).SID.Value

$pasta = 'C:\prova-cliente'
New-Item -ItemType Directory -Force $pasta, "$pasta\registros" | Out-Null
& icacls.exe $pasta /grant "*${sid}:(OI)(CI)F" | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'FALHOU: dar a pasta da prova ao usuario' }
Copy-Item -LiteralPath $Instalador -Destination "$pasta\atual.exe"
Copy-Item -LiteralPath $InstaladorAnterior -Destination "$pasta\anterior.exe"
Copy-Item -LiteralPath $Avisos -Destination "$pasta\avisos-de-mentira.exe"
foreach ($arquivo in 'como-cliente.ps1', 'prova-comum.ps1', 'dados-de-prova.py') {
    Copy-Item -LiteralPath "$PSScriptRoot\$arquivo" -Destination "$pasta\$arquivo"
}
$parametros = @{ usuario = $nome; python = (Get-Command python).Source; jcmd = "$env:JAVA_HOME\bin\jcmd.exe" }
[IO.File]::WriteAllText("$pasta\parametros.json", ($parametros | ConvertTo-Json), [Text.Encoding]::UTF8)

Add-Type -Path "$PSScriptRoot\OutroUsuario.cs"
[OutroUsuario]::LiberarTela($sid)
$comando = "cmd.exe /c powershell.exe -NoProfile -ExecutionPolicy Bypass -File $pasta\como-cliente.ps1 > $pasta\saida.txt 2>&1"
$codigo = [OutroUsuario]::Rodar($nome, $senha, "$env:WINDIR\System32\cmd.exe", $comando, $pasta, 1200000)

$diario = @(Get-Content -LiteralPath "$pasta\diario.txt" -Encoding UTF8 -ErrorAction SilentlyContinue)
$diario | ForEach-Object { if ($_ -like 'AVISO:*') { Write-Output "::warning::$_" } else { Write-Output $_ } }
Copy-Item -Path "$pasta\registros\*" -Destination $env:RUNNER_TEMP -ErrorAction SilentlyContinue
if ($codigo -ne 0 -or $diario -notcontains 'PROVA DO CLIENTE COMPLETA.') {
    Write-Output "--- saida do PowerShell do cliente ---"
    Get-Content -LiteralPath "$pasta\saida.txt" -ErrorAction SilentlyContinue | Write-Output
    throw "FALHOU: a prova do cliente sem administrador (codigo $codigo)"
}
Write-Output 'ok: a prova inteira passou como usuario comum'
