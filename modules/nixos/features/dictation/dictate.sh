# dictate: push-to-talk dictation into the focused window (Sway). Every
# recording is a draft on disk until its text is delivered.
#
#   dictate press      key down: start a session, or stop if already latched
#   dictate release    key up: held >= tap threshold -> stop; a short tap
#                      latches (toggle mode: press again to stop)
#   dictate toggle     start (latched) / stop (for a single binding or a script)
#   dictate stop       stop and deliver; never starts one (click on the bar)
#   dictate cancel     stop recording or transcribing; nothing more is typed
#                      (the draft is kept)
#   dictate mode [batch|stream|toggle]
#                      the mode of the next sessions: batch types the text at
#                      the end, stream types each segment at its pause
#   dictate tier [work|personal|auto]
#                      privacy tier of the next session only (training lab:
#                      work may be analysed by Claude); auto: from the app
#   dictate status     waybar JSON (idle / recording mm:ss / transcribing)
#   dictate drafts     list drafts: status, duration, first words
#   dictate recover [ID|--latest] [--type|--copy] [--all] [--fresh]
#                      transcribe what a draft has not delivered; print it,
#                      type it or copy it (no ID: every pending draft)
#   dictate last       paste the newest dictation again (its paste missed)
#   dictate discard ID delete a draft
#   dictate input [auto|NODE|next]
#                      list the mics and which one the next session uses, or
#                      choose one (auto: newest headset, else the default)
#   dictate lang [keyboard|en|ar|...|mixed]
#                      the spoken language of the next sessions: from the
#                      keyboard layout, always that one, or several at once
#   dictate act paste|retry|again|last|mic [ID] [--show] [--lang L]
#                      a button of the panel or an action of the launcher;
#                      --show: a panel says how it went
#   dictate play ID    play a draft's recording; again: stop it
#   dictate menu       open the launcher's Dictation page (vicinae/extensions/
#                      dictation): drafts with their full text, the language,
#                      the mic, the mode and the tier of the next ones
#   dictate settings   those settings as JSON (for the page)
#   dictate file WAV [--stream] [--mode M] [--realtime] [--overlay]
#                      run the pipeline on a 16-bit WAV and print the text
#                      (--stream: each segment as it commits, with times)
#   dictate backends   show which engine a dictation would use right now
#
# The session itself (recording, VAD segmenting, transcription, typing,
# drafts, journal, overlay) is `dictate-stream record`; this script owns the
# key semantics, the settings and the bar. Every config value can be overridden from the
# environment for testing, e.g. DICTATE_SERVERS= (empty) forces the local
# engine, DICTATE_LANG=ar forces Arabic.

servers=()
read -r -a servers <<<"${DICTATE_SERVERS-$cfg_servers}"
lang_override=${DICTATE_LANG:-}
local_socket=${DICTATE_LOCAL_SOCKET:-$cfg_local_socket}
state_dir="${XDG_RUNTIME_DIR:?}/dictate"

mkdir -p "$state_dir"
exec 9>"$state_dir/lock"

lock() { flock 9; }
unlock() { flock -u 9; }
now_ms() { date +%s%3N; }
get() { cat "$state_dir/$1" 2>/dev/null || true; }
put() { printf '%s' "$2" >"$state_dir/$1"; }

refresh_bar() {
  systemctl --user kill --kill-whom=main -s "SIGRTMIN+$cfg_waybar_signal" waybar.service >/dev/null 2>&1 || true
}

notify() { # urgency timeout-ms body; the launcher's page says it itself
  [[ -z ${DICTATE_QUIET:-} ]] || return 0
  notify-send -a Dictation -i audio-input-microphone -u "$1" -t "$2" "Dictation" "$3" 2>/dev/null || true
}

session_alive() {
  local pid
  pid=$(get pid)
  [[ -n $pid ]] && kill -0 "$pid" 2>/dev/null
}

# idle | recording | transcribing; a crashed session counts as idle.
current_state() {
  local s
  s=$(get state)
  case "$s" in
  recording | transcribing) session_alive || s=idle ;;
  *) s=idle ;;
  esac
  echo "$s"
}

# What Whisper knows.
languages=" en zh de es ru ko fr ja pt tr pl ca nl ar sv it id hi fi vi he uk el ms cs ro da hu ta no th ur hr bg lt la mi ml cy sk te fa lv bn sr az sl kn et mk br eu is hy ne mn bs kk sq sw gl mr pa si km sn yo so af oc ka be tg sd gu am yi lo uz fo ht ps tk nn mt sa lb my bo tl mg as tt haw ln ha ba jw su yue "

# keyboard | mixed | a language code (sticky, `dictate lang`)
lang_choice() {
  local l
  l=$(cat "$cfg_lang_file" 2>/dev/null || true)
  if [[ $l == mixed || ( $l =~ ^[a-z]+$ && $languages == *" $l "* ) ]]; then echo "$l"; else echo keyboard; fi
}

