param(
  [Parameter(Mandatory=$true)][string]$HtmlPath,
  [Parameter(Mandatory=$true)][string]$JsonPath,
  [Parameter(Mandatory=$true)][string]$EnvPath,
  [int]$TimeoutMin = 15,
  [int]$Port = 8777
)
# R13/R15 — painel de decisão + recepção de chave service_role.
# TcpListener cru em 0.0.0.0 (LAN): GET /serve o HTML; GET /decidir grava a decisão;
# POST /chave grava a chave SUPABASE_SERVICE_ROLE_KEY= no .env (com backup). Encerra sozinho.
$utf8 = New-Object System.Text.UTF8Encoding($false)
$html = [System.IO.File]::ReadAllText($HtmlPath)
$listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Any, $Port)
$listener.Start()
$sw = [System.Diagnostics.Stopwatch]::StartNew()
$done = $false
function Send-Body($sock, [string]$corpo) {
  $cab = "HTTP/1.1 200 OK`r`nContent-Type: text/html; charset=utf-8`r`nContent-Length: " + $utf8.GetByteCount($corpo) + "`r`nConnection: close`r`n`r`n"
  $b = $utf8.GetBytes($cab + $corpo)
  try { $s = $sock.GetStream(); $s.Write($b, 0, $b.Length); $s.Flush(); $s.Close() } catch {}
  try { $sock.Close() } catch {}
}
function Grava-Chave([string]$chave) {
  $linhas = @()
  if ([System.IO.File]::Exists($EnvPath)) {
    $linhas = [System.IO.File]::ReadAllLines($EnvPath)
    Copy-Item $EnvPath ($EnvPath + ".bak") -Force
  }
  $achou = $false
  for ($i = 0; $i -lt $linhas.Count; $i++) {
    if ($linhas[$i] -like "SUPABASE_SERVICE_ROLE_KEY=*") { $linhas[$i] = "SUPABASE_SERVICE_ROLE_KEY=$chave"; $achou = $true }
  }
  if (-not $achou) { $linhas += "SUPABASE_SERVICE_ROLE_KEY=$chave" }
  [System.IO.File]::WriteAllLines($EnvPath, $linhas, $utf8)
}
function Find-HeaderEnd([byte[]]$bytes, [int]$length, [int]$startAt = 0) {
  $begin = [Math]::Max(0, $startAt)
  for ($i = $begin; $i -le ($length - 4); $i++) {
    if ($bytes[$i] -eq 13 -and $bytes[$i + 1] -eq 10 -and $bytes[$i + 2] -eq 13 -and $bytes[$i + 3] -eq 10) {
      return $i
    }
  }
  return -1
}
function Read-HttpRequest($client) {
  $maxHeaderBytes = 65536
  $maxBodyBytes = 65536
  $maxReadMs = 10000
  $client.ReceiveTimeout = 5000
  $client.SendTimeout = 5000
  $stream = $client.GetStream()
  $stream.ReadTimeout = 5000
  $ms = New-Object System.IO.MemoryStream
  $buf = New-Object byte[] 4096
  $readSw = [System.Diagnostics.Stopwatch]::StartNew()
  $headerEnd = -1
  $contentLength = 0
  $totalNeeded = -1
  $cabecalho = ""
  try {
    while ($readSw.ElapsedMilliseconds -lt $maxReadMs) {
      $prevLen = [int]$ms.Length
      $n = $stream.Read($buf, 0, $buf.Length)
      if ($n -le 0) { break }
      $ms.Write($buf, 0, $n)
      $curLen = [int]$ms.Length

      if ($headerEnd -lt 0) {
        $bytes = $ms.GetBuffer()
        $headerEnd = Find-HeaderEnd $bytes $curLen ($prevLen - 3)
        if ($headerEnd -lt 0) {
          if ($curLen -gt $maxHeaderBytes) { return $null }
          continue
        }
        $cabecalho = [System.Text.Encoding]::ASCII.GetString($bytes, 0, $headerEnd)
        if ([regex]::Matches($cabecalho, "(?im)^Content-Length:").Count -gt 1) { return $null }
        if ($cabecalho -match "(?im)^Content-Length:[ \t]*([^\r\n]*)") {
          $rawLen = $Matches[1].Trim()
          $parsedLen = 0L
          if ($rawLen -notmatch '^\d+$' -or -not [long]::TryParse($rawLen, [ref]$parsedLen) -or $parsedLen -lt 0 -or $parsedLen -gt $maxBodyBytes) {
            return $null
          }
          $contentLength = [int]$parsedLen
        } else {
          $contentLength = 0
        }
        $totalNeeded = $headerEnd + 4 + $contentLength
      }

      if ($curLen -ge $totalNeeded) { break }
      if ($curLen -gt ($headerEnd + 4 + $maxBodyBytes)) { return $null }
    }
    if ($headerEnd -lt 0) { return $null }
    $allBytes = $ms.ToArray()
    $bodyOffset = $headerEnd + 4
    $bodyAvailable = $allBytes.Length - $bodyOffset
    if ($bodyAvailable -lt $contentLength) { return $null }
    $body = if ($contentLength -gt 0) { $utf8.GetString($allBytes, $bodyOffset, $contentLength) } else { "" }
    $primeiraLinha = ($cabecalho -split "`r`n", 2)[0]
    if ($primeiraLinha -match "^(\w+) (\S+)") { $metodo = $Matches[1]; $alvo = $Matches[2] } else { $metodo = "GET"; $alvo = "/" }
    return [pscustomobject]@{ Metodo = $metodo; Alvo = $alvo; Body = $body }
  } catch [System.IO.IOException] {
    return $null
  } catch [System.Net.Sockets.SocketException] {
    return $null
  } finally {
    $readSw.Stop()
    $ms.Dispose()
  }
}
while (-not $done -and $sw.Elapsed.TotalMinutes -lt $TimeoutMin) {
  $client = $listener.AcceptTcpClient()
  try {
    $reqObj = Read-HttpRequest $client
    if ($null -eq $reqObj) {
      try { $client.Close() } catch {}
      continue
    }
    $metodo = $reqObj.Metodo
    $alvo = $reqObj.Alvo
    $corpo = $null
    if ($metodo -eq "POST" -and $alvo -like "/chave*") {
      $chave = $reqObj.Body.Trim()
      if ($chave.Length -ge 20 -and $chave -notmatch '\s') {
        Grava-Chave $chave
        $json = [ordered]@{ decisao = "service_role recebida e gravada no .env"; hora = (Get-Date -Format "yyyy-MM-dd HH:mm:ss") } | ConvertTo-Json -Compress
        [System.IO.File]::WriteAllText($JsonPath, $json, $utf8)
        $corpo = "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#7dd487;text-align:center;padding-top:20vh'><h1>Chave recebida!</h1><p>O agente ja tem controle do Supabase. Pode fechar esta pagina.</p></body></html>"
        $done = $true
      } else {
        $corpo = "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#f5c26b;text-align:center;padding-top:20vh'><h1>Chave invalida</h1><p>Cole a chave completa (sem espacos) e envie de novo.</p></body></html>"
      }
    } elseif ($alvo -like "/decidir*") {
      $op = ""
      if ($alvo -match "[?&]op=([^& ]+)") { $op = [System.Uri]::UnescapeDataString($Matches[1]) }
      $json = [ordered]@{ decisao = $op; hora = (Get-Date -Format "yyyy-MM-dd HH:mm:ss") } | ConvertTo-Json -Compress
      [System.IO.File]::WriteAllText($JsonPath, $json, $utf8)
      $corpo = "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#7dd487;text-align:center;padding-top:20vh'><h1>Decisao registrada!</h1><p>Pode fechar esta pagina.</p></body></html>"
      $done = $true
    } else {
      $corpo = $html
    }
    Send-Body $client $corpo
  } catch {
    try { $client.Close() } catch {}
  }
}
$listener.Stop()
