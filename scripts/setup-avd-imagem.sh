#!/usr/bin/env bash
# Setup one-shot: cmdline-tools (sdkmanager/avdmanager) + system-image do AVD existente.
# SDK alvo: $ANDROID_HOME (C:/Users/Gabriel/Documents/android_RN14/android). Idempotente.
set -Eeuo pipefail

SDK="${ANDROID_HOME:-C:/Users/Gabriel/Documents/android_RN14/android}"
export JAVA_HOME="${JAVA_HOME:-C:/Program Files/Java/jdk-23}"
if [[ ! -d "$JAVA_HOME" || ( ! -f "$JAVA_HOME/bin/java.exe" && ! -x "$JAVA_HOME/bin/java" ) ]]; then
  echo "ERRO: JAVA_HOME inválido ('$JAVA_HOME') — java não encontrado em bin/." >&2
  exit 1
fi
SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager.bat"
PS="C:/Windows/System32/WindowsPowerShell/v1.0/powershell.exe"
TMPD_U=""

cleanup() {
  if [[ -n "${TMPD_U:-}" && -d "$TMPD_U" ]]; then
    rm -rf "$TMPD_U/ct.zip" "$TMPD_U/ct"
  fi
  if [[ -n "${SDK:-}" ]]; then
    rm -rf "$SDK/cmdline-tools/.tmp-latest"
  fi
}
trap cleanup EXIT
trap 'cleanup; trap - INT; exit 130' INT
trap 'cleanup; trap - TERM; exit 143' TERM

if [[ ! -f "$SDKMANAGER" ]]; then
  # curl evita Invoke-WebRequest (~55x mais lento por barra de progresso); temporários são limpos no trap.
  TMPD_U="${TEMP:-${TMP:-/tmp}}"; [[ -d "$TMPD_U" ]] || TMPD_U="/tmp"
  TMPD_W="$(cygpath -w "$TMPD_U" 2>/dev/null || echo "$TMPD_U")"
  echo "[setup] baixando cmdline-tools (~156 MB) via curl..."
  curl -L --retry 3 -sS -o "$TMPD_U/ct.zip" "https://dl.google.com/android/repository/commandlinetools-win-15859902_latest.zip"
  CT_ZIP="${TMPD_W%\\}\\ct.zip" CT_DIR="${TMPD_W%\\}\\ct" \
    "$PS" -NoProfile -Command 'Expand-Archive -LiteralPath $env:CT_ZIP -DestinationPath $env:CT_DIR -Force'
  mkdir -p "$SDK/cmdline-tools"
  rm -rf "$SDK/cmdline-tools/.tmp-latest"
  mv "$TMPD_U/ct/cmdline-tools" "$SDK/cmdline-tools/.tmp-latest"
  mv "$SDK/cmdline-tools/.tmp-latest" "$SDK/cmdline-tools/latest"
  echo "[setup] cmdline-tools instalado em $SDK/cmdline-tools/latest"
else
  echo "[setup] cmdline-tools já existe — pulando download."
fi

echo "[setup] aceitando licenças..."
set +e
yes | "$SDKMANAGER" --licenses
pipe_status=("${PIPESTATUS[@]}")
set -e
yes_rc="${pipe_status[0]:-0}"
sdk_rc="${pipe_status[1]:-0}"
if (( sdk_rc != 0 )); then
  echo "ERRO: sdkmanager --licenses falhou (código $sdk_rc)." >&2
  exit "$sdk_rc"
fi
if (( yes_rc != 0 && yes_rc != 141 )); then
  echo "ERRO: comando yes falhou (código $yes_rc)." >&2
  exit "$yes_rc"
fi

echo "[setup] instalando system-image do AVD existente (android-34 google_apis x86_64, ~1,3 GB)..."
"$SDKMANAGER" "system-images;android-34;google_apis;x86_64"

echo "[setup] OK. Verificação:"
ls "$SDK/system-images/android-34/google_apis/x86_64" 2>/dev/null | head -5
"$SDK/cmdline-tools/latest/bin/avdmanager.bat" list avd 2>/dev/null || true