lang_name() {
  case "$1" in
  keyboard) echo "follows the keyboard" ;;
  mixed) echo "mixed (detected as you speak)" ;;
  en) echo "always English" ;;
  ar) echo "always Arabic" ;;
  *) echo "always $(lang_label "$1")" ;;
  esac
}

set_lang() {
  mkdir -p "$(dirname "$cfg_lang_file")"
  printf '%s\n' "$1" >"$cfg_lang_file"
  notify low 3000 "Dictation language: $(lang_name "$1")"
}

current_lang() {
  if [[ -n $lang_override ]]; then
    echo "$lang_override"
    return
  fi
  local layout
  layout=$(lang_choice)
  case "$layout" in
  keyboard) ;;
  mixed) # Whisper detects it, segment by segment
    echo auto
    return
    ;;
  *)
    echo "$layout"
    return
    ;;
  esac
  layout=$(swaymsg -t get_inputs -r 2>/dev/null | jq -r '
    [.[] | select(.type == "keyboard")] as $k
    | (([$k[] | select((.xkb_layout_names | length) > 1)] + $k)[0].xkb_active_layout_name) // ""
  ' 2>/dev/null) || layout=""
  layout_lang "$layout"
}

lang_label() {
  case "$1" in
  auto) echo Mixed ;;
  en) echo English ;;
  ar) echo Arabic ;;
  *) tr '[:lower:]' '[:upper:]' <<<"$1" ;;
  esac
}

current_mode() {
  local m
  m=$(cat "$cfg_mode_file" 2>/dev/null || true)
  case "$m" in
  batch | stream) echo "$m" ;;
  *) echo "$cfg_mode" ;;
  esac
}

mode_label() {
  case "$1" in
  stream) echo "live typing at each pause" ;;
  *) echo "pasted at the end" ;;
  esac
}

set_mode() {
  local m=$1
  if [[ $m == toggle ]]; then
    m="batch"
    [[ $(current_mode) == batch ]] && m="stream"
  fi
  mkdir -p "$(dirname "$cfg_mode_file")"
  printf '%s\n' "$m" >"$cfg_mode_file"
  notify low 3000 "Next dictation: $(mode_label "$m") ($m mode)"
}

# One-shot: the next session takes it (start() deletes it), then the tier
# comes from the focused app again. A flag older than 5 minutes is dropped,
# so one set and forgotten never marks a later session as work.
set_tier() {
  case "$1" in
  work | personal)
    put tier "$1"
    notify low 3000 "Next dictation: $1"
    ;;
  auto)
    rm -f "$state_dir/tier"
    notify low 3000 "Next dictation: tier from the app"
    ;;
  esac
}

# The tier the next session takes: work, personal or auto (from the app).
next_tier() {
  local t=""
  [[ -z $(find "$state_dir/tier" -mmin -5 2>/dev/null) ]] || t=$(get tier)
  echo "${t:-auto}"
}

start() { # [latched]: no key is held, so no release will come
  local lang t0 tier_args=()
  lang=$(current_lang)
  t0=$(now_ms)
  mode=$(current_mode)
  [[ $(next_tier) == auto ]] || tier_args=(--tier "$(next_tier)")
  rm -f "$state_dir"/{pid,latched,tier}
  put t0 "$t0"
  put lang "$lang"
  put mode "$mode"
  [[ ${1:-} != latched ]] || put latched 1
  put state recording
  # dictate-stream starts the recorder before anything else; it stops on
  # SIGUSR1 (flushing the last segment) and cancels on SIGUSR2. Until it can
  # listen, a signal would kill it: ignored, it reads the state instead
  # (missed_request).
  (
    trap '' USR1 USR2
    exec 9>&-
    exec setsid "$cfg_stream" record --lang "$lang" --t0 "$t0" --mode "$mode" "${tier_args[@]}" \
      </dev/null >"$state_dir/session.log" 2>&1
  ) &
  put pid $!
  unlock
  refresh_bar
}

# Called with the lock held and state == recording (cancel: or transcribing).
stop() {
  put state transcribing
  kill -USR1 "$(get pid)" 2>/dev/null || put state idle
  unlock
  refresh_bar
}

still_transcribing() {
  notify normal 5000 "Still transcribing the last dictation. $cfg_cancel_key cancels it (the recording is kept)."
}

cancel() {
  kill -USR2 "$(get pid)" 2>/dev/null || true
  put state idle
  unlock
  refresh_bar
}

status() {
  local t0 sec class engine
  case "$(current_state)" in
  recording)
    t0=$(get t0)
    sec=$((($(now_ms) - ${t0:-0}) / 1000))
    engine=$(get backend)
    class='"recording"'
    ((sec >= cfg_long_sec)) && class='"recording","long"'
    printf '{"text":"󰍬\\n<span size='"'"'%spx'"'"'>%02d:%02d</span>","class":[%s],"tooltip":%s}\n' \
      "$cfg_caption_px" $((sec / 60)) $((sec % 60)) "$class" \
      "$(printf 'Dictating in %s, %s\nMic: %s%s\nClick to stop (or %s), right-click to cancel (or %s)' \
        "$(lang_label "$(get lang)")" "$(mode_label "$(get mode)")" "$(get input)" \
        "${engine:+$'\n'Transcribed on: $engine}" "$cfg_key" "$cfg_cancel_key" | jq -Rs .)"
    ;;
  transcribing)
    printf '{"text":"󰔟","class":"transcribing","tooltip":%s}\n' \
      "$(jq -Rn --arg k "$cfg_cancel_key" '"Transcribing the draft. Right-click, or \($k), to cancel (the recording is kept)."')"
    ;;
  *) printf '{"text":""}\n' ;;
  esac
}

