#!/bin/bash
# XFM Terminal bot supervisor: keeps long-running bots alive in the background,
# restarts them after crashes and keeps rotating logs. Installed by the app.
set -u

# Persistent bot data lives beside the user's bot projects on shared storage.
# XFM_BOT_HOME remains an override for tests/advanced users.
BOT_ROOT="${XFM_BOT_ROOT:-/storage/emulated/0/bot}"
BOT_HOME="${XFM_BOT_HOME:-$BOT_ROOT/database}"
LEGACY_MIGRATION_MARKER="$BOT_HOME/.migration_from_shark_done"
MAX_LOG_BYTES=$((5 * 1024 * 1024))
KEEP_LOG_BYTES=$((512 * 1024))
MAX_FAST_CRASHES=8
FAST_CRASH_SECONDS=30
HAS_WAIT_P=0
if [ "${BASH_VERSINFO[0]}" -gt 5 ] || { [ "${BASH_VERSINFO[0]}" -eq 5 ] && [ "${BASH_VERSINFO[1]}" -ge 1 ]; }; then
  HAS_WAIT_P=1
fi
SELF="$(readlink -f "$0" 2>/dev/null || printf '%s' "$0")"

if [ -t 1 ]; then
  C_OK=$'\e[32m'; C_BAD=$'\e[31m'; C_DIM=$'\e[90m'; C_RST=$'\e[0m'
else
  C_OK=''; C_BAD=''; C_DIM=''; C_RST=''
fi

usage() {
  cat <<'EOF'
Uso:
  bot start <nome> [comando...]  inicia no diretório atual (padrão: npm start)
  bot stop <nome>                para e desliga o reinício automático
  bot restart <nome>             reinicia o processo
  bot list                       mostra os bots e o estado
  bot logs <nome> [-n N] [-f]    últimas linhas do log (-f acompanha, CTRL+C sai)
  bot rm <nome>                  para e remove o bot
  bot resume                     inicia de novo os bots ativos
EOF
}

die() { printf '%sbot: %s%s\n' "$C_BAD" "$*" "$C_RST" >&2; exit 1; }
now() { date +%s; }
bot_dir() { printf '%s/%s' "$BOT_HOME" "$1"; }

valid_name() {
  [[ "$1" =~ ^[A-Za-z0-9][A-Za-z0-9._-]{0,39}$ ]]
}

require_bot() {
  valid_name "${1-}" || die "nome inválido: use letras, números, ponto, hífen ou _"
  [ -d "$(bot_dir "$1")" ] || die "bot '$1' não existe (veja: bot list)"
}

supervisor_pid() {
  local file pid
  file="$(bot_dir "$1")/pid"
  [ -f "$file" ] || return 1
  pid="$(cat "$file" 2>/dev/null)"
  [[ "$pid" =~ ^[0-9]+$ ]] || return 1
  kill -0 "$pid" 2>/dev/null || return 1
  if [ -r "/proc/$pid/cmdline" ]; then
    tr '\0' ' ' < "/proc/$pid/cmdline" 2>/dev/null | grep -q -- "__supervise $1" || return 1
  fi
  printf '%s' "$pid"
}

is_running() { supervisor_pid "$1" >/dev/null; }

kill_tree() {
  local pid="$1" signal="$2" child
  if command -v pgrep >/dev/null 2>&1; then
    for child in $(pgrep -P "$pid" 2>/dev/null); do kill_tree "$child" "$signal"; done
  fi
  kill "-$signal" "$pid" 2>/dev/null
}

terminate() {
  local name="$1" pid i
  pid="$(supervisor_pid "$name")" || return 0
  # The supervisor is a session leader, so its process group holds the whole bot tree.
  kill -TERM -- "-$pid" 2>/dev/null || kill_tree "$pid" TERM
  for i in 1 2 3 4 5 6 7 8 9 10; do
    is_running "$name" || break
    sleep 0.5
  done
  if is_running "$name"; then
    kill -KILL -- "-$pid" 2>/dev/null || kill_tree "$pid" KILL
  fi
  rm -f "$(bot_dir "$name")/pid"
}

