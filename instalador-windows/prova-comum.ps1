# O que as provas novas do instalador tem em comum. Carregado com ". prova-comum.ps1" por quem ja conferiu que esta no CI.
# So ASCII: o Windows PowerShell le arquivo sem BOM na pagina de codigo antiga; acento vai por [char].
$ErrorActionPreference = 'Stop'
$chave = 'Software\Microsoft\Windows\CurrentVersion\Uninstall\{2674E5FF-DFA1-494E-890A-69A286C4BA44}_is1'
if (-not $registros) { $registros = $env:RUNNER_TEMP }

Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
Add-Type @'
using System; using System.Collections.Generic; using System.Runtime.InteropServices; using System.Text;
public class Janela { public IntPtr H; public int Processo; public string Classe; public string Titulo; }
public static class Telas {
  delegate bool Cada(IntPtr h, IntPtr p);
  [DllImport("user32.dll")] static extern bool EnumWindows(Cada c, IntPtr p);
  [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint processo);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetClassName(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] public static extern bool IsWindow(IntPtr h);
  [DllImport("user32.dll")] public static extern bool PostMessage(IntPtr h, uint mensagem, IntPtr w, IntPtr l);
  public static Janela[] Visiveis() {
    var achadas = new List<Janela>();
    EnumWindows((h, p) => {
      if (!IsWindowVisible(h)) return true;
      uint dono; GetWindowThreadProcessId(h, out dono);
      var classe = new StringBuilder(200); GetClassName(h, classe, 200);
      var titulo = new StringBuilder(200); GetWindowText(h, titulo, 200);
      achadas.Add(new Janela { H = h, Processo = (int)dono, Classe = classe.ToString(), Titulo = titulo.ToString() });
      return true;
    }, IntPtr.Zero);
    return achadas.ToArray();
  }
}
'@

function Diz($texto) {
    Write-Host $texto
    if ($diario) { [IO.File]::AppendAllText($diario, "$texto`r`n", [Text.Encoding]::UTF8) }
}
function Conferir($certo, $oQue) { if (-not $certo) { throw "FALHOU: $oQue" }; Diz "ok: $oQue" }

function Retrato($quando) {
    Diz "--- janelas e processos: $quando ---"
    foreach ($j in [Telas]::Visiveis()) {
        $p = Get-Process -Id $j.Processo -ErrorAction SilentlyContinue
        Diz "    pid=$($j.Processo) $($p.ProcessName) classe=$($j.Classe) titulo='$($j.Titulo)'"
    }
    Get-ChildItem "$registros\instalador-programa-*" -ErrorAction SilentlyContinue |
        ForEach-Object { Get-Content -LiteralPath $_.FullName -Tail 30 | ForEach-Object { Diz "    $_" } }
}

