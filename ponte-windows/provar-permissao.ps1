# Prova, numa maquina descartavel do GitHub, o que um computador novo faz com a leitura dos avisos:
# o estado de fabrica das chaves, o teste com aviso proprio (ponte.exe --testar-avisos), a recusa e a volta da permissao,
# e quanto a ponte grava em disco enquanto consulta a lista. So MEXE no registro quando GITHUB_ACTIONS = true.
$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true') { throw 'so roda numa maquina descartavel do GitHub: ele muda a permissao de avisos' }
$saida = Join-Path $PSScriptRoot 'saida'
$ponte = Join-Path $saida 'ponte.exe'
$deMentira = Join-Path $saida 'avisos-de-mentira.exe'
if (-not (Test-Path -LiteralPath $ponte)) { throw 'falta saida\ponte.exe (rode montar.ps1 antes)' }
$consentimento = 'Software\Microsoft\Windows\CurrentVersion\CapabilityAccessManager\ConsentStore\userNotificationListener'
$falhas = New-Object Collections.Generic.List[string]

function Chave($caminho) {
    if (-not (Test-Path -LiteralPath $caminho)) { Write-Output "  $caminho : (nao existe)"; return }
    foreach ($k in @(Get-Item -LiteralPath $caminho) + @(Get-ChildItem -LiteralPath $caminho -Recurse -ErrorAction SilentlyContinue)) {
        $valores = @($k.GetValueNames() | ForEach-Object { "$_=$($k.GetValue($_))" })
        Write-Output "  $($k.Name) : $($valores -join '; ')"
    }
}
function Estado($quando) {
    Write-Output "----- chaves: $quando -----"
    Chave "HKCU:\$consentimento"
    Chave "HKLM:\$consentimento"
    Chave 'HKCU:\Software\Microsoft\Windows\CurrentVersion\PushNotifications'
    Chave 'HKLM:\SOFTWARE\Policies\Microsoft\Windows\AppPrivacy'
    Chave 'HKCU:\Software\Policies\Microsoft\Windows\CurrentVersion\PushNotifications'
    Chave 'HKCU:\Software\Classes\AppUserModelId\BarberFlow.Avisos'
}
# Roda a ponte num modo de conferencia e devolve codigo e saida. Sem entrada e com prazo.
function Ponte($modo) {
    $pedido = New-Object Diagnostics.ProcessStartInfo($ponte, $modo)
    $pedido.UseShellExecute = $false
    $pedido.RedirectStandardInput = $true
    $pedido.RedirectStandardOutput = $true
    $pedido.RedirectStandardError = $true
    $p = [Diagnostics.Process]::Start($pedido)
    $null = $p.Handle
    $p.StandardInput.Close()
    if (-not $p.WaitForExit(120000)) { $p.Kill(); return @{ codigo = -1; texto = 'nao terminou em 120 s' } }
    @{ codigo = $p.ExitCode; texto = ($p.StandardOutput.ReadToEnd() + $p.StandardError.ReadToEnd()).Trim() }
}
function Mostrar($nome, $r) { Write-Output "$nome -> codigo $($r.codigo): $($r.texto)" }
function Exigir($nome, $condicao) {
    if ($condicao) { Write-Output "ok: $nome" } else { Write-Output "FALHOU: $nome"; $falhas.Add($nome) }
}

# 1. Quem somos e como a maquina veio, ANTES de mexer em qualquer coisa.
$eu = [Security.Principal.WindowsIdentity]::GetCurrent()
$so = Get-CimInstance Win32_OperatingSystem
Write-Output "Windows: $($so.Caption) build $($so.BuildNumber), $env:PROCESSOR_ARCHITECTURE"
Write-Output "Usuario: $($eu.Name); sessao $((Get-Process -Id $PID).SessionId); interativo: $([Environment]::UserInteractive)"
Write-Output "Elevado: $(([Security.Principal.WindowsPrincipal]$eu).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator))"
Get-Service WpnService, 'WpnUserService*', camsvc -ErrorAction SilentlyContinue | ForEach-Object { "Servico $($_.Name): $($_.Status)" }
Estado 'de fabrica'

# 2. De fabrica: so olhar, depois o teste (com um aviso de OUTRO programa na lista, que nao pode aparecer na saida).
Mostrar 'de fabrica, conferir' (Ponte '--conferir-permissao')
$alheio = $null
if (Test-Path -LiteralPath $deMentira) {
    $alheio = Start-Process -FilePath $deMentira -ArgumentList '120000', '0', '"Pessoa Alheia|segredo-alheio-123"' -PassThru -WindowStyle Hidden
    Start-Sleep -Seconds 5
}
$r = Ponte '--testar-avisos'
Mostrar 'de fabrica, testar' $r
Exigir 'o teste nunca devolve texto de outro programa' ($r.texto -notmatch 'segredo-alheio|Pessoa Alheia')
Estado 'depois do primeiro teste'

