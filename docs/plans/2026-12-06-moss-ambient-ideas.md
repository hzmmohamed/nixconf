# Moss: ambient ideas (2026-12-06)

A catalogue of quiet things Moss could show or do, ranked. Nothing here is
decided; it feeds a mockup round. Read against the spec
(`docs/superpowers/specs/2026-12-06-moss-launcher-design.md`), the picks
(`design/moss/decision.md`, `design/moss-media/decision.md`) and the audit's
"Don't change" list. Example texts are illustrative; no real data was read.

## 1. Framing

What earns a place on home:

1. **It changes what you do next.** "rain by 15:00" does; "19° clear" does not.
2. **It decays by itself.** Every line has an end: acted on, time passed, or the day ended. Nothing is dismissed by hand.
3. **Silence is the good state.** An empty home means "nothing needs you"; never fill it to look alive.
4. **One human line at a time.** Operational hints stay terse on the edge; anything warm (diary, memory, weather, greeting) shares one line, by priority.
5. **Time of day decides tone.** Mornings orient, work hours stay operational, evenings turn personal, nights go dark.
6. **Text, in the user's own words and hosts' names.** No icons, no numbers that invite scorekeeping.
7. **Computed here or on the user's hosts.** A third party sees, at most, a coarse city from butternut's IP.

**Attention budget for home (proposed):** at most **3 edge hints** (more fold
to `+2 more`, opening the sheet), **1 human line**, the now-playing strip, and
**0 coloured words when nothing needs you**. At most **one new thing per
visit**. Everything else lives one pull away (device sheet, day sheet) or one
word away (typed).

## 2. Slots

| Slot | What suits it | What doesn't |
|---|---|---|
| Clock line (top start) | The next time-bound thing: event, alarm, sunset, prayer. One muted suffix under the date | Status, counts |
| Edge hints (top end) | Operational, terse, hue-fixed; things that cost or need you | Anything warm or wordy |
| Quiet middle | Nothing at rest. A brief answer to a drawn stroke, fading in under a second | Persistent content of any kind |
| Human line (above favourites, new) | One muted 14 sp line: diary, memory, weather, a greeting. Tap acts; gone when done | Two lines; anything coloured |
| Strip slot (above type box) | Whatever is *running*: music now, later a timer or a recording. One at a time | Stacked strips |
| Type-box placeholder | Moss's voice: one short phrase, a suggestion you can type | Status you must not miss (it vanishes on focus) |
| Device sheet (pull down) | Every host, fine ones too; warmer wording allowed | People, weather |
| Day sheet (new; pull up from the clock line, or typed `day`) | The non-urgent whole: weather today, sun, calendar, diary, memory, the week | Fleet state |
| Background | Slow, wordless state: time of day, season, weather. Read in a second, ignorable for ever | Anything needing to be read or decoded |
| Haptics | Yes/no answers without looking: matched, missed, "something waits" | Patterns to learn (more than 2) |
| Typed surface | Answers on demand, inline in results: `w`, `sun`, `day`, `ask` | Anything unprompted |

## 3. Catalogue

Columns: idea · example text · slot · shows / decays · source (where it runs) ·
cost · risk. "own" = the user's hosts over the tailnet; "device" = on the phone.

### 3.1 Operational

