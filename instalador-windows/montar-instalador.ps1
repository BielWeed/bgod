# Confere a imagem do programa (gradlew :computador-telas:createDistributable) e monta o instalador com o Inno Setup 6
# (gratuito; ja vem no windows-latest do GitHub). Nao instala nada nem muda o computador.
param(
    [string]$Imagem = "$PSScriptRoot\..\computador-telas\build\compose\binaries\main\app\Barber Flow",
    [string]$Saida = "$PSScriptRoot\saida",
    [string]$Versao,     # so a prova do CI usa (versao antiga de mentira); sem ela vale a da imagem
    [string]$Forma = 'travado',   # travado | teste | venda: tem de ser a marcada dentro do programa (-PformaBarber)
    [switch]$Ensaio,     # so no CI: aceita a entrada de prova, para testar instalar e desinstalar
    [switch]$SoConferir, # confere a imagem e para, sem precisar do Inno
    [string]$JavaHome = $env:JAVA_HOME,  # o Java que montou a imagem: diz qual codigo-fonte LICENCAS.txt aponta
    [string]$Licencas = "$PSScriptRoot\LICENCAS.txt",
    [string]$UltimaEntrega = "$PSScriptRoot\ULTIMA-ENTREGA.txt",
    [string]$Iscc        # so o teste da montagem usa
)
$ErrorActionPreference = 'Stop'
function Falhar($motivo) { throw "NAO MONTEI: $motivo" }
function Valor($linhas, $nome) { ("$(@($linhas) -match "^$nome=")" -replace "^$nome=", '').Trim('"') }
$daEntrega = 'principal.AbrirBarberKt'   # a entrada que o cliente recebe

if (-not (Test-Path -LiteralPath $Imagem)) { Falhar "nao achei a imagem do programa em $Imagem" }
$Imagem = (Resolve-Path -LiteralPath $Imagem).Path
foreach ($peca in 'Barber Flow.exe', 'app\Barber Flow.cfg', 'app\resources\ponte.exe', 'runtime\bin\server\jvm.dll', 'runtime\release') {
    if (-not (Test-Path -LiteralPath (Join-Path $Imagem $peca))) { Falhar "falta $peca na imagem" }
}

