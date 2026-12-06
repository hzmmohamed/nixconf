# Dictation lab: card and teach step, decisions

Round 1, decided 2026-12-06 by the owner. Review page: `design/dictation-lab/dictation-lab.html`.

Problem: after a fix, "Learn the word" and "Make a rule" read as the same thing.
The card doesn't say that routelab has been in the public vocabulary since
2026-11-22. The same mistake also keeps coming back card after card, even after
it has been taught.

## 1. Telling a hint from a rule: **1B Verdict**

- The card shows an evidence box: whether the word is already a Whisper hint
  (public or private, and since when), and how many drafts made this mistake
  before and after the hint (shown as dots on a line).
- It offers one fix that follows from the evidence as the primary button, so
  Accept and the teach step become one tap:
  - already a hint, misheard after it → "Always replace X → Y" (rule);
  - not a hint yet → "Add 'Y' as a hint" (vocabulary; then public/private as today);
  - Parakeet drafts: no hint possible → the rule.
- Secondary buttons: "Fix only these N" (= just this once), It's right, Skip. "Other fixes…" opens Edit and the full hint / rule / once choice.
- Drafts with no record of which prompt they used fall back to 1A wording:
  each option says what it changes.
- "Learn the word" is renamed "Hint Whisper" / "Add as a hint" everywhere.
- Rejected: **1A Spelled out**, which still asks a second question after every fix and leaves the reasoning to the user. **1C Suggest later**, which moves the rule away from the audio that justified it.

## 2. Repeats: **2A One card**

- Suspects with the same (text, suggestion) pair become one card, headed
  "rootlab → routelab", listing each draft (snippet, date, device, before or
  after the hint, ▶ play) with a tick box. At most 5 rows, then "and N more".
- One answer writes a corrections row for each ticked suspect. Unticked ones
  stay open.
- Rejected: **2B Follow along**, where the other drafts change unseen and the Undo toast is easy to miss.

## 3. Auto-close covered drafts: **yes**

- After a rule, every open suspect with the same from → to is closed with a
  correction row (source "rule"). After a hint, only drafts transcribed
  without that hint are closed. Drafts transcribed with the hint that still
  got the word wrong stay open, because they are the evidence for a rule.
- The round summary lists "Closed for you: N older drafts" by rule or hint,
  with "Review them".

## Open questions

- Which hints a draft saw: drafts store only `prompt_sha`, not the prompt
  text. Either store the prompt text (or its word list) in the draft meta from
  now on, or keep a sha → prompt map in the lab. The empty prompt's sha
  identifies the old desktop drafts that had no hints at all.
  **Resolved (implementation):** both. Desktop drafts store the prompt text
  in their meta from now on; the lab maps sha → words for the prompts the
  fleet sends (`serve --prompts`, from the module), `<data>/prompts.json`
  for older ones, and the empty prompt. Pollen is unchanged: its sha matches
  the fleet prompt. "Since" is the first draft whose prompt held the word.

## Tokens

No new colour tokens. The new components use existing palette roles only:
`.facts` (evidence box), the before/after dots, `.snip` (grouped row), and
`.auto` (closed-for-you list).
