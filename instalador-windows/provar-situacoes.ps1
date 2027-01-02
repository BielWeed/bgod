# Quando da errado: disco cheio, instalacao interrompida no meio (a primeira e uma atualizacao) e arquivo preso por outro
# programa. INSTALA E DESINSTALA de verdade e cria um disco virtual: so na maquina descartavel do CI.
param(
    [Parameter(Mandatory)][string]$Instalador,
    [Parameter(Mandatory)][string]$InstaladorAnterior
)
$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true') { throw 'Esta prova instala e desinstala programa: so roda no CI.' }
. "$PSScriptRoot\prova-comum.ps1"

$programa = "$env:LOCALAPPDATA\Programs\Barber Flow"
$exe = "$programa\Barber Flow.exe"
$dados = "$env:LOCALAPPDATA\BarberFlow"
$banco = "$dados\dados\barber-flow.db"
$ativacao = "$env:LOCALAPPDATA\BarberFlow-Ativacao"
$env:SKIKO_RENDER_API = 'SOFTWARE'
$python = (Get-Command python).Source

function Desinstalar {
    Conferir ((Rodar "$programa\unins000.exe") -eq 0) 'desinstalou'
    foreach ($i in 1..60) { if (-not (Test-Path -LiteralPath $exe) -and -not (Versao)) { break }; Start-Sleep 1 }
    Conferir (-not (Test-Path -LiteralPath $exe)) 'o programa saiu'
}
# Comeca o instalador e o mata quando $noMeio responder que sim. Falso: ele acabou antes.
function Interromper($arquivo, [scriptblock]$noMeio) {
    $a = ArgumentosDoInstalador @()
    $p = Start-Process -FilePath $arquivo -ArgumentList $a.Lista -PassThru
    $null = $p.Handle
    $fim = (Get-Date).AddSeconds(120)
    while (-not $p.HasExited -and (Get-Date) -lt $fim) {
        if (& $noMeio) { break }
        Start-Sleep -Milliseconds 20
    }
    if ($p.HasExited) { return $false }
    MatarArvore $p.Id
    $null = $p.WaitForExit(10000)
    Start-Sleep 2
    $true
}
function AbrirEFechar { FecharPeloX (AbrirPrograma $exe) }

Conferir (-not (Test-Path -LiteralPath $exe) -and -not (Versao)) 'programa nao instalado nesta conta'