# O Java vai reduzido. Sem estes modulos o programa abre e so falha depois: a ativacao, ou o menu de dias em ingles.
$release = Get-Content -LiteralPath (Join-Path $Imagem 'runtime\release')
$modulos = $release -match '^MODULES='
foreach ($modulo in 'java.desktop', 'jdk.crypto.ec', 'jdk.localedata', 'jdk.unsupported') {
    if ("$modulos" -notmatch "[`" ]$([regex]::Escape($modulo))[`" ]") { Falhar "o Java da imagem nao tem o modulo $modulo" }
}

$ajustes = Get-Content -LiteralPath (Join-Path $Imagem 'app\Barber Flow.cfg')
$entrada = "$($ajustes -match '^app\.mainclass=')" -replace '^app\.mainclass=', ''
if (-not $entrada) { Falhar "a imagem nao diz qual e a classe de entrada" }
if ($Ensaio -and $env:GITHUB_ACTIONS -ne 'true') { Falhar "-Ensaio so existe na maquina descartavel do CI" }
if ($Forma -cnotin 'travado', 'teste', 'venda') { Falhar "forma desconhecida '$Forma': use travado, teste ou venda" }
# Os atalhos de prova do ensaio (apagar dados, fingir disco cheio) nao vao num programa com o robo liberado.
if ($Ensaio -and $Forma -cne 'travado') { Falhar "o ensaio so existe para o programa travado" }
if ($entrada -cne $daEntrega) {
    if ($entrada -clike 'prova.*') {
        if (-not $Ensaio) {
            Falhar "a imagem abre a PROVA ($entrada): banco de exemplo que se apaga ao fechar. Nao e para cliente. Troque classeDeEntrada em computador-telas\build.gradle.kts."
        }
    }
    else { Falhar "a imagem abre '$entrada'; o instalador so aceita $daEntrega (classeDeEntrada em computador-telas\build.gradle.kts)" }
}

if (-not $Versao) { $Versao = "$($ajustes -match 'jpackage\.app-version=')" -replace '^.*jpackage\.app-version=', '' }
if ($Versao -notmatch '^\d+\.\d+\.\d+$') { Falhar "versao invalida: '$Versao'" }
# Duas entregas diferentes com o mesmo numero deixam o cliente sem saber o que tem. A de teste nao vai a cliente.
$eEntrega = -not $Ensaio -and $Forma -cne 'teste'
if ($eEntrega) {
    $entregue = if (Test-Path -LiteralPath $UltimaEntrega) {
        "$(@(Get-Content -LiteralPath $UltimaEntrega) -match '^\d+\.\d+\.\d+$' | Select-Object -Last 1)"
    }
    if (-not $entregue) { Falhar "nao consegui ler o registro da ultima entrega ($UltimaEntrega)" }
    if ([version]$Versao -le [version]$entregue) {
        Falhar "a versao $entregue ja foi entregue; suba packageVersion em computador-telas\build.gradle.kts (a imagem e $Versao)"
    }
}

# Ferramenta de quem desenvolve nao vai para o cliente: o robo de linha de comando e, fora do ensaio dela, a prova.
Add-Type -AssemblyName System.IO.Compression.FileSystem
$jars = @(Get-ChildItem -LiteralPath (Join-Path $Imagem 'app') -Recurse -Filter *.jar)
if (-not $jars) { Falhar "nenhum .jar em app\: nao da para conferir o que vai no pacote" }
$formas = @()
foreach ($jar in $jars) {
    $zip = [IO.Compression.ZipFile]::OpenRead($jar.FullName)
    try {
        foreach ($doZip in $zip.Entries) {
            $classe = $doZip.FullName
            if ($classe -ceq 'barberflow-forma.txt') {
                $leitor = New-Object IO.StreamReader($doZip.Open())
                try { $formas += $leitor.ReadToEnd().Trim() } finally { $leitor.Dispose() }
            }
            if ($classe -clike 'ligacao/PrincipalKt*') { Falhar "$($jar.Name) leva o robo de linha de comando ($classe)" }
            if ($entrada -cnotlike 'prova.*' -and $classe -clike 'prova/*') { Falhar "$($jar.Name) leva a prova ($classe)" }
        }
    }
    finally { $zip.Dispose() }
}

# A forma vai marcada dentro do programa e dentro da ponte. Uma montagem nao passa pela outra.
if ($formas.Count -ne 1) { Falhar "a imagem nao diz de que forma foi montada (esperava uma marca barberflow-forma.txt, achei $($formas.Count))" }
if ($formas[0] -cne $Forma) { Falhar "a imagem e da forma '$($formas[0])' e a montagem pediu '$Forma': monte com -PformaBarber=$Forma" }
# So a ponte de venda atende o WhatsApp sem --so <contato>.
$daPonte = [Text.Encoding]::ASCII.GetString([IO.File]::ReadAllBytes((Join-Path $Imagem 'app\resources\ponte.exe')))
$marcas = @([regex]::Matches($daPonte, 'barberflow-ponte:(travada|venda)') | ForEach-Object { $_.Groups[1].Value } | Select-Object -Unique)
$esperada = if ($Forma -ceq 'venda') { 'venda' } else { 'travada' }
if ($marcas.Count -ne 1 -or $marcas[0] -cne $esperada) {
    Falhar "a ponte da imagem nao e a da forma '$Forma' (esperava barberflow-ponte:$esperada, achei '$($marcas -join ', ')')"
}
# De 1.0.0 para cima so a de venda. Assim o instalador tambem recusa por uma de teste por cima de uma de venda.
$maior = ([version]$Versao).Major
if ($Forma -ceq 'venda' -and $maior -lt 1) { Falhar "versao $Versao incoerente: a de venda comeca em 1.0.0" }
if ($Forma -cne 'venda' -and $maior -ge 1) { Falhar "versao $Versao incoerente: de 1.0.0 para cima so a de venda (pediram '$Forma')" }

# Licencas: o texto do repositorio, com a versao e o codigo-fonte do Java que vai dentro.
if (-not (Test-Path -LiteralPath $Licencas)) { Falhar "falta o texto das licencas ($Licencas)" }
$texto = Get-Content -LiteralPath $Licencas -Raw -Encoding UTF8
# A Skia leva outras bibliotecas por dentro (ICU, HarfBuzz...): um trecho de cada uma tem de estar no texto.
foreach ($trecho in 'Copyright (c) 2011 Google Inc.', 'Apache License', 'Version 2.0, January 2004', '{FONTE_DO_JAVA}',
        'UNICODE LICENSE V3', 'Old MIT', 'PNG Reference Library License version 2', 'Jean-loup Gailly and Mark Adler',
        'work of the Independent JPEG Group', 'D. R. Commander', 'Copyright (c) 2010, Google Inc.', 'Thai Open Source Software Center',
        'Advanced Micro Devices', 'Wuffs', 'SPIRV-Cross', 'Gson 2.11.0') {
    if (-not $texto.Contains($trecho)) { Falhar "o texto das licencas esta incompleto: falta '$trecho'" }
}
if (-not $JavaHome -or -not (Test-Path -LiteralPath "$JavaHome\release")) { Falhar "nao sei com qual Java a imagem foi montada: informe -JavaHome" }
$jdk = Get-Content -LiteralPath "$JavaHome\release"
if ((Valor $jdk 'IMPLEMENTOR') -notlike '*Adoptium*') {
    Falhar "monte a imagem com o Java Temurin (Eclipse Adoptium), que e o que LICENCAS.txt declara"
}
$doJava = Valor $release 'JAVA_VERSION'
if ((Valor $jdk 'JAVA_VERSION') -ne $doJava) { Falhar "a imagem leva o Java $doJava e -JavaHome aponta outro Java" }
if ((Valor $jdk 'JAVA_RUNTIME_VERSION') -notmatch '^((\d+)[\d.]*)\+(\d+)') { Falhar "o Java de -JavaHome nao diz o numero de compilacao" }
$numero, $linha, $compilacao = $Matches[1], $Matches[2], $Matches[3]
$fonte = "https://github.com/adoptium/temurin$linha-binaries/releases/download/jdk-$numero%2B$compilacao/OpenJDK${linha}U-jdk-sources_${numero}_$compilacao.tar.gz"

Write-Output "Imagem conferida: entrada $entrada, versao $Versao, forma $Forma."
if ($SoConferir) { return }

$texto = $texto.Replace('{VERSAO_DO_JAVA}', "$numero+$compilacao").Replace('{FONTE_DO_JAVA}', $fonte)
[IO.File]::WriteAllText((Join-Path $Imagem 'LICENCAS.txt'), $texto, (New-Object Text.UTF8Encoding $true))

if (-not $Iscc) { $Iscc = "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe", "$env:ProgramFiles\Inno Setup 6\ISCC.exe", "$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe" |
    Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1 }
if (-not $Iscc) { Falhar "o Inno Setup 6 nao esta neste computador (o CI ja tem)" }

# O nome do arquivo diz a forma.
$sufixo = @{ travado = 'instalador'; teste = 'TESTE-COM-WHATSAPP'; venda = 'VENDA' }[$Forma]
$arquivo = if ($Ensaio) { "ENSAIO-NAO-ENTREGAR-$Versao" } else { "BarberFlow-$Versao-$sufixo" }
$doEnsaio = if ($Ensaio) { '/DEnsaio=1' }   # liga os parametros que so a prova usa
& $Iscc "/DImagem=$Imagem" "/DVersao=$Versao" "/DArquivo=$arquivo" "/O$Saida" @($doEnsaio | Where-Object { $_ }) "$PSScriptRoot\BarberFlow.iss"
if ($LASTEXITCODE -ne 0) { Falhar "o Inno Setup recusou (codigo $LASTEXITCODE)" }
$pronto = Get-Item -LiteralPath (Join-Path $Saida "$arquivo.exe")
Write-Output ("{0} ({1:N1} MB) SHA-256 {2}" -f $pronto.FullName, ($pronto.Length / 1MB), (Get-FileHash -LiteralPath $pronto.FullName).Hash)
if ($eEntrega) {
    $comentarios = @(Get-Content -LiteralPath $UltimaEntrega) -match '^#'
    Set-Content -LiteralPath $UltimaEntrega (@($comentarios) + $Versao)
    Write-Output "Registrei a $Versao como entregue em ${UltimaEntrega}: faca o commit desse arquivo."
}
