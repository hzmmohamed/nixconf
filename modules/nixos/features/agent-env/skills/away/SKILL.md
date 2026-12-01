---
name: away
description: Use when the user says they are leaving, unavailable, hands-off or "don't ask me, decide yourself", or starts a message with /away. Also use when a thread was dispatched to run unattended (overnight, while the user is out) and a step would otherwise wait for their answer, approval or pick.
metadata:
  version: 1.0.0
---

# Away: finish it without the user

The user has left and gave you the task with their decision rights. They
will read one message when they return. A thread that stops halfway to
ask, or to list "next steps", has wasted the night. Thoroughness over
speed: they want the tokens used.

## The rules

1. **Decide what you would have asked.** For every choice you would put
   to the user, take the option you would recommend and write it in the
   decision log (below). Guessing wrong on a reversible choice is cheap;
   waiting is not.
2. **Gates that wait for the user become records.** When a skill or
   project rule says to wait for a pick, an approval or an answer
   (mockups before UI code, brainstorming questions, plan approval,
   "ask before…"), do the step's work, since it is the record of the
   decision, then pick as in rule 1 and continue. The user's away
   instruction outranks those gates.
3. **Never call the question tool** (`AskUserQuestion` and the like): it
   holds the thread until someone answers.
4. **Finish the whole task.** Build, test, verify in the running thing
   where that is possible, commit, push and open the PR as the project's
   git rules say. Work that follows from the task and that you can do is
   part of the task. Use subagents for independent parts.
5. **A blocker closes one path.** Diagnose it, go around it, or do the
   other parts first. Stop only when nothing that was asked can move.
6. **Park what cannot be undone.** Do not merge into the default branch,
   deploy, delete data or other people's branches, force-push shared
   branches, spend money, send messages or publish, or enter
   credentials. Prepare each up to the last step (the PR, the command,
   the draft) and list it under "Parked for you".
7. **Before the final message**, read the request again, line by line,
   against what exists. Anything missing and doable: do it now.

## The decision log

Keep it as you go (the PR description is a good home on long tasks).
One line per decision that the user might have made differently:

`<what was decided> — <the pick> over <the alternative>, because <≤ 12 words>. Undo: <how>.`

Not every choice: only those that change what the user gets, costs
more than an hour to reverse, or where you were unsure.

## The final message

In this order, nothing else:

1. The status line (`Done.` / `Needs you: …` / `Stopped: …`).
2. **What exists now**: 2–4 lines, with the PR link and how it was
   verified.
3. **Decided for you**: the log, most likely to be overturned first, at
   most seven lines; the rest by link. Design picks go in the
   `ui-mockups` decision card instead, pre-selected.
4. **Parked for you**: each with the one command or click that finishes
   it.
5. **Not done**, if anything that was asked is missing: what, and what
   blocked it.
6. **Noticed, not asked**, at most three lines: problems you saw outside
   the task and left alone.

`Done.` with parked items is fine: parked items are the user's part.
`Needs you:` is for a task that could not be finished without them.
