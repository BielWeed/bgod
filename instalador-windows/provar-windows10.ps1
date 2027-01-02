# Prova, numa maquina descartavel do GitHub, o caminho que um cliente de Windows 10 faz: ler o padrao de fabrica das
# chaves de aviso, instalar o ensaio, abrir, testar o aviso proprio, responder avisos DE MENTIRA pela tela, tirar foto e
# desinstalar. Nunca usa o WhatsApp.
#
# O GitHub nao tem Windows 10, e a Microsoft nao oferece mais imagem de avaliacao dele. O Windows Server 2022 (20348) usa
# a mesma linha de tela do 10 e serve de PARENTE, nao de prova do 10. O 2025 (26100, linha do 11) e o controle: o que
# falha so no 2022 e diferenca de Windows; o que falha nos dois e defeito da maquina ou da prova.
#
# Antes: gradlew :computador-telas:createDistributable (monta tambem saida\ponte.exe e saida\avisos-de-mentira.exe) e
# montar-instalador.ps1 -Ensaio.
param([Parameter(Mandatory)][string]$Instalador, [string]$Fotos = "$PSScriptRoot\saida\fotos")
$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true') { throw 'so roda numa maquina descartavel do GitHub: instala programa e muda permissao' }

$programa = "$env:LOCALAPPDATA\Programs\Barber Flow"
$exe = "$programa\Barber Flow.exe"
$ponte = "$programa\app\resources\ponte.exe"
$ponteWindows = (Resolve-Path -LiteralPath "$PSScriptRoot\..\ponte-windows").Path
$deMentira = "$ponteWindows\saida\avisos-de-mentira.exe"
$consentimento = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\CapabilityAccessManager\ConsentStore\userNotificationListener'
$falhas = New-Object Collections.Generic.List[string]
New-Item -ItemType Directory -Force $Fotos | Out-Null

function Exigir($nome, $condicao) {
    if ($condicao) { Write-Output "ok: $nome" } else { Write-Output "FALHOU: $nome"; $falhas.Add($nome) }
}
function Valores($caminho, [switch]$Fundo) {
    if (-not (Test-Path -LiteralPath $caminho)) { Write-Output "  $caminho : (nao existe)"; return }
    $chaves = @(Get-Item -LiteralPath $caminho)
    if ($Fundo) { $chaves += @(Get-ChildItem -LiteralPath $caminho -Recurse -ErrorAction SilentlyContinue) }
    foreach ($k in $chaves) {
        Write-Output "  $($k.Name) : $(@($k.GetValueNames() | ForEach-Object { "$_=$($k.GetValue($_))" }) -join '; ')"
    }
}
function Chaves($quando) {
    Write-Output "----- chaves de aviso: $quando -----"
    Valores $consentimento
    Valores ($consentimento -replace '^HKCU:', 'HKLM:')
    # So os valores desta (ToastEnabled mora aqui); as subchaves sao enormes e nao dizem nada.
    Valores 'HKCU:\Software\Microsoft\Windows\CurrentVersion\PushNotifications'
    Valores 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Notifications\Settings' -Fundo
    Valores 'HKCU:\Software\Policies\Microsoft\Windows\CurrentVersion\PushNotifications'
    Valores 'HKLM:\SOFTWARE\Policies\Microsoft\Windows\AppPrivacy'
}
Add-Type -AssemblyName System.Windows.Forms, System.Drawing, UIAutomationClient, UIAutomationTypes
function Foto($nome) {
    try {
        $tela = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
        $imagem = New-Object System.Drawing.Bitmap($tela.Width, $tela.Height)
        $pincel = [System.Drawing.Graphics]::FromImage($imagem)
        $pincel.CopyFromScreen($tela.Location, [System.Drawing.Point]::Empty, $tela.Size)
        $imagem.Save((Join-Path $Fotos "$nome.png"), [System.Drawing.Imaging.ImageFormat]::Png)
        $pincel.Dispose(); $imagem.Dispose()
        Write-Output "foto: $nome.png ($($tela.Width)x$($tela.Height))"
    }
    catch { Write-Output "sem foto '$nome': $_" }
}
function Ponte($modo) {
    $pedido = New-Object Diagnostics.ProcessStartInfo($ponte, $modo)
    $pedido.UseShellExecute = $false
    $pedido.RedirectStandardInput = $true
    $pedido.RedirectStandardOutput = $true
    $p = [Diagnostics.Process]::Start($pedido)
    $null = $p.Handle
    $p.StandardInput.Close()
    if (-not $p.WaitForExit(120000)) { $p.Kill(); return @{ codigo = -1; texto = 'nao terminou em 120 s' } }
    @{ codigo = $p.ExitCode; texto = $p.StandardOutput.ReadToEnd().Trim() }
}
function Silencioso($arquivo) {
    (Start-Process -FilePath $arquivo -ArgumentList '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART' -PassThru -Wait).ExitCode
}
function EsperarJanela {
    foreach ($i in 1..90) {
        $j = Get-Process -Name 'Barber Flow' -ErrorAction SilentlyContinue |
            Where-Object { $_.MainWindowTitle -like 'Barber Flow*' } | Select-Object -First 1
        if ($j) { return $j }
        Start-Sleep 1
    }
}
function FecharPrograma($janela) {
    if ($janela) { $null = $janela.CloseMainWindow(); $null = $janela.WaitForExit(20000) }
    # Sobra so em maquina descartavel: sem isto a desinstalacao silenciosa pararia na pergunta.
    Get-Process -Name 'Barber Flow' -ErrorAction SilentlyContinue | Stop-Process -Force
}

