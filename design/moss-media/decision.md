# Moss now playing: decision (2026-12-06)

Reference page: `design/moss-media/moss-media.html` (round 1, built by `build.py`).
Picked by the user: `15C 16A 17A`. Numbers follow on from `design/moss/` (1–14).

## Decisions

15. **15C Strip.** One row directly above the type box: a 2 px ink progress rule on a
    hairline track, then title (one line) over artist · source app (one line), then
    pause/play and next as 48 px glyph buttons. Tap the text: open the player. Swipe
    up on the strip opens search, as on favourites and the type box. Hidden while
    searching.
    - *Rejected:* 15A Hint line (small target far from the thumb; tap means "devices"
      on every other hint), 15B Card (widget-sized, eats ~120 px of the gesture area).
16. **16A No art.** Text only, consistent with Moss's no-icons home.
    - *Rejected:* 16B Art (a cover is the loudest thing on home, breaks the rule).
17. **17A Hide 15 min after pause.** Playing session first, else the most recently
    paused one within 15 minutes; nothing otherwise.
    - *Rejected:* 17B on pause (can't resume from home), 17C swipe away (manual
      tidying, stale sessions pile up).

## Already decided (chat)

- Any app with a MediaSession (Spotify, SoundCloud, YouTube Music, podcast apps).
  No Spotify SDK, no accounts.
- Off until turned on: Settings → Now playing opens Android's notification-access
  page. Moss ignores notification contents; the listener exists only because
  `getActiveSessions` requires one owned by the caller (Prune's can't be shared).
- MediaController callbacks registered only while home is resumed.

## Tokens to add to the app

None new in colour. Components marked NEW in `design/_kit/paper.css`: `.np-row`,
`.np-title`, `.np-sub`, `.np-btn`, `.np-track` (`.np-art`, `.np-card` were for the
rejected 16B/15B).

## Open

- HyperOS may unbind the listener under battery saver; Settings should show when
  access is lost.
