# kb web experience: decision (2026-12-07)

Reference page: `design/kb-web/kb-web.html` (round 2, built by `build.py`). Picked by the
owner: `1A 2A 3A 4A 5A`. An earlier version of this file recorded 4 as 4B, reading the
owner's note "facets and tables a secondary view" that way; the owner then gave the pick as
4A and added that the table view is still interesting. The table is therefore its own
decision, 6: a second drawing of the same list, drawn in round 2.

Scope, from the conversation: one UX shared by phone and desktop, built on
Effect UI; a web experience first, to get a feel for the app and for what the
graph core makes possible.

## Decisions

1. **1A Desk.** Places, a list and the open page side by side, opening on the
   tray; the tray stays in view while a save is open. The phone stacks the same
   three levels.
   - *Rejected:* 1B Pages (one page at a time loses the tray while you work on a
     save), 1C Map (a canvas as the home makes every daily task a spatial one;
     most expensive).
2. **2A Why first.** A save opens as a page whose one question is why; kb
   offers where it fits (questions, projects).
   - *Rejected:* 2B Quick line (the why shrinks to an afterthought), 2C Why
     later (the reason is asked when it has faded).
3. **3A Statements.** Every fact on a thing's page is one kind of row, with its
   valid period and lock (private/sealed) beside it; a new type needs no new
   layout.
   - *Rejected:* 3B Document (facts hidden in a side box), 3C Neighbours (links
     shown, properties and periods lost).
4. **4A Facets.** The Desk's list, narrowed by type, kind and what is near a
   thing (one or two links away), with counts. Looking through many things is
   that list, not a separate place.
   - *Rejected:* 4B Table as a screen of its own (it comes back in 6 as a
     drawing of this list), 4C Map (neighbourhood drawing, costly, little use
     daily), 4D Trail (columns that follow links; revisit if browsing by links
     proves common).
5. **5A On the row.** Two versions of a value are settled on its own row; "as
   of a day" and "what agents see" are lenses over the whole app.
   - *Rejected:* 5B Side log (every write in a column: noise), 5C Tray cards
     (conflicts compete with the daily sort).
6. **Open: the table as a second drawing of the narrowed list** (round 2,
   asked 2026-12-07). A List | Table switch in Everything: the same narrowed
   list drawn wide, one line per thing, a column per label (a property or a
   relation, as on the page), cells with the row's marks, any column sorts,
   a new fact is a new column. Enter narrows it back to the list with the
   page. Recommended: yes, in the first build (about 2 days); the other answer
   is "not yet". Weighed and not drawn: a table on each type's own page (it
   repeats the list beside it and needs its own narrowing).

## Tokens to add to the app

`design/_kit/kb.css` mirrors the generated kb tokens (`design/tokens/kb/`);
NEW, since kb has no UI yet: the type scale (`--size-*`) and IBM Plex Sans
Arabic in `--font-ui`. Every component in the kit is a first draft.

## Open

- Decision 6, above.
- Effect UI now ships inside `effect` (≥ 4.2.0, `effect/ui`, experimental);
  kb pins effect 4.1.5, so the prototype moves that pin.
- K2d: an Effect UI phone app on the React Native host (`@effect/ui-native`,
  Hermes) replaces the planned Kotlin shell with the core in QuickJS. A
  decision for the owner before K2d is planned; D1 (one core) holds either way.
- The prototype: the real kb core in the browser over an in-memory replica with
  seed data (no real data, no keys), Effect UI's DOM host.
