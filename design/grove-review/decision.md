# Grove weekly Review and Search: decision (round 1, 2027-01-01)

Reference page: `design/grove-review/grove-review.html` (layout, spacing,
copy). The user took every recommendation. Decision 4 was left at the
recommended default when they answered the other four.

## Chosen

| # | Pick | In one line |
|---|---|---|
| 1 | **1A One page** | After the telling, the week is one scroll: mood line, what came up more than once, places and events, then what the telling missed |
| 2 | **2A Day marks** | The same ink bars as Home's week strip: a tap is a solid bar, a model guess a dashed outline labelled "guess", everywhere in the app |
| 3 | **3A Inline chips** | Suggested people, places and events sit as keep/drop chips inside their own section. Ignoring one leaves it as a suggestion, and there is no inbox |
| 4 | **4A Own screen** | Search opens from the top-bar icon the decided Home already has, as a screen of its own; filters are chips under the field |
| 5 | **5B By entry** | Hits are grouped under their day and entry. A tap opens the entry scrolled to the sentence, highlighted and cued in the player. Meaning-only hits are marked "≈ close in meaning" |

## Rejected

- **1B Steps:** reading the week becomes a chore to finish. **1C Days:** splits what came up across days.
- **2B Line:** a continuous line implies data between entries. **2C Entry strip:** busy weeks crowd it.
- **3B Confirm at the end:** an inbox of chores, away from the sentences. **3C Swipe cards:** a game out of the user's own week.
- **4B Field on Home / 4C Filter bar on Home:** they crowd the reading screen decided in design/grove.
- **5A Sentences:** loses which day and entry a hit is from. **5C Snippets:** one card per hit repeats the same entry.

## Open, for the build

- **Server filters:** `/v1/search` must take the filters (date range, person, place, kind, mood) and say when meaning search was unavailable (`semantic: false`), so the "Words only" state can show. PR #150 follow-up.
- **"Not in your telling"** fills only once the telling itself is transcribed and analysed. Until then it shows a waiting line.
- **Names across scripts** ("Teta" and "تيتا") don't group by themselves. Grouping is the user's keep action, for now.

## Tokens marked NEW (see design/_kit/paper.css)

Suggested-name chip, meaning label, search match, sheet, step dots, switch, mood line and strip. Only the chip, the meaning label and the match are used by the picks.
