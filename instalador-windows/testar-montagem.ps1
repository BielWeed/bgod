# Testa as recusas do montar-instalador.ps1 com imagens de mentira numa pasta temporaria. Nao precisa de Java nem do Inno.
$ErrorActionPreference = 'Stop'
$montar = "$PSScriptRoot\montar-instalador.ps1"
$raiz = Join-Path ([IO.Path]::GetTempPath()) "bf-montagem-$([guid]::NewGuid())"
$falhas = 0
$antes = $env:GITHUB_ACTIONS
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem

$doPrograma = 'principal.AbrirBarberKt'
$modulosCertos = 'java.base java.desktop jdk.crypto.ec jdk.localedata jdk.unsupported'

function Gravar($arquivo, $linhas) {
    New-Item -ItemType Directory -Force (Split-Path $arquivo) | Out-Null
    Set-Content -LiteralPath $arquivo $linhas
}
function Jar($arquivo, $classes) {
    New-Item -ItemType Directory -Force (Split-Path $arquivo) | Out-Null
    $zip = [IO.Compression.ZipFile]::Open($arquivo, 'Create')
    try { foreach ($classe in $classes) { $null = $zip.CreateEntry($classe) } } finally { $zip.Dispose() }
}
function Imagem($entrada = $doPrograma, $modulos = $modulosCertos, $sem = '', $classes = @('telas/JanelaKt.class'), $java = '17.0.13') {
    $pasta = Join-Path $raiz ([guid]::NewGuid())
    $pecas = @{
        'Barber Flow.exe'            = 'x'
        'app\Barber Flow.cfg'        = "[Application]`r`napp.mainclass=$entrada`r`n`r`n[JavaOptions]`r`njava-options=-Djpackage.app-version=1.2.3"
        'app\resources\ponte.exe'    = 'x'
        'runtime\bin\server\jvm.dll' = 'x'
        'runtime\release'            = "JAVA_VERSION=`"$java`"`r`nMODULES=`"$modulos`""
    }
    foreach ($nome in $pecas.Keys) { if ($nome -ne $sem) { Gravar (Join-Path $pasta $nome) $pecas[$nome] } }
    if ($classes) { Jar (Join-Path $pasta 'app\programa.jar') $classes }
    $pasta
}
function Jdk($dono = 'Eclipse Adoptium', $java = '17.0.13') {
    $pasta = Join-Path $raiz ([guid]::NewGuid())
    Gravar "$pasta\release" "IMPLEMENTOR=`"$dono`"`r`nJAVA_RUNTIME_VERSION=`"$java+11`"`r`nJAVA_VERSION=`"$java`""
    $pasta
}
function Entregues($versao) {
    $arquivo = Join-Path $raiz "entregues-$([guid]::NewGuid()).txt"
    Gravar $arquivo "# ultima entrega`r`n$versao"
    $arquivo
}

function Completar($argumentos) {
    $todos = @{ JavaHome = $temurin; UltimaEntrega = (Entregues '1.2.2') }
    foreach ($chave in $argumentos.Keys) { $todos[$chave] = $argumentos[$chave] }
    $todos
}
function Esperar($nome, $trecho, $argumentos) {
    $todos = Completar $argumentos
    try { $saida = "$(& $montar -SoConferir @todos)" } catch { $saida = "$_" }
    if ($saida -like "*$trecho*") { Write-Output "ok: $nome" }
    else { Write-Output "FALHOU: $nome -> $saida"; $script:falhas++ }
}
function Certo($nome, $condicao) {
    if ($condicao) { Write-Output "ok: $nome" } else { Write-Output "FALHOU: $nome"; $script:falhas++ }
}

