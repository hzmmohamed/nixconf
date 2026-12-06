---
name: report
description: Use when a final message would be long or have several parts - results from several subagents or delegates, an audit or review with many findings, a comparison, an investigation across files or pages - or when the user asks for a summary they can skim, a visual report, or less text.
metadata:
  version: 1.0.0
---

# Report: one card the user can skim and unfold

The user reads a report to decide what to do next, usually between other
threads and often on a phone. They need the outcome and their part of it
in the first screen, and the evidence only when they reach for it.

## When

- Several parts (one per subagent, page, file or option), more than
  about eight findings, or a comparison.
- A short result needs no card: status line and a few lines of text.
- A design decision uses the `ui-mockups` decision card instead.

## One report

Wait for every subagent or delegate before you summarise. While they
return, write one line each at most. Then merge: the same finding from
two agents is one finding; findings are ordered by consequence across
all parts, not by who found them.

## The card (T3 Code)

Copy this skill's `report-card.html` and edit only its `REPORT` object:

| Field | Holds | Limit |
|---|---|---|
| `status` | `done`, `needs-you` or `stopped` | Same as the status line |
| `outcome` | What is true now | Two sentences |
| `needsYou` | What the user must decide or do | Each ≤ 20 words; omit if none |
| `parts[].name` | Subagent's subject, page, topic | 2–3 words |
| `parts[].summary` | The part's verdict | One sentence |
| `parts[].items[]` | `level` (high, medium, low, ok), `text`, `detail` | Text ≤ 15 words; detail is what unfolds: evidence, where, the fix |
| `verified` | How it was checked | One line |

Levels mean: **high** blocks the user or loses work; **medium** slows or
confuses; **low** polish; **ok** checked and fine (keep a few: they show
what was covered). Put a number in the text when you have one.

Show it with `html_preview` (look at it), then `html_render`, passing
the file's content as `html`. The card has a fixed height: do not add
content that grows the page.

## The message under the card

Under six lines, nothing the card already says:

1. The status line.
2. Links: the PR, the files or pages the report is about.
3. Anything the user must know that fits neither card field.

If the report ends in a decision you cannot continue without and the
user is attended, ask it with the question tool after the card, using
the card's wording (each option a whole answer: T3 has no "Other" or
notes, typed text replaces the pick).

## Without T3 Code

The same order as text: status line, outcome, "Needs you", then one
table (part, high, medium, low, verdict), then the high findings as
one line each. Detail goes in a file or the PR, by link.