function ArgumentosDoInstalador($extra) {
    $registro = "$registros\instalador-$(Get-Date -Format HHmmssfff)-$(Get-Random -Maximum 1000).log"
    @{ Registro = $registro; Lista = @('/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', "/LOG=`"$registro`"") + $extra }
}
# Codigo de saida do instalador. Com prazo: uma caixa esperando resposta nao pode segurar a rodada ate o fim do job.
function Rodar($arquivo, $extra = @()) {
    $a = ArgumentosDoInstalador $extra
    $script:ultimoRegistro = $a.Registro
    $p = Start-Process -FilePath $arquivo -ArgumentList $a.Lista -PassThru
    $null = $p.Handle
    if (-not $p.WaitForExit(240000)) { Retrato 'o instalador nao terminou'; MatarArvore $p.Id; throw "FALHOU: $arquivo nao terminou em 4 minutos" }
    # Tambem nas recusas esperadas: quando a recusa nao era esperada, o motivo ja esta no registro da rodada.
    if ($p.ExitCode -ne 0) {
        Diz "    $arquivo saiu com codigo $($p.ExitCode); fim do registro:"
        if (Test-Path -LiteralPath $a.Registro) { Get-Content -LiteralPath $a.Registro -Encoding UTF8 -Tail 15 | ForEach-Object { Diz "      $_" } }
        else { Diz '      (nenhum registro: saiu antes de abrir o arquivo de registro)' }
    }
    $p.ExitCode
}
function MatarArvore($processo) {
    foreach ($filho in @(Get-CimInstance Win32_Process -Filter "ParentProcessId=$processo" -ErrorAction SilentlyContinue)) { MatarArvore $filho.ProcessId }
    Stop-Process -Id $processo -Force -ErrorAction SilentlyContinue
}

function Versao { (Get-ItemProperty -LiteralPath "HKCU:\$chave" -ErrorAction SilentlyContinue).DisplayVersion }
# O mesmo que "Desinstalar" nas Configuracoes do Windows: roda o que o REGISTRO manda, nao um nome fixo. Depois de uma
# primeira instalacao interrompida o unins000 fica pela metade no disco e o registrado passa a ser o unins001.
function Desinstalar($programa) {
    $registrado = "$((Get-ItemProperty -LiteralPath "HKCU:\$chave" -ErrorAction SilentlyContinue).UninstallString)".Trim('"')
    Conferir ($registrado -like "$programa\unins*.exe" -and (Test-Path -LiteralPath $registrado)) "o desinstalador registrado existe ($registrado)"
    $codigo = Rodar $registrado
    Conferir ($codigo -eq 0) "desinstalou (codigo de saida $codigo)"
    foreach ($i in 1..60) { if (-not (Test-Path -LiteralPath "$programa\Barber Flow.exe") -and -not (Versao)) { break }; Start-Sleep 1 }
    Conferir (-not (Test-Path -LiteralPath "$programa\Barber Flow.exe") -and -not (Versao)) 'o programa saiu, e do registro tambem'
    $sobrou = @(Get-ChildItem -LiteralPath $programa -Recurse -File -Force -ErrorAction SilentlyContinue | ForEach-Object { $_.Name })
    if ($sobrou.Count) { Diz "    sobrou na pasta do programa: $($sobrou -join ', ')" }
}
function Vivos { @(Get-Process -Name 'Barber Flow' -ErrorAction SilentlyContinue | ForEach-Object { $_.Id }) }

# So a janela principal (SunAwtFrame): os avisos "ja esta aberto" e "nao deu para abrir" tem o mesmo titulo e sao dialogos.
function JanelaPrincipal($jaAbertos = @()) {
    [Telas]::Visiveis() | Where-Object { $_.Classe -eq 'SunAwtFrame' -and $_.Titulo -like 'Barber Flow*' -and $jaAbertos -notcontains $_.Processo } | Select-Object -First 1
}
function Iniciar($exe) {
    $n = [guid]::NewGuid().ToString('N').Substring(0, 6)
    Start-Process -FilePath $exe -PassThru -RedirectStandardOutput "$registros\instalador-programa-$n.log" -RedirectStandardError "$registros\instalador-programa-$n-erro.log"
}
function AbrirPrograma($exe) {
    $antes = @(Vivos)
    $null = Iniciar $exe
    foreach ($i in 1..180) {
        $janela = JanelaPrincipal $antes
        if ($janela) {
            $p = Get-Process -Id $janela.Processo
            $null = $p.Handle   # sem isto o codigo de saida se perde quando o processo termina
            return $p
        }
        Start-Sleep -Milliseconds 500
    }
    Retrato 'a janela principal nao abriu'
    throw "FALHOU: a janela principal abriu ($exe)"
}
# O programa sai com 0 so quando parou o robo e fechou o banco.
function FecharPeloX($processo) {
    Start-Sleep 8
    $processo.Refresh()
    $null = $processo.CloseMainWindow()
    Conferir ($processo.WaitForExit(20000) -and $processo.ExitCode -eq 0) 'fechou pelo X (codigo de saida 0)'
}

# As propriedades do programa aberto, decodificadas (o jcmd escreve acento como \uXXXX).
function Propriedade($jcmd, $processo, $nome) {
    $linhas = @(& $jcmd $processo.Id VM.system_properties)
    if ($LASTEXITCODE -ne 0) { throw "FALHOU: o jcmd respondeu sobre o programa aberto (codigo $LASTEXITCODE)" }
    $linha = @($linhas | Where-Object { $_.StartsWith("$nome=") }) | Select-Object -First 1
    if ($linha) { [regex]::Unescape($linha.Substring($nome.Length + 1)) }
}

function PedeAdministrador($arquivo) {
    $texto = [Text.Encoding]::GetEncoding(28591).GetString([IO.File]::ReadAllBytes($arquivo))
    $texto -match 'level\s*=\s*["''](requireAdministrator|highestAvailable)["'']'
}

# O banco por dentro (SQLite do Python da maquina do CI). "semear" grava um cliente, um servico, um barbeiro e um horario.
function Banco($python, $banco, $acao) {
    $saida = & $python "$PSScriptRoot\dados-de-prova.py" $banco $acao
    if ($LASTEXITCODE -ne 0) { throw "FALHOU: $acao no banco $banco" }
    "$saida"
}
# Cada arquivo das pastas dadas, com a soma dele.
function Somas($pastas) {
    @(Get-ChildItem -LiteralPath $pastas -Recurse -File -Force -ErrorAction SilentlyContinue | Sort-Object FullName |
        ForEach-Object { "$($_.FullName)|$((Get-FileHash -LiteralPath $_.FullName).Hash)" })
}
function Iguais($antes, $depois, $oQue) {
    $diferencas = @(Compare-Object @($antes) @($depois))
    $diferencas | ForEach-Object { Diz "    $($_.SideIndicator) $($_.InputObject)" }
    Conferir ($diferencas.Count -eq 0 -and @($antes).Count -gt 0) "$oQue ($(@($antes).Count) arquivos)"
}
