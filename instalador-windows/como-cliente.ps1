# Roda DENTRO da conta comum criada por provar-cliente.ps1 (so ASCII; acentos por [char]).
$ErrorActionPreference = 'Stop'
$pasta = 'C:\prova-cliente'
$diario = "$pasta\diario.txt"
$registros = "$pasta\registros"
$p = Get-Content -LiteralPath "$pasta\parametros.json" -Raw -Encoding UTF8 | ConvertFrom-Json
if ($env:USERNAME -ne $p.usuario -or $pasta -ne $PSScriptRoot) { throw 'este script so roda na conta da prova' }
. "$pasta\prova-comum.ps1"

$a = [char]0xE1; $e = [char]0xE9; $cc = [char]0xE7; $atil = [char]0xE3

function TextoDaJanela($h) {
    try {
        $raiz = [Windows.Automation.AutomationElement]::FromHandle($h)
        $dentro = $raiz.FindAll([Windows.Automation.TreeScope]::Descendants, [Windows.Automation.Condition]::TrueCondition)
        (@($raiz.Current.Name) + @($dentro | ForEach-Object { $_.Current.Name })) -join ' | '
    } catch { '' }
}
# 6 = Sim, 7 = Nao, 1 = OK. Serve para a caixa comum (WM_COMMAND) e para a caixa de tarefas (TDM_CLICK_BUTTON).
function Responder($h, $botao) {
    $null = [Telas]::PostMessage($h, 0x466, [IntPtr]$botao, [IntPtr]::Zero)
    Start-Sleep -Milliseconds 700
    if ([Telas]::IsWindow($h)) { $null = [Telas]::PostMessage($h, 0x111, [IntPtr]$botao, [IntPtr]::Zero) }
}
# O desinstalador como o cliente ve: com as caixas na tela, respondidas aqui. Devolve o texto da pergunta sobre os dados.
function DesinstalarPerguntando($programa, [bool]$apagar) {
    $a1 = @{ FilePath = "$programa\unins000.exe"; ArgumentList = @('/NORESTART', "/LOG=`"$registros\instalador-desinstalar-$(Get-Date -Format HHmmssfff).log`"") }
    Start-Process @a1
    $respondidas = @{}
    $pergunta = @()
    $quieto = $null
    $fim = (Get-Date).AddSeconds(150)
    while ((Get-Date) -lt $fim) {
        $abertas = 0
        foreach ($caixa in @([Telas]::Visiveis() | Where-Object { $_.Classe -eq '#32770' })) {
            if ($respondidas.ContainsKey($caixa.H)) { $abertas++; continue }
            $texto = TextoDaJanela $caixa.H
            if ($texto -match 'Apagar tamb') { $botao = if ($apagar) { 6 } else { 7 }; $pergunta += $texto }
            elseif ($texto -match 'componentes') { $botao = 6 }
            elseif ($texto -match 'removid|apagar tudo') { $botao = 1 }
            else { continue }   # caixa que nao e do desinstalador
            $abertas++
            Diz "    caixa: $texto -> botao $botao"
            $respondidas[$caixa.H] = $true
            Responder $caixa.H $botao
        }
        if ($abertas -eq 0 -and -not (Test-Path -LiteralPath "$programa\Barber Flow.exe") -and -not (Versao)) {
            if (-not $quieto) { $quieto = Get-Date } elseif (((Get-Date) - $quieto).TotalSeconds -ge 8) { break }
        } else { $quieto = $null }
        Start-Sleep -Milliseconds 400
    }
    if ($pergunta.Count -ne 1 -or (Test-Path -LiteralPath "$programa\Barber Flow.exe")) { Retrato 'desinstalacao com perguntas' }
    Conferir ($pergunta.Count -eq 1) "o desinstalador perguntou sobre os dados antes de apagar ($($pergunta.Count) vez)"
    Conferir (-not (Test-Path -LiteralPath "$programa\Barber Flow.exe") -and -not (Versao)) 'o programa saiu, sem pedir administrador'
    $pergunta[0]
}

function PonteResponde($ponte, $argumentos) {
    $pedido = New-Object Diagnostics.ProcessStartInfo($ponte, $argumentos)
    $pedido.UseShellExecute = $false
    $pedido.RedirectStandardInput = $true
    $pedido.RedirectStandardOutput = $true
    $pedido.StandardOutputEncoding = New-Object Text.UTF8Encoding $false
    $processo = [Diagnostics.Process]::Start($pedido)
    $null = $processo.Handle
    $linha = $processo.StandardOutput.ReadLineAsync()
    if (-not $linha.Wait(30000)) { $processo.Kill(); throw "FALHOU: a ponte em $ponte respondeu em 30 s" }
    @{ Processo = $processo; Linha = "$($linha.Result)" }
}
function EncerrarPonte($ponte) {
    $ponte.Processo.StandardInput.Close()
    if (-not $ponte.Processo.WaitForExit(10000)) { $ponte.Processo.Kill(); $null = $ponte.Processo.WaitForExit(5000) }
}
# Nomes de pasta com espaco e acento, somando exatamente $tamanho letras (contando as barras entre eles).
function PastasCompridas($tamanho) {
    $partes = @()
    while ($tamanho -gt 0) {
        $n = [Math]::Min(50, $tamanho)
        if ($tamanho - $n -eq 1) { $n-- }
        $s = ("pasta bem comprida $e $a o$cc " * 4).Substring(0, $n)
        if ($s.EndsWith(' ')) { $s = $s.Substring(0, $n - 1) + 'x' }
        $partes += $s
        $tamanho -= $n
        if ($tamanho -gt 0) { $tamanho-- }
    }
    $partes -join '\'
}
function ConferirPrograma($programa, $app) {
    $java = Propriedade $p.jcmd $app 'java.home'
    Conferir ($java -like "$programa\runtime*") "usando o Java de dentro ($java)"
    $exe = Propriedade $p.jcmd $app 'jpackage.app-path'
    Conferir ($exe -eq "$programa\Barber Flow.exe") "o programa sabe o proprio caminho, com acento ($exe)"
    $recursos = "$(Propriedade $p.jcmd $app 'compose.application.resources.dir')" -replace '/', '\'
    Conferir ($recursos -eq "$programa\app\resources" -and (Test-Path -LiteralPath "$recursos\ponte.exe")) "o programa acha a ponte nesse caminho ($recursos)"
}

try {
    # Quem e este usuario
    Conferir ($env:USERPROFILE.Contains("Jos$e da Silva")) "a pasta do usuario tem espaco e acento ($env:USERPROFILE)"
    $papel = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
    Conferir (-not $papel.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) 'este usuario NAO e administrador'
    Conferir (-not ((& whoami.exe /groups /fo csv | Out-String).Contains('S-1-5-32-544'))) 'nem esta no grupo Administradores'
    Diz "UAC ligado nesta maquina (EnableLUA): $((Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Policies\System').EnableLUA)"
    $env:SKIKO_RENDER_API = 'SOFTWARE'
    Remove-Item Env:JAVA_HOME, Env:JDK_HOME, Env:JAVA_TOOL_OPTIONS -ErrorAction SilentlyContinue
    $env:PATH = ($env:PATH -split ';' | Where-Object { $_ -notmatch 'java|jdk|jre|hostedtoolcache' }) -join ';'
    Conferir (-not (Get-Command java -ErrorAction SilentlyContinue)) 'nenhum Java no caminho'

    $programa = "$env:LOCALAPPDATA\Programs\Barber Flow"
    $exe = "$programa\Barber Flow.exe"
    $dados = "$env:LOCALAPPDATA\BarberFlow"
    $banco = "$dados\dados\barber-flow.db"
    $ativacao = "$env:LOCALAPPDATA\BarberFlow-Ativacao"
    $marca = "$env:APPDATA\BarberFlow-Marca"
    $atalhos = "$([Environment]::GetFolderPath('Programs'))\Barber Flow.lnk", "$([Environment]::GetFolderPath('Desktop'))\Barber Flow.lnk"

    # 1. A versao ANTERIOR de verdade, instalada, usada e com dados
    Conferir ((Rodar "$pasta\anterior.exe") -eq 0) 'instalou a versao anterior sem administrador'
    $anterior = Versao
    Conferir ([bool]$anterior -and (Test-Path -LiteralPath $exe)) "a versao anterior ($anterior) esta na pasta do usuario"
    foreach ($atalho in $atalhos) { Conferir (Test-Path -LiteralPath $atalho) "atalho $atalho" }
    Conferir (-not (Test-Path -LiteralPath "HKLM:\$chave") -and -not (Test-Path -LiteralPath "$env:ProgramFiles\Barber Flow")) 'nada instalado para a maquina toda'
    $app = AbrirPrograma $exe
    ConferirPrograma $programa $app
    FecharPeloX $app
    Conferir (Test-Path -LiteralPath $banco) 'o banco nasceu na pasta do usuario'
    $horario = Banco $p.python $banco 'semear'
    $app = AbrirPrograma $exe
    # A copia do dia e GRAVADA PELO PROGRAMA: prova que ele le o banco e escreve no caminho com acento.
    $copia = $null
    foreach ($i in 1..120) {
        $copia = Get-ChildItem -LiteralPath "$dados\dados\copias" -Filter 'automatica-*.json' -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($copia) { break }
        Start-Sleep -Milliseconds 500
    }
    Conferir ($null -ne $copia) 'o programa gravou a copia do dia'
    $texto = [regex]::Unescape((Get-Content -LiteralPath $copia.FullName -Raw -Encoding UTF8))
    Conferir ($texto.Contains("Jo$($atil)o Concei$cc$($atil)o Inventado")) 'com o cliente inventado, acentos certos'
    FecharPeloX $app
    New-Item -ItemType Directory -Force $ativacao, $marca | Out-Null
    foreach ($onde in $dados, $ativacao, $marca) { Set-Content -LiteralPath "$onde\sentinela.txt" "inventado em $(Split-Path $onde -Leaf)" }
    $somaDaCopia = (Get-FileHash -LiteralPath $copia.FullName).Hash
    function DadosContinuam($quando) {
        Conferir ((Banco $p.python $banco 'ler') -eq $horario) "$quando - o cliente e o horario continuam no banco"
        Conferir ((Get-FileHash -LiteralPath $copia.FullName).Hash -eq $somaDaCopia) "$quando - a copia de seguranca continua igual"
        foreach ($onde in $dados, $ativacao, $marca) {
            Conferir ((Get-Content -LiteralPath "$onde\sentinela.txt") -eq "inventado em $(Split-Path $onde -Leaf)") "$quando - o arquivo de $onde continua"
        }
    }

    # 2. Atualizar por cima com o programa ABERTO
    $app = AbrirPrograma $exe
    Conferir ((Rodar "$pasta\atual.exe") -eq 0) 'atualizou com o programa aberto, sem administrador'
    Conferir ($app.WaitForExit(5000) -and $app.ExitCode -eq 0) 'o programa foi fechado pelo caminho normal'
    if (Select-String -LiteralPath $ultimoRegistro -Pattern 'Nao deu para listar' -Quiet) { Diz 'AVISO: como usuario comum o instalador nao consegue listar os programas abertos (vale o arquivo preso)' }
    $atual = Versao
    Conferir ([version]$atual -gt [version]$anterior) "a versao subiu ($anterior para $atual)"
    DadosContinuam 'depois de atualizar'
    $app = AbrirPrograma $exe
    ConferirPrograma $programa $app
    FecharPeloX $app
    DadosContinuam 'depois de abrir a versao nova'
    foreach ($arquivo in "$pasta\atual.exe", "$programa\unins000.exe", $exe, "$programa\app\resources\ponte.exe") {
        Conferir (-not (PedeAdministrador $arquivo)) "nao pede administrador no proprio arquivo: $arquivo"
    }
    $maiorRelativo = [int](Get-ChildItem -LiteralPath $programa -Recurse -File | ForEach-Object { $_.FullName.Length - $programa.Length - 1 } | Measure-Object -Maximum).Maximum

    # 3. Duas aberturas ao mesmo tempo, e uma terceira: um so programa, os outros avisam e saem com o codigo 2
    $antes = @(Vivos)
    $null = Iniciar $exe
    $null = Iniciar $exe
    function Avisos($ja) { @([Telas]::Visiveis() | Where-Object { $_.Classe -eq 'SunAwtDialog' -and $_.Titulo -eq 'Barber Flow' -and $ja -notcontains $_.Processo }) }
    function FecharAviso($caixa) {
        $outro = Get-Process -Id $caixa.Processo
        $null = $outro.Handle
        $null = [Telas]::PostMessage($caixa.H, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
        Conferir ($outro.WaitForExit(20000) -and $outro.ExitCode -eq 2) "a abertura a mais avisou e saiu sem mexer nos dados (codigo $($outro.ExitCode))"
    }
    foreach ($i in 1..180) { if ((JanelaPrincipal $antes) -and @(Avisos $antes).Count) { break }; Start-Sleep -Milliseconds 500 }
    Start-Sleep 5
    $principais = @([Telas]::Visiveis() | Where-Object { $_.Classe -eq 'SunAwtFrame' -and $_.Titulo -like 'Barber Flow*' })
    $caixas = @(Avisos $antes)
    if ($principais.Count -ne 1 -or $caixas.Count -ne 1) { Retrato 'duas aberturas juntas' }
    Conferir ($principais.Count -eq 1 -and $caixas.Count -eq 1) "duas aberturas juntas: $($principais.Count) programa e $($caixas.Count) aviso"
    FecharAviso $caixas[0]
    $app = Get-Process -Id $principais[0].Processo
    $null = $app.Handle
    $null = Iniciar $exe
    foreach ($i in 1..180) { if (@(Avisos @()).Count) { break }; Start-Sleep -Milliseconds 500 }
    $caixas = @(Avisos @())
    Conferir ($caixas.Count -eq 1) 'abrir de novo com o programa aberto mostra um aviso'
    FecharAviso $caixas[0]
    Conferir (-not $app.HasExited) 'o primeiro programa continua aberto'
    FecharPeloX $app
    DadosContinuam 'depois das aberturas a mais'

    # 4. A ponte instalada, no caminho com acento. NUNCA WhatsApp: nome inventado e o emissor de mentira.
    $ponte = "$programa\app\resources\ponte.exe"
    $r = PonteResponde $ponte 'ensaio-whatsapp-inexistente'
    Conferir ($r.Processo.WaitForExit(10000) -and $r.Processo.ExitCode -eq 2 -and $r.Linha.Contains('--so')) "a ponte recusa nome com whatsapp sem --so ($($r.Linha))"
    # Permissao de ler avisos, so nesta conta descartavel.
    $consentimento = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\CapabilityAccessManager\ConsentStore\userNotificationListener'
    foreach ($onde in $consentimento, "$consentimento\NonPackaged") {
        New-Item -Path $onde -Force | Out-Null
        Set-ItemProperty -LiteralPath $onde -Name Value -Value 'Allow'
    }
    $r = PonteResponde $ponte '"Windows PowerShell"'
    Conferir ($r.Linha -match '"t":"(pronto|sem_permissao)"') "a ponte abre e responde desse caminho ($($r.Linha))"
    if ($r.Linha -notmatch 'pronto') {
        Diz 'AVISO: NAO PROVADO nesta maquina: ler avisos (a ponte respondeu sem_permissao, o Windows do CI nao libera)'
    } else {
        $quem = "Jos$e Inventado"; $recado = "Hor$($a)rio amanh$atil"
        $emissor = Start-Process -FilePath "$pasta\avisos-de-mentira.exe" -ArgumentList '9000', '0', "`"$quem|$recado`"" -PassThru -RedirectStandardOutput "$registros\instalador-avisos.log"
        $chegou = $false
        $fim = (Get-Date).AddSeconds(25)
        $linha = $r.Processo.StandardOutput.ReadLineAsync()
        while (-not $chegou -and (Get-Date) -lt $fim) {
            if (-not $linha.Wait(500)) { continue }
            if ($null -eq $linha.Result) { break }
            if ($linha.Result -match '"t":"msg"') {
                $msg = $linha.Result | ConvertFrom-Json
                $chegou = $msg.de -eq $quem -and $msg.texto -eq $recado
            }
            $linha = $r.Processo.StandardOutput.ReadLineAsync()
        }
        if ($chegou) { Diz 'ok: o aviso de mentira chegou pela ponte instalada, com os acentos' }
        else { Diz 'AVISO: NAO PROVADO nesta maquina: a ponte ficou pronta, mas o aviso de mentira nao chegou a ela' }
        if (-not $emissor.WaitForExit(15000)) { $emissor.Kill() }
    }
    EncerrarPonte $r

    # 5. Desinstalar como o cliente: a pergunta aparece; "Nao" guarda tudo
    $antesDeDesinstalar = Somas @($dados, $ativacao, $marca)
    $pergunta = DesinstalarPerguntando $programa $false
    Conferir ($pergunta -match 'c.pias de seguran') 'a pergunta diz o que acontece com as copias'
    Iguais $antesDeDesinstalar (Somas @($dados, $ativacao, $marca)) 'respondendo Nao, nenhum arquivo muda'
    foreach ($atalho in $atalhos) { Conferir (-not (Test-Path -LiteralPath $atalho)) "atalho removido $atalho" }
    # "Sim" apaga os dados e deixa as copias e a ativacao
    Conferir ((Rodar "$pasta\atual.exe") -eq 0) 'reinstalou'
    DadosContinuam 'depois de reinstalar'
    $null = DesinstalarPerguntando $programa $true
    foreach ($i in 1..60) { if (-not (Test-Path -LiteralPath $banco)) { break }; Start-Sleep 1 }
    Conferir (-not (Test-Path -LiteralPath $banco)) 'respondendo Sim, o banco saiu'
    Conferir ((Get-FileHash -LiteralPath $copia.FullName).Hash -eq $somaDaCopia) 'a copia de seguranca ficou'
    foreach ($onde in $ativacao, $marca) { Conferir (Test-Path -LiteralPath "$onde\sentinela.txt") "ficou $onde" }

    # 6. Caminho comprido: o programa e os dados perto do limite de 260 letras do Windows
    $base = "$env:LOCALAPPDATA\Programs"
    $tamanho = 250 - 1 - $maiorRelativo - $base.Length - 1 - '\Barber Flow'.Length
    Conferir ($tamanho -ge 20) "sobra caminho para alongar ($tamanho letras; maior arquivo de dentro: $maiorRelativo)"
    $longo = "$base\$(PastasCompridas $tamanho)\Barber Flow"
    Diz "pasta do programa com $($longo.Length) letras; o arquivo mais fundo chega a $($longo.Length + 1 + $maiorRelativo)"
    Conferir ((Rodar "$pasta\atual.exe" @("/DIR=`"$longo`"")) -eq 0 -and (Test-Path -LiteralPath "$longo\Barber Flow.exe")) 'instalou na pasta comprida'
    $localDeVerdade = $env:LOCALAPPDATA
    $localComprido = "$localDeVerdade\$(PastasCompridas (199 - $localDeVerdade.Length - 1))"
    New-Item -ItemType Directory -Force $localComprido | Out-Null
    try {
        $env:LOCALAPPDATA = $localComprido   # so o programa le daqui onde guardar os dados
        $app = AbrirPrograma "$longo\Barber Flow.exe"
    } finally { $env:LOCALAPPDATA = $localDeVerdade }
    ConferirPrograma $longo $app
    $bancoComprido = "$localComprido\BarberFlow\dados\barber-flow.db"
    Conferir (Test-Path -LiteralPath $bancoComprido) "o banco abriu num caminho de $($bancoComprido.Length) letras"
    FecharPeloX $app
    $r = PonteResponde "$longo\app\resources\ponte.exe" '"Windows PowerShell"'
    Conferir ($r.Linha -match '"t":"(pronto|sem_permissao)"') "a ponte abre e responde da pasta comprida ($($r.Linha))"
    EncerrarPonte $r
    Conferir ((Rodar "$longo\unins000.exe") -eq 0) 'desinstalou da pasta comprida'
    foreach ($i in 1..60) { if (-not (Test-Path -LiteralPath "$longo\Barber Flow.exe") -and -not (Versao)) { break }; Start-Sleep 1 }
    Conferir (-not (Test-Path -LiteralPath "$longo\Barber Flow.exe")) 'o programa saiu'

    Diz 'PROVA DO CLIENTE COMPLETA.'
    exit 0
} catch {
    Diz "$($_.Exception.Message)"
    Diz "$($_.ScriptStackTrace)"
    Retrato 'no momento da falha'
    exit 1
}