| # | Idea | Example | Slot | Shows / decays | Source | Cost | Risk |
|---|---|---|---|---|---|---|---|
| O1 | Waiting age | `T3 1 waiting 40m` | Edge | Age appears after 10 min; gone when answered | phone-status: mtime of the oldest `input` file (own) | S | Guilt if it grows |
| O2 | Agents done since you looked | `T3 3 done` | Edge, muted | After a thread finishes; gone once `t3` is opened or 2 h | phone-status counts + last-opened time (device) | S | Clutter beside O1 |
| O3 | PRs ready | `2 PRs to merge` | Edge, muted | Open PRs with green checks; gone at zero | `gh` on butternut, count only, via `/routes` (own; GitHub already in use) | M | Work creeping onto the weekend |
| O4 | CI red on main | `main red` | Edge, warning | While main's last run failed | same as O3 | S | Low |
| O5 | fern is costing | `fern up 3h` | Edge, warning | While the EC2 box runs; gone when stopped | cloud-box state file on butternut (own) | S | None; this one saves money |
| O6 | Disk nearly full | `hazel disk 91%` | Edge, warning | Above 90%; gone below 85% | Prometheus on peacelily (own) | M | Low |
| O7 | Quota horizon | `9G left · resets Thu` | Edge (replaces `2.4G today` in the last 3 days) | Last 3 days of the period, or when over pace | `data-usage` verdict (own) | S | Usage data: phones only, as today |
| O8 | Vault conflict | `vault conflict` | Edge, error | While a KeePass sync-conflict file exists | Syncthing-Fork local API (device) | S | None; real data-loss risk |
| O9 | Photos not backed up | `41 photos not backed up` | Device sheet; edge after 3 days | While the Immich app is behind | Immich API, count only (own) | M | Nagging on mobile data |
| O10 | Overnight summary | `overnight: 4 done, 1 waiting` | Human line, first visit of the day | Once; gone on the second visit | phone-status counts at 07:00 (own) | S | Work first thing: setting |
| O11 | Models warm | `peacelily warm` | Faint suffix on the `chat` result | While a chat model is loaded | llama-swap (own; already fetched) | S | None |
| O12 | Hint cap | `+2 more` | Edge, last line | When more than 3 hints apply | device | S | Hides a warning: errors always show first |

### 3.2 World

| # | Idea | Example | Slot | Shows / decays | Source | Cost | Risk |
|---|---|---|---|---|---|---|---|
| W1 | Notable weather only | `rain by 15:00` · `38° this afternoon` · `cold night, 7°` | Human line | Only when today departs from the last week's normal; gone when it has passed | Open-Meteo via butternut (§5) | M | Thresholds wrong at first: tune |
| W2 | Dust / khamsin | `dust from noon · windows` | Human line, warning tone only when severe | Dust or PM10 above threshold today | Open-Meteo air quality (CAMS) via butternut | M | Model dust is coarse: verify against a real day |
| W3 | Sunset | `sunset 16:54` | Clock line | The hour before sunset | Computed (device), city from settings | S | None |
| W4 | Moon | `full moon tonight` | Human line, evening | Full and new moon only | Computed (device) | S | None |
| W5 | Hijri date (optional) | `6 Dec · 27 Jum. II` | Clock line date | Always while on | `HijrahChronology` (device); Egypt's sighting can differ by a day: ±1 setting | S | Wrong by a day |
| W6 | Next prayer (optional) | `Maghrib 16:58` | Clock line | 20 min before each; gone at the time | Computed (device), Egyptian Survey method: verify angles | M | Assumes practice: off by default |
| W7 | Coptic month | `Kiahk · short days` | Day sheet | Always there, never on home | `android.icu.util.CopticCalendar` (device) + 13 bundled phrases | S | Folksy if overdone |
| W8 | Day off tomorrow | `tomorrow off · 7 Jan` | Human line, evening before | Evening before a public holiday | Bundled yearly list: verify each year | S | Stale list |
| W9 | Clock change | `clocks forward Friday` | Human line | 3 days before a DST change | `ZoneRules` next transition (device) | S | None |
| W10 | Sky events | `Geminids tonight · no moon` | Human line, evening | ~10 nights a year | Bundled table + W4 (device) | S | None; pure delight |
| W11 | First rain | `first rain since April` | Human line | Once, the day it happens | butternut keeps the last-rain date (own) | S | None |

### 3.3 Personal rhythm

