# Prova em maquina limpa: instala, abre sem Java, atualiza com o programa aberto, recusa versao velha, desinstala e
# reinstala conferindo que os dados ficaram. INSTALA E DESINSTALA de verdade: so roda na maquina descartavel do CI.
param(
    [Parameter(Mandatory)][string]$Instalador,
    [Parameter(Mandatory)][string]$InstaladorAntigo
)
$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true') { throw 'Esta prova instala e desinstala programa: so roda no CI.' }

$programa = "$env:LOCALAPPDATA\Programs\Barber Flow"
$exe = "$programa\Barber Flow.exe"
$dados = "$env:LOCALAPPDATA\BarberFlow"
$ativacao = "$env:LOCALAPPDATA\BarberFlow-Ativacao"
$chave = 'Software\Microsoft\Windows\CurrentVersion\Uninstall\{2674E5FF-DFA1-494E-890A-69A286C4BA44}_is1'
$inicio = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
$atalhos = "$([Environment]::GetFolderPath('Programs'))\Barber Flow.lnk", "$([Environment]::GetFolderPath('Desktop'))\Barber Flow.lnk"

function Conferir($certo, $oQue) { if (-not $certo) { throw "FALHOU: $oQue" }; Write-Output "ok: $oQue" }
function Rodar($arquivo, $extra) {
    $registro = "$env:RUNNER_TEMP\instalador-$(Get-Date -Format HHmmssfff).log"
    $argumentos = @('/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', "/LOG=`"$registro`"") + $extra
    (Start-Process -FilePath $arquivo -ArgumentList $argumentos -PassThru -Wait).ExitCode
}
function Desinstalar {
    Conferir ((Rodar "$programa\unins000.exe" @()) -eq 0) 'desinstalador terminou'
    # O desinstalador se copia para outra pasta e pode terminar depois: espera o programa E o registro sumirem.
    foreach ($i in 1..60) { if (-not (Test-Path -LiteralPath $exe) -and -not (Versao)) { break }; Start-Sleep 1 }
    Conferir (-not (Test-Path -LiteralPath $exe)) 'o programa saiu'
}
function DoInicio { (Get-ItemProperty -Path $inicio -ErrorAction SilentlyContinue).BarberFlow }
function Versao { (Get-ItemProperty -LiteralPath "HKCU:\$chave" -ErrorAction SilentlyContinue).DisplayVersion }
function DadosIntactos {
    Conferir ((Get-Content -LiteralPath "$dados\sentinela.txt") -eq 'agenda') 'os dados continuam'
    Conferir ((Get-Content -LiteralPath "$ativacao\sentinela.txt") -eq 'ativacao') 'a ativacao continua'
}

Conferir (-not (Test-Path -LiteralPath $programa)) 'maquina limpa'

# 1. Instalar sem administrador
Conferir ((Rodar $Instalador @()) -eq 0) 'instalou'
Conferir (Test-Path -LiteralPath $exe) 'programa na pasta do usuario'
Conferir (Test-Path -LiteralPath "$programa\app\resources\ponte.exe") 'a ponte veio junto'
foreach ($atalho in $atalhos) { Conferir (Test-Path -LiteralPath $atalho) "atalho $atalho" }
Conferir (Versao) 'aparece em Aplicativos instalados, so deste usuario'
Conferir (-not (Test-Path -LiteralPath "HKLM:\$chave")) 'nada instalado para a maquina toda'
Conferir (-not (DoInicio)) 'abrir junto com o Windows vem desligado'
$versao = Versao
New-Item -ItemType Directory -Force $dados, $ativacao | Out-Null
Set-Content -LiteralPath "$dados\sentinela.txt" 'agenda'
Set-Content -LiteralPath "$ativacao\sentinela.txt" 'ativacao'

# 2. Abrir sem Java no computador
$jcmd = "$env:JAVA_HOME\bin\jcmd.exe"   # so para perguntar ao programa aberto o que ele enxerga; ele nao usa este Java
Remove-Item Env:JAVA_HOME, Env:JDK_HOME, Env:JAVA_TOOL_OPTIONS -ErrorAction SilentlyContinue
$env:PATH = ($env:PATH -split ';' | Where-Object { $_ -notmatch 'java|jdk|jre|hostedtoolcache' }) -join ';'
Conferir (-not (Get-Command java -ErrorAction SilentlyContinue)) 'nenhum Java no caminho'
$env:SKIKO_RENDER_API = 'SOFTWARE'   # a maquina do CI nao tem placa de video
Start-Process -FilePath $exe -RedirectStandardOutput "$env:RUNNER_TEMP\instalador-programa.log" -RedirectStandardError "$env:RUNNER_TEMP\instalador-programa-erro.log"
$janela = $null
foreach ($i in 1..90) {
    $janela = Get-Process -Name 'Barber Flow' -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowTitle -like 'Barber Flow*' }
    if ($janela) { break }
    Start-Sleep 1
}
if (-not $janela) {
    Get-Process | Where-Object { $_.Name -like 'Barber*' } | Format-Table Id, Name, MainWindowTitle | Out-String | Write-Output
    Get-Content "$env:RUNNER_TEMP\instalador-programa*.log" -ErrorAction SilentlyContinue | Write-Output
}
Conferir $janela 'a janela abriu'
$java = $janela.Modules | Where-Object { $_.ModuleName -eq 'jvm.dll' }
Conferir ($java.FileName -like "$programa\runtime\*") "usando o Java de dentro ($($java.FileName))"
Start-Sleep 10
Conferir (-not $janela.HasExited) 'continua aberto depois de 10 segundos'
# O que "abrir junto com o Windows" e a ponte usam para se achar, visto de dentro do programa instalado.
$propriedades = @(& $jcmd $janela.Id VM.system_properties)
if ($LASTEXITCODE -ne 0) { Write-Output "::warning::jcmd nao respondeu; as propriedades do programa NAO foram provadas" }
else {
    Conferir ($propriedades -match '^jpackage\.app-path=.*Programs.*Barber Flow\.exe$') 'o programa sabe o caminho do proprio .exe'
    Conferir ($propriedades -match '^compose\.application\.resources\.dir=.*Programs.*resources$') 'o programa sabe onde esta a ponte'
}

# 3. Atualizar com o programa aberto e uma ponte viva (a entrada dela fica aberta, como quando o robo esta ligado)
$pedido = New-Object Diagnostics.ProcessStartInfo("$programa\app\resources\ponte.exe", 'NomeDeMentira')
$pedido.UseShellExecute = $false
$pedido.RedirectStandardInput = $true
$pedido.RedirectStandardOutput = $true
$ponte = [Diagnostics.Process]::Start($pedido)
$linha = $ponte.StandardOutput.ReadLineAsync()
if ($linha.Wait(20000)) { Write-Output "ponte instalada respondeu: $($linha.Result)" }
Start-Sleep 2
# Informativo: esta maquina e Windows Server, a resposta nao prova nada sobre o Windows 10 nem o 11.
$ponteViva = -not $ponte.HasExited
if (-not $ponteViva) { Write-Output "::warning::a ponte saiu sozinha (codigo $($ponte.ExitCode)); atualizar com ponte viva NAO foi provado" }
Conferir ((Rodar $Instalador @()) -eq 0) 'instalou por cima com o programa aberto'
Conferir (-not (Get-Process -Name 'Barber Flow' -ErrorAction SilentlyContinue)) 'o programa foi fechado antes'
if ($ponteViva) { Conferir ($ponte.WaitForExit(5000)) 'a ponte viva foi encerrada' }
DadosIntactos

# 4. Versao velha por cima e recusada
Conferir ((Rodar $InstaladorAntigo @()) -ne 0) 'versao antiga recusada'
Conferir ((Versao) -eq $versao) 'a versao instalada nao mudou'
Conferir (Test-Path -LiteralPath $exe) 'o programa continua la'

# 5. Desinstalar sem perguntar nao apaga dados
Desinstalar
foreach ($atalho in $atalhos) { Conferir (-not (Test-Path -LiteralPath $atalho)) "atalho removido $atalho" }
Conferir (-not (Versao)) 'saiu de Aplicativos instalados'
DadosIntactos

# 6. Abrir junto com o Windows: liga na instalacao, atualizar respeita a escolha, desinstalar tira
Conferir ((Rodar $Instalador @('/TASKS="atalho,abrircomowindows"')) -eq 0) 'reinstalou'
DadosIntactos
Conferir ((DoInicio) -eq "`"$exe`"") 'ligado quando a pessoa marca'
Remove-ItemProperty -Path $inicio -Name BarberFlow
Conferir ((Rodar $Instalador @('/TASKS="atalho,abrircomowindows"')) -eq 0) 'atualizou'
Conferir (-not (DoInicio)) 'atualizar nao religa o que a pessoa desligou'
Set-ItemProperty -Path $inicio -Name BarberFlow -Value "`"$exe`""
Desinstalar
Conferir (-not (DoInicio)) 'desinstalar tira do inicio do Windows'
DadosIntactos
Write-Output 'PROVA COMPLETA.'
