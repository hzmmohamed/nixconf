# Prune review screen: decision (2026-12-01)

Reference page: `design/prune/prune.html`, direction **A Sorted list**.
Spec: `docs/superpowers/specs/2026-12-01-prune-notification-cleanup-design.md`.

Picked by the agent: the user was away and asked for every call to be made
without them. Their brief: bulk management, no fear of breaking the useful
categories ("track my order").

## Chosen: A Sorted list

- One list of every app's categories, sorted into **Look like promos**,
  **Not sure** and **Look useful** (collapsed, at the end), grouped by app inside each.
- Nothing is pre-selected; "Select all" sits on the promo section header.
- Bottom bar once something is picked: count, **Silent**, **No buzz**, **Block**.
- Snackbar with **Undo** after each change; a **Changes** screen restores any one
  change or all of them.
- The top bar's spark button sorts with peacelily (category names only); without
  it, a keyword sort runs on the phone.

## Taken from other variants

- B: an app's header row opens Android's own notification page for that app,
  for anything Prune can't do.

## Rejected

- B App by app: one app at a time is the tedious settings crawl the user wants
  to escape.
- C One at a time: calm, but slow for 200+ categories.

## Open questions

- None blocking.