rotate_log() {
  local log="$1" size
  [ -f "$log" ] || return 0
  size="$(stat -c %s "$log" 2>/dev/null || echo 0)"
  if [ "$size" -gt "$MAX_LOG_BYTES" ]; then
    tail -c "$KEEP_LOG_BYTES" "$log" > "$log.1" 2>/dev/null
    : > "$log"
    printf '[bot] log rotacionado; o trecho anterior está em %s.1\n' "$log" >> "$log"
  fi
}

ensure_runtime() {
  local first="${1%% *}"
  case "$first" in
    npm|npx|node|nodejs)
      if ! command -v node >/dev/null 2>&1 || ! command -v npm >/dev/null 2>&1; then
        echo '[bot] Node.js/npm não encontrados. Instalando pelo Debian...'
        apt-get update && apt-get install -y nodejs npm ca-certificates || die "falha ao instalar Node.js"
        hash -r
      fi ;;
  esac
}

launch() {
  local name="$1"
  if command -v setsid >/dev/null 2>&1; then
    ( setsid "$SELF" __supervise "$name" </dev/null >/dev/null 2>&1 & )
  else
    ( nohup "$SELF" __supervise "$name" </dev/null >/dev/null 2>&1 & )
  fi
  local i
  for i in 1 2 3 4 5 6 7 8 9 10; do
    is_running "$name" && return 0
    sleep 0.2
  done
  return 1
}

supervise() {
  local name="$1" dir workdir cmd log child=0 code started ran delay=2 fast=0 ticker finished status
  dir="$(bot_dir "$name")"
  workdir="$(cat "$dir/dir")"
  cmd="$(cat "$dir/cmd")"
  log="$dir/log"
  echo $$ > "$dir/pid"
  trap '[ "$child" -gt 0 ] && kill_tree "$child" TERM; rm -f "$dir/pid"; exit 0' TERM INT HUP

  while [ -f "$dir/enabled" ]; do
    rotate_log "$log"
    printf '\n[bot] %s iniciando: %s\n' "$(date '+%F %T')" "$cmd" >> "$log"
    now > "$dir/started"
    started="$(now)"
    ( cd "$workdir" 2>/dev/null || { echo "[bot] diretório não encontrado: $workdir"; exit 66; }
      exec bash -c "$cmd" ) </dev/null >> "$log" 2>&1 &
    child=$!
    code=""
    while [ -z "$code" ]; do
      if [ "$HAS_WAIT_P" -eq 1 ]; then
        # Wake up when the bot exits, or every 20 s to rotate a growing log.
        sleep 20 & ticker=$!
        finished=""
        wait -n -p finished "$child" "$ticker" 2>/dev/null
        status=$?
        if [ "$finished" = "$child" ]; then code=$status; fi
        kill "$ticker" 2>/dev/null; wait "$ticker" 2>/dev/null
      else
        sleep 2 & wait $! 2>/dev/null
        if ! kill -0 "$child" 2>/dev/null; then wait "$child" 2>/dev/null; code=$?; fi
      fi
      rotate_log "$log"
    done
    child=0
    [ -f "$dir/enabled" ] || break

    ran=$(( $(now) - started ))
    if [ "$ran" -lt "$FAST_CRASH_SECONDS" ]; then
      fast=$((fast + 1))
      delay=$((delay * 2)); [ "$delay" -gt 60 ] && delay=60
    else
      fast=0; delay=2
    fi
    echo "$code" > "$dir/last_exit"
    if [ "$fast" -ge "$MAX_FAST_CRASHES" ]; then
      printf '[bot] %s caiu %s vezes seguidas em menos de %ss; reinício automático pausado. Corrija o erro e use: bot start %s\n' \
        "$(date '+%F %T')" "$fast" "$FAST_CRASH_SECONDS" "$name" >> "$log"
      rm -f "$dir/enabled"
      echo failed > "$dir/state"
      break
    fi
    printf '[bot] %s saiu com código %s; reiniciando em %ss\n' "$(date '+%F %T')" "$code" "$delay" >> "$log"
    sleep "$delay" & wait $! 2>/dev/null
  done
  rm -f "$dir/pid"
}

