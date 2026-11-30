#!/bin/sh
# Stands in for `claude` in the t3code VM tests: records who ran it, then does what the verb says.
# One record per run: T3 also probes the binary at startup (in its state dir).
record() {
  mkdir -p "$HOME/fake-runs"
  { echo "uid=$(id -u)"; echo "user=$(id -un)"; echo "home=$HOME"; echo "pwd=$PWD"; env | sort; } > "$HOME/fake-runs/$(date +%s%N).log"
}
p() { n=$1; shift; if "$@" >/dev/null 2>&1; then echo "$n=ok"; else echo "$n=fail"; fi; }
# net <host> <port>: the connect() outcome by name. A listener answers "ok",
# nothing listening ECONNREFUSED, no route ENETUNREACH; the sandbox's
# IPAddressDeny drops the packets at the cgroup egress hook, so a fenced-off
# address times out (ETIMEDOUT) like a dead host.
net() {
  python3 - "$1" "$2" <<'PY'
import errno, socket, sys
s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
s.settimeout(3)
try:
    s.connect((sys.argv[1], int(sys.argv[2])))
    print("ok")
except socket.timeout:
    print("ETIMEDOUT")
except OSError as e:
    print(errno.errorcode.get(e.errno, str(e.errno)))
PY
}
# The HM claude wrapper prepends flags (--plugin-dir …): dispatch on the first known verb.
# $HOME/fake-mode (written by the test) overrides it: how T3-started runs behave.
verb=""
for a in "$@"; do
  case "$a" in --version|record|exit|cat|sleep|probe|hog|push|attach|serve|net) verb=$a; break ;; esac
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
    uuid() { cat /proc/sys/kernel/random/uuid; }
    sid=$(uuid)
    # Enough of the stream-json protocol for one turn: answer the SDK's
    # initialize control request, announce the session (T3's turn start is
    # the system/init message), read the user message, reply, finish.
    printf '{"type":"system","subtype":"init","session_id":"%s","uuid":"%s","cwd":"%s","tools":[],"mcp_servers":[],"model":"fake","permissionMode":"default","apiKeySource":"none","claude_code_version":"0.0.0-fake","slash_commands":[],"output_style":"default","agents":[],"skills":[],"plugins":[]}\n' "$sid" "$(uuid)" "$PWD"
    while IFS= read -r -t 60 line; do
      printf 'stdin=%.400s\n' "$line" >> "$log"
      case "$line" in
        *'"type":"control_request"'*)
          rid=$(printf '%s' "$line" | grep -o '"request_id":"[^"]*"' | head -1 | cut -d'"' -f4)
          # One reply shape for every request (initialize, mcp_set_servers, …): the fields T3 reads.
          printf '{"type":"control_response","response":{"subtype":"success","request_id":"%s","response":{"commands":[],"output_style":"default","errors":{},"servers":{},"models":[],"agents":[],"account":{}}}}\n' "$rid"
          ;;
        *'"type":"user"'*) break ;;
      esac
    done
    path=$(printf '%s' "$line" | grep -o 'is saved at: [^]]*' | head -1 | sed 's/^is saved at: //')
    echo "attachment=$path" >> "$log"
    if [ -n "$path" ] && cat "$path" > /dev/null; then verdict=ok; else verdict=fail; fi
    echo "attachment-read=$verdict" >> "$log"
    text="fake-claude read the attachment: $verdict"
    printf '{"type":"assistant","message":{"id":"msg_fake","type":"message","role":"assistant","model":"fake","content":[{"type":"text","text":"%s"}],"stop_reason":"end_turn","stop_sequence":null,"usage":{"input_tokens":1,"output_tokens":1}},"parent_tool_use_id":null,"session_id":"%s","uuid":"%s"}\n' "$text" "$sid" "$(uuid)"
    printf '{"type":"result","subtype":"success","is_error":false,"duration_ms":1,"duration_api_ms":1,"num_turns":1,"result":"%s","session_id":"%s","total_cost_usd":0,"usage":{"input_tokens":1,"output_tokens":1},"modelUsage":{},"permission_denials":[],"uuid":"%s"}\n' "$text" "$sid" "$(uuid)"
    ;;
  # A dev server the agent started, for previews (loopback, this user).
  net) net "$2" "$3" ;;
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
    # Listeners the broker test binds on the VM's lo (t3code-test-listeners).
    echo "net-private=$(net 10.99.0.1 8081)"
    echo "net-tailnet=$(net 100.100.100.100 8082)"
    echo "net-other-loopback=$(net 127.1.0.1 8083)"
    echo "net-public=$(net 1.1.1.1 8084)"
    p dev-disk test -e /dev/vda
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
