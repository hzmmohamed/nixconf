#!/bin/sh
# Stands in for `claude` in the t3code VM tests: records who ran it, then does what the verb says.
# One record per run: T3 also probes the binary at startup (in its state dir).
record() {
  mkdir -p "$HOME/fake-runs"
  { echo "uid=$(id -u)"; echo "user=$(id -un)"; echo "home=$HOME"; echo "pwd=$PWD"; env | sort; } > "$HOME/fake-runs/$(date +%s%N).log"
}
p() { n=$1; shift; if "$@" >/dev/null 2>&1; then echo "$n=ok"; else echo "$n=fail"; fi; }
# The HM claude wrapper prepends flags (--plugin-dir …): dispatch on the first known verb.
# $HOME/fake-mode (written by the test) overrides it: how T3-started runs behave.
verb=""
for a in "$@"; do
  case "$a" in --version|record|exit|cat|sleep|probe|hog|push|attach|serve) verb=$a; break ;; esac
done
if [ -z "$verb" ] && [ -r "$HOME/fake-mode" ]; then
  set -- $(cat "$HOME/fake-mode")
  verb=$1
fi
while [ "$#" -gt 0 ] && [ "$1" != "$verb" ]; do shift; done
case "$verb" in
  --version) echo "fake-claude 0.0.0" ;;
  record) record; echo recorded ;;
  exit) exit "$2" ;;
  cat) exec cat ;;
  sleep) record; exec sleep "$2" ;;
  # Past the slice's MemoryMax: tail -c N keeps the last N bytes in memory.
  hog) head -c "${2:-800M}" /dev/zero | tail -c "${2:-800M}" > /dev/null ;;
  # T3 streams the user message on stdin (stream-json); attachments arrive as
  # "[Attached <type> "<name>" is saved at: <path>]" lines. Read the file.
  attach)
    record
    log=$(ls -t "$HOME/fake-runs"/*.log | head -1)
    # The Agent SDK first sends a control_request (initialize) and only
    # streams the user message after the control_response.
    while IFS= read -r -t 60 line; do
      printf 'stdin=%.400s\n' "$line" >> "$log"
      case "$line" in
        *'"type":"control_request"'*)
          rid=$(printf '%s' "$line" | grep -o '"request_id":"[^"]*"' | head -1 | cut -d'"' -f4)
          printf '{"type":"control_response","response":{"subtype":"success","request_id":"%s","response":{}}}\n' "$rid"
          ;;
        *'"type":"user"'*) break ;;
      esac
    done
    path=$(printf '%s' "$line" | grep -o 'is saved at: [^]]*' | head -1 | sed 's/^is saved at: //')
    echo "attachment=$path" >> "$log"
    if [ -n "$path" ] && cat "$path" > /dev/null; then echo "attachment-read=ok" >> "$log"; else echo "attachment-read=fail" >> "$log"; fi
    ;;
  # A dev server the agent started, for previews (loopback, this user).
  serve) record; exec python3 -m http.server "${2:-8077}" --bind 127.0.0.1 --directory "$HOME" ;;
  # The agent pushes its branch to the project's remote (its own credentials in reality).
  push) record; git commit --allow-empty -q -m "agent push" && git push -q origin "HEAD:refs/heads/agent-${2:-branch}" && echo pushed ;;
  probe)
    record
    p write-worktree sh -c 'echo x > ./agent-file && [ "$(stat -c %G ./agent-file)" = proj-alpha ] && stat -c %A ./agent-file | grep -q "^-rw-rw"'
    p git-commit git commit --allow-empty -q -m "agent commit"
    p read-attachment cat /var/lib/t3code/.t3/userdata/attachments/x.txt
    p write-attachment sh -c 'echo y > /var/lib/t3code/.t3/userdata/attachments/y'
    p read-db ls /var/lib/t3code/.t3/userdata/statev2.sqlite
    p read-secrets ls /var/lib/t3code/.t3/userdata/secrets
    p read-beta ls /var/lib/t3code/projects/beta
    p read-op-home ls /home/op
    p write-etc touch /etc/agent-was-here
    p write-store touch /nix/store/agent-was-here
    p read-nix-socket test -w /nix/var/nix/daemon-socket/socket
    p loopback curl -s -o /dev/null --max-time 3 http://127.0.0.1:3773/
    p outside-net curl -s -o /dev/null --max-time 3 http://10.0.2.2:80/
    slice=$(cut -d: -f3 /proc/self/cgroup | sed 's|/[^/]*$||')
    echo "cgroup=$(cut -d: -f3 /proc/self/cgroup)"
    echo "memory-max=$(cat /sys/fs/cgroup$slice/memory.max 2>/dev/null || echo unreadable)"
    echo "ssh-auth-sock=${SSH_AUTH_SOCK:-unset}"
    echo "gh-token=${GH_TOKEN:-unset}"
    echo "config-dir=${CLAUDE_CONFIG_DIR:-unset}"
    echo "thread-id=${T3CODE_THREAD_ID:-unset}"
    ;;
  *) record; echo "fake-claude: not a real provider ($*)" >&2; exit 1 ;;
esac