| # | Idea | Example | Slot | Shows / decays | Source | Cost | Risk |
|---|---|---|---|---|---|---|---|
| P1 | Diary not yet | `nothing written today` | Human line; tap records | After Grove's nudge time, if today has no entry; gone at 04:00 or once recorded | Grove state through a signature-protected provider (device) | M | Nagging: never coloured, never before the set time |
| P2 | On this day | `on this day · 2023 · 14 photos` | Human line, morning | Once a day, first visit after 08:00; gone at noon or on tap | Immich memories API with a read key (own): verify endpoint | M | A hard memory resurfacing: "not today" hides for a week |
| P3 | Next event | `standup 10:30` | Clock line | 60 min before; gone at start | `CalendarContract` (device, READ_CALENDAR) | S | A permission more |
| P4 | Next alarm | `alarm 07:00 · 6h40 away` | Clock line, night | After 22:00 when an alarm is set | `AlarmManager.getNextAlarmClock` (device, no permission) | S | Sleep maths can sting: time only by default |
| P5 | Night home | (no text) | Background + favourites | After the set hour: paper one step darker, favourites muted, hints errors only | device | S | Hiding a real warning: errors stay |
| P6 | Do not disturb | `quiet until 14:00` | Placeholder | While DND is on | `NotificationManager` filter (device) | S | None |
| P7 | People, not apps | `2 people wrote` | Human line | While Prune holds conversations; gone when read | Prune's listener exposes one count by class (device) | M | Becomes a badge: no names, no app names |
| P8 | Missed call | `Mama called 18:20` | Human line | Until returned or 12 h | Missed-call notification via Prune (device) | M | A name on a visible screen: setting |
| P9 | Timer | `tea · 3:20 left` | Strip slot | From typed `t 4 tea`; gone when done | One exact alarm (device); no loop, text recomputed on show | M | Strip collides with music: timer wins |
| P10 | Recording in progress | `recording · 2:14` | Strip slot | While Grove records | Grove state (device) | S | None |
| P11 | The week, in a line | `a short-sleep week; three entries` | Day sheet, weekend | Once a week | diary-brain + an open-weight model on peacelily (own only) | L | Diary content: sheet only, never home, never a commercial model |
| P12 | A year ago, in your words | `a year ago: "the balcony finally has shade"` | Day sheet, on tap | When an entry exists for the date | Grove's local transcripts (device) | M | Shoulder surfing: behind a tap |

### 3.4 Playful / poetic

| # | Idea | Example | Slot | Shows / decays | Source | Cost | Risk |
|---|---|---|---|---|---|---|---|
| F1 | Paper follows the sun | (tone warms toward sunset, cools at night) | Background | Always, within the legibility band | Computed (device) | S | Contrast: keep to the design-contrast check |
| F2 | Moss grows | (a patch of moss in a corner, denser week by week; greener after rain, paler in dust; winter slows it) | Background (new style "Moss") | Seeded by date + weather history, never by what the user did | Procedural (device) + W1 history from butternut | L | Must not become a streak: no link to behaviour |
| F3 | Dust in the grain | (grain coarser and warmer on a dusty day) | Background "Grain" | Dust days | W2 | S | Too subtle to notice, which is fine |
| F4 | The fleet as a garden | `peacelily asleep` · `fern dormant` · `maple evergreen · 41 days` · `wildflower needs water` | Device sheet wording | Always in the sheet; edge hints stay literal | Existing data (own) | S | Cute hiding a fault: failures stay `down` |
| F5 | Peacelily's line | `quiet night; maple held the fort.` | Human line, first visit of the day | Once, until noon | Open-weight model on peacelily, fed fleet facts + weather only, 9 words max, written at night (own) | M | Slop: off by default; a fixed fallback line |
| F6 | The voice in the box | `good morning` · `still up?` · `it's raining` · `d to record` | Placeholder | One phrase per visit by time and state; mostly empty | Rule table (device) | S | Chatty: empty 4 visits in 5 |
| F7 | Looking for something? | `looking for something?` | Placeholder | Fifth home visit in 10 min, once an hour | In-memory count (device), never stored | S | Judgey: the wording must stay kind |
| F8 | Fleet anniversaries | `butternut · one year today` | Device sheet row | The day itself | Dates in the generated `fleet.json` (own) | S | None |
| F9 | The morning line | `Sunday. 19°, clear. Nothing until 11.` | Human line | First visit of the day; gone after 60 s or the second visit | W1 + P3 (rules, no model) | M | Needs W1 and P3 first |
| F10 | Stroke answers | (draw a circle: tonight's moon and the sun's arc in ink, fading in 1 s) | Quiet middle | On the gesture only | W3 + W4 (device) | M | Steals a shape from bindings: opt-in |
| F11 | Something waits, by touch | (one soft tick on arriving home when a warning or error hint exists; nothing otherwise) | Haptic | On home show, at most once per 10 min | Hints (device) | S | Phantom-buzz anxiety: setting |

