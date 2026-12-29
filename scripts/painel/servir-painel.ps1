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
function Assert-NotReparsePoint([string]$path) {
  try {
    $attrs = [System.IO.File]::GetAttributes($path)
  } catch [System.IO.FileNotFoundException] {
    return
  } catch [System.IO.DirectoryNotFoundException] {
    return
  }
  if ($attrs -band [System.IO.FileAttributes]::ReparsePoint) {
    throw "Caminho nao pode ser reparse point: $path"
  }
}
function New-OwnerOnlyFileSecurity {
  $sid = [System.Security.Principal.WindowsIdentity]::GetCurrent().User
  if ($null -eq $sid) {
    throw "Nao foi possivel obter SID do usuario atual."
  }
  $acl = New-Object System.Security.AccessControl.FileSecurity
  $acl.SetAccessRuleProtection($true, $false)
  $rule = New-Object System.Security.AccessControl.FileSystemAccessRule(
    $sid,
    [System.Security.AccessControl.FileSystemRights]::FullControl,
    [System.Security.AccessControl.AccessControlType]::Allow
  )
  $acl.AddAccessRule($rule)
  return $acl
}
function Set-OwnerOnlyAcl([string]$filePath) {
  Assert-NotReparsePoint $filePath
  $acl = New-OwnerOnlyFileSecurity
  if ($PSVersionTable.PSVersion.Major -ge 6) {
    [System.IO.FileSystemAclExtensions]::SetAccessControl([System.IO.FileInfo]::new($filePath), $acl)
  } else {
    [System.IO.File]::SetAccessControl($filePath, $acl)
  }
}
function Write-AtomicFile([string]$destPath, [string]$content, [bool]$restrictAcl = $false) {
  $fullDest = [System.IO.Path]::GetFullPath($destPath)
  $dir = [System.IO.Path]::GetDirectoryName($fullDest)
  if (-not [string]::IsNullOrEmpty($dir)) {
    Assert-NotReparsePoint $dir
    if ([System.IO.File]::Exists($dir) -or [System.IO.Directory]::Exists($dir)) {
      if (-not [System.IO.Directory]::Exists($dir)) {
        throw "Diretorio pai nao e uma pasta: $dir"
      }
    } else {
      [System.IO.Directory]::CreateDirectory($dir) | Out-Null
      Assert-NotReparsePoint $dir
    }
  }
  Assert-NotReparsePoint $fullDest
  if ([System.IO.Directory]::Exists($fullDest)) {
    throw "Caminho de destino e um diretorio: $fullDest"
  }
  $bytes = $utf8.GetBytes($content)
  $tmpPath = "$fullDest.tmp." + [guid]::NewGuid().ToString('N')
  $tmpCreated = $false
  $needsPostCloseAcl = $false
  try {
    $fs = $null
    if ($restrictAcl) {
      $acl = New-OwnerOnlyFileSecurity
      if ($PSVersionTable.PSVersion.Major -lt 6) {
        $fs = New-Object System.IO.FileStream(
          $tmpPath,
          [System.IO.FileMode]::CreateNew,
          [System.Security.AccessControl.FileSystemRights]::WriteData,
          [System.IO.FileShare]::None,
          4096,
          [System.IO.FileOptions]::None,
          $acl
        )
      } else {
        $aclExtType = 'System.IO.FileSystemAclExtensions' -as [type]
        $createMethod = if ($null -ne $aclExtType) {
          $aclExtType.GetMethod('Create', [type[]]@(
            [System.IO.FileInfo],
            [System.IO.FileMode],
            [System.Security.AccessControl.FileSystemRights],
            [System.IO.FileShare],
            [int],
            [System.IO.FileOptions],
            [System.Security.AccessControl.FileSecurity]
          ))
        } else {
          $null
        }
        if ($null -ne $createMethod) {
          $fs = [System.IO.FileSystemAclExtensions]::Create(
            [System.IO.FileInfo]::new($tmpPath),
            [System.IO.FileMode]::CreateNew,
            [System.Security.AccessControl.FileSystemRights]::WriteData,
            [System.IO.FileShare]::None,
            4096,
            [System.IO.FileOptions]::None,
            $acl
          )
        } else {
          $fs = [System.IO.File]::Open($tmpPath, [System.IO.FileMode]::CreateNew, [System.IO.FileAccess]::Write, [System.IO.FileShare]::None)
          $needsPostCloseAcl = $true
        }
      }
    } else {
      $fs = [System.IO.File]::Open($tmpPath, [System.IO.FileMode]::CreateNew, [System.IO.FileAccess]::Write, [System.IO.FileShare]::None)
    }
    $tmpCreated = $true
    try {
      $fs.Write($bytes, 0, $bytes.Length)
      $fs.Flush($true)
    } finally {
      $fs.Dispose()
    }
    if ($needsPostCloseAcl) {
      Set-OwnerOnlyAcl $tmpPath
    }
    if (-not [string]::IsNullOrEmpty($dir)) {
      Assert-NotReparsePoint $dir
    }
    Assert-NotReparsePoint $fullDest
    if ([System.IO.Directory]::Exists($fullDest)) {
      throw "Caminho de destino e um diretorio: $fullDest"
    }
    Move-Item -LiteralPath $tmpPath -Destination $fullDest -Force -ErrorAction Stop
    if ($restrictAcl) {
      Assert-NotReparsePoint $fullDest
      Set-OwnerOnlyAcl $fullDest
    }
  } finally {
    if ($tmpCreated -and (Test-Path -LiteralPath $tmpPath)) {
      Remove-Item -LiteralPath $tmpPath -Force -ErrorAction SilentlyContinue
    }
  }
}
$fullHtmlPath = [System.IO.Path]::GetFullPath($HtmlPath)
$htmlDir = [System.IO.Path]::GetDirectoryName($fullHtmlPath)
if (-not [string]::IsNullOrEmpty($htmlDir)) {
  Assert-NotReparsePoint $htmlDir
}
Assert-NotReparsePoint $fullHtmlPath
if ([System.IO.Directory]::Exists($fullHtmlPath) -or -not [System.IO.File]::Exists($fullHtmlPath)) {
  throw "Arquivo HTML do painel invalido ou ausente: $fullHtmlPath"
}
$html = [System.IO.File]::ReadAllText($fullHtmlPath, $utf8)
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
        Write-AtomicFile $JsonPath $json $true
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
