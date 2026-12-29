param(
  [Parameter(Mandatory=$true)][string]$HtmlPath,
  [Parameter(Mandatory=$true)][string]$JsonPath,
  [int]$TimeoutMin = 15,
  [int]$Port = 8777,
  [string]$CsrfToken = $env:BF_CSRF_TOKEN
)
# R13 — servidor mínimo do painel de decisão (HttpListener, só loopback).
# GET /         -> serve o HTML do painel (com Host loopback válido)
# POST /decidir -> exige Host/Origin loopback, Sec-Fetch-Site: same-origin (quando presente)
#                  e X-Painel-Token válido; grava a decisão em JSON e encerra.
$utf8 = New-Object System.Text.UTF8Encoding($false)
if ([string]::IsNullOrWhiteSpace($CsrfToken)) {
  $tokenBytes = New-Object byte[] 32
  $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
  try { $rng.GetBytes($tokenBytes) } finally { $rng.Dispose() }
  $effectiveCsrfToken = ([System.BitConverter]::ToString($tokenBytes)).Replace("-", "").ToLowerInvariant()
} elseif ($CsrfToken -match '^[0-9a-fA-F]{32,128}$') {
  $effectiveCsrfToken = $CsrfToken
} else {
  throw "CsrfToken invalido: esperado hexadecimal de 32 a 128 caracteres."
}
function Test-ConstantTimeEqual([string]$a, [string]$b) {
  if ($null -eq $a -or $null -eq $b) { return $false }
  $ba = $utf8.GetBytes($a)
  $bb = $utf8.GetBytes($b)
  $diff = $ba.Length -bxor $bb.Length
  $len = [Math]::Max($ba.Length, $bb.Length)
  for ($i = 0; $i -lt $len; $i++) {
    $xa = if ($i -lt $ba.Length) { $ba[$i] } else { 0 }
    $xb = if ($i -lt $bb.Length) { $bb[$i] } else { 0 }
    $diff = $diff -bor ($xa -bxor $xb)
  }
  return ($diff -eq 0)
}
function Test-LoopbackRequestHeaders($headers, [int]$boundPort, [switch]$RequireOrigin) {
  if ($null -eq $headers) { return $false }
  $hostValues = $headers.GetValues("Host")
  if ($null -eq $hostValues -or $hostValues.Count -ne 1) { return $false }
  $reqHost = $hostValues[0].Trim().ToLowerInvariant()
  $allowedHosts = @("127.0.0.1:$boundPort", "localhost:$boundPort")
  if ($boundPort -eq 80) {
    $allowedHosts += @("127.0.0.1", "localhost")
  }
  if ($allowedHosts -notcontains $reqHost) { return $false }
  $originValues = $headers.GetValues("Origin")
  if ($null -ne $originValues) {
    if ($originValues.Count -ne 1) { return $false }
    $reqOrigin = $originValues[0].Trim().ToLowerInvariant()
    $allowedOrigins = @("http://127.0.0.1:$boundPort", "http://localhost:$boundPort")
    if ($boundPort -eq 80) {
      $allowedOrigins += @("http://127.0.0.1", "http://localhost")
    }
    if ($allowedOrigins -notcontains $reqOrigin) { return $false }
  } elseif ($RequireOrigin) {
    return $false
  }
  return $true
}
function Test-DecidirCsrf($headers, [int]$boundPort, [string]$expectedToken) {
  if (-not (Test-LoopbackRequestHeaders $headers $boundPort -RequireOrigin)) { return $false }
  $sfsValues = $headers.GetValues("Sec-Fetch-Site")
  if ($null -ne $sfsValues) {
    if ($sfsValues.Count -ne 1) { return $false }
    if ($sfsValues[0].Trim().ToLowerInvariant() -ne "same-origin") { return $false }
  }
  $tokValues = $headers.GetValues("X-Painel-Token")
  if ($null -eq $tokValues -or $tokValues.Count -ne 1) { return $false }
  return (Test-ConstantTimeEqual $tokValues[0].Trim() $expectedToken)
}
function Send-Html($resp, [string]$corpo, [int]$statusCode = 200, [string]$allowHeader = $null) {
  $bytes = $utf8.GetBytes($corpo)
  try {
    $resp.StatusCode = $statusCode
    if ($null -ne $allowHeader) {
      $resp.Headers["Allow"] = $allowHeader
    }
    $resp.ContentType = "text/html; charset=utf-8"
    $resp.ContentLength64 = $bytes.Length
    $resp.OutputStream.Write($bytes, 0, $bytes.Length)
  } catch {} finally {
    try { $resp.OutputStream.Close() } catch {}
    try { $resp.Close() } catch {}
  }
}
function Read-BoundedBody($req, [int]$maxBytes = 65536) {
  if ($req.ContentLength64 -gt $maxBytes) { return $null }
  $ms = New-Object System.IO.MemoryStream
  $buf = New-Object byte[] 4096
  try {
    while ($true) {
      $n = $req.InputStream.Read($buf, 0, $buf.Length)
      if ($n -le 0) { break }
      if (($ms.Length + $n) -gt $maxBytes) { return $null }
      $ms.Write($buf, 0, $n)
    }
    return $utf8.GetString($ms.ToArray())
  } finally {
    $ms.Dispose()
  }
}
$html = [System.IO.File]::ReadAllText($HtmlPath)
$listener = [System.Net.HttpListener]::new()
$listener.Prefixes.Add("http://127.0.0.1:$Port/")
$sw = [System.Diagnostics.Stopwatch]::StartNew()
$done = $false
try {
  $listener.Start()
  while (-not $done -and $sw.Elapsed.TotalMinutes -lt $TimeoutMin) {
    $ctx = $listener.GetContext()
    $req = $ctx.Request
    $resp = $ctx.Response
    try {
      if (-not (Test-LoopbackRequestHeaders $req.Headers $Port)) {
        Send-Html $resp "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#f5c26b;text-align:center;padding-top:20vh'><h1>403 Forbidden</h1><p>Origem ou host nao permitido.</p></body></html>" 403
        continue
      }
      $path = $req.Url.AbsolutePath
      if ($path -eq "/decidir" -or $path -like "/decidir/*") {
        if ($req.HttpMethod -ne "POST") {
          Send-Html $resp "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#f5c26b;text-align:center;padding-top:20vh'><h1>405 Method Not Allowed</h1><p>Use POST /decidir.</p></body></html>" 405 "POST"
          continue
        }
        if (-not (Test-DecidirCsrf $req.Headers $Port $effectiveCsrfToken)) {
          Send-Html $resp "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#f5c26b;text-align:center;padding-top:20vh'><h1>403 Forbidden</h1><p>Requisicao de decisao recusada.</p></body></html>" 403
          continue
        }
        $op = Read-BoundedBody $req
        if ($null -eq $op) {
          Send-Html $resp "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#f5c26b;text-align:center;padding-top:20vh'><h1>413 Payload Too Large</h1><p>Corpo excedeu o limite.</p></body></html>" 413
          continue
        }
        $json = [ordered]@{ decisao = $op; hora = (Get-Date -Format "yyyy-MM-dd HH:mm:ss") } | ConvertTo-Json -Compress
        [System.IO.File]::WriteAllText($JsonPath, $json, $utf8)
        Send-Html $resp "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#7dd487;text-align:center;padding-top:20vh'><h1>Decisao registrada!</h1><p>Pode fechar esta aba.</p></body></html>" 200
        $done = $true
      } else {
        Send-Html $resp $html 200
      }
    } catch {
      try { $resp.Abort() } catch {}
    }
  }
} finally {
  if ($listener.IsListening) {
    try { $listener.Stop() } catch {}
  }
  try { $listener.Close() } catch {}
}
