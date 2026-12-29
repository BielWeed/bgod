#!/usr/bin/env bash
# R13 — painel de decisão: pergunta + opções -> página HTML local para o Gabriel escolher.
# Uso: bash scripts/painel/abrir-painel.sh "Pergunta?" "Opção 1" "Opção 2" ... [--timeout N(min)]
# Saída: JSON {"decisao": "...", "hora": "..."} (ou TIMEOUT). A decisão fica em .adb/painel/decisao.json.
set -Eeuo pipefail
_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd -P)"
PERGUNTA="${1:?uso: abrir-painel.sh \"Pergunta?\" \"Op 1\" \"Op 2\" ... [--timeout N]}"; shift
TIMEOUT_MIN=10
OPS=()
while [[ $# -gt 0 ]]; do
  a="$1"
  if [[ "$a" == "--timeout" ]]; then
    [[ $# -ge 2 ]] || { echo "ERRO: faltou o valor de --timeout." >&2; exit 1; }
    TIMEOUT_MIN="$2"; shift 2
  elif [[ "$a" == --timeout=* ]]; then TIMEOUT_MIN="${a#--timeout=}"; shift
  else OPS+=("$a"); shift; fi
done
[[ "$TIMEOUT_MIN" =~ ^[1-9][0-9]*$ ]] || { echo "ERRO: --timeout deve ser um inteiro positivo (minutos)." >&2; exit 1; }
[[ ${#OPS[@]} -ge 1 ]] || { echo "ERRO: informe ao menos uma opção." >&2; exit 1; }
PS="C:/Windows/System32/WindowsPowerShell/v1.0/powershell.exe"
ROOTW="$(cygpath -w "$_ROOT")"
SCRIPTSW="$(cygpath -w "$_ROOT/scripts")"
PAINEL_DIRW="$(cygpath -w "$_ROOT/scripts/painel")"
ADB_DIR="$_ROOT/.adb"
DIR="$ADB_DIR/painel"
ADB_DIRW="$(cygpath -w "$ADB_DIR")"
DIRW="$(cygpath -w "$DIR")"
BF_ROOT="$ROOTW" BF_SCRIPTS="$SCRIPTSW" BF_PAINEL_DIR="$PAINEL_DIRW" PAINEL_CHECK_ADB="$ADB_DIRW" PAINEL_CHECK_DIR="$DIRW" "$PS" -NoProfile -Command '
  $ErrorActionPreference = "Stop"
  foreach ($raw in @($env:BF_ROOT, $env:BF_SCRIPTS, $env:BF_PAINEL_DIR)) {
    if ([string]::IsNullOrEmpty($raw)) {
      throw "Pasta base do painel vazia."
    }
    $d = [System.IO.Path]::GetFullPath($raw)
    $dattrs = [System.IO.File]::GetAttributes($d)
    if ($dattrs -band [System.IO.FileAttributes]::ReparsePoint) {
      throw "Pasta base do painel nao pode ser reparse point."
    }
    if (-not ($dattrs -band [System.IO.FileAttributes]::Directory)) {
      throw "Caminho base do painel nao e uma pasta."
    }
  }
  foreach ($raw in @($env:PAINEL_CHECK_ADB, $env:PAINEL_CHECK_DIR)) {
    if ([string]::IsNullOrEmpty($raw)) {
      throw "Caminho do painel vazio."
    }
    $p = [System.IO.Path]::GetFullPath($raw)
    $existe = $true
    try {
      $attrs = [System.IO.File]::GetAttributes($p)
    } catch [System.IO.FileNotFoundException] {
      $existe = $false
    } catch [System.IO.DirectoryNotFoundException] {
      $existe = $false
    }
    if ($existe) {
      if ($attrs -band [System.IO.FileAttributes]::ReparsePoint) {
        throw "Pasta do painel nao pode ser reparse point."
      }
      if (-not ($attrs -band [System.IO.FileAttributes]::Directory)) {
        throw "Caminho do painel nao e uma pasta."
      }
    } else {
      [System.IO.Directory]::CreateDirectory($p) | Out-Null
      $attrs = [System.IO.File]::GetAttributes($p)
      if ($attrs -band [System.IO.FileAttributes]::ReparsePoint) {
        throw "Pasta do painel nao pode ser reparse point."
      }
      if (-not ($attrs -band [System.IO.FileAttributes]::Directory)) {
        throw "Caminho do painel nao e uma pasta."
      }
    }
  }
  $dir = [System.IO.Path]::GetFullPath($env:PAINEL_CHECK_DIR)
  foreach ($nome in @("decisao.json", "painel.html")) {
    $f = [System.IO.Path]::Combine($dir, $nome)
    $existe = $true
    try {
      $attrs = [System.IO.File]::GetAttributes($f)
    } catch [System.IO.FileNotFoundException] {
      $existe = $false
    } catch [System.IO.DirectoryNotFoundException] {
      $existe = $false
    }
    if ($existe) {
      if ($attrs -band [System.IO.FileAttributes]::ReparsePoint) {
        throw "Arquivo do painel nao pode ser reparse point: $nome"
      }
      if ($attrs -band [System.IO.FileAttributes]::Directory) {
        throw "Arquivo do painel nao pode ser um diretorio: $nome"
      }
      [System.IO.File]::Delete($f)
    }
  }
'
if command -v openssl >/dev/null 2>&1; then
  CSRF_TOKEN="$(openssl rand -hex 32 | tr -d '\r\n')"
else
  CSRF_TOKEN="$(od -An -tx1 -N32 /dev/urandom | tr -d ' \r\n')"
fi
[[ "$CSRF_TOKEN" =~ ^[0-9a-fA-F]{64}$ ]] || { echo "ERRO: falha ao gerar token de segurança do painel." >&2; exit 1; }
SERVER_PID=""
HTMLW="$(cygpath -w "$DIR/painel.html")"
cleanup() {
  local pid="${SERVER_PID:-}"
  SERVER_PID=""
  if [[ -n "$pid" && "$pid" =~ ^[0-9]+$ ]]; then
    BF_PID="$pid" "$PS" -NoProfile -Command 'if ($env:BF_PID -match "^\d+$") { Stop-Process -Id ([int]$env:BF_PID) -Force -ErrorAction SilentlyContinue }' >/dev/null 2>&1 || true
  fi
  BF_ROOT="$ROOTW" BF_SCRIPTS="$SCRIPTSW" BF_PAINEL_DIR="$PAINEL_DIRW" PAINEL_CHECK_ADB="$ADB_DIRW" PAINEL_CHECK_DIR="$DIRW" PAINEL_HTMLW="$HTMLW" "$PS" -NoProfile -Command '
    $ErrorActionPreference = "Stop"
    $dirsOk = $true
    foreach ($raw in @($env:BF_ROOT, $env:BF_SCRIPTS, $env:BF_PAINEL_DIR, $env:PAINEL_CHECK_ADB, $env:PAINEL_CHECK_DIR)) {
      if ([string]::IsNullOrEmpty($raw)) {
        $dirsOk = $false
        break
      }
      $d = [System.IO.Path]::GetFullPath($raw)
      try {
        $da = [System.IO.File]::GetAttributes($d)
      } catch [System.IO.FileNotFoundException] {
        $dirsOk = $false
        break
      } catch [System.IO.DirectoryNotFoundException] {
        $dirsOk = $false
        break
      }
      if (($da -band [System.IO.FileAttributes]::ReparsePoint) -or -not ($da -band [System.IO.FileAttributes]::Directory)) {
        $dirsOk = $false
        break
      }
    }
    if ($dirsOk -and -not [string]::IsNullOrEmpty($env:PAINEL_HTMLW)) {
      $p = [System.IO.Path]::GetFullPath($env:PAINEL_HTMLW)
      $htmlExists = $true
      try {
        $attrs = [System.IO.File]::GetAttributes($p)
      } catch [System.IO.FileNotFoundException] {
        $htmlExists = $false
      } catch [System.IO.DirectoryNotFoundException] {
        $htmlExists = $false
      }
      if ($htmlExists -and -not ($attrs -band [System.IO.FileAttributes]::ReparsePoint) -and -not ($attrs -band [System.IO.FileAttributes]::Directory)) {
        [System.IO.File]::Delete($p)
      }
    }
  ' >/dev/null 2>&1 || true
}
trap cleanup EXIT
trap 'cleanup; trap - INT; exit 130' INT
trap 'cleanup; trap - TERM; exit 143' TERM
esc() { sed -e 's/&/\&amp;/g' -e 's/</\&lt;/g' -e 's/>/\&gt;/g' -e 's/"/\&quot;/g'; }
{
  echo '<!doctype html><html lang="pt-BR"><head><meta charset="utf-8"><title>Barber Flow — Decisão</title>'
  echo '<style>body{margin:0;font-family:system-ui,Segoe UI,sans-serif;background:#0f1220;color:#eee;display:flex;align-items:center;justify-content:center;min-height:100vh}.card{background:#1a1f35;border-radius:16px;padding:40px;max-width:640px;width:92%;box-shadow:0 10px 40px #0008}h1{margin:0 0 6px;font-size:20px;color:#f5c26b}p{font-size:22px;line-height:1.4;margin:14px 0 28px}.ops{display:flex;flex-direction:column;gap:12px}button{font-size:18px;padding:16px;border:0;border-radius:12px;background:#2b3357;color:#fff;cursor:pointer;text-align:left}button:hover{background:#3a4478}#st{margin-top:18px;color:#7dd487;min-height:24px;font-size:16px}</style></head>'
  echo '<body><div class="card"><h1>Barber Flow — o agente precisa de uma decisão</h1>'
  printf '<p>%s</p><div class="ops">' "$(printf '%s' "$PERGUNTA" | esc)"
  for op in "${OPS[@]}"; do
    printf '<button onclick="decidir(this.textContent)">%s</button>' "$(printf '%s' "$op" | esc)"
  done
  printf '</div><div id="st"></div><hr style="border:0;border-top:1px solid #2b3357;margin:24px 0"><div class="ops"><input id="k" type="password" inputmode="text" autocomplete="off" placeholder="Ou cole aqui a service_role key" style="font-size:16px;padding:14px;border-radius:12px;border:1px solid #2b3357;background:#111527;color:#eee;width:100%%;box-sizing:border-box"><button onclick="enviarChave()">Enviar chave ao agente</button></div><div id="st2" style="margin-top:18px;color:#7dd487;min-height:24px;font-size:16px"></div></div><script>var PAINEL_TOKEN="%s";function decidir(t){fetch("/decidir",{method:"POST",headers:{"Content-Type":"text/plain; charset=utf-8","X-Painel-Token":PAINEL_TOKEN},body:t}).then(function(r){document.getElementById("st").textContent=r.ok?"Decisão registrada: "+t+" — pode fechar esta aba.":"Falha ao registrar decisão (código "+r.status+")."})}function enviarChave(){var v=document.getElementById("k").value.trim();if(!v){return}fetch("/chave",{method:"POST",headers:{"Content-Type":"text/plain; charset=utf-8","X-Painel-Token":PAINEL_TOKEN},body:v}).then(function(r){if(!r.ok){document.getElementById("st2").textContent="Falha ao enviar chave (código "+r.status+").";return null}return r.text()}).then(function(t){if(t===null){return}document.getElementById("st2").textContent=t.replace(/<[^>]*>/g," ").indexOf("recebida")>=0?"Chave enviada ao agente — pode fechar esta aba.":"Chave inválida — confira e envie de novo."})}</script></body></html>\n' "$CSRF_TOKEN"
} | BF_ROOT="$ROOTW" BF_SCRIPTS="$SCRIPTSW" BF_PAINEL_DIR="$PAINEL_DIRW" PAINEL_CHECK_ADB="$ADB_DIRW" PAINEL_CHECK_DIR="$DIRW" PAINEL_HTMLW="$HTMLW" "$PS" -NoProfile -Command '
  $ErrorActionPreference = "Stop"
  foreach ($raw in @($env:BF_ROOT, $env:BF_SCRIPTS, $env:BF_PAINEL_DIR, $env:PAINEL_CHECK_ADB, $env:PAINEL_CHECK_DIR)) {
    if ([string]::IsNullOrEmpty($raw)) {
      throw "Pasta do painel vazia."
    }
    $d = [System.IO.Path]::GetFullPath($raw)
    try {
      $dattrs = [System.IO.File]::GetAttributes($d)
    } catch [System.IO.FileNotFoundException] {
      throw "Pasta do painel ausente."
    } catch [System.IO.DirectoryNotFoundException] {
      throw "Pasta do painel ausente."
    }
    if ($dattrs -band [System.IO.FileAttributes]::ReparsePoint) {
      throw "Pasta do painel nao pode ser reparse point."
    }
    if (-not ($dattrs -band [System.IO.FileAttributes]::Directory)) {
      throw "Caminho do painel nao e uma pasta."
    }
  }
  if ([string]::IsNullOrEmpty($env:PAINEL_HTMLW)) {
    throw "Caminho de painel.html vazio."
  }
  $p = [System.IO.Path]::GetFullPath($env:PAINEL_HTMLW)
  $htmlExists = $true
  try {
    $attrs = [System.IO.File]::GetAttributes($p)
  } catch [System.IO.FileNotFoundException] {
    $htmlExists = $false
  } catch [System.IO.DirectoryNotFoundException] {
    $htmlExists = $false
  }
  if ($htmlExists) {
    if ($attrs -band [System.IO.FileAttributes]::ReparsePoint) {
      throw "painel.html nao pode ser reparse point."
    }
    throw "painel.html ja existe."
  }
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
  $stdin = [System.Console]::OpenStandardInput()
  $mem = New-Object System.IO.MemoryStream
  try {
    $stdin.CopyTo($mem)
    $bytes = $mem.ToArray()
  } finally {
    $mem.Dispose()
    $stdin.Dispose()
  }
  $fs = New-Object System.IO.FileStream(
    $p,
    [System.IO.FileMode]::CreateNew,
    [System.Security.AccessControl.FileSystemRights]::WriteData,
    [System.IO.FileShare]::None,
    4096,
    [System.IO.FileOptions]::None,
    $acl
  )
  $written = $false
  try {
    $fs.Write($bytes, 0, $bytes.Length)
    $fs.Flush($true)
    $written = $true
  } finally {
    $fs.Dispose()
    if (-not $written) {
      try {
        $dirOk = $true
        foreach ($raw in @($env:BF_ROOT, $env:BF_SCRIPTS, $env:BF_PAINEL_DIR, $env:PAINEL_CHECK_ADB, $env:PAINEL_CHECK_DIR)) {
          $d = [System.IO.Path]::GetFullPath($raw)
          $da = [System.IO.File]::GetAttributes($d)
          if (($da -band [System.IO.FileAttributes]::ReparsePoint) -or -not ($da -band [System.IO.FileAttributes]::Directory)) {
            $dirOk = $false
            break
          }
        }
        if ($dirOk) {
          $attrs = [System.IO.File]::GetAttributes($p)
          if (-not ($attrs -band [System.IO.FileAttributes]::ReparsePoint) -and -not ($attrs -band [System.IO.FileAttributes]::Directory)) {
            [System.IO.File]::Delete($p)
          }
        }
      } catch {
      }
    }
  }
'
# Servidor apenas em loopback (127.0.0.1); PID salvo para encerramento garantido no trap.
PS1W="$(cygpath -w "$_ROOT/scripts/painel/servir-painel-tcp.ps1")"
JSONW="$(cygpath -w "$DIR/decisao.json")"
ENVW="$(cygpath -w "$_ROOT/.env")"
# Validacao de diretorios, arquivos opcionais e servir-painel-tcp.ps1 via PowerShell GetAttributes (sem depender de flag de symlink do MSYS2).
PS_CMD='$ErrorActionPreference = '\''Stop'\''; foreach ($raw in @($env:BF_ROOT, $env:BF_SCRIPTS, $env:BF_PAINEL_DIR, $env:PAINEL_CHECK_ADB, $env:PAINEL_CHECK_DIR)) { if ([string]::IsNullOrEmpty($raw)) { throw "Pasta do painel vazia." }; $d = [System.IO.Path]::GetFullPath($raw); $da = [System.IO.File]::GetAttributes($d); if (($da -band [System.IO.FileAttributes]::ReparsePoint) -or -not ($da -band [System.IO.FileAttributes]::Directory)) { throw "Pasta do painel invalida." } }; foreach ($raw in @($env:BF_ENV, $env:BF_JSON)) { if ([string]::IsNullOrEmpty($raw)) { throw "Caminho do painel vazio." }; $f = [System.IO.Path]::GetFullPath($raw); try { $fa = [System.IO.File]::GetAttributes($f); if (($fa -band [System.IO.FileAttributes]::ReparsePoint) -or ($fa -band [System.IO.FileAttributes]::Directory)) { throw "Arquivo do painel invalido." } } catch [System.IO.FileNotFoundException] { } catch [System.IO.DirectoryNotFoundException] { } }; if ([string]::IsNullOrEmpty($env:BF_PS1)) { throw "Script do servidor vazio." }; $s = [System.IO.Path]::GetFullPath($env:BF_PS1); $sa = [System.IO.File]::GetAttributes($s); if (($sa -band [System.IO.FileAttributes]::ReparsePoint) -or ($sa -band [System.IO.FileAttributes]::Directory)) { throw "Script do servidor invalido." }; function Q([string]$s) { [char]34 + $s.Replace([string][char]34, [string][char]92 + [char]34) + [char]34 }; $a = @('\''-NoProfile'\'', '\''-ExecutionPolicy'\'', '\''Bypass'\'', '\''-File'\'', (Q $env:BF_PS1), '\''-HtmlPath'\'', (Q $env:BF_HTML), '\''-JsonPath'\'', (Q $env:BF_JSON), '\''-EnvPath'\'', (Q $env:BF_ENV), '\''-TimeoutMin'\'', $env:BF_TIMEOUT); $p = Start-Process -PassThru -FilePath '\''C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe'\'' -ArgumentList $a; Write-Output $p.Id'
if ! SERVER_PID="$(BF_ROOT="$ROOTW" BF_SCRIPTS="$SCRIPTSW" BF_PAINEL_DIR="$PAINEL_DIRW" PAINEL_CHECK_ADB="$ADB_DIRW" PAINEL_CHECK_DIR="$DIRW" BF_PS1="$PS1W" BF_HTML="$HTMLW" BF_JSON="$JSONW" BF_ENV="$ENVW" BF_TIMEOUT="$TIMEOUT_MIN" BF_CSRF_TOKEN="$CSRF_TOKEN" \
  "$PS" -NoProfile -Command "$PS_CMD" | tr -d '\r' | tail -n 1)"; then
  SERVER_PID=""
  echo "ERRO: falha ao iniciar o servidor do painel ($PS1W)." >&2
  exit 1
fi
if [[ ! "$SERVER_PID" =~ ^[0-9]+$ ]]; then
  SERVER_PID=""
  echo "ERRO: PID inválido ao iniciar o servidor do painel ($PS1W)." >&2
  exit 1
fi
sleep 2
# Servidor vinculado a loopback (127.0.0.1); abre no navegador local apenas se continuar vivo.
URL_PAINEL="http://127.0.0.1:8777/"
WAIT_EXIT=0
# A espera roda em segundo plano com `wait`: assim INT/TERM disparam a limpeza na hora, e nao so no fim do tempo limite.
exec 3< <(BF_ROOT="$ROOTW" BF_SCRIPTS="$SCRIPTSW" BF_PAINEL_DIR="$PAINEL_DIRW" PAINEL_CHECK_ADB="$ADB_DIRW" PAINEL_CHECK_DIR="$DIRW" PAINEL_JSONW="$JSONW" BF_PID="$SERVER_PID" BF_TIMEOUT="$TIMEOUT_MIN" BF_URL="$URL_PAINEL" "$PS" -NoProfile -Command '
  $ErrorActionPreference = "Stop"
  [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)
  if ([string]::IsNullOrEmpty($env:PAINEL_JSONW)) { throw "Caminho de decisao.json vazio." }
  if ([string]::IsNullOrEmpty($env:BF_URL)) { throw "URL do painel vazia." }
  if ($env:BF_PID -notmatch "^\d+$") { throw "PID do servidor invalido." }
  if ($env:BF_TIMEOUT -notmatch "^[1-9][0-9]*$") { throw "Timeout invalido." }
  function Assert-PanelDirs {
    foreach ($raw in @($env:BF_ROOT, $env:BF_SCRIPTS, $env:BF_PAINEL_DIR, $env:PAINEL_CHECK_ADB, $env:PAINEL_CHECK_DIR)) {
      if ([string]::IsNullOrEmpty($raw)) { throw "Pasta do painel vazia." }
      $d = [System.IO.Path]::GetFullPath($raw)
      $da = [System.IO.File]::GetAttributes($d)
      if (($da -band [System.IO.FileAttributes]::ReparsePoint) -or -not ($da -band [System.IO.FileAttributes]::Directory)) {
        throw "Pasta do painel invalida."
      }
    }
  }
  function Get-AttrsOrNull([string]$path) {
    try {
      return [System.IO.File]::GetAttributes($path)
    } catch [System.IO.FileNotFoundException] {
      return $null
    } catch [System.IO.DirectoryNotFoundException] {
      return $null
    }
  }
  function Test-ServerAlive([int]$procId) {
    try {
      $proc = [System.Diagnostics.Process]::GetProcessById($procId)
      return (-not $proc.HasExited)
    } catch [System.ArgumentException] {
      return $false
    } catch [System.InvalidOperationException] {
      return $false
    }
  }
  function Read-DecisaoIfPresent([string]$path) {
    $attrs = Get-AttrsOrNull $path
    if ($null -eq $attrs) {
      return $null
    }
    if (($attrs -band [System.IO.FileAttributes]::ReparsePoint) -or ($attrs -band [System.IO.FileAttributes]::Directory)) {
      throw "decisao.json invalido."
    }
    return [System.IO.File]::ReadAllText($path, [System.Text.UTF8Encoding]::new($false))
  }
  $serverPid = [int]$env:BF_PID
  $maxTicks = ([int]$env:BF_TIMEOUT) * 120
  $jsonPath = [System.IO.Path]::GetFullPath($env:PAINEL_JSONW)
  $browserOpened = $false
  for ($tick = 0; $tick -le $maxTicks; $tick++) {
    Assert-PanelDirs
    $decisao = Read-DecisaoIfPresent $jsonPath
    if ($null -ne $decisao) {
      [Console]::Write($decisao)
      exit 0
    }
    if (-not (Test-ServerAlive $serverPid)) {
      $decisao = Read-DecisaoIfPresent $jsonPath
      if ($null -ne $decisao) {
        [Console]::Write($decisao)
        exit 0
      }
      exit 2
    }
    if (-not $browserOpened) {
      Start-Process -FilePath $env:BF_URL | Out-Null
      $browserOpened = $true
    }
    if ($tick -lt $maxTicks) {
      Start-Sleep -Milliseconds 500
    }
  }
  exit 3
')
wait "$!" || WAIT_EXIT=$?
DECISAO_OUT="$(cat <&3)"
exec 3<&-
if [[ "$WAIT_EXIT" -eq 0 ]]; then
  printf '%s' "$DECISAO_OUT"
elif [[ "$WAIT_EXIT" -eq 2 ]]; then
  SERVER_PID=""
  echo "ERRO: servidor do painel encerrou antes de gravar decisao.json (verifique se a porta 8777 está ocupada)." >&2
  exit 1
elif [[ "$WAIT_EXIT" -eq 3 ]]; then
  echo '{"decisao": "TIMEOUT — sem resposta do Gabriel", "hora": "'$(date +%H:%M:%S)'"}'
else
  exit "$WAIT_EXIT"
fi