# 3. Recusado e permitido, mexendo SO no HKCU desta maquina descartavel. Volta como estava no fim.
$chave = "HKCU:\$consentimento"
$havia = Test-Path -LiteralPath $chave
$antes = if ($havia) { (Get-Item -LiteralPath $chave).GetValue('Value') }
try {
    if (-not $havia) { New-Item -Path $chave -Force | Out-Null }
    Set-ItemProperty -LiteralPath $chave -Name Value -Value 'Deny'
    Start-Sleep -Seconds 5
    $c = Ponte '--conferir-permissao'
    Mostrar 'com Deny, conferir' $c
    if ($c.codigo -ne 3) {
        Write-Output 'O Deny nao valeu de imediato: reiniciando o servico que guarda as permissoes (camsvc).'
        Restart-Service camsvc -Force -ErrorAction SilentlyContinue
        Start-Sleep -Seconds 5
        $c = Ponte '--conferir-permissao'
        Mostrar 'com Deny, depois de reiniciar o camsvc' $c
    }
    Exigir 'recusado: a conferencia diz que nao tem permissao' ($c.codigo -eq 3 -and $c.texto -like '*sem_permissao*')
    $r = Ponte '--testar-avisos'
    Mostrar 'com Deny, testar' $r
    Exigir 'recusado: o teste diz que nao tem permissao' ($r.codigo -eq 3 -and $r.texto -like '*sem_permissao*')

    Set-ItemProperty -LiteralPath $chave -Name Value -Value 'Allow'
    Start-Sleep -Seconds 5
    $c = Ponte '--conferir-permissao'
    Mostrar 'com Allow, conferir' $c
    if ($c.codigo -ne 0) {
        Restart-Service camsvc -Force -ErrorAction SilentlyContinue
        Start-Sleep -Seconds 5
        $c = Ponte '--conferir-permissao'
        Mostrar 'com Allow, depois de reiniciar o camsvc' $c
    }
    Exigir 'permitido: a conferencia diz que tem permissao' ($c.codigo -eq 0)
    $r = Ponte '--testar-avisos'
    Mostrar 'com Allow, testar' $r
    Exigir 'permitido: leu o proprio aviso' ($r.codigo -eq 0 -and $r.texto -like '*"ok"*')
    Exigir 'permitido: de novo, sem texto de outro programa' ($r.texto -notmatch 'segredo-alheio|Pessoa Alheia')

    # 4. Quanto grava em disco enquanto consulta a lista: 2 minutos sem a ponte e 2 minutos com ela, sem mensagem nenhuma.
    function Gravado {
        $total = @{}
        foreach ($p in Get-CimInstance Win32_Process) { $total["$($p.Name) $($p.ProcessId)"] = [double]$p.WriteTransferCount }
        $total
    }
    function Medir($nome, $durante) {
        $inicio = Gravado
        $disco = @()
        for ($i = 0; $i -lt 12; $i++) {
            # E medida, nao conferencia: sem o contador, so espera.
            try { $disco += (Get-Counter '\PhysicalDisk(_Total)\Disk Write Bytes/sec' -SampleInterval 10 -MaxSamples 1).CounterSamples[0].CookedValue }
            catch { Start-Sleep -Seconds 10 }
        }
        $fim = Gravado
        $soma = 0.0
        $linhas = foreach ($k in $fim.Keys) {
            $d = $fim[$k] - $(if ($inicio.ContainsKey($k)) { $inicio[$k] } else { 0 })
            if ($d -gt 0) { $soma += $d; New-Object PSObject -Property @{ Programa = $k; KB = [Math]::Round($d / 1KB) } }
        }
        $media = ($disco | Measure-Object -Average).Average
        Write-Output ("{0}: disco {1:N0} KB/s em media; todos os programas gravaram {2:N0} KB em 2 min" -f $nome, ($media / 1KB), ($soma / 1KB))
        $linhas | Sort-Object KB -Descending | Select-Object -First 6 | ForEach-Object { "    $($_.Programa): $($_.KB) KB" }
        if ($durante) { $durante.Refresh(); Write-Output "    ponte ainda no ar: $(-not $durante.HasExited)" }
    }
    Medir 'sem a ponte' $null
    $pedido = New-Object Diagnostics.ProcessStartInfo($ponte, 'aplicativo-que-nao-existe')
    $pedido.UseShellExecute = $false
    $pedido.RedirectStandardInput = $true
    $pedido.RedirectStandardOutput = $true
    $no_ar = [Diagnostics.Process]::Start($pedido)
    try { Medir 'com a ponte consultando' $no_ar }
    finally {
        $no_ar.StandardInput.Close()
        if (-not $no_ar.WaitForExit(10000)) { $no_ar.Kill() }
        Write-Output "saida da ponte: $($no_ar.StandardOutput.ReadToEnd().Trim())"
    }
}
finally {
    if (-not $havia) { Remove-Item -LiteralPath $chave -Recurse -Force -ErrorAction SilentlyContinue }
    elseif ($null -ne $antes) { Set-ItemProperty -LiteralPath $chave -Name Value -Value $antes }
    if ($alheio -and -not $alheio.HasExited) { Stop-Process -Id $alheio.Id -Force }
}
Estado 'no fim'
if ($falhas.Count) { throw "$($falhas.Count) verificacao(oes) falharam: $($falhas -join ' | ')" }
Write-Output 'Permissao de avisos: tudo como esperado nesta maquina.'
