# Prova a conferencia da pasta de ENTREGA de conferir-licencas.ps1, com imagem e arquivos de mentira em %TEMP%.
# Nao precisa de Java nem de imagem de verdade: powershell -File instalador-windows\testar-conferir-licencas.ps1
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$conferir = Join-Path $PSScriptRoot 'conferir-licencas.ps1'
$raiz = Join-Path $env:TEMP "bf-licencas-$([guid]::NewGuid())"
$script:falhas = 0

function Gravar($arquivo, $conteudo) {
    New-Item -ItemType Directory -Force (Split-Path $arquivo) | Out-Null
    [IO.File]::WriteAllText($arquivo, $conteudo)
}
function Imagem($java = '17.0.99+7') {
    $imagem = Join-Path $raiz "imagem-$([guid]::NewGuid())"
    New-Item -ItemType Directory -Force "$imagem\app" | Out-Null
    $jar = [IO.Compression.ZipFile]::Open("$imagem\app\gson-2.11.0.jar", 'Create')
    $jar.Dispose()
    Gravar "$imagem\app\skiko-windows-x64.dll" "libpng version 1.6.43`0 deflate 1.3.0.1 Copyright`0libjpeg-turbo version 2.1.4`0expat_2.5.0`0icudt74l"
    Gravar "$imagem\runtime\bin\server\jvm.dll" "abc`0$java`0abc"
    Gravar "$imagem\runtime\release" "JAVA_VERSION=`"$(($java -split '\+')[0])`""
    Gravar "$imagem\runtime\legal\java.base\LICENSE" 'GPL'
    $imagem
}
function Entrega($sem, $fontes = 'codigo do java') {
    $pasta = Join-Path $raiz "entrega-$([guid]::NewGuid())"
    New-Item -ItemType Directory -Force $pasta | Out-Null
    if ($sem -ne 'instalador') { Gravar "$pasta\BarberFlow-1.2.3-instalador.exe" 'x' }
    if ($sem -ne 'fontes') { Gravar "$pasta\java-fontes.tar.gz" $fontes }
    if ($sem -ne 'roteiros') { Gravar "$pasta\java-roteiros.zip" 'roteiros' }
    $pasta
}
function Esperar($nome, $trecho, $argumentos) {
    $todos = @{ Imagem = (Imagem); Licencas = $texto; Fontes = $tabela }
    foreach ($chave in $argumentos.Keys) { $todos[$chave] = $argumentos[$chave] }
    $saida = New-Object System.Collections.Generic.List[string]
    try { & $conferir @todos | ForEach-Object { $saida.Add("$_") } } catch { $saida.Add("$_") }
    if (("$saida") -like "*$trecho*") { Write-Output "ok: $nome" }
    else { Write-Output "FALHOU: $nome -> $saida"; $script:falhas++ }
}

try {
    $texto = Join-Path $raiz 'LICENCAS.txt'
    $citado = 'gson-2.11.0 skiko-windows-x64.dll libpng 1.6.43 zlib 1.3.0.1 libjpeg-turbo 2.1.4 Expat 2.5.0 ICU 74 java-fontes.tar.gz java-roteiros.zip'
    Gravar $texto $citado
    Gravar "$raiz\modelo" 'codigo do java'
    $tabela = @{ '17.0.99+7' = @{ Arquivo = 'java-fontes.tar.gz'; Soma = (Get-FileHash -LiteralPath "$raiz\modelo").Hash; Roteiros = 'java-roteiros.zip' } }
    $passa = 'Entrega conferida'

    Esperar 'entrega completa passa' $passa @{ Entrega = (Entrega) }
    Esperar 'recusa sem o codigo-fonte do Java' 'FALTA: java-fontes.tar.gz' @{ Entrega = (Entrega 'fontes') }
    Esperar 'recusa codigo-fonte com soma errada' 'soma nao bate' @{ Entrega = (Entrega -fontes 'outro arquivo') }
    Esperar 'recusa sem os roteiros de compilacao' 'FALTA: java-roteiros.zip' @{ Entrega = (Entrega 'roteiros') }
    Esperar 'recusa sem o instalador' 'instalador' @{ Entrega = (Entrega 'instalador') }
    # A forma de venda sai com outro nome; a de teste nao e entrega a cliente.
    $daVenda = Entrega 'instalador'
    Gravar "$daVenda\BarberFlow-1.2.3-VENDA.exe" 'x'
    Esperar 'o instalador de venda conta como entrega' $passa @{ Entrega = $daVenda }
    $doTeste = Entrega 'instalador'
    Gravar "$doTeste\BarberFlow-0.2.0-TESTE-COM-WHATSAPP.exe" 'x'
    Esperar 'o instalador de teste nao conta como entrega' 'instalador' @{ Entrega = $doTeste }
    Esperar 'recusa Java sem fontes registradas' 'nao esta na tabela' @{ Entrega = (Entrega); Imagem = (Imagem '17.0.98+1') }
    Esperar 'numero de compilacao diferente nao vale' 'nao esta na tabela' @{ Entrega = (Entrega); Imagem = (Imagem '17.0.99+70') }
    $outro = Join-Path $raiz 'LICENCAS-sem-nome.txt'
    Gravar $outro $citado.Replace('java-fontes.tar.gz', '')
    Esperar 'recusa texto que nao cita o arquivo que vai junto' 'java-fontes.tar.gz (texto' @{ Entrega = (Entrega); Licencas = $outro }
}
finally { Remove-Item -Recurse -Force -LiteralPath $raiz -ErrorAction SilentlyContinue }

if ($script:falhas) { Write-Output "$($script:falhas) falha(s)"; exit 1 }
Write-Output 'Conferencia da entrega: todas as recusas funcionam.'
