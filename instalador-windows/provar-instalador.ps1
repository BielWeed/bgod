# Prova em maquina limpa: atualiza de uma versao menor conferindo o que a pessoa guarda, instala, abre sem Java, atualiza com o programa aberto, recusa versao velha, desinstala e
# reinstala conferindo que os dados ficaram. INSTALA E DESINSTALA de verdade: so roda na maquina descartavel do CI.
param(
    [Parameter(Mandatory)][string]$Instalador,
    [Parameter(Mandatory)][string]$InstaladorAntigo
)
$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true') { throw 'Esta prova instala e desinstala programa: so roda no CI.' }

$programa = "$env:LOCALAPPDATA\Programs\Barber Flow"
$exe = "$programa\Barber Flow.exe"
$ponteInstalada = "$programa\app\resources\ponte.exe"
$dados = "$env:LOCALAPPDATA\BarberFlow"
$ativacao = "$env:LOCALAPPDATA\BarberFlow-Ativacao"
$marcaDoRelogio = "$env:APPDATA\BarberFlow-Marca"
$chave = 'Software\Microsoft\Windows\CurrentVersion\Uninstall\{2674E5FF-DFA1-494E-890A-69A286C4BA44}_is1'
$inicio = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
$atalhos = "$([Environment]::GetFolderPath('Programs'))\Barber Flow.lnk", "$([Environment]::GetFolderPath('Desktop'))\Barber Flow.lnk"

