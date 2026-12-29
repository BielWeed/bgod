#!/usr/bin/env bash
# R13 — painel de decisão: pergunta + opções -> página HTML local para o Gabriel escolher.
# Uso: bash scripts/painel/abrir-painel.sh "Pergunta?" "Opção 1" "Opção 2" ... [--timeout N(min)]
# Saída: JSON {"decisao": "...", "hora": "..."} (ou TIMEOUT). A decisão fica em .adb/painel/decisao.json.
set -Eeuo pipefail
_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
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
DIR="$_ROOT/.adb/painel"; mkdir -p "$DIR"; rm -f "$DIR/decisao.json"
if command -v openssl >/dev/null 2>&1; then
  CSRF_TOKEN="$(openssl rand -hex 32 | tr -d '\r\n')"
else
  CSRF_TOKEN="$(od -An -tx1 -N32 /dev/urandom | tr -d ' \r\n')"
fi
[[ "$CSRF_TOKEN" =~ ^[0-9a-fA-F]{64}$ ]] || { echo "ERRO: falha ao gerar token de segurança do painel." >&2; exit 1; }
SERVER_PID=""
cleanup() {
  local pid="${SERVER_PID:-}"
  SERVER_PID=""
  if [[ -n "$pid" && "$pid" =~ ^[0-9]+$ ]]; then
    BF_PID="$pid" "$PS" -NoProfile -Command 'if ($env:BF_PID -match "^\d+$") { Stop-Process -Id ([int]$env:BF_PID) -Force -ErrorAction SilentlyContinue }' >/dev/null 2>&1 || true
  fi
  rm -f "$DIR/painel.html"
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
} > "$DIR/painel.html"
# Servidor apenas em loopback (127.0.0.1); PID salvo para encerramento garantido no trap.
PS1W="$(cygpath -w "$_ROOT/scripts/painel/servir-painel-tcp.ps1")"
HTMLW="$(cygpath -w "$DIR/painel.html")"
JSONW="$(cygpath -w "$DIR/decisao.json")"
ENVW="$(cygpath -w "$_ROOT/.env")"
if [[ ! -f "$_ROOT/scripts/painel/servir-painel-tcp.ps1" ]]; then
  echo "ERRO: servidor do painel não encontrado em $_ROOT/scripts/painel/servir-painel-tcp.ps1." >&2
  exit 1
fi
PS_CMD='$ErrorActionPreference = '\''Stop'\''; function Q([string]$s) { [char]34 + $s.Replace([string][char]34, [string][char]92 + [char]34) + [char]34 }; $a = @('\''-NoProfile'\'', '\''-ExecutionPolicy'\'', '\''Bypass'\'', '\''-File'\'', (Q $env:BF_PS1), '\''-HtmlPath'\'', (Q $env:BF_HTML), '\''-JsonPath'\'', (Q $env:BF_JSON), '\''-EnvPath'\'', (Q $env:BF_ENV), '\''-TimeoutMin'\'', $env:BF_TIMEOUT); $p = Start-Process -PassThru -FilePath '\''C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe'\'' -ArgumentList $a; Write-Output $p.Id'
if ! SERVER_PID="$(BF_PS1="$PS1W" BF_HTML="$HTMLW" BF_JSON="$JSONW" BF_ENV="$ENVW" BF_TIMEOUT="$TIMEOUT_MIN" BF_CSRF_TOKEN="$CSRF_TOKEN" \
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
# Servidor vinculado a loopback (127.0.0.1); abre no navegador local do PC.
URL_PAINEL="http://127.0.0.1:8777/"
BF_URL="$URL_PAINEL" "$PS" -NoProfile -Command '$ErrorActionPreference = '\''Stop'\''; Start-Process -FilePath $env:BF_URL' >/dev/null
for _ in $(seq 1 $((TIMEOUT_MIN*120))); do
  [[ -f "$DIR/decisao.json" ]] && break
  sleep 0.5
done
if [[ -f "$DIR/decisao.json" ]]; then
  cat "$DIR/decisao.json"
else
  echo '{"decisao": "TIMEOUT — sem resposta do Gabriel", "hora": "'$(date +%H:%M:%S)'"}'
fi