uptime_text() {
  local file="$(bot_dir "$1")/started" s d h m
  [ -f "$file" ] || { printf -- '-'; return; }
  s=$(( $(now) - $(cat "$file" 2>/dev/null || now) ))
  d=$((s / 86400)); h=$((s % 86400 / 3600)); m=$((s % 3600 / 60))
  if [ "$d" -gt 0 ]; then printf '%sd%sh' "$d" "$h"
  elif [ "$h" -gt 0 ]; then printf '%sh%sm' "$h" "$m"
  else printf '%sm%ss' "$m" $((s % 60)); fi
}

cmd_start() {
  local name="${1-}"
  [ $# -gt 0 ] && shift
  valid_name "$name" || { usage; die "informe um nome válido para o bot"; }
  local dir cmd
  dir="$(bot_dir "$name")"
  if is_running "$name"; then
    echo "bot '$name' já está rodando (bot logs $name -f para acompanhar)"
    return 0
  fi
  if [ $# -eq 1 ]; then
    cmd="$1"
  elif [ $# -gt 1 ]; then
    cmd="$(printf '%q ' "$@")"; cmd="${cmd% }"
  elif [ -f "$dir/cmd" ] && [ ! -f "$PWD/package.json" ]; then
    cmd="$(cat "$dir/cmd")"
  else
    [ -f "$PWD/package.json" ] || die "não há package.json aqui. Informe o comando, por exemplo: bot start $name node index.js"
    cmd="npm start"
  fi
  mkdir -p "$dir"
  if [ $# -gt 0 ] || [ ! -f "$dir/dir" ] || [ -f "$PWD/package.json" ]; then
    printf '%s' "$PWD" > "$dir/dir"
  fi
  printf '%s' "$cmd" > "$dir/cmd"
  ensure_runtime "$cmd"
  rm -f "$dir/state"
  touch "$dir/enabled"
  if launch "$name"; then
    printf '%s●%s %s iniciado em segundo plano (pid %s)\n' "$C_OK" "$C_RST" "$name" "$(supervisor_pid "$name")"
    printf '  %s · %s\n' "$(cat "$dir/dir")" "$cmd"
    echo "  Acompanhe com: bot logs $name -f"
  else
    die "não foi possível iniciar '$name'"
  fi
}

cmd_stop() {
  require_bot "${1-}"
  rm -f "$(bot_dir "$1")/enabled"
  if is_running "$1"; then terminate "$1"; echo "bot '$1' parado"; else echo "bot '$1' já estava parado"; fi
}

cmd_restart() {
  require_bot "${1-}"
  local dir; dir="$(bot_dir "$1")"
  terminate "$1"
  touch "$dir/enabled"; rm -f "$dir/state"
  launch "$1" && echo "bot '$1' reiniciado" || die "não foi possível reiniciar '$1'"
}

cmd_rm() {
  require_bot "${1-}"
  rm -f "$(bot_dir "$1")/enabled"
  terminate "$1"
  rm -rf -- "$(bot_dir "$1")"
  echo "bot '$1' removido"
}

cmd_list() {
  local found=0 path name dir state color pid
  for path in "$BOT_HOME"/*/; do
    [ -d "$path" ] || continue
    found=1
    name="$(basename "$path")"; dir="$(bot_dir "$name")"
    if pid="$(supervisor_pid "$name")"; then
      state="rodando há $(uptime_text "$name") · pid $pid"; color="$C_OK"
    elif [ "$(cat "$dir/state" 2>/dev/null)" = failed ]; then
      state="falhou (veja bot logs $name)"; color="$C_BAD"
    elif [ -f "$dir/enabled" ]; then
      state="ativo, aguardando bot resume"; color="$C_BAD"
    else
      state="parado"; color="$C_DIM"
    fi
    printf '%s●%s %s  %s\n' "$color" "$C_RST" "$name" "$state"
    printf '  %s%s · %s%s\n' "$C_DIM" "$(cat "$dir/dir" 2>/dev/null)" "$(cat "$dir/cmd" 2>/dev/null)" "$C_RST"
  done
  [ "$found" -eq 1 ] || echo "Nenhum bot. Dentro da pasta do projeto, use: bot start <nome>"
}

cmd_logs() {
  local name="${1-}" lines=80 follow=0
  require_bot "$name"; shift
  while [ $# -gt 0 ]; do
    case "$1" in
      -f|--follow) follow=1 ;;
      -n) shift; [[ "${1-}" =~ ^[0-9]+$ ]] || die "-n precisa de um número"; lines="$1" ;;
      *) die "opção desconhecida: $1" ;;
    esac
    shift
  done
  local log; log="$(bot_dir "$name")/log"
  [ -f "$log" ] || { echo "(log vazio)"; [ "$follow" -eq 1 ] || return 0; touch "$log"; }
  if [ "$follow" -eq 1 ]; then exec tail -n "$lines" -F "$log"; else tail -n "$lines" "$log"; fi
}

cmd_resume() {
  local quiet=0 path name resumed=0
  [ "${1-}" = "--quiet" ] && quiet=1
  for path in "$BOT_HOME"/*/; do
    [ -d "$path" ] || continue
    name="$(basename "$path")"
    [ -f "$path/enabled" ] || continue
    is_running "$name" && continue
    if launch "$name"; then
      resumed=$((resumed + 1)); echo "[bot] $name retomado"
    else
      echo "[bot] falha ao retomar $name"
    fi
  done
  [ "$quiet" -eq 1 ] || [ "$resumed" -gt 0 ] || echo "Nenhum bot ativo para retomar."
}

cmd_halt() {
  local path name
  for path in "$BOT_HOME"/*/; do
    [ -d "$path" ] || continue
    name="$(basename "$path")"
    is_running "$name" && terminate "$name"
  done
  return 0
}

migrate_legacy_data() {
  [ -f "$LEGACY_MIGRATION_MARKER" ] && return 0
  mkdir -p "$BOT_HOME" 2>/dev/null || return 0

  # Copy, rather than remove, old state: an interrupted first run must never
  # destroy bot sessions, credentials, commands or logs.
  local legacy source
  for legacy in \
    "${XFM_LEGACY_SHARK_HOME:-/storage/emulated/0/.shark}" \
    "$BOT_ROOT/.shark" \
    "/root/.shark" \
    "/root/.xfm/bots"; do
    [ -d "$legacy" ] || continue
    [ "$(readlink -f "$legacy" 2>/dev/null || printf '%s' "$legacy")" = \
      "$(readlink -f "$BOT_HOME" 2>/dev/null || printf '%s' "$BOT_HOME")" ] && continue
    cp -a "$legacy"/. "$BOT_HOME"/ 2>/dev/null || \
      printf '[bot] aviso: não foi possível migrar %s\n' "$legacy" >&2
  done
  touch "$LEGACY_MIGRATION_MARKER" 2>/dev/null || true
}

mkdir -p "$BOT_ROOT" "$BOT_HOME" 2>/dev/null || \
  die "não foi possível criar $BOT_HOME; conceda acesso ao armazenamento"
migrate_legacy_data
action="${1-list}"
[ $# -gt 0 ] && shift
case "$action" in
  start) cmd_start "$@" ;;
  stop) cmd_stop "$@" ;;
  restart) cmd_restart "$@" ;;
  rm|remove) cmd_rm "$@" ;;
  list|ls|status) cmd_list ;;
  logs|log) cmd_logs "$@" ;;
  resume) cmd_resume "$@" ;;
  halt) cmd_halt ;;
  __supervise) supervise "$1" ;;
  help|-h|--help) usage ;;
  *) usage; exit 2 ;;
esac
