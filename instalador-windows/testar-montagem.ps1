# Testa as recusas do montar-instalador.ps1 com imagens de mentira numa pasta temporaria. Nao precisa de Java nem do Inno.
$ErrorActionPreference = 'Stop'
$montar = "$PSScriptRoot\montar-instalador.ps1"
$raiz = Join-Path ([IO.Path]::GetTempPath()) "bf-montagem-$([guid]::NewGuid())"
$falhas = 0
$antes = $env:GITHUB_ACTIONS

function Imagem($entrada, $modulos = 'java.base java.desktop jdk.crypto.ec jdk.unsupported', $sem = '') {
    $pasta = Join-Path $raiz ([guid]::NewGuid())
    $pecas = @{
        'Barber Flow.exe'         = 'x'
        'app\Barber Flow.cfg'     = "[Application]`r`napp.mainclass=$entrada`r`n`r`n[JavaOptions]`r`njava-options=-Djpackage.app-version=1.2.3"
        'app\resources\ponte.exe' = 'x'
        'runtime\bin\server\jvm.dll' = 'x'
        'runtime\release'         = "JAVA_VERSION=`"17`"`r`nMODULES=`"$modulos`""
    }
    foreach ($nome in $pecas.Keys) {
        if ($nome -eq $sem) { continue }
        $arquivo = Join-Path $pasta $nome
        New-Item -ItemType Directory -Force (Split-Path $arquivo) | Out-Null
        Set-Content -LiteralPath $arquivo $pecas[$nome]
    }
    $pasta
}

function Esperar($nome, $trecho, $argumentos) {
    try { $saida = "$(& $montar -SoConferir @argumentos)" } catch { $saida = "$_" }
    if ($saida -like "*$trecho*") { Write-Output "ok: $nome" }
    else { Write-Output "FALHOU: $nome -> $saida"; $script:falhas++ }
}

try {
    $env:GITHUB_ACTIONS = ''
    Esperar 'entrada de verdade passa' 'entrada de.Verdade, versao 1.2.3' @{ Imagem = (Imagem 'de.Verdade') }
    Esperar 'recusa a prova, que se apaga ao fechar' 'abre a PROVA' @{ Imagem = (Imagem 'prova.AbrirProvaKt') }
    Esperar 'recusa o ensaio fora do CI' 'so existe na maquina descartavel' @{ Imagem = (Imagem 'prova.AbrirProvaKt'); Ensaio = $true }
    foreach ($peca in 'app\resources\ponte.exe', 'runtime\release', 'Barber Flow.exe') {
        Esperar "recusa sem $peca" "falta $peca" @{ Imagem = (Imagem 'de.Verdade' -sem $peca) }
    }
    Esperar 'recusa Java sem o modulo da assinatura' 'modulo jdk.crypto.ec' @{ Imagem = (Imagem 'de.Verdade' 'java.base java.desktop jdk.unsupported') }
    Esperar 'nome parecido de modulo nao conta' 'modulo java.desktop' @{ Imagem = (Imagem 'de.Verdade' 'java.base java.desktop.extra jdk.crypto.ec jdk.unsupported') }
    Esperar 'recusa versao torta' 'versao invalida' @{ Imagem = (Imagem 'de.Verdade'); Versao = '1.0' }
    Esperar 'recusa pasta que nao existe' 'nao achei a imagem' @{ Imagem = (Join-Path $raiz 'nada') }
    $env:GITHUB_ACTIONS = 'true'
    Esperar 'no CI o ensaio passa' 'entrada prova.AbrirProvaKt' @{ Imagem = (Imagem 'prova.AbrirProvaKt'); Ensaio = $true }
    Esperar 'no CI, sem pedir ensaio, a prova continua recusada' 'abre a PROVA' @{ Imagem = (Imagem 'prova.AbrirProvaKt') }
}
finally {
    $env:GITHUB_ACTIONS = $antes
    Remove-Item -Recurse -Force $raiz -ErrorAction SilentlyContinue
}
if ($falhas) { throw "$falhas verificacao(oes) da montagem falharam" }
Write-Output 'Montagem: todas as recusas funcionam.'