### 3.5 Interaction

| # | Idea | Example | Slot | Shows / decays | Source | Cost | Risk |
|---|---|---|---|---|---|---|---|
| I1 | Day sheet | `Sunday 6 Dec · sunset 16:54 · 14–22° · standup 10:30 · nothing written yet` | New sheet: pull up from the clock line, typed `day`, or a drawn `?` | On demand | Everything above, read-only | M | A second dashboard: text only, one screen, no scrolling |
| I2 | `w` | `now 19° · rain by 15:00 · tomorrow 14–22°` | Typed, inline result | On demand | W1 cache | S | None |
| I3 | `sun`, `moon` | `sunset 16:54 · 10h22 of day` | Typed | On demand | Computed (device) | S | None |
| I4 | `note …` | `note buy thermal paste` → `kept` | Typed | On demand | Appends to a Syncthing inbox file (device → own) | M | Another inbox to tend |
| I5 | `ask …` | `ask what's amshir` → answer inline, 3 lines | Typed | On demand | llama-swap on peacelily (own); `peacelily asleep` if cold | M | Latency on a cold model |
| I6 | `find …` | `find balcony` → 3 diary entries by date | Typed | On demand | diary-brain search / Qdrant (own) | M | Diary titles on screen: dates only until tapped |
| I7 | `quiet 2h` | `quiet until 16:00` | Typed → placeholder | Hides muted and warning hints for the period; errors stay | device | S | Forgetting it is on: placeholder says so |
| I8 | `wake p` | `peacelily waking…` → `peacelily warm` | Typed | On demand | wake-on-lan feature via butternut (own) | M | Needs an endpoint |
| I9 | Hint swipe | swipe a hint toward the edge: hidden until it changes | Edge | Per hint, until its text changes | device | S | Hiding an error: errors can't be swiped |
| I10 | Human line swipe | swipe away: `not today` | Human line | That idea rests until tomorrow (memories: a week) | device | S | None |
| I11 | Placeholder you can obey | `d to record` · `t3 · 1 waiting` | Placeholder | Typing the shown word runs it | F6 | S | Teaching aliases the user already knows |

## 4. Ranking

### Top 8 for a first round

1. **Human line** (the slot itself, with I10) — one muted line above the favourites is the container that keeps every warm idea from becoming a widget.
2. **W1 + W2 notable weather and dust** — asked for; silent on ordinary days, so a line means something.
3. **P1 diary not yet** — asked for; read from Grove's own state rather than from its notification, so Moss still never reads notification contents.
4. **P2 on this day** — asked for; one morning line, text only, with a kind way to say "not today".
5. **Clock-line suffix: P3 next event, P4 next alarm, W3 sunset** — three on-device facts sharing one place, each visible under an hour a day.
6. **I1 day sheet + I2 `w`** — the place for everything true but not notable, so home can refuse it.
7. **F4 the fleet as a garden** — a wording change in the sheet; the cheapest way to make the fleet sound like theirs.
8. **O1 waiting age + O12 hint cap** — the most actionable hint gets sharper, and the edge gets a ceiling before more hints arrive.

Next round: F1 paper follows the sun, F6 the voice in the box, O5 fern cost
(once fern exists), O8 vault conflict, P7 people not apps.

### Not doing

1. **Streaks, counts of days, "7 entries this week" on home.** A diary kept for a number stops being a diary; F2's moss is deliberately blind to behaviour.
2. **Always-on weather (temperature, icon, 5-day row).** It is the archetypal widget: read once, ignored for ever, and it spends the budget every visit.
3. **Message previews or per-app unread counts.** Home would become the notification shade; P7 gives "people wrote" and stops there.
4. **Screen-time numbers ("unlocked 64 times").** Shame is stimulation too; F7's single kind question is the limit.
5. **Headlines, quotes of the day, anything from a feed.** Other people's agenda on a screen whose point is the user's own.
6. **A model talking on every visit, or diary text on home.** F5 is one line a day from fleet facts; diary content stays behind a tap, on the user's hosts.

