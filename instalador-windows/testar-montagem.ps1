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
function Jar($arquivo, $classes, $forma) {
    New-Item -ItemType Directory -Force (Split-Path $arquivo) | Out-Null
    $zip = [IO.Compression.ZipFile]::Open($arquivo, 'Create')
    try {
        foreach ($classe in $classes) { $null = $zip.CreateEntry($classe) }
        if ($forma) {
            $escritor = New-Object IO.StreamWriter($zip.CreateEntry('barberflow-forma.txt').Open())
            try { $escritor.Write($forma) } finally { $escritor.Dispose() }
        }
    }
    finally { $zip.Dispose() }
}
function Imagem($entrada = $doPrograma, $modulos = $modulosCertos, $sem = '', $classes = @('telas/JanelaKt.class'), $java = '17.0.13',
        $forma = 'travado', $versao = '', $ponte = '', $semMarca = $false) {
    $pasta = Join-Path $raiz ([guid]::NewGuid())
    # Sem dizer nada, uma imagem coerente: a versao e a ponte que aquela forma leva.
    if (-not $versao) { $versao = if ($forma -ceq 'venda') { '1.2.3' } else { '0.2.3' } }
    if (-not $ponte) { $ponte = "x barberflow-ponte:$(if ($forma -ceq 'venda') { 'venda' } else { 'travada' }) x" }
    $marca = if ($semMarca) { '' } else { $forma }
    $pecas = @{
        'Barber Flow.exe'            = 'x'
        'app\Barber Flow.cfg'        = "[Application]`r`napp.mainclass=$entrada`r`n`r`n[JavaOptions]`r`njava-options=-Djpackage.app-version=$versao"
        'app\resources\ponte.exe'    = $ponte
        'runtime\bin\server\jvm.dll' = 'x'
        'runtime\release'            = "JAVA_VERSION=`"$java`"`r`nMODULES=`"$modulos`""
    }
    foreach ($nome in $pecas.Keys) { if ($nome -ne $sem) { Gravar (Join-Path $pasta $nome) $pecas[$nome] } }
    if ($classes) { Jar (Join-Path $pasta 'app\programa.jar') $classes $marca }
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
    $todos = @{ JavaHome = $temurin; UltimaEntrega = (Entregues '0.2.2') }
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
    $passa = "entrada $doPrograma, versao 0.2.3"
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

    Esperar 'recusa a versao ja entregue' 'suba packageVersion' @{ Imagem = (Imagem); UltimaEntrega = (Entregues '0.2.3') }
    Esperar 'recusa versao mais velha que a entregue' 'suba packageVersion' @{ Imagem = (Imagem); UltimaEntrega = (Entregues '0.10.0') }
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

    # A forma (travado, teste ou venda) e marcada dentro do programa e tem de ser a que a montagem pediu.
    Esperar 'o travado nao passa por venda' "a imagem e da forma 'travado' e a montagem pediu 'venda'" @{ Imagem = (Imagem); Forma = 'venda' }
    Esperar 'o travado nao passa por teste' "a imagem e da forma 'travado' e a montagem pediu 'teste'" @{ Imagem = (Imagem); Forma = 'teste' }
    Esperar 'a venda nao sai sem pedir' "a imagem e da forma 'venda' e a montagem pediu 'travado'" @{ Imagem = (Imagem -forma 'venda') }
    Esperar 'o teste nao sai sem pedir' "a imagem e da forma 'teste' e a montagem pediu 'travado'" @{ Imagem = (Imagem -forma 'teste') }
    Esperar 'o teste nao passa por venda' "a imagem e da forma 'teste' e a montagem pediu 'venda'" @{ Imagem = (Imagem -forma 'teste'); Forma = 'venda' }
    Esperar 'imagem sem a marca da forma' 'nao diz de que forma' @{ Imagem = (Imagem -semMarca $true) }
    Esperar 'forma inventada' 'forma desconhecida' @{ Imagem = (Imagem); Forma = 'aberta' }
    Esperar 'forma com maiuscula nao vale' 'forma desconhecida' @{ Imagem = (Imagem -forma 'venda'); Forma = 'VENDA' }
    Esperar 'a de teste passa quando pedida' "entrada $doPrograma, versao 0.2.3, forma teste" @{ Imagem = (Imagem -forma 'teste'); Forma = 'teste' }
    Esperar 'a de venda passa quando pedida' "entrada $doPrograma, versao 1.2.3, forma venda" @{ Imagem = (Imagem -forma 'venda'); Forma = 'venda' }
    Esperar 'a ponte que atende todos nao vai no teste' 'a ponte da imagem nao e a da forma' @{ Imagem = (Imagem -forma 'teste' -ponte 'barberflow-ponte:venda'); Forma = 'teste' }
    Esperar 'nem no travado' 'a ponte da imagem nao e a da forma' @{ Imagem = (Imagem -ponte 'barberflow-ponte:venda') }
    Esperar 'a venda nao leva a ponte travada' 'a ponte da imagem nao e a da forma' @{ Imagem = (Imagem -forma 'venda' -ponte 'barberflow-ponte:travada'); Forma = 'venda' }
    Esperar 'ponte sem marca e recusada' 'a ponte da imagem nao e a da forma' @{ Imagem = (Imagem -ponte 'x') }
    Esperar 'venda com numero de versao de teste' 'a de venda comeca em 1.0.0' @{ Imagem = (Imagem -forma 'venda' -versao '0.9.0'); Forma = 'venda' }
    Esperar 'teste com numero de versao de venda' 'so a de venda' @{ Imagem = (Imagem -forma 'teste' -versao '1.0.0'); Forma = 'teste' }
    Esperar 'travado com numero de versao de venda' 'so a de venda' @{ Imagem = (Imagem -versao '1.0.0') }

    $env:GITHUB_ACTIONS = 'true'
    Esperar 'o ensaio nao existe para a de venda' 'o ensaio so existe para o programa travado' @{ Imagem = (Imagem -forma 'venda'); Forma = 'venda'; Ensaio = $true }
    Esperar 'o ensaio nao existe para a de teste' 'o ensaio so existe para o programa travado' @{ Imagem = (Imagem -forma 'teste'); Forma = 'teste'; Ensaio = $true }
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
    $registro = Entregues '0.2.2'
    $montagem = @{ Imagem = $imagem; JavaHome = $temurin; UltimaEntrega = $registro; Saida = "$raiz\saida"; Iscc = $inno }
    try { $null = & $montar @montagem } catch { Write-Output "$_" }
    Certo 'a entrega sai' (Test-Path -LiteralPath "$raiz\saida\BarberFlow-0.2.3-instalador.exe")
    $licencas = "$(Get-Content -LiteralPath "$imagem\LICENCAS.txt" -Raw -Encoding UTF8 -ErrorAction SilentlyContinue)"
    Certo 'o pacote leva a licenca da Skia' $licencas.Contains('Copyright (c) 2011 Google Inc.')
    Certo 'o pacote leva a Apache 2.0 inteira' $licencas.Contains('END OF TERMS AND CONDITIONS')
    Certo 'e o endereco do codigo-fonte do Java usado' $licencas.Contains('https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.13%2B11/OpenJDK17U-jdk-sources_17.0.13_11.tar.gz')
    Certo 'sem lacuna por preencher' (-not ($licencas -match '\{[A-Z_]+\}'))
    Certo 'a entrega fica registrada' ((Get-Content -LiteralPath $registro | Select-Object -Last 1) -eq '0.2.3')
    Certo 'o instalador da entrega nao tem os atalhos do ensaio' (-not (@(Get-Content -LiteralPath "$raiz\inno-args.txt") -match '^/DEnsaio'))
    try { $segunda = "$(& $montar @montagem)" } catch { $segunda = "$_" }
    Certo 'a mesma versao nao e entregue duas vezes' ($segunda -like '*suba packageVersion*')

    # O nome do arquivo diz a forma, e so o que vai a cliente conta como entrega.
    $registro = Entregues '0.2.2'
    $montagem = @{ Imagem = (Imagem -forma 'teste'); Forma = 'teste'; JavaHome = $temurin; UltimaEntrega = $registro; Saida = "$raiz\saida-teste"; Iscc = $inno }
    try { $null = & $montar @montagem } catch { Write-Output "$_" }
    Certo 'a de teste sai com o nome de teste' (Test-Path -LiteralPath "$raiz\saida-teste\BarberFlow-0.2.3-TESTE-COM-WHATSAPP.exe")
    Certo 'a de teste nao conta como entrega' ((Get-Content -LiteralPath $registro | Select-Object -Last 1) -eq '0.2.2')
    $registro = Entregues '0.2.2'
    $montagem = @{ Imagem = (Imagem -forma 'venda'); Forma = 'venda'; JavaHome = $temurin; UltimaEntrega = $registro; Saida = "$raiz\saida-venda"; Iscc = $inno }
    try { $null = & $montar @montagem } catch { Write-Output "$_" }
    Certo 'a de venda sai com o nome de venda' (Test-Path -LiteralPath "$raiz\saida-venda\BarberFlow-1.2.3-VENDA.exe")
    Certo 'a de venda fica registrada como entrega' ((Get-Content -LiteralPath $registro | Select-Object -Last 1) -eq '1.2.3')

    $env:GITHUB_ACTIONS = 'true'
    $registro = Entregues '0.2.2'
    $montagem = @{ Imagem = (Imagem 'prova.AbrirProvaKt' -classes $daProva); Ensaio = $true; JavaHome = $temurin; UltimaEntrega = $registro; Saida = "$raiz\saida"; Iscc = $inno }
    try { $null = & $montar @montagem } catch { Write-Output "$_" }
    Certo 'o ensaio sai com o nome de ensaio' (Test-Path -LiteralPath "$raiz\saida\ENSAIO-NAO-ENTREGAR-0.2.3.exe")
    Certo 'o ensaio leva os atalhos de prova' (@(Get-Content -LiteralPath "$raiz\inno-args.txt") -contains '/DEnsaio=1')
    Certo 'o ensaio nao conta como entrega' ((Get-Content -LiteralPath $registro | Select-Object -Last 1) -eq '0.2.2')
}
finally {
    $env:GITHUB_ACTIONS = $antes
    Remove-Item -Recurse -Force $raiz -ErrorAction SilentlyContinue
}
if ($falhas) { throw "$falhas verificacao(oes) da montagem falharam" }
Write-Output 'Montagem: todas as recusas funcionam.'
