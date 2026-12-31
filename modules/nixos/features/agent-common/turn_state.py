"""Has a Claude Code session really stopped when its turn ends?

A Stop hook fires at the end of every turn. That is also when the agent
ends a turn to wait for background work that wakes it again later (a
background shell or subagent, a Monitor, a T3 delegate), and when the
turn was asked by another agent (a T3 delegate child), which is told on
its own when it is done. Neither is "done" for the user.

`agent-turn-state <transcript.jsonl>` reads the session's transcript
(the hook's `transcript_path`) and prints one word:

  idle       nothing pending, and the user asked for the turn
  waiting    background work started in this session is still running
  delegated  another agent asked for the turn (T3's agent-to-agent message)

Stateless: everything comes from the transcript. Any doubt (no file, a
line that doesn't parse, a format it doesn't know) reads as `idle`, so a
change in Claude Code's formats costs a spurious push, never a lost one.
"""

import json
import re
import sys
from datetime import datetime, timezone

# Background work older than this is presumed lost (its session died
# before the notice came), so it doesn't silence "done" forever.
STALE_SECONDS = 6 * 3600

TERMINAL = {"completed", "failed", "killed", "stopped", "cancelled", "canceled", "expired", "error", "timed_out", "interrupted"}

# Tool results that start background work (the id the notice will carry).
LAUNCHED = [
    # Bash run_in_background, or one the user moved to the background.
    re.compile(r"Command (?:running in background|was manually backgrounded by user) with ID: (\w+)"),
    # A background subagent, or a foreground one that handed back early
    # and keeps running.
    re.compile(r"(?:Async agent launched successfully|its SubagentHandback call\)).*?agentId: (\w+)", re.S),
    re.compile(r"Monitor started \(task (\w+)"),
]
AGENT_ID = re.compile(r"agentId: (\w+)")
NOTICE = re.compile(r"<task-notification>.*?<task-id>(\w+)</task-id>.*?(?:<status>(\w+)</status>|</task-notification>)", re.S)
DELEGATED_DONE = re.compile(r"Delegated task (\S+) .*? in child thread \S+ \[(\w+)\]", re.S)
AGENT_ASKED = "[T3 Code: the agent in T3 thread"


def _texts(content):
    """(kind, text) for each piece of a message: tool results and text."""
    if isinstance(content, str):
        yield "text", content
        return
    for block in content if isinstance(content, list) else []:
        if not isinstance(block, dict):
            continue
        if block.get("type") == "text":
            yield "text", block.get("text") or ""
        elif block.get("type") == "tool_result":
            inner = block.get("content")
            if isinstance(inner, str):
                yield "result", inner
            elif isinstance(inner, list):
                yield "result", "\n".join(b.get("text") or "" for b in inner if isinstance(b, dict))


def _epoch(stamp):
    try:
        return datetime.fromisoformat(stamp.replace("Z", "+00:00")).timestamp()
    except (AttributeError, ValueError):
        return None


def _t3_task(text):
    """A T3 tool result that left a delegate running: its taskId."""
    try:
        data = json.loads(text)
    except ValueError:
        return None
    if isinstance(data, dict) and data.get("taskId") and data.get("status") not in TERMINAL | {None}:
        return data["taskId"]
    return None


def turn_state(lines, now=None):
    pending = {}  # id -> launch time (epoch s or None)
    agents = set()
    asked_by_agent = False
    for line in lines:
        try:
            entry = json.loads(line)
        except ValueError:
            continue
        if not isinstance(entry, dict):
            continue
        message = entry.get("message") or {}
        content = message.get("content") if isinstance(message, dict) else None
        when = _epoch(entry.get("timestamp"))
        if entry.get("type") == "assistant":
            for block in content if isinstance(content, list) else []:
                if not isinstance(block, dict) or block.get("type") != "tool_use":
                    continue
                name, args = block.get("name") or "", block.get("input") or {}
                if name == "TaskStop":
                    pending.pop(args.get("task_id") or args.get("shell_id"), None)
                elif name.endswith("task_cancel"):
                    pending.pop(args.get("taskId"), None)
                elif name == "SendMessage" and args.get("to") in agents:
                    pending[args["to"]] = when  # a finished subagent continued
            continue
        kind_of = entry.get("type")
        attachment = entry.get("attachment") if isinstance(entry.get("attachment"), dict) else {}
        if kind_of == "last-prompt":
            # Claude Code's own record of the latest prompt.
            asked_by_agent = str(entry.get("lastPrompt") or "").lstrip().startswith(AGENT_ASKED)
            continue
        if kind_of == "queue-operation" and isinstance(entry.get("content"), str):
            # Notices and prompts that arrived mid-turn are queued here,
            # often never written as a user message.
            pieces = [("text", entry["content"])]
        elif attachment.get("type") == "queued_command" and isinstance(attachment.get("prompt"), str):
            pieces = [("text", attachment["prompt"])]
        elif kind_of == "user":
            pieces = list(_texts(content))
        else:
            continue
        for kind, text in pieces:
            if kind == "result":
                for pattern in LAUNCHED:
                    found = pattern.search(text)
                    if found:
                        pending[found.group(1)] = when
                # Any subagent can be continued later (SendMessage).
                agents.update(AGENT_ID.findall(text))
                task = _t3_task(text)
                if task:
                    pending[task] = when
                continue
            notices = NOTICE.findall(text) + DELEGATED_DONE.findall(text)
            for task, status in notices:
                if status in TERMINAL:
                    pending.pop(task, None)
            if notices or text.startswith("<") or kind_of != "user":
                continue  # a notice, a reminder or a queued copy, not a prompt
            # The latest prompt decides who asked for the turn.
            asked_by_agent = text.lstrip().startswith(AGENT_ASKED)
    now = datetime.now(timezone.utc).timestamp() if now is None else now
    live = [t for t in pending.values() if t is None or now - t < STALE_SECONDS]
    if live:
        return "waiting"
    return "delegated" if asked_by_agent else "idle"


def main(argv):
    if len(argv) < 2:
        print("idle")
        return 0
    try:
        with open(argv[1], encoding="utf-8", errors="replace") as handle:
            print(turn_state(handle))
    except OSError:
        print("idle")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
