# Confere a imagem do programa (gradlew :computador-telas:createDistributable) e monta o instalador com o Inno Setup 6
# (gratuito; ja vem no windows-latest do GitHub). Nao instala nada nem muda o computador.
param(
    [string]$Imagem = "$PSScriptRoot\..\computador-telas\build\compose\binaries\main\app\Barber Flow",
    [string]$Saida = "$PSScriptRoot\saida",
    [string]$Versao,     # so a prova do CI usa (versao antiga de mentira); sem ela vale a da imagem
    [switch]$Ensaio,     # so no CI: aceita a entrada de prova, para testar instalar e desinstalar
    [switch]$SoConferir  # confere a imagem e para, sem precisar do Inno
)
$ErrorActionPreference = 'Stop'
function Falhar($motivo) { throw "NAO MONTEI: $motivo" }

if (-not (Test-Path -LiteralPath $Imagem)) { Falhar "nao achei a imagem do programa em $Imagem" }
$Imagem = (Resolve-Path -LiteralPath $Imagem).Path
foreach ($peca in 'Barber Flow.exe', 'app\Barber Flow.cfg', 'app\resources\ponte.exe', 'runtime\bin\server\jvm.dll', 'runtime\release') {
    if (-not (Test-Path -LiteralPath (Join-Path $Imagem $peca))) { Falhar "falta $peca na imagem" }
}

# O Java vai reduzido. Sem estes modulos o programa abre e so falha depois (a ativacao, por exemplo).
$modulos = (Get-Content -LiteralPath (Join-Path $Imagem 'runtime\release')) -match '^MODULES='
foreach ($modulo in 'java.desktop', 'jdk.crypto.ec', 'jdk.unsupported') {
    if ("$modulos" -notmatch "[`" ]$([regex]::Escape($modulo))[`" ]") { Falhar "o Java da imagem nao tem o modulo $modulo" }
}

$ajustes = Get-Content -LiteralPath (Join-Path $Imagem 'app\Barber Flow.cfg')
$entrada = "$($ajustes -match '^app\.mainclass=')" -replace '^app\.mainclass=', ''
if (-not $entrada) { Falhar "a imagem nao diz qual e a classe de entrada" }
if ($entrada -like 'prova.*') {
    if (-not $Ensaio) {
        Falhar "a imagem abre a PROVA ($entrada): banco de exemplo que se apaga ao fechar. Nao e para cliente. Troque classeDeEntrada em computador-telas\build.gradle.kts."
    }
    if ($env:GITHUB_ACTIONS -ne 'true') { Falhar "-Ensaio so existe na maquina descartavel do CI" }
}

if (-not $Versao) { $Versao = "$($ajustes -match 'jpackage\.app-version=')" -replace '^.*jpackage\.app-version=', '' }
if ($Versao -notmatch '^\d+\.\d+\.\d+$') { Falhar "versao invalida: '$Versao'" }
Write-Output "Imagem conferida: entrada $entrada, versao $Versao."
if ($SoConferir) { return }

$iscc = "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe", "$env:ProgramFiles\Inno Setup 6\ISCC.exe", "$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe" |
    Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
if (-not $iscc) { Falhar "o Inno Setup 6 nao esta neste computador (o CI ja tem)" }

$arquivo = if ($Ensaio) { "ENSAIO-NAO-ENTREGAR-$Versao" } else { "BarberFlow-$Versao-instalador" }
& $iscc "/DImagem=$Imagem" "/DVersao=$Versao" "/DArquivo=$arquivo" "/O$Saida" "$PSScriptRoot\BarberFlow.iss"
if ($LASTEXITCODE -ne 0) { Falhar "o Inno Setup recusou (codigo $LASTEXITCODE)" }
$pronto = Get-Item -LiteralPath (Join-Path $Saida "$arquivo.exe")
Write-Output ("{0} ({1:N1} MB) SHA-256 {2}" -f $pronto.FullName, ($pronto.Length / 1MB), (Get-FileHash -LiteralPath $pronto.FullName).Hash)