# Os nomes que a ponte procura no aviso da tela, e o que este Windows realmente tem. E o dado que falta sobre o 10.
Add-Type @'
using System; using System.Runtime.InteropServices;
public static class Janelinhas {
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern IntPtr FindWindowEx(IntPtr pai, IntPtr depois, string classe, string nome);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
}
'@
$A = [System.Windows.Automation.AutomationElement]
function ArvoreDoAviso {
    $tudo = [System.Windows.Automation.Condition]::TrueCondition
    $cartao = New-Object System.Windows.Automation.PropertyCondition($A::AutomationIdProperty, 'NormalToastView')
    $outras = @()
    foreach ($i in 1..30) {
        $h = [IntPtr]::Zero
        $outras = @()
        while (($h = [Janelinhas]::FindWindowEx([IntPtr]::Zero, $h, 'Windows.UI.Core.CoreWindow', $null)) -ne [IntPtr]::Zero) {
            if (-not [Janelinhas]::IsWindowVisible($h)) { continue }
            $janela = $A::FromHandle($h)
            $outras += $janela
            foreach ($no in @($janela.FindAll([System.Windows.Automation.TreeScope]::Descendants, $cartao))) {
                Write-Output 'aviso na tela, elementos (tipo | AutomationId | classe | nome):'
                foreach ($e in @($no.FindAll([System.Windows.Automation.TreeScope]::Descendants, $tudo))) {
                    $c = $e.Current
                    Write-Output "    $($c.ControlType.ProgrammaticName) | $($c.AutomationId) | $($c.ClassName) | $($c.Name)"
                }
                Foto 'aviso-com-resposta'
                return
            }
        }
        Start-Sleep -Milliseconds 200
    }
    Write-Output 'nenhum NormalToastView em janela visivel. O que ha nas janelas CoreWindow visiveis:'
    foreach ($janela in $outras) {
        Write-Output "  janela '$($janela.Current.Name)'"
        foreach ($e in @($janela.FindAll([System.Windows.Automation.TreeScope]::Descendants, $tudo)) | Select-Object -First 40) {
            $c = $e.Current
            Write-Output "    $($c.ControlType.ProgrammaticName) | $($c.AutomationId) | $($c.ClassName) | $($c.Name)"
        }
    }
    Foto 'sem-aviso'
}

