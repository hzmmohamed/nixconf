# Moss ambient: decision (2026-12-06)

Reference page: `design/moss-ambient/moss-ambient.html` (round 1, built by `build.py`).
Idea catalogue (57 ideas, five tiers, ranking, "not doing"): `docs/plans/2026-12-06-moss-ambient-ideas.md`.
Picked by the user: `18A`, 19 as a setting (default 19A) plus tomorrow's notable weather,
`20B`, `21A`, `22Y`. Numbers follow on from `design/moss-media/` (15–17).

## Decisions

18. **18A Human line.** One muted 14 px line above the favourites, one thing at a time,
    gone when done (acted on, time passed, day ended). Tap acts; swipe away = "not today"
    (memories rest a week). Priority: severe dust/heat, then the evening diary nudge, the
    morning memory, other weather news. Coloured (warning) only on a severe dust or heat day.
    Now playing stays above the type box.
    - *Rejected:* 18B placeholder voice (vanishes when you tap to type), 18C day sheet only
      (the diary nudge would never reach you). The day sheet is still built, behind `day`.
19. **Weather on home is a setting** (user's answer): *Only when notable* (default, 19A) ·
    *Always in the clock* (19B: muted "19° clear" after the date) · *Only when asked* (19C:
    nothing on home). Plus, in every mode except "only when asked": **tomorrow's weather
    when notable**, e.g. "rain tomorrow morning", "dust tomorrow from noon" — shown from
    18:00, in the human line.
20. **20B The phone fetches directly** (user's pick, against the recommendation 20A).
    Open-Meteo forecast + air quality (dust, PM10), no key; coordinates from the city typed
    in Moss settings, rounded to 0.1° (no GPS); fetched on home show when the cache is older
    than an hour, never in the background. "Normal" is computed on the phone from its own
    cache of past days (bootstrap: Open-Meteo `past_days`). Credit "Open-Meteo, CC BY 4.0"
    in the day sheet and Settings. Off until a city is set.
    - *Rejected:* 20A via butternut (no weather off the tailnet; user prefers the simpler
      path), 20C self-hosted (gigabytes a day for one city).
21. **21A Paper follows the sun.** Paper tone: a touch cooler after sunrise, warmer in the
    hour before sunset, a step darker at night; computed on the phone from the city's sun
    times; inside the paper system's contrast check. Setting, on by default once a city is set.
    - *Rejected for now:* 21B moss grows (round two), 21C flat paper.
22. **22Y First-round set:**
    - Human line with: notable weather and dust (today, and tomorrow from 18:00);
      "nothing written today" in the evening, from Grove's own state (a
      signature-protected provider in Grove), never from its notification; "on this day ·
      2023 · 14 photos" in the morning from Immich's memories (read-only key, count only).
    - Clock line suffix (one fact, ≤ an hour): next calendar event within 60 min
      (CalendarContract, opt-in permission), next alarm after 22:00
      (AlarmManager.getNextAlarmClock), sunset in the hour before.
    - Typed `w` (now, today, tomorrow) and `sun`; the day sheet behind `day` (text only, one
      screen, no scrolling).
    - Calendar in the day sheet (added on PR #87): today's remaining events, all-day ones as
      one "all day" line, five lines at most; declined and cancelled ones left out; the work
      profile's calendars too when its admin shares them; calendars switched off one by one in
      Settings; `cal` opens the same sheet. Only what syncs into the phone's calendar provider
      (Google Calendar; Outlook with "Sync calendars" on): no accounts, no network.
    - Device sheet in garden words: "peacelily asleep", "fern dormant",
      "maple evergreen · 41 days"; faults stay literal ("maple down").
    - "T3 1 waiting 40m" (age after 10 min; phone-status reports the oldest wait) and a cap of
      three edge hints ("+2 more" opens the sheet; errors always show first). Amends spec §5.3.

## Already settled

- KDE Connect state stays on the laptop.
- Diary and photos never reach a commercial model; nothing in this round uses a model.
- The city is never committed to the public repo.

## Tokens to add to the app

No new colours. Components marked NEW in `design/_kit/paper.css`: `.human`, `.day-line`,
`.sun-morning` / `.sun-low` / `.sun-night` (mixes of surface with info, warning,
inverse-surface), `.moss-patch` (for the rejected 21B).

## Open

- Notable thresholds (any rain, ±6° on the trailing week, wind > 40 km/h, dust/PM10 level)
  need tuning against real days.
- Immich memories endpoint and key handling: verify against the deployed Immich version.
