# Confere se LICENCAS.txt fala de tudo o que vai dentro da imagem do programa: cada .jar, cada .dll/.exe/.dat solto e a
# versao das bibliotecas que a Skia e o SQLite levam por dentro. So le; nao executa nada do que confere.
# Nao julga licenca: biblioteca nova reprova ate alguem ler a licenca dela e escrever o nome no texto.
#
# -Entrega <pasta>: confere tambem o que vai na midia entregue ao cliente. O Java e GPL versao 2 e o codigo-fonte dele
# tem de ACOMPANHAR o programa (secao 3, letra a): o instalador, o arquivo de fontes da versao que esta DENTRO do
# programa (com a soma oficial) e os roteiros de compilacao. Trocou o Java, acrescente a linha na tabela $Fontes:
# nome e soma saem da pagina da versao em github.com/adoptium/temurin17-binaries (arquivo .sha256.txt), e o commit dos
# roteiros esta em "buildRef" no .json do zip do Windows. A Adoptium nao publica soma para o zip dos roteiros.
param(
    [string]$Imagem = "$PSScriptRoot\..\computador-telas\build\compose\binaries\main\app\Barber Flow",
    [string]$Licencas = "$PSScriptRoot\LICENCAS.txt",
    [string]$Entrega,
    [hashtable]$Fontes = @{   # so o teste troca a tabela
        '17.0.21.1+2' = @{
            Arquivo  = 'OpenJDK17U-jdk-sources_17.0.21.1_2.tar.gz'
            Soma     = '8f1f079f28e006318c4f79f0736dbc1300cb4a07f8b7e3ff4d8efc3ef914ea73'
            Roteiros = 'temurin-build-8d9fd6fa96e5066571a13823b07c2934e5958d8b.zip'
        }
    }
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$faltas = New-Object System.Collections.Generic.List[string]

if (-not (Test-Path -LiteralPath (Join-Path $Imagem 'app'))) { throw "nao achei a imagem do programa em $Imagem" }
$app = (Resolve-Path -LiteralPath (Join-Path $Imagem 'app')).Path
$texto = Get-Content -LiteralPath $Licencas -Raw -Encoding UTF8

# O nome tem de aparecer inteiro: "sqlite-jvm-2.5.1" nao vale por "sqlite-jvm-2.5.10" nem por "xsqlite-jvm-2.5.1".
function Exigir($nome, $de) {
    if ($texto -notmatch "(?<![\w.-])$([regex]::Escape($nome))(?![\w-]|\.\w)") { $faltas.Add("$nome ($de)") }
}
# Latin-1 mantem um caractere por byte: da para procurar texto dentro de um binario.
function ComoTexto([byte[]]$bytes) { [Text.Encoding]::GetEncoding(28591).GetString($bytes) }
function ExigirVersao($conteudo, $padrao, $nome, $de) {
    $achado = [regex]::Match($conteudo, $padrao)
    if (-not $achado.Success) { $faltas.Add("nao achei a versao de $nome dentro de ${de}: confira a mao"); return }
    Exigir "$nome $($achado.Groups[1].Value)" "dentro de $de"
}

$nossos = '^(computador|computador-telas|licensing-core)$'
$jars = @(Get-ChildItem -LiteralPath $app -Recurse -Filter *.jar)
if (-not $jars) { throw "nenhum .jar em $app" }
foreach ($jar in $jars) {
    # O empacotador acrescenta um resumo hexadecimal ao nome: gson-2.11.0-<hex>.jar.
    $nome = $jar.BaseName -replace '-[0-9a-f]{20,}$', ''
    if ($nome -notmatch $nossos) { Exigir $nome 'jar' }
}
foreach ($solto in Get-ChildItem -LiteralPath $app -Recurse -File | Where-Object { '.dll', '.exe', '.dat' -contains $_.Extension }) {
    Exigir $solto.Name 'arquivo solto'
}

$skia = Join-Path $app 'skiko-windows-x64.dll'
if (Test-Path -LiteralPath $skia) {
    $c = ComoTexto ([IO.File]::ReadAllBytes($skia))
    ExigirVersao $c 'libpng version (\d+(?:\.\d+)+)' 'libpng' 'Skia'
    ExigirVersao $c ' deflate (\d+(?:\.\d+)+) Copyright' 'zlib' 'Skia'
    ExigirVersao $c 'libjpeg-turbo version (\d+(?:\.\d+)+)' 'libjpeg-turbo' 'Skia'
    ExigirVersao $c 'expat_(\d+(?:\.\d+)+)' 'Expat' 'Skia'
    ExigirVersao $c 'icudt(\d+)l' 'ICU' 'Skia'
}
else { $faltas.Add('skiko-windows-x64.dll nao esta na imagem: confira a mao o que desenha as telas') }

$sqlite = $jars | Where-Object { $_.Name -like 'sqlite-bundled-jvm-*' } | Select-Object -First 1
if ($sqlite) {
    $zip = [IO.Compression.ZipFile]::OpenRead($sqlite.FullName)
    try {
        $entrada = $zip.GetEntry('natives/windows_x64/sqliteJni.dll')
        if ($entrada) {
            $copia = New-Object IO.MemoryStream
            $aberta = $entrada.Open()
            try { $aberta.CopyTo($copia) } finally { $aberta.Dispose() }
            ExigirVersao (ComoTexto $copia.ToArray()) '(?<![\d.])(3\.\d{2}\.\d)(?![\d.])' 'SQLite' 'sqliteJni.dll'
        }
        else { $faltas.Add('sqliteJni.dll do Windows nao esta no jar do SQLite: confira a mao') }
    }
    finally { $zip.Dispose() }
}

# O JDK leva os proprios avisos; o texto so aponta para eles.
if (-not (Test-Path -LiteralPath (Join-Path $Imagem 'runtime\legal\java.base\LICENSE'))) {
    $faltas.Add('runtime\legal\java.base\LICENSE nao esta na imagem')
}

if ($Entrega) {
    if (-not (Test-Path -LiteralPath $Entrega -PathType Container)) { throw "nao achei a pasta de entrega $Entrega" }
    # O de venda sai como -VENDA.exe (montar-instalador.ps1 -Forma venda); o de teste nao e entrega.
    if (-not (Get-ChildItem -LiteralPath $Entrega -File | Where-Object { $_.Name -match '^BarberFlow-\d+\.\d+\.\d+-(instalador|VENDA)\.exe$' })) {
        $faltas.Add('o instalador BarberFlow-<versao>-instalador.exe na pasta de entrega')
    }
    # O numero de compilacao ("+2") nao esta em runtime\release: so o proprio jvm.dll o diz.
    $jvm = Join-Path $Imagem 'runtime\bin\server\jvm.dll'
    $dentro = if (Test-Path -LiteralPath $jvm) { ComoTexto ([IO.File]::ReadAllBytes($jvm)) }
    $java = @($Fontes.Keys | Where-Object { $dentro -match "(?<![\d.])$([regex]::Escape($_))(?!\d)" })
    if ($java.Count -ne 1) {
        $faltas.Add('o Java que esta dentro do programa nao esta na tabela $Fontes deste script: registre as fontes dele')
    }
    else {
        $do = $Fontes[$java[0]]
        foreach ($nome in $do.Arquivo, $do.Roteiros) {
            Exigir $nome 'texto de LICENCAS.txt'
            if (-not (Test-Path -LiteralPath (Join-Path $Entrega $nome) -PathType Leaf)) { $faltas.Add("$nome na pasta de entrega") }
        }
        $fonte = Join-Path $Entrega $do.Arquivo
        if ((Test-Path -LiteralPath $fonte -PathType Leaf) -and (Get-FileHash -LiteralPath $fonte -Algorithm SHA256).Hash -ne $do.Soma) {
            $faltas.Add("$($do.Arquivo): a soma nao bate com a oficial (arquivo trocado ou baixado pela metade)")
        }
    }
}

if ($faltas.Count) {
    $faltas | ForEach-Object { Write-Output "FALTA: $_" }
    throw "Licencas ou entrega incompletas: $($faltas.Count) item(ns)"
}
Write-Output "Licencas conferidas: $($jars.Count) jars cobertos."
if ($Entrega) { Write-Output "Entrega conferida: $Entrega" }
