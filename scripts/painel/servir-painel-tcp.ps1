param(
  [Parameter(Mandatory=$true)][string]$HtmlPath,
  [Parameter(Mandatory=$true)][string]$JsonPath,
  [Parameter(Mandatory=$true)][string]$EnvPath,
  [int]$TimeoutMin = 15,
  [int]$Port = 8777,
  [string]$CsrfToken = $env:BF_CSRF_TOKEN
)
# R13/R15 — painel de decisão + recepção de chave service_role.
# TcpListener cru em 127.0.0.1 (loopback): GET / serve o HTML; POST /decidir e POST /chave
# (ambos com Origin loopback, Sec-Fetch-Site: same-origin quando presente e header X-Painel-Token
# valido) gravam respectivamente a decisão e a chave SUPABASE_SERVICE_ROLE_KEY= no .env (com backup).
# Encerra sozinho.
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
function Get-AttributesOrNull([string]$path) {
  try {
    return [System.IO.File]::GetAttributes($path)
  } catch [System.IO.FileNotFoundException] {
    return $null
  } catch [System.IO.DirectoryNotFoundException] {
    return $null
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
    $dirAttrs = Get-AttributesOrNull $dir
    if ($null -ne $dirAttrs) {
      if ($dirAttrs -band [System.IO.FileAttributes]::ReparsePoint) {
        throw "Caminho nao pode ser reparse point: $dir"
      }
      if (-not ($dirAttrs -band [System.IO.FileAttributes]::Directory)) {
        throw "Diretorio pai nao e uma pasta: $dir"
      }
    } else {
      [System.IO.Directory]::CreateDirectory($dir) | Out-Null
      $createdDirAttrs = [System.IO.File]::GetAttributes($dir)
      if ($createdDirAttrs -band [System.IO.FileAttributes]::ReparsePoint) {
        throw "Caminho nao pode ser reparse point: $dir"
      }
      if (-not ($createdDirAttrs -band [System.IO.FileAttributes]::Directory)) {
        throw "Diretorio pai nao e uma pasta: $dir"
      }
    }
  }
  $destAttrs = Get-AttributesOrNull $fullDest
  if ($null -ne $destAttrs) {
    if ($destAttrs -band [System.IO.FileAttributes]::ReparsePoint) {
      throw "Caminho nao pode ser reparse point: $fullDest"
    }
    if ($destAttrs -band [System.IO.FileAttributes]::Directory) {
      throw "Caminho de destino e um diretorio: $fullDest"
    }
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
      $dirAttrs = Get-AttributesOrNull $dir
      if ($null -eq $dirAttrs) {
        throw "Diretorio pai ausente: $dir"
      }
      if ($dirAttrs -band [System.IO.FileAttributes]::ReparsePoint) {
        throw "Caminho nao pode ser reparse point: $dir"
      }
      if (-not ($dirAttrs -band [System.IO.FileAttributes]::Directory)) {
        throw "Diretorio pai nao e uma pasta: $dir"
      }
    }
    $destAttrs = Get-AttributesOrNull $fullDest
    if ($null -ne $destAttrs) {
      if ($destAttrs -band [System.IO.FileAttributes]::ReparsePoint) {
        throw "Caminho nao pode ser reparse point: $fullDest"
      }
      if ($destAttrs -band [System.IO.FileAttributes]::Directory) {
        throw "Caminho de destino e um diretorio: $fullDest"
      }
    }
    Move-Item -LiteralPath $tmpPath -Destination $fullDest -Force -ErrorAction Stop
    $tmpCreated = $false
    if ($restrictAcl) {
      Assert-NotReparsePoint $fullDest
      Set-OwnerOnlyAcl $fullDest
    }
  } finally {
    if ($tmpCreated) {
      try {
        $parentOk = $true
        if (-not [string]::IsNullOrEmpty($dir)) {
          $parentAttrs = Get-AttributesOrNull $dir
          if ($null -eq $parentAttrs -or ($parentAttrs -band [System.IO.FileAttributes]::ReparsePoint) -or -not ($parentAttrs -band [System.IO.FileAttributes]::Directory)) {
            $parentOk = $false
          }
        }
        if ($parentOk) {
          $tmpAttrs = Get-AttributesOrNull $tmpPath
          if ($null -ne $tmpAttrs -and -not ($tmpAttrs -band [System.IO.FileAttributes]::ReparsePoint) -and -not ($tmpAttrs -band [System.IO.FileAttributes]::Directory)) {
            [System.IO.File]::Delete($tmpPath)
          }
        }
      } catch {
      }
    }
  }
}
$fullHtmlPath = [System.IO.Path]::GetFullPath($HtmlPath)
$htmlDir = [System.IO.Path]::GetDirectoryName($fullHtmlPath)
if (-not [string]::IsNullOrEmpty($htmlDir)) {
  Assert-NotReparsePoint $htmlDir
}
Assert-NotReparsePoint $fullHtmlPath
$htmlAttrs = Get-AttributesOrNull $fullHtmlPath
if ($null -eq $htmlAttrs -or ($htmlAttrs -band [System.IO.FileAttributes]::ReparsePoint) -or ($htmlAttrs -band [System.IO.FileAttributes]::Directory)) {
  throw "Arquivo HTML do painel invalido ou ausente: $fullHtmlPath"
}
$html = [System.IO.File]::ReadAllText($fullHtmlPath, $utf8)
$listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, $Port)
$sw = [System.Diagnostics.Stopwatch]::StartNew()
$done = $false
function Send-Body($sock, [string]$corpo, [int]$statusCode = 200, [string]$statusText = "OK") {
  $cab = "HTTP/1.1 $statusCode $statusText`r`nContent-Type: text/html; charset=utf-8`r`nContent-Length: " + $utf8.GetByteCount($corpo) + "`r`nConnection: close`r`n`r`n"
  $b = $utf8.GetBytes($cab + $corpo)
  try { $s = $sock.GetStream(); $s.Write($b, 0, $b.Length); $s.Flush(); $s.Close() } catch {}
  try { $sock.Close() } catch {}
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
  if ($null -eq $headers -or -not $headers.ContainsKey("host")) { return $false }
  $hostValues = $headers["host"]
  if ($hostValues.Count -ne 1) { return $false }
  $reqHost = $hostValues[0].Trim().ToLowerInvariant()
  $allowedHosts = @("127.0.0.1:$boundPort", "localhost:$boundPort")
  if ($boundPort -eq 80) {
    $allowedHosts += @("127.0.0.1", "localhost")
  }
  if ($allowedHosts -notcontains $reqHost) { return $false }
  if ($headers.ContainsKey("origin")) {
    $originValues = $headers["origin"]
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
  if ($headers.ContainsKey("sec-fetch-site")) {
    $sfs = $headers["sec-fetch-site"]
    if ($sfs.Count -ne 1) { return $false }
    if ($sfs[0].Trim().ToLowerInvariant() -ne "same-origin") { return $false }
  }
  if (-not $headers.ContainsKey("x-painel-token")) { return $false }
  $tokValues = $headers["x-painel-token"]
  if ($tokValues.Count -ne 1) { return $false }
  return (Test-ConstantTimeEqual $tokValues[0].Trim() $expectedToken)
}
function Grava-Chave([string]$chave) {
  $fullEnvPath = [System.IO.Path]::GetFullPath($EnvPath)
  $envDir = [System.IO.Path]::GetDirectoryName($fullEnvPath)
  if (-not [string]::IsNullOrEmpty($envDir)) {
    Assert-NotReparsePoint $envDir
  }
  Assert-NotReparsePoint $fullEnvPath
  $envAttrs = Get-AttributesOrNull $fullEnvPath
  if ($null -ne $envAttrs) {
    if ($envAttrs -band [System.IO.FileAttributes]::ReparsePoint) {
      throw "Caminho nao pode ser reparse point: $fullEnvPath"
    }
    if ($envAttrs -band [System.IO.FileAttributes]::Directory) {
      throw "Caminho do .env e um diretorio: $fullEnvPath"
    }
  }
  $conteudoOriginal = $null
  $existeOriginal = $false
  try {
    $conteudoOriginal = [System.IO.File]::ReadAllText($fullEnvPath, $utf8)
    $existeOriginal = $true
  } catch [System.IO.FileNotFoundException] {
    $existeOriginal = $false
  } catch [System.IO.DirectoryNotFoundException] {
    $existeOriginal = $false
  }
  $linhas = New-Object 'System.Collections.Generic.List[string]'
  if ($existeOriginal) {
    Assert-NotReparsePoint ($fullEnvPath + ".bak")
    Write-AtomicFile ($fullEnvPath + ".bak") $conteudoOriginal $true
    $reader = New-Object System.IO.StringReader($conteudoOriginal)
    try {
      while ($null -ne ($linha = $reader.ReadLine())) {
        $linhas.Add($linha)
      }
    } finally {
      $reader.Dispose()
    }
  }
  $achou = $false
  for ($i = 0; $i -lt $linhas.Count; $i++) {
    if ($linhas[$i] -like "SUPABASE_SERVICE_ROLE_KEY=*") { $linhas[$i] = "SUPABASE_SERVICE_ROLE_KEY=$chave"; $achou = $true }
  }
  if (-not $achou) { $linhas.Add("SUPABASE_SERVICE_ROLE_KEY=$chave") }
  $novoConteudo = if ($linhas.Count -gt 0) { ($linhas -join [Environment]::NewLine) + [Environment]::NewLine } else { "" }
  Write-AtomicFile $fullEnvPath $novoConteudo $true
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
    $linhasCabecalho = $cabecalho -split "`r`n"
    $primeiraLinha = $linhasCabecalho[0]
    $headers = [System.Collections.Generic.Dictionary[string, System.Collections.Generic.List[string]]]::new([System.StringComparer]::OrdinalIgnoreCase)
    for ($i = 1; $i -lt $linhasCabecalho.Count; $i++) {
      $linha = $linhasCabecalho[$i]
      if ([string]::IsNullOrEmpty($linha)) { continue }
      $colon = $linha.IndexOf(':')
      if ($colon -le 0) { return $null }
      $headerName = $linha.Substring(0, $colon)
      if ($headerName -match '\s') { return $null }
      $headerValue = $linha.Substring($colon + 1).Trim()
      if (-not $headers.ContainsKey($headerName)) {
        $headers[$headerName] = [System.Collections.Generic.List[string]]::new()
      }
      $headers[$headerName].Add($headerValue)
    }
    if ($primeiraLinha -match "^(\w+) (\S+)") { $metodo = $Matches[1]; $alvo = $Matches[2] } else { $metodo = "GET"; $alvo = "/" }
    return [pscustomobject]@{ Metodo = $metodo; Alvo = $alvo; Body = $body; Headers = $headers }
  } catch [System.IO.IOException] {
    return $null
  } catch [System.Net.Sockets.SocketException] {
    return $null
  } finally {
    $readSw.Stop()
    $ms.Dispose()
  }
}
try {
  $listener.Start()
  $boundPort = ([System.Net.IPEndPoint]$listener.LocalEndpoint).Port
  while (-not $done -and $sw.Elapsed.TotalMinutes -lt $TimeoutMin) {
    $client = $listener.AcceptTcpClient()
    try {
      $reqObj = Read-HttpRequest $client
      if ($null -eq $reqObj) {
        try { $client.Close() } catch {}
        continue
      }
      if (-not (Test-LoopbackRequestHeaders $reqObj.Headers $boundPort)) {
        Send-Body $client "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#f5c26b;text-align:center;padding-top:20vh'><h1>403 Forbidden</h1><p>Origem ou host nao permitido.</p></body></html>" 403 "Forbidden"
        continue
      }
      $metodo = $reqObj.Metodo
      $alvo = $reqObj.Alvo
      $corpo = $null
      if ($alvo -eq "/chave" -or $alvo -like "/chave?*" -or $alvo -like "/chave/*") {
        if ($metodo -ne "POST" -or -not (Test-DecidirCsrf $reqObj.Headers $boundPort $effectiveCsrfToken)) {
          Send-Body $client "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#f5c26b;text-align:center;padding-top:20vh'><h1>403 Forbidden</h1><p>Requisicao de chave recusada.</p></body></html>" 403 "Forbidden"
          continue
        }
        $chave = $reqObj.Body.Trim()
        if ($chave.Length -ge 20 -and $chave -notmatch '\s') {
          Grava-Chave $chave
          $json = [ordered]@{ decisao = "service_role recebida e gravada no .env"; hora = (Get-Date -Format "yyyy-MM-dd HH:mm:ss") } | ConvertTo-Json -Compress
          Write-AtomicFile $JsonPath $json $true
          $corpo = "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#7dd487;text-align:center;padding-top:20vh'><h1>Chave recebida!</h1><p>O agente ja tem controle do Supabase. Pode fechar esta pagina.</p></body></html>"
          $done = $true
        } else {
          $corpo = "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#f5c26b;text-align:center;padding-top:20vh'><h1>Chave invalida</h1><p>Cole a chave completa (sem espacos) e envie de novo.</p></body></html>"
        }
      } elseif ($alvo -eq "/decidir" -or $alvo -like "/decidir?*" -or $alvo -like "/decidir/*") {
        if ($metodo -ne "POST" -or -not (Test-DecidirCsrf $reqObj.Headers $boundPort $effectiveCsrfToken)) {
          Send-Body $client "<html><body style='font-family:system-ui,sans-serif;background:#0f1220;color:#f5c26b;text-align:center;padding-top:20vh'><h1>403 Forbidden</h1><p>Requisicao de decisao recusada.</p></body></html>" 403 "Forbidden"
          continue
        }
        $op = $reqObj.Body
        if ([string]::IsNullOrEmpty($op) -and $alvo -match "[?&]op=([^& ]+)") {
          $op = [System.Uri]::UnescapeDataString($Matches[1])
        }
        $json = [ordered]@{ decisao = $op; hora = (Get-Date -Format "yyyy-MM-dd HH:mm:ss") } | ConvertTo-Json -Compress
        Write-AtomicFile $JsonPath $json $true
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
} finally {
  $listener.Stop()
}