try {
    $temurin = Jdk
    $passa = "entrada $doPrograma, versao 1.2.3"
    $env:GITHUB_ACTIONS = ''
    Esperar 'a entrada do programa passa' $passa @{ Imagem = (Imagem) }
    Esperar 'so a entrada do programa passa' 'so aceita principal.AbrirBarberKt' @{ Imagem = (Imagem 'de.OutraKt') }
    Esperar 'o robo de linha de comando nao e entrada' 'so aceita principal.AbrirBarberKt' @{ Imagem = (Imagem 'ligacao.PrincipalKt') }
    Esperar 'recusa a prova, que se apaga ao fechar' 'abre a PROVA' @{ Imagem = (Imagem 'prova.AbrirProvaKt') }
    Esperar 'recusa o ensaio fora do CI' 'so existe na maquina descartavel' @{ Imagem = (Imagem 'prova.AbrirProvaKt'); Ensaio = $true }
    foreach ($peca in 'app\resources\ponte.exe', 'runtime\release', 'Barber Flow.exe') {
        Esperar "recusa sem $peca" "falta $peca" @{ Imagem = (Imagem -sem $peca) }
    }
    Esperar 'recusa Java sem o modulo da assinatura' 'modulo jdk.crypto.ec' @{ Imagem = (Imagem -modulos 'java.base java.desktop jdk.localedata jdk.unsupported') }
    Esperar 'recusa Java sem os dias em portugues' 'modulo jdk.localedata' @{ Imagem = (Imagem -modulos 'java.base java.desktop jdk.crypto.ec jdk.unsupported') }
    Esperar 'nome parecido de modulo nao conta' 'modulo java.desktop' @{ Imagem = (Imagem -modulos 'java.base java.desktop.extra jdk.crypto.ec jdk.localedata jdk.unsupported') }
    Esperar 'recusa versao torta' 'versao invalida' @{ Imagem = (Imagem); Versao = '1.0' }
    Esperar 'recusa pasta que nao existe' 'nao achei a imagem' @{ Imagem = (Join-Path $raiz 'nada') }

    Esperar 'recusa a versao ja entregue' 'suba packageVersion' @{ Imagem = (Imagem); UltimaEntrega = (Entregues '1.2.3') }
    Esperar 'recusa versao mais velha que a entregue' 'suba packageVersion' @{ Imagem = (Imagem); UltimaEntrega = (Entregues '1.10.0') }
    Esperar 'sem o registro da ultima entrega nao monta' 'registro da ultima entrega' @{ Imagem = (Imagem); UltimaEntrega = (Join-Path $raiz 'sumiu.txt') }
    Esperar 'registro ilegivel nao conta' 'registro da ultima entrega' @{ Imagem = (Imagem); UltimaEntrega = (Entregues 'nenhuma') }

    Esperar 'recusa o robo de linha de comando dentro do jar' 'linha de comando' @{ Imagem = (Imagem -classes 'telas/JanelaKt.class', 'ligacao/PrincipalKt.class') }
    Esperar 'recusa a prova dentro do jar' 'leva a prova' @{ Imagem = (Imagem -classes 'telas/JanelaKt.class', 'prova/AbrirProvaKt.class') }
    Esperar 'recusa imagem sem jar, que nao daria para conferir' 'nenhum .jar' @{ Imagem = (Imagem -classes @()) }

    Esperar 'recusa Java que nao e o Temurin das licencas' 'Temurin' @{ Imagem = (Imagem); JavaHome = (Jdk 'Oracle Corporation') }
    Esperar 'recusa Java de outra versao que o da imagem' 'outro Java' @{ Imagem = (Imagem -java '17.0.9') }
    Esperar 'recusa sem saber o Java da montagem' 'informe -JavaHome' @{ Imagem = (Imagem); JavaHome = (Join-Path $raiz 'sem-jdk') }
    Esperar 'recusa sem o texto das licencas' 'texto das licencas' @{ Imagem = (Imagem); Licencas = (Join-Path $raiz 'sumiu.txt') }
    $pela = Join-Path $raiz 'licencas-pela-metade.txt'
    Gravar $pela 'Apache License, Version 2.0, January 2004. {FONTE_DO_JAVA}'
    Esperar 'recusa licencas sem a da Skia' 'Copyright (c) 2011 Google Inc.' @{ Imagem = (Imagem); Licencas = $pela }

    # O texto do repositorio, sem uma das bibliotecas que a Skia leva por dentro: a montagem tem de recusar.
    $inteiro = Get-Content -LiteralPath "$PSScriptRoot\LICENCAS.txt" -Raw -Encoding UTF8
    foreach ($trecho in 'UNICODE LICENSE V3', 'Old MIT', 'PNG Reference Library License version 2', 'Jean-loup Gailly and Mark Adler',
            'work of the Independent JPEG Group', 'D. R. Commander', 'Copyright (c) 2010, Google Inc.', 'Thai Open Source Software Center',
            'Advanced Micro Devices', 'Wuffs', 'SPIRV-Cross', 'Gson 2.11.0') {
        $sem = Join-Path $raiz "licencas-sem-$([guid]::NewGuid()).txt"
        [IO.File]::WriteAllText($sem, $inteiro.Replace($trecho, ''), (New-Object Text.UTF8Encoding $true))
        Esperar "recusa licencas sem '$trecho'" "falta '$trecho'" @{ Imagem = (Imagem); Licencas = $sem }
    }

    $env:GITHUB_ACTIONS = 'true'
    $daProva = @('telas/JanelaKt.class', 'prova/AbrirProvaKt.class')
    Esperar 'no CI o ensaio passa, com a prova no jar' 'entrada prova.AbrirProvaKt' @{ Imagem = (Imagem 'prova.AbrirProvaKt' -classes $daProva); Ensaio = $true }
    Esperar 'no CI o ensaio da entrada de verdade tambem passa' $passa @{ Imagem = (Imagem); Ensaio = $true }
    Esperar 'nem no ensaio o robo de linha de comando vai' 'linha de comando' @{ Imagem = (Imagem 'prova.AbrirProvaKt' -classes 'ligacao/PrincipalKt.class'); Ensaio = $true }
    Esperar 'no CI, sem pedir ensaio, a prova continua recusada' 'abre a PROVA' @{ Imagem = (Imagem 'prova.AbrirProvaKt' -classes $daProva) }

    # A montagem inteira, com um "Inno" de mentira que anota o que recebeu e cria o arquivo.
    $env:GITHUB_ACTIONS = ''
    $inno = Join-Path $raiz 'inno.ps1'
    Gravar $inno @'
Set-Content -LiteralPath "$PSScriptRoot\inno-args.txt" $args
$nome = "$($args -like '/DArquivo=*')" -replace '^/DArquivo=', ''
$pasta = "$($args -like '/O*')" -replace '^/O', ''
New-Item -ItemType Directory -Force $pasta | Out-Null
Set-Content -LiteralPath "$pasta\$nome.exe" 'x'
exit 0
'@
    $imagem = Imagem
    $registro = Entregues '1.2.2'
    $montagem = @{ Imagem = $imagem; JavaHome = $temurin; UltimaEntrega = $registro; Saida = "$raiz\saida"; Iscc = $inno }
    try { $null = & $montar @montagem } catch { Write-Output "$_" }
    Certo 'a entrega sai' (Test-Path -LiteralPath "$raiz\saida\BarberFlow-1.2.3-instalador.exe")
    $licencas = "$(Get-Content -LiteralPath "$imagem\LICENCAS.txt" -Raw -Encoding UTF8 -ErrorAction SilentlyContinue)"
    Certo 'o pacote leva a licenca da Skia' $licencas.Contains('Copyright (c) 2011 Google Inc.')
    Certo 'o pacote leva a Apache 2.0 inteira' $licencas.Contains('END OF TERMS AND CONDITIONS')
    Certo 'e o endereco do codigo-fonte do Java usado' $licencas.Contains('https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.13%2B11/OpenJDK17U-jdk-sources_17.0.13_11.tar.gz')
    Certo 'sem lacuna por preencher' (-not ($licencas -match '\{[A-Z_]+\}'))
    Certo 'a entrega fica registrada' ((Get-Content -LiteralPath $registro | Select-Object -Last 1) -eq '1.2.3')
    Certo 'o instalador da entrega nao tem os atalhos do ensaio' (-not (@(Get-Content -LiteralPath "$raiz\inno-args.txt") -match '^/DEnsaio'))
    try { $segunda = "$(& $montar @montagem)" } catch { $segunda = "$_" }
    Certo 'a mesma versao nao e entregue duas vezes' ($segunda -like '*suba packageVersion*')

    $env:GITHUB_ACTIONS = 'true'
    $registro = Entregues '1.2.2'
    $montagem = @{ Imagem = (Imagem 'prova.AbrirProvaKt' -classes $daProva); Ensaio = $true; JavaHome = $temurin; UltimaEntrega = $registro; Saida = "$raiz\saida"; Iscc = $inno }
    try { $null = & $montar @montagem } catch { Write-Output "$_" }
    Certo 'o ensaio sai com o nome de ensaio' (Test-Path -LiteralPath "$raiz\saida\ENSAIO-NAO-ENTREGAR-1.2.3.exe")
    Certo 'o ensaio leva os atalhos de prova' (@(Get-Content -LiteralPath "$raiz\inno-args.txt") -contains '/DEnsaio=1')
    Certo 'o ensaio nao conta como entrega' ((Get-Content -LiteralPath $registro | Select-Object -Last 1) -eq '1.2.2')
}
finally {
    $env:GITHUB_ACTIONS = $antes
    Remove-Item -Recurse -Force $raiz -ErrorAction SilentlyContinue
}
if ($falhas) { throw "$falhas verificacao(oes) da montagem falharam" }
Write-Output 'Montagem: todas as recusas funcionam.'