$so = Get-CimInstance Win32_OperatingSystem
Write-Output "Windows: $($so.Caption) build $($so.BuildNumber), $env:PROCESSOR_ARCHITECTURE, sessao $((Get-Process -Id $PID).SessionId)"
Chaves 'de fabrica, antes de instalar'

$havia = Test-Path -LiteralPath $consentimento
$antes = if ($havia) { (Get-Item -LiteralPath $consentimento).GetValue('Value') }
try {
    Exigir 'instalou' ((Silencioso $Instalador) -eq 0)
    Exigir 'o programa e a ponte estao no lugar' ((Test-Path -LiteralPath $exe) -and (Test-Path -LiteralPath $ponte))

    # Sem forcar o desenho por software: num computador sem placa de video o programa tem de cair para ele sozinho.
    Start-Process -FilePath $exe
    $janela = EsperarJanela
    Exigir 'abriu a janela com o desenho escolhido sozinho' ($null -ne $janela)
    if (-not $janela) {
        FecharPrograma $null
        $env:SKIKO_RENDER_API = 'SOFTWARE'
        Start-Process -FilePath $exe
        $janela = EsperarJanela
        Exigir 'abriu a janela forcando o desenho por software' ($null -ne $janela)
    }
    Start-Sleep 5
    Foto 'programa-aberto'
    FecharPrograma $janela

    $r = Ponte '--testar-avisos'
    Write-Output "de fabrica, teste do aviso proprio -> codigo $($r.codigo): $($r.texto)"
    Chaves 'depois do primeiro teste'

    if (-not (Test-Path -LiteralPath $consentimento)) { New-Item -Path $consentimento -Force | Out-Null }
    Set-ItemProperty -LiteralPath $consentimento -Name Value -Value 'Allow'
    Start-Sleep 5
    $r = Ponte '--testar-avisos'
    Write-Output "com a permissao ligada -> codigo $($r.codigo): $($r.texto)"
    Exigir 'leu o aviso proprio' ($r.codigo -eq 0 -and $r.texto -like '*"ok"*')

    $um = Start-Process -FilePath $deMentira -ArgumentList '8000', '0', '"Cliente Inventado|oi"' -PassThru -WindowStyle Hidden
    # So informa: uma falha aqui nao pode impedir a volta inteira abaixo.
    try { ArvoreDoAviso } catch { Write-Output "sem a arvore do aviso: $_" }
    $null = $um.WaitForExit(20000)

    # A volta inteira pela tela, com a ponte INSTALADA: ler, escrever no aviso, apertar e provar.
    $env:PONTE = $ponte
    $env:PYTHONUTF8 = '1'
    foreach ($caso in 'so', 'reinicio', 'tres', 'rapido', 'texto') {
        Write-Output "----- caso: $caso -----"
        & python "$ponteWindows\teste\teste_ponte.py" $caso
        Exigir "ponte com avisos de mentira, caso $caso" ($LASTEXITCODE -eq 0)
    }

    Get-Process -Name 'ponte' -ErrorAction SilentlyContinue | Stop-Process -Force
    Exigir 'desinstalador terminou' ((Silencioso "$programa\unins000.exe") -eq 0)
    foreach ($i in 1..60) { if (-not (Test-Path -LiteralPath $exe)) { break }; Start-Sleep 1 }
    Exigir 'o programa saiu' (-not (Test-Path -LiteralPath $exe))
}
finally {
    if (-not $havia) { Remove-Item -LiteralPath $consentimento -Recurse -Force -ErrorAction SilentlyContinue }
    elseif ($null -ne $antes) { Set-ItemProperty -LiteralPath $consentimento -Name Value -Value $antes }
}
if ($falhas.Count) { throw "$($falhas.Count) verificacao(oes) falharam: $($falhas -join ' | ')" }
Write-Output 'Caminho do Windows 10: tudo como esperado NESTE Windows (que nao e um Windows 10).'
