"""turn_state: is a Claude Code session done when its turn ends?

Fixtures mimic Claude Code 2.1 transcript lines (made up, no real data).
"""

import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
import turn_state  # noqa: E402

NOW = 1_800_000_000.0
STAMP = "2027-01-15T08:00:00.000Z"  # == NOW


def at(offset):
    from datetime import datetime, timezone

    return datetime.fromtimestamp(NOW + offset, timezone.utc).isoformat().replace("+00:00", "Z")


def user(text, when=STAMP):
    return json.dumps({"type": "user", "timestamp": when, "message": {"role": "user", "content": text}})


def result(text, when=STAMP):
    return json.dumps({"type": "user", "timestamp": when, "message": {"role": "user", "content": [
        {"type": "tool_result", "tool_use_id": "toolu_1", "content": text}]}})


def tool(name, args, when=STAMP):
    return json.dumps({"type": "assistant", "timestamp": when, "message": {"role": "assistant", "content": [
        {"type": "tool_use", "id": "toolu_1", "name": name, "input": args}], "stop_reason": "tool_use"}})


def end(when=STAMP):
    return json.dumps({"type": "assistant", "timestamp": when, "message": {"role": "assistant", "content": [
        {"type": "text", "text": "ok"}], "stop_reason": "end_turn"}})


def queued(text):
    return json.dumps({"type": "queue-operation", "operation": "enqueue", "timestamp": STAMP, "content": text})


def notice(task, status="completed"):
    return f"<task-notification>\n<task-id>{task}</task-id>\n<status>{status}</status>\n<summary>x</summary>\n</task-notification>"


BG_BASH = "Command running in background with ID: b1abc. Output is being written to: /tmp/x"
BG_AGENT = "Async agent launched successfully.\nagentId: a1f00 (internal ID)"
HANDBACK = "This agent's report was delivered to you as a message from \"a2f00\" (its SubagentHandback call).\nagentId: a2f00 (use SendMessage)"
DONE_AGENT = "Report text.\nagentId: a3f00 (use SendMessage with to: 'a3f00' to continue)"
DELEGATE = json.dumps({"taskId": "node:delegated-task:x1", "status": "running", "next": "Completion wakes this thread."})
DELEGATE_WAITED = json.dumps({"taskId": "node:delegated-task:x2", "status": "completed"})
AGENT_PROMPT = "[T3 Code: the agent in T3 thread \"t-1\" sent this message, not the user.]\n\nDo the thing."


def state(*lines):
    return turn_state.turn_state(list(lines), now=NOW)


class TurnState(unittest.TestCase):
    def test_plain_turn_is_idle(self):
        self.assertEqual(state(user("fix it"), tool("Bash", {"command": "ls"}), result("a b"), end()), "idle")

    def test_background_shell_is_waiting_until_its_notice(self):
        lines = [user("build it"), tool("Bash", {"command": "make", "run_in_background": True}), result(BG_BASH), end()]
        self.assertEqual(state(*lines), "waiting")
        self.assertEqual(state(*lines, user(notice("b1abc")), end()), "idle")

    def test_notice_queued_mid_turn_counts(self):
        lines = [user("build it"), result(BG_BASH), queued(notice("b1abc")), end()]
        self.assertEqual(state(*lines), "idle")

    def test_failed_and_killed_notices_end_the_wait(self):
        for status in ("failed", "killed", "stopped"):
            self.assertEqual(state(user("go"), result(BG_BASH), user(notice("b1abc", status)), end()), "idle")

    def test_task_stop_ends_the_wait(self):
        self.assertEqual(state(user("go"), result(BG_BASH), tool("TaskStop", {"task_id": "b1abc"}), end()), "idle")

    def test_user_backgrounded_command(self):
        text = "Command was manually backgrounded by user with ID: b9xyz. Output is being written to: /tmp/y"
        self.assertEqual(state(user("go"), result(text), end()), "waiting")

    def test_background_and_handed_back_agents(self):
        self.assertEqual(state(user("go"), result(BG_AGENT), end()), "waiting")
        self.assertEqual(state(user("go"), result(HANDBACK), end()), "waiting")
        self.assertEqual(state(user("go"), result(BG_AGENT), queued(notice("a1f00")), end()), "idle")

    def test_finished_agent_continued_by_send_message(self):
        lines = [user("go"), result(DONE_AGENT)]
        self.assertEqual(state(*lines, end()), "idle")
        self.assertEqual(state(*lines, tool("SendMessage", {"to": "a3f00", "message": "more"}), end()), "waiting")

    def test_monitor(self):
        text = "Monitor started (task m1mon, expires in 15m unless the source ends first)."
        self.assertEqual(state(user("watch"), result(text), end()), "waiting")
        self.assertEqual(state(user("watch"), result(text), user(notice("m1mon")), end()), "idle")

    def test_t3_delegate(self):
        lines = [user("delegate"), tool("mcp__t3-code__delegate_task", {"task": "x"}), result(DELEGATE), end()]
        self.assertEqual(state(*lines), "waiting")
        done = "Delegated task node:delegated-task:x1 (Title) in child thread thread:x1 [completed]:\nDone."
        self.assertEqual(state(*lines, user(done), end()), "idle")
        self.assertEqual(state(*lines, tool("mcp__t3-code__task_cancel", {"taskId": "node:delegated-task:x1"}), end()), "idle")
        self.assertEqual(state(user("delegate"), result(DELEGATE_WAITED), end()), "idle")

    def test_stale_work_does_not_silence_done_forever(self):
        old = at(-(turn_state.STALE_SECONDS + 60))
        self.assertEqual(state(user("go", old), result(BG_BASH, old), end()), "idle")

    def test_turn_asked_by_another_agent(self):
        self.assertEqual(state(user(AGENT_PROMPT), end()), "delegated")
        # The latest prompt decides: the user typing into the thread is the user's turn.
        self.assertEqual(state(user(AGENT_PROMPT), end(), user("now you"), end()), "idle")
        # A notice waking the child doesn't change who asked.
        self.assertEqual(state(user(AGENT_PROMPT), result(BG_BASH), end(), user(notice("b1abc")), end()), "delegated")
        last = json.dumps({"type": "last-prompt", "lastPrompt": AGENT_PROMPT})
        self.assertEqual(state(user("hi"), last, end()), "delegated")

    def test_waiting_beats_delegated(self):
        self.assertEqual(state(user(AGENT_PROMPT), result(BG_BASH), end()), "waiting")

    def test_reminders_are_not_prompts(self):
        self.assertEqual(state(user(AGENT_PROMPT), user("<system-reminder>x</system-reminder>"), end()), "delegated")

    def test_garbage_reads_as_idle(self):
        self.assertEqual(state("not json", "[1,2]", json.dumps({"type": "user", "message": None}), end()), "idle")

    def test_cli_missing_file_is_idle(self):
        with tempfile.TemporaryFile(mode="w+") as out:
            old, sys.stdout = sys.stdout, out
            try:
                turn_state.main(["agent-turn-state", "/nonexistent/x.jsonl"])
                turn_state.main(["agent-turn-state"])
            finally:
                sys.stdout = old
            out.seek(0)
            self.assertEqual(out.read().split(), ["idle", "idle"])


if __name__ == "__main__":
    unittest.main()