# What the launcher's Dictation page shows as settings, in one read.
settings() {
  jq -n --arg lang "$(lang_choice)" --arg now "$(current_lang)" --arg mode "$(current_mode)" \
    --arg tier "$(next_tier)" --argjson mic "$("$cfg_stream" input --json)" '$ARGS.named'
}

cmd=${1:-toggle}
case "$cmd" in
press | toggle)
  lock
  case "$(current_state)" in
  recording) stop ;;
  transcribing)
    unlock
    still_transcribing
    ;;
  *) if [[ $cmd == toggle ]]; then start latched; else start; fi ;;
  esac
  ;;
stop)
  lock
  case "$(current_state)" in
  recording) stop ;;
  transcribing)
    unlock
    still_transcribing
    ;;
  esac
  ;;
release)
  lock
  [[ $(current_state) == recording && $(get latched) != 1 ]] || exit 0
  t0=$(get t0)
  if (($(now_ms) - ${t0:-0} < cfg_tap_ms)); then
    put latched 1
    unlock
    [[ $cfg_overlay == 1 ]] || notify low 3000 "Listening ($(lang_label "$(get lang)"))… press again to stop"
  else
    stop
  fi
  ;;
cancel)
  lock
  [[ $(current_state) != idle ]] || exit 0
  cancel
  ;;
status) status ;;
file)
  [[ -r ${2:-} ]] || {
    echo "usage: dictate file WAV [--stream] [--realtime] [--overlay]" >&2
    exit 2
  }
  DICTATE_LANG=$(current_lang) exec "$cfg_stream" "$@"
  ;;
last) exec "$cfg_stream" act last --show --delay 0.5 ;; # the launcher gives the focus back
act | play | recover | drafts | discard) exec "$cfg_stream" "$@" ;;
input)
  if [[ ${2:-} == next ]]; then
    # Sway forgets the release of a held key once another is pressed: go on
    # latched (the panel then says how to stop).
    lock
    [[ $(current_state) != recording ]] || put latched 1
    unlock
    exec "$cfg_stream" input --next
  elif [[ -n ${2:-} ]]; then
    label=$("$cfg_stream" input --set "$2")
    echo "next session: $label"
  else
    exec "$cfg_stream" input
  fi
  ;;
lang)
  case "${2:-}" in
  "") echo "$(lang_name "$(lang_choice)"); now: $(current_lang)" ;;
  keyboard | auto) set_lang keyboard ;;
  *)
    if [[ $2 == mixed || ( $2 =~ ^[a-z]+$ && $languages == *" $2 "* ) ]]; then
      set_lang "$2"
    else
      echo "usage: dictate lang [keyboard|mixed|en|ar|... (a Whisper language code)]" >&2
      exit 2
    fi
    ;;
  esac
  ;;
mode)
  case "${2:-}" in
  "") echo "$(current_mode) ($(mode_label "$(current_mode)"))" ;;
  batch | stream | toggle) set_mode "$2" ;;
  *)
    echo "usage: dictate mode [batch|stream|toggle]" >&2
    exit 2
    ;;
  esac
  ;;
tier)
  case "${2:-}" in
  "")
    t=$(next_tier)
    [[ $t != auto ]] || t="auto (from the app)"
    echo "$t"
    ;;
  work | personal | auto) set_tier "$2" ;;
  *)
    echo "usage: dictate tier [work|personal|auto]" >&2
    exit 2
    ;;
  esac
  ;;
menu) exec vicinae deeplink "$cfg_page" ;;
settings) settings ;;
backends)
  lang=$(current_lang)
  for url in "${servers[@]}"; do
    if curl -fsS -o /dev/null --connect-timeout 0.6 -m 20 "$url/" 2>/dev/null; then
      echo "up    $url"
    else
      echo "down  $url"
    fi
  done
  if curl -fsS -o /dev/null -m 60 --unix-socket "$local_socket" http://local/ready 2>/dev/null; then
    echo "up    local engine ($local_socket)"
  else
    echo "down  local engine ($local_socket)"
  fi
  echo "language now: $lang"
  echo "mode now: $(current_mode)"
  "$cfg_stream" drafts
  ;;
*)
  echo "usage: dictate press|release|toggle|stop|cancel|mode|tier|input|lang|status|drafts|recover|last|act|play|discard|menu|settings|file WAV|backends" >&2
  exit 2
  ;;
esac