# Todas as janelas de um processo, inclusive as "so de mensagens", que nao aparecem na tela.
Add-Type @'
using System; using System.Collections.Generic; using System.Runtime.InteropServices; using System.Text;
public static class Janelas {
  delegate bool Cada(IntPtr h, IntPtr p);
  [DllImport("user32.dll")] static extern bool EnumWindows(Cada c, IntPtr p);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern IntPtr FindWindowEx(IntPtr pai, IntPtr depois, string classe, string nome);
  [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint processo);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetClassName(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  public static string[] De(uint processo) {
    var achadas = new List<string>();
    Action<IntPtr, string> anotar = (h, tipo) => {
      uint dono; GetWindowThreadProcessId(h, out dono);
      if (dono != processo) return;
      var classe = new StringBuilder(200); GetClassName(h, classe, 200);
      var titulo = new StringBuilder(200); GetWindowText(h, titulo, 200);
      achadas.Add(tipo + "classe=" + classe + " titulo='" + titulo + "' visivel=" + IsWindowVisible(h));
    };
    EnumWindows((h, p) => { anotar(h, ""); return true; }, IntPtr.Zero);
    var mensagens = new IntPtr(-3);
    for (var h = FindWindowEx(mensagens, IntPtr.Zero, null, null); h != IntPtr.Zero; h = FindWindowEx(mensagens, h, null, null))
      anotar(h, "SO-MENSAGENS ");
    return achadas.ToArray();
  }
}
'@

function Conferir($certo, $oQue) { if (-not $certo) { throw "FALHOU: $oQue" }; Write-Output "ok: $oQue" }
function Rodar($arquivo, $extra) {
    $registro = "$env:RUNNER_TEMP\instalador-$(Get-Date -Format HHmmssfff).log"
    $argumentos = @('/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', "/LOG=`"$registro`"") + $extra
    (Start-Process -FilePath $arquivo -ArgumentList $argumentos -PassThru -Wait).ExitCode
}
function Vivos { @(Get-Process -Name 'Barber Flow' -ErrorAction SilentlyContinue | ForEach-Object { $_.Id }) }
function Retrato($quando) {
    Write-Output "--- processos e janelas: $quando ---"
    foreach ($p in @(Get-CimInstance Win32_Process -Filter "Name='Barber Flow.exe' OR Name='ponte.exe'")) {
        Write-Output "pid=$($p.ProcessId) pai=$($p.ParentProcessId) $($p.Name)"
        [Janelas]::De([uint32]$p.ProcessId) | ForEach-Object { Write-Output "    $_" }
    }
}
# O programa sai com 0 so quando parou o robo e fechou o banco; morto a forca, nao.
function SaiuPeloCaminhoNormal($processo) { $processo.WaitForExit(10000) -and $processo.ExitCode -eq 0 }
function AbrirPrograma($jaAbertos) {
    $n = [guid]::NewGuid().ToString('N').Substring(0, 6)
    Start-Process -FilePath $exe -RedirectStandardOutput "$env:RUNNER_TEMP\instalador-programa-$n.log" -RedirectStandardError "$env:RUNNER_TEMP\instalador-programa-$n-erro.log"
    foreach ($i in 1..90) {
        $janela = Get-Process -Name 'Barber Flow' -ErrorAction SilentlyContinue |
            Where-Object { $jaAbertos -notcontains $_.Id -and $_.MainWindowTitle -like 'Barber Flow*' } | Select-Object -First 1
        if ($janela) { return $janela }
        Start-Sleep 1
    }
    Retrato 'a janela nao abriu' | Write-Host
    Get-Content "$env:RUNNER_TEMP\instalador-programa-*.log" -ErrorAction SilentlyContinue | Write-Host
    throw 'FALHOU: a janela abriu'
}
function Desinstalar($extra = @()) {
    Conferir ((Rodar "$programa\unins000.exe" $extra) -eq 0) 'desinstalador terminou'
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

# Cada arquivo do que a pessoa guarda (dados e copias, ativacao, marca do relogio), com a soma dele.
function Guardado {
    @(Get-ChildItem -LiteralPath $dados, $ativacao, $marcaDoRelogio -Recurse -File -Force | Sort-Object FullName |
        ForEach-Object { "$($_.FullName)|$((Get-FileHash -LiteralPath $_.FullName).Hash)" })
}
# O banco por dentro, com o SQLite do Python que a maquina do CI ja tem: nada e instalado para isto.
function NoBanco($comando) {
    $codigo = "import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); r=c.execute(sys.argv[2]).fetchall(); c.commit(); c.close(); print(r[0][0] if r else '')"
    $saida = & python -c $codigo "$dados\dados\barber-flow.db" $comando
    if ($LASTEXITCODE -ne 0) { throw "FALHOU: ler o banco ($comando)" }
    "$saida"
}
function Fechar($processo) {
    $null = $processo.Handle
    Start-Sleep 10
    $null = $processo.CloseMainWindow()
    Conferir (SaiuPeloCaminhoNormal $processo) 'fechou pelo X (codigo de saida 0)'
}

Conferir (-not (Test-Path -LiteralPath $programa)) 'maquina limpa'
$env:SKIKO_RENDER_API = 'SOFTWARE'   # a maquina do CI nao tem placa de video

# 0. Atualizar de uma versao MENOR. A "antiga" e o mesmo programa com numero menor: prova o instalador, nao a leitura de
# um banco de outro formato. LIMITE: do banco so se confere o cliente inventado abaixo, gravado no formato atual.
Conferir ((Rodar $InstaladorAntigo @()) -eq 0) 'instalou a versao menor'
$menor = Versao
# Registro vazio ou outro numero passaria na comparacao de baixo sem ter havido versao menor.
Conferir ($menor -eq '0.0.1') "a versao menor instalada e a 0.0.1 (registro: '$menor')"
Fechar (AbrirPrograma @())
Conferir (Test-Path -LiteralPath "$dados\dados\barber-flow.db") 'a versao menor criou o banco'
# Dados inventados, um em cada lugar que a atualizacao nao pode tocar, mais uma copia de seguranca.
New-Item -ItemType Directory -Force "$dados\dados\copias", $ativacao, $marcaDoRelogio | Out-Null
foreach ($pasta in $dados, $ativacao, $marcaDoRelogio) { Set-Content -LiteralPath "$pasta\sentinela.txt" "inventado em $(Split-Path $pasta -Leaf)" }
$copiaInventada = "$dados\dados\copias\automatica-2026-01-01.json"
Set-Content -LiteralPath $copiaInventada 'copia inventada'
$null = NoBanco "insert into clients (id, name, phone, source, nameConfirmed) values ('prova-ci', 'Pessoa Inventada', '', null, 1)"
# Sobra da versao menor dentro do programa: some quando a maior troca os arquivos.
Set-Content -LiteralPath "$programa\app\sobra-da-menor.txt" 'x'
$antesDeAtualizar = Guardado
Conferir ((Rodar $Instalador @()) -eq 0) 'instalou a maior por cima da menor'
$maior = Versao
Conferir ([version]$maior -gt [version]$menor) "a versao registrada subiu ($menor para $maior)"
Conferir (-not (Test-Path -LiteralPath "$programa\app\sobra-da-menor.txt")) 'os arquivos do programa foram trocados'
$diferencas = @(Compare-Object $antesDeAtualizar (Guardado))
$diferencas | ForEach-Object { Write-Output "    $($_.SideIndicator) $($_.InputObject)" }
Conferir ($diferencas.Count -eq 0) "dados, ativacao, marca e copias iguais ($($antesDeAtualizar.Count) arquivos)"
Fechar (AbrirPrograma @())
Conferir ((Versao) -eq $maior) 'abriu e continua na versao maior'
Conferir (Test-Path -LiteralPath "$dados\dados\barber-flow.db") 'o banco continua'
Conferir ((NoBanco "select name from clients where id = 'prova-ci'") -eq 'Pessoa Inventada') 'o cliente inventado continua no banco depois de abrir'
Conferir ((Get-Content -LiteralPath $copiaInventada) -eq 'copia inventada') 'a copia continua igual'
foreach ($pasta in $dados, $ativacao, $marcaDoRelogio) {
    Conferir ((Get-Content -LiteralPath "$pasta\sentinela.txt") -eq "inventado em $(Split-Path $pasta -Leaf)") "depois de abrir, o arquivo de $pasta continua"
}
# Volta a maquina limpa para o resto da prova (so existe na maquina descartavel do CI).
Desinstalar
Remove-Item -Recurse -Force -LiteralPath $dados, $ativacao, $marcaDoRelogio

# 1. Instalar sem administrador
Conferir ((Rodar $Instalador @()) -eq 0) 'instalou'
Conferir (Test-Path -LiteralPath $exe) 'programa na pasta do usuario'
Conferir (Test-Path -LiteralPath $ponteInstalada) 'a ponte veio junto'
foreach ($atalho in $atalhos) { Conferir (Test-Path -LiteralPath $atalho) "atalho $atalho" }
Conferir (Versao) 'aparece em Aplicativos instalados, so deste usuario'
Conferir (-not (Test-Path -LiteralPath "HKLM:\$chave")) 'nada instalado para a maquina toda'
Conferir (-not (DoInicio)) 'abrir junto com o Windows vem desligado'
$versao = Versao
New-Item -ItemType Directory -Force $dados, $ativacao | Out-Null
Set-Content -LiteralPath "$dados\sentinela.txt" 'agenda'
Set-Content -LiteralPath "$ativacao\sentinela.txt" 'ativacao'

# A trava da ponte, na ponte INSTALADA: aplicativo com "whatsapp" no nome so roda com --so <contato>. O nome e inventado (nao
# existe aplicativo assim) e a recusa vem antes de qualquer leitura de aviso.
$pedido = New-Object Diagnostics.ProcessStartInfo($ponteInstalada, 'ensaio-whatsapp-inexistente')
$pedido.UseShellExecute = $false
$pedido.RedirectStandardInput = $true
$pedido.RedirectStandardOutput = $true
$travada = [Diagnostics.Process]::Start($pedido)
$null = $travada.Handle
if (-not $travada.WaitForExit(10000)) { $travada.Kill(); throw 'FALHOU: a ponte sem --so nao recusou o aplicativo com whatsapp no nome' }
$recusa = $travada.StandardOutput.ReadToEnd()
Conferir ($travada.ExitCode -eq 2 -and $recusa -like '*--so*') "a ponte instalada recusa whatsapp sem --so (codigo $($travada.ExitCode): $recusa)"

# 2. Abrir sem Java no computador
$jcmd = "$env:JAVA_HOME\bin\jcmd.exe"   # so para perguntar ao programa aberto o que ele enxerga; ele nao usa este Java
Remove-Item Env:JAVA_HOME, Env:JDK_HOME, Env:JAVA_TOOL_OPTIONS -ErrorAction SilentlyContinue
$env:PATH = ($env:PATH -split ';' | Where-Object { $_ -notmatch 'java|jdk|jre|hostedtoolcache' }) -join ';'
Conferir (-not (Get-Command java -ErrorAction SilentlyContinue)) 'nenhum Java no caminho'
$janela = AbrirPrograma @()
Conferir $janela 'a janela abriu'
$null = $janela.Handle   # sem isto o codigo de saida se perde quando o processo termina
$java = $janela.Modules | Where-Object { $_.ModuleName -eq 'jvm.dll' }
Conferir ($java.FileName -like "$programa\runtime\*") "usando o Java de dentro ($($java.FileName))"
Start-Sleep 10
Conferir (-not $janela.HasExited) 'continua aberto depois de 10 segundos'
Conferir (Test-Path -LiteralPath "$dados\dados\barber-flow.db") 'o banco esta na pasta da barbearia, fora da pasta do programa'
# O que "abrir junto com o Windows" e a ponte usam para se achar, visto de dentro do programa instalado.
$propriedades = @(& $jcmd $janela.Id VM.system_properties)
if ($LASTEXITCODE -ne 0) { Write-Output "::warning::jcmd nao respondeu; as propriedades do programa NAO foram provadas" }
else {
    Conferir ($propriedades -match '^jpackage\.app-path=.*Programs.*Barber Flow\.exe$') 'o programa sabe o caminho do proprio .exe'
    Conferir ($propriedades -match '^compose\.application\.resources\.dir=.*Programs.*resources$') 'o programa sabe onde esta a ponte'
}

# O Java DO PACOTE escreve dia, mes e dinheiro em portugues? O pacote nao leva java.exe: numa copia do Java instalado vai
# o do mesmo JDK, que usa as bibliotecas e os dados de idioma da copia.
$jdk = Split-Path (Split-Path $jcmd)
$doPacote = "$env:RUNNER_TEMP\java-do-pacote"
Copy-Item -LiteralPath "$programa\runtime" -Destination $doPacote -Recurse
Copy-Item -LiteralPath "$jdk\bin\java.exe" -Destination "$doPacote\bin\java.exe"
& "$jdk\bin\javac.exe" -d "$doPacote\conferir" "$PSScriptRoot\ConferirDatas.java"
Conferir ($LASTEXITCODE -eq 0) 'conferencia de idioma compilada'
& "$doPacote\bin\java.exe" -cp "$doPacote\conferir" ConferirDatas
Conferir ($LASTEXITCODE -eq 0) 'o Java do pacote escreve em portugues'

$licencas = Get-Content -LiteralPath "$programa\LICENCAS.txt" -Raw -Encoding UTF8
Conferir ($licencas.Contains('Copyright (c) 2011 Google Inc.') -and $licencas.Contains('END OF TERMS AND CONDITIONS')) 'as licencas foram junto'
$fonte = [regex]::Match($licencas, 'https://github\.com/adoptium/\S+-sources_\S+\.tar\.gz').Value
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$existe = $false
foreach ($i in 1..3) {
    try { $existe = (Invoke-WebRequest -Method Head -Uri $fonte -UseBasicParsing).StatusCode -eq 200 } catch { Write-Output "$_" }
    if ($existe) { break }
    Start-Sleep 5
}
Conferir $existe "o codigo-fonte do Java usado existe no endereco declarado ($fonte)"

# 3. Abrir de novo com o programa aberto: a entrada de verdade so mostra o aviso "ja esta aberto" (uma caixa, sem janela
# principal e sem dado nenhum). Ela e encerrada aqui, so os processos que nasceram agora.
$antes = @(Vivos)
Start-Process -FilePath $exe
Start-Sleep 15
Retrato 'com a segunda abertura'
@(Vivos | Where-Object { $antes -notcontains $_ }) | ForEach-Object { Stop-Process -Id $_ -Force -ErrorAction SilentlyContinue }
Start-Sleep 2
Conferir (@(Vivos).Count -eq $antes.Count) 'a segunda abertura saiu'
Conferir (-not $janela.HasExited) 'a primeira janela continua aberta'

# 4. Atualizar com o programa aberto e uma ponte viva
# Informativo (Windows Server nao prova nada sobre o 10 nem o 11): o que a ponte de verdade responde instalada.
$pedido = New-Object Diagnostics.ProcessStartInfo($ponteInstalada, 'NomeDeMentira')
$pedido.UseShellExecute = $false
$pedido.RedirectStandardInput = $true
$pedido.RedirectStandardOutput = $true
$deVerdade = [Diagnostics.Process]::Start($pedido)
$linha = $deVerdade.StandardOutput.ReadLineAsync()
if ($linha.Wait(20000)) { Write-Output "ponte instalada respondeu: $($linha.Result)" }
$deVerdade.StandardInput.Close()
if (-not $deVerdade.WaitForExit(10000)) { $deVerdade.Kill(); $null = $deVerdade.WaitForExit(5000) }
# Nesta maquina a ponte de verdade sai sozinha (sem permissao). Para provar que uma ponte viva e encerrada, um programa
# que nao sai, com o mesmo nome e no mesmo lugar; a atualizacao tem de encerra-lo e por a ponte de verdade de volta.
$original = (Get-FileHash -LiteralPath $ponteInstalada).Hash
$oficina = "$env:RUNNER_TEMP\ponte-de-mentira"
New-Item -ItemType Directory -Force $oficina | Out-Null
Set-Content -LiteralPath "$oficina\falsa.cs" 'class Falsa { static void Main() { System.Threading.Thread.Sleep(600000); } }'
& "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo "/out:$oficina\ponte.exe" "$oficina\falsa.cs"
Conferir ($LASTEXITCODE -eq 0) 'ponte de mentira montada'
Copy-Item -LiteralPath "$oficina\ponte.exe" -Destination $ponteInstalada -Force
$falsa = Start-Process -FilePath $ponteInstalada -PassThru -WindowStyle Hidden
$null = $falsa.Handle
Start-Sleep 2
Conferir (-not $falsa.HasExited) 'ponte de mentira viva dentro da pasta do programa'
Retrato 'antes do pedido de fechar'
$hora = Get-Date
$codigo = Rodar $Instalador @()
Write-Output "a atualizacao levou $([int]((Get-Date) - $hora).TotalSeconds) s"
Retrato 'depois do pedido de fechar'
Conferir ($codigo -eq 0) 'instalou por cima com o programa aberto'
Conferir ((Vivos).Count -eq 0) 'o programa foi fechado antes'
Conferir (SaiuPeloCaminhoNormal $janela) 'saiu pelo caminho normal de fechar (codigo de saida 0)'
Conferir (Test-Path -LiteralPath "$dados\dados\barber-flow.db") 'o banco continua'
Conferir ($falsa.WaitForExit(5000)) 'a ponte viva foi encerrada'
Conferir ((Get-FileHash -LiteralPath $ponteInstalada).Hash -eq $original) 'a ponte de verdade voltou'
DadosIntactos

# 5. Versao velha por cima e recusada
Conferir ((Rodar $InstaladorAntigo @()) -ne 0) 'versao antiga recusada'
Conferir ((Versao) -eq $versao) 'a versao instalada nao mudou'
Conferir (Test-Path -LiteralPath $exe) 'o programa continua la'
Conferir (Select-String -Path "$env:RUNNER_TEMP\instalador-*.log" -Pattern 'mais nova do Barber Flow' -Quiet) 'e o instalador disse por que'
DadosIntactos

# Nada disto pode apagar o que esta instalado: a marca dentro de app\ sumiria junto com as bibliotecas.
$marca = "$programa\app\marca-da-prova.txt"
Set-Content -LiteralPath $marca 'x'
# Programa em uso que a consulta ao Windows nao ve (e o que acontece quando ela falha): vale o arquivo preso.
$seguro = [IO.File]::Open($exe, 'Open', 'Read', 'Read')
try {
    Conferir ((Rodar $Instalador @()) -ne 0) 'com o arquivo do programa em uso o instalador nao continua'
    Conferir (Test-Path -LiteralPath $marca) 'e nao apagou nada'
}
finally { $seguro.Close() }
Conferir ((Rodar $Instalador @('/ENSAIOESPACOMB=999999999')) -ne 0) 'sem espaco livre, recusa'
Conferir (Test-Path -LiteralPath $marca) 'antes de apagar qualquer coisa'
# Instalacao interrompida depois de apagadas as bibliotecas: rodar de novo conserta.
Remove-Item -Recurse -Force -LiteralPath "$programa\app"
Conferir ((Rodar $Instalador @()) -eq 0) 'instalou de novo sobre a instalacao pela metade'

# 6. Desinstalar com o programa aberto (e prova de que o consertado acima abre): fecha do mesmo jeito e, sem ninguem responder, nao apaga dados
$aberto = AbrirPrograma @()
$null = $aberto.Handle
Start-Sleep 5
# O botao "Testar os avisos" registra o nome do Barber para mandar o aviso de teste: a desinstalacao leva junto.
$nomeDosAvisos = 'HKCU:\Software\Classes\AppUserModelId\BarberFlow.Avisos'
New-Item -Path $nomeDosAvisos -Force | Out-Null
Set-ItemProperty -LiteralPath $nomeDosAvisos -Name DisplayName -Value 'Barber Flow'
Desinstalar
Conferir (-not (Test-Path -LiteralPath $nomeDosAvisos)) 'desinstalar tira o nome usado no teste dos avisos'
Conferir ((Vivos).Count -eq 0) 'desinstalar fechou o programa aberto'
Conferir (SaiuPeloCaminhoNormal $aberto) 'tambem pelo caminho normal de fechar'
foreach ($atalho in $atalhos) { Conferir (-not (Test-Path -LiteralPath $atalho)) "atalho removido $atalho" }
Conferir (-not (Versao)) 'saiu de Aplicativos instalados'
DadosIntactos

# 7. Abrir junto com o Windows: liga na instalacao, atualizar respeita a escolha, desinstalar tira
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

# 8. Desinstalar respondendo "Sim" (parametro que so o instalador de ensaio tem): some tudo menos as copias de seguranca.
$banco = "$dados\dados\barber-flow.db"
$copia = "$dados\dados\copias\automatica-2026-01-01.json"
$fora = "$env:RUNNER_TEMP\fora-dos-dados"
New-Item -ItemType Directory -Force "$dados\dados\copias", "$dados\dados\ajustes", $fora | Out-Null
Set-Content -LiteralPath $copia 'copia'
Set-Content -LiteralPath $banco 'banco'
Set-Content -LiteralPath "$dados\dados\ajustes\robo.json" 'x'
Set-Content -LiteralPath "$fora\nao-e-dado.txt" 'fora'
$null = New-Item -ItemType Junction -Path "$dados\dados\atalho" -Target $fora
# Copias salvas a mao, com o nome que a tela sugere, fora da pasta das copias (a segunda com maiusculas e " (2)").
$manuais = "$dados\barber-flow-dados.json", "$dados\dados\minhas\Barber-Flow-Dados (2).JSON"
New-Item -ItemType Directory -Force "$dados\dados\minhas" | Out-Null
foreach ($manual in $manuais) { Set-Content -LiteralPath $manual 'copia' }
Set-Content -LiteralPath "$dados\dados\minhas\outra.txt" 'x'
Set-Content -LiteralPath "$dados\dados\preso.txt" 'x'
Conferir ((Rodar $Instalador @()) -eq 0) 'instalou para a prova do Sim'
$preso = [IO.File]::Open("$dados\dados\preso.txt", 'Open', 'Read', 'None')
try {
    Desinstalar @('/ENSAIOAPAGARDADOS')
    foreach ($i in 1..60) { if (-not (Test-Path -LiteralPath $banco)) { break }; Start-Sleep 1 }
    Start-Sleep 3
    Conferir ((Get-Content -LiteralPath $copia) -eq 'copia') 'a copia de seguranca fica'
    foreach ($manual in $manuais) { Conferir ((Get-Content -LiteralPath $manual) -eq 'copia') "a copia salva a mao fica: $manual" }
    Conferir (-not (Test-Path -LiteralPath "$dados\dados\minhas\outra.txt")) 'o que nao e copia, na mesma pasta, saiu'
    Conferir (-not (Test-Path -LiteralPath $banco)) 'o banco saiu'
    Conferir (-not (Test-Path -LiteralPath "$dados\dados\ajustes")) 'os ajustes sairam'
    Conferir (-not (Test-Path -LiteralPath "$dados\sentinela.txt")) 'o resto dos dados saiu'
    Conferir (-not (Test-Path -LiteralPath "$dados\dados\atalho")) 'o atalho de pasta saiu'
    Conferir (Test-Path -LiteralPath "$fora\nao-e-dado.txt") 'sem apagar o que estava do outro lado dele'
    Conferir (Test-Path -LiteralPath "$dados\dados\preso.txt") 'o arquivo em uso ficou'
    Conferir (Select-String -Path "$env:RUNNER_TEMP\instalador-*.log" -Pattern 'para apagar tudo' -Quiet) 'e o desinstalador avisou'
    Conferir ((Get-Content -LiteralPath "$ativacao\sentinela.txt") -eq 'ativacao') 'a ativacao continua'
}
finally { $preso.Close() }
# Sem copia nenhuma, a pasta dos dados sai inteira.
Remove-Item -Recurse -Force -LiteralPath "$dados\dados\copias"
foreach ($manual in $manuais) { Remove-Item -Force -LiteralPath $manual }
Conferir ((Rodar $Instalador @()) -eq 0) 'instalou de novo'
Desinstalar @('/ENSAIOAPAGARDADOS')
foreach ($i in 1..60) { if (-not (Test-Path -LiteralPath $dados)) { break }; Start-Sleep 1 }
Conferir (-not (Test-Path -LiteralPath $dados)) 'sem copias, nao sobra pasta de dados'
Conferir ((Get-Content -LiteralPath "$ativacao\sentinela.txt") -eq 'ativacao') 'a ativacao continua'

# 9. A propria pasta dos dados como atalho para outro lugar: o "Sim" nao apaga nada do que esta la.
$alheia = "$env:RUNNER_TEMP\raiz-ligada"
New-Item -ItemType Directory -Force "$alheia\dados" | Out-Null
Set-Content -LiteralPath "$alheia\foto-da-familia.txt" 'alheio'
Set-Content -LiteralPath "$alheia\dados\barber-flow.db" 'banco'
$null = New-Item -ItemType Junction -Path $dados -Target $alheia
Conferir ((Rodar $Instalador @()) -eq 0) 'instalou com a pasta dos dados ligada a outra'
Desinstalar @('/ENSAIOAPAGARDADOS')
Start-Sleep 5
Conferir ((Get-Content -LiteralPath "$alheia\foto-da-familia.txt") -eq 'alheio') 'o arquivo alheio fica'
Conferir ((Get-Content -LiteralPath "$alheia\dados\barber-flow.db") -eq 'banco') 'e os dados tambem'
Conferir (Test-Path -LiteralPath "$dados\foto-da-familia.txt") 'o atalho continua'
Conferir (Select-String -Path "$env:RUNNER_TEMP\instalador-*.log" -Pattern 'pasta dos dados e um atalho' -Quiet) 'e o desinstalador disse por que'
[IO.Directory]::Delete($dados)   # tira so o atalho, sem entrar nele
Write-Output 'PROVA COMPLETA.'