# 1. Disco de verdade sem espaco: um disco virtual de 200 MB
$vhd = "$env:RUNNER_TEMP\disco-pequeno.vhdx"
$letra = 'Q', 'R', 'S', 'T' | Where-Object { -not (Test-Path "${_}:\") } | Select-Object -First 1
$roteiro = "$env:RUNNER_TEMP\disco.txt"
Set-Content -LiteralPath $roteiro -Encoding ASCII "create vdisk file=`"$vhd`" maximum=200 type=expandable", 'attach vdisk', 'create partition primary', 'format fs=ntfs quick', "assign letter=$letra"
& diskpart.exe /s $roteiro | Write-Host
Conferir (Test-Path "${letra}:\") "disco pequeno montado em ${letra}:"
try {
    $destino = "${letra}:\Barber Flow"
    Conferir ((Rodar $Instalador @("/DIR=`"$destino`"")) -ne 0) 'com o disco quase cheio o instalador nao continua'
    Conferir (Select-String -LiteralPath $ultimoRegistro -Pattern 'Falta espa' -Quiet) 'e disse que falta espaco'
    Conferir (-not (Test-Path -LiteralPath "$destino\Barber Flow.exe") -and -not (Versao)) 'sem deixar nada pela metade'
} finally {
    Set-Content -LiteralPath $roteiro -Encoding ASCII "select vdisk file=`"$vhd`"", 'detach vdisk'
    & diskpart.exe /s $roteiro | Write-Host
}

# 2. Primeira instalacao interrompida no meio (queda de luz, processo morto): abrir o instalador de novo conserta
$interrompida = $false
foreach ($tentativa in 1..3) {
    if ((Interromper $Instalador { Test-Path -LiteralPath "$programa\runtime" }) -and -not (Versao)) { $interrompida = $true; break }
    Diz "tentativa $tentativa acabou antes de dar para interromper"
    if (Versao) { Desinstalar }
}
Conferir $interrompida 'a primeira instalacao foi interrompida no meio'
Diz "ficou pela metade: $(@(Get-ChildItem -LiteralPath $programa -Recurse -File -ErrorAction SilentlyContinue).Count) arquivos"
Conferir ((Rodar $Instalador) -eq 0) 'rodar o instalador de novo termina'
AbrirEFechar
Desinstalar
Remove-Item -Recurse -Force -LiteralPath $dados -ErrorAction SilentlyContinue

# 3. Atualizacao interrompida no meio, com dados
Conferir ((Rodar $InstaladorAnterior) -eq 0) 'instalou a versao anterior'
$anterior = Versao
AbrirEFechar
$horario = Banco $python $banco 'semear'
AbrirEFechar
New-Item -ItemType Directory -Force $ativacao | Out-Null
Set-Content -LiteralPath "$ativacao\sentinela.txt" 'ativacao'
$guardado = Somas @($dados, $ativacao)
$interrompida = $false
foreach ($tentativa in 1..3) {
    $sobra = "$programa\app\sobra-da-anterior.txt"
    Set-Content -LiteralPath $sobra 'x'
    # A marca some quando o instalador ja apagou as bibliotecas velhas; a pasta runtime volta quando ele esta copiando.
    $morreu = Interromper $Instalador { -not (Test-Path -LiteralPath $sobra) -and (Test-Path -LiteralPath "$programa\runtime") }
    if ($morreu -and (Versao) -eq $anterior) { $interrompida = $true; break }
    Diz "tentativa $tentativa acabou antes de dar para interromper"
    Conferir ((Rodar "$programa\unins000.exe") -eq 0) 'voltando para a versao anterior'
    foreach ($i in 1..60) { if (-not (Versao)) { break }; Start-Sleep 1 }
    Conferir ((Rodar $InstaladorAnterior) -eq 0) 'versao anterior de novo'
}
Conferir $interrompida 'a atualizacao foi interrompida no meio'
Iguais $guardado (Somas @($dados, $ativacao)) 'interrompida, os dados e a ativacao nao mudaram'
Conferir ((Rodar $Instalador) -eq 0) 'rodar o instalador de novo termina a atualizacao'
Conferir ([version](Versao) -gt [version]$anterior) 'na versao nova'
Iguais $guardado (Somas @($dados, $ativacao)) 'e os dados continuam iguais'
AbrirEFechar
Conferir ((Banco $python $banco 'ler') -eq $horario) 'o cliente e o horario continuam'

# 4. Um arquivo preso por outro programa (antivirus, indexador) na hora de atualizar: nada pode ser apagado
$preso = "$programa\runtime\bin\server\jvm.dll"
$pecas = @(Get-ChildItem -LiteralPath "$programa\app", "$programa\runtime" -Recurse -File | ForEach-Object { $_.FullName } | Sort-Object)
$segurando = [IO.File]::Open($preso, 'Open', 'Read', 'None')
try {
    Conferir ((Rodar $Instalador) -ne 0) 'com um arquivo de dentro preso o instalador nao continua'
} finally { $segurando.Close() }
$agora = @(Get-ChildItem -LiteralPath "$programa\app", "$programa\runtime" -Recurse -File | ForEach-Object { $_.FullName } | Sort-Object)
Conferir (@(Compare-Object $pecas $agora).Count -eq 0) "e nao apagou nada do programa ($($pecas.Count) arquivos, agora $($agora.Count))"
Conferir (Select-String -LiteralPath $ultimoRegistro -Pattern 'Arquivo em uso' -Quiet) 'e anotou qual arquivo'
AbrirEFechar
Conferir ((Rodar $Instalador) -eq 0) 'solto o arquivo, instala'
AbrirEFechar
Desinstalar
Conferir ((Banco $python $banco 'ler') -eq $horario) 'os dados continuam depois de tudo'
Write-Output 'PROVA DAS SITUACOES COMPLETA.'