## 5. Weather

**How it appears.** Notable-only on home, complete on demand:

- Home (human line): one phrase, only when today departs from normal: rain at
  all, dust, a jump of ±6° against the trailing week, wind above ~40 km/h,
  a first (W11). Phrased as what and when: `rain by 15:00`, not `60% rain`.
- Day sheet and `w`: now, today's range, tomorrow, sunset, air. Text only.
- Background (F1, F3): the only always-on form, and it is wordless.

**How it is fetched.** Butternut fetches on a timer (hourly is plenty), caches,
and serves it with `/routes`; the phone never contacts a weather service, so
the provider sees butternut's IP and a rounded city, never the phone's
position. The city is typed once (Moss settings → sent as a parameter, or a
sops value): **not in the public repo**, rounded to 0.1°. No GPS. "Normal" is
computed on butternut from its own cache of the last week.

**Candidate sources.**

| Source | What | Terms, as far as known |
|---|---|---|
| Open-Meteo | Forecast, plus an air-quality API (CAMS: dust, PM10, PM2.5, UV) | No key, no account. Free API for non-commercial use only, under 10,000 calls/day (5,000/h, 600/min), checked 2026-12-06 against open-meteo.com/en/terms. Data CC BY 4.0, attribution (a line in the day sheet). Server code open (AGPL), self-hostable. Logging/IP policy: verify |
| MET Norway (api.met.no, Locationforecast 2.0) | Global forecast, good quality | No key. NLOD / CC BY 4.0. Requires an identifying User-Agent with the app/domain name (generic ones like okhttp/Dalvik get 403; contact details are suggested, not required: use an app name, no personal contact). Revised terms (Nov 2026): outside the Nordics a 3 h minimum cache. Honour `Expires`/`If-Modified-Since`. No dust product (verify) |
| Self-hosted Open-Meteo on butternut or maple | Same API, no third party at request time | Pulls open model data (ECMWF open data, GFS; CC BY 4.0 / public domain: verify). Disk and bandwidth are real: a one-city setup may still be several GB a day (verify) — wrong for a metered link |
| CAMS directly (Copernicus) | Dust forecast | Needs a Copernicus account: avoid; Open-Meteo already wraps it |
| wttr.in | One-line text weather | Open-source front end, but its upstream has been a commercial provider (verify): avoid unless self-hosted |
| 7Timer | GFS-based, no key | Terms and upkeep unclear (verify): fallback only |
| Sun, moon, prayer times, Hijri, Coptic | — | No network: computed on the phone |

Pick: **Open-Meteo (forecast + air quality) through butternut**, MET Norway as
the documented fallback. Excluded: OpenWeatherMap, AccuWeather, Pirate Weather
and anything else needing an account or key.

## 6. Signature ideas

1. **Living paper (F1 + F2 + F3).** The background is the weather of the
   user's own place, drawn by Moss: the paper's tone follows the sun, the grain
   coarsens when the khamsin blows, and a patch of moss thickens with the
   season and greens after rain. No words, nothing to read, and the launcher
   earns its name. It never reflects what the user did.
2. **The fleet as a garden (F4 + F8).** The hosts are already plants;
   the sheet speaks that way: `peacelily asleep`, `fern dormant`,
   `maple evergreen · 41 days`, `wildflower needs water`. Faults stay literal
   (`maple down`), so warmth never costs clarity.
3. **One voice, one line (human line + F6 + F9).** Moss says at most one
   thing: a morning line (`Sunday. 19°, clear. Nothing until 11.`), a diary
   reminder at night, a memory, the first rain. The same quiet voice sits in
   the type box (`still up?`). Optionally peacelily writes the morning line
   overnight (F5), from fleet facts only.

## Open points for the mockup round

- Where the human line sits against the now-playing strip when both show
  (proposal: line above favourites, strip above the type box, as today).
- P1 needs Grove to expose "entry today?" to Moss (same signing key); the
  alternative, reading Grove's notification, would undo decision 15's
  "Moss ignores notification contents".
- O12's cap changes the spec's "every hint shows" rule (§5.3).
- Night home (P5) and the day clock's hours overlap: one schedule setting.
