# Data usage: bar cell, tooltip, report, decided

Picked by the user on 2026-12-03: `1A 2A 3A 4A`; `5:yes` taken by the agent
(recommended, reversible; the user can say otherwise). Review page:
`data-usage.html` (same folder). Earlier, in conversation: counting by our
own per-cgroup probe (approach A), and threads roll up their delegates.

## Decisions

1. **1A GB used today** in the bar cell (glyph + `6.2G`), coloured by the
   cycle verdict: normal on track, warning when the forecast runs out before
   the reset, error once butternut's share is used up.
   - *Rejected:* 1B GB left (barely moves within a day), 1C glyph only (quiet
     until it is already late).
2. **2A Verdict first** tooltip: line 1 today's GB (up/down), then the verdict
   in words with the run-out date and "up to X GB a working day", the cycle
   meter, a 14-day block sparkline, today's top four users (top thread named).
   Pango text only.
   - *Rejected:* 2B Ledger (verdict on line 6, numbers to work out yourself).
3. **3A A static page in Firefox**, rebuilt by a timer from the history,
   opened from a launcher entry and by clicking the bar cell. No server. The
   `data-usage` terminal command ships too (SSH, agents).
   - *Rejected:* 3B launcher view (no charts), 3C terminal only.
4. **4A Overview + tabs**: tiles (today, cycle, forecast, Claude tokens),
   cycle burn-up with forecast, per-day stacked bars by category (agents, CI
   and containers, nix, desktop apps, not traced), then Days / Programs and
   services / Threads tabs; threads nest delegates and the CI jobs they
   started.
   - *Rejected:* 4B day grid (no forecast; a feature's cost spread over a row).
     Its per-day grid could return later as a Days-tab view.
5. **Notifications: yes.** One when the forecast turns over pace, then at 80%
   and 95% of the share; replaced, not stacked; warn only.

## Tokens to add to the desktop

From `design/_kit/kit.css` (NEW): chart series `--series-1..4` and
`--series-other` (light/dark), validated for colour-blind separation; the
desktop's ANSI pastels fail it. The report page takes them from the palette
module, not literals.

## Open

- How thread titles and parents are read from T3 (`t3ctl thread list --json`
  as the user) is unverified from the agent sandbox; see the design doc.

## Round 2: tailnet route (decided by the user, 2026-12-03: `6A 7A 8B+8C`)

Assurance, not a fix: on Dec 2 every tailnet path was direct. Route per peer
from `tailscale status --json`: private `CurAddr` = LAN, public = internet
(spends quota), empty `CurAddr` with `Relay` = relay.

6. **6A Network tooltip.** The shared Wi-Fi/Tailscale tooltip lists peers
   under the Tailscale line (LAN / internet / relay / idle; GB today for a
   costly one). The Tailscale glyph gets a "net"/"relay" caption only while
   an active peer is on a costly path. *Rejected:* 6B (data tooltip past 20
   lines; routes hidden behind the quota cell).
7. **7A Only when it costs.** Hazel's faint butternut laptop (battery-notify
   remote item) is unchanged on LAN, with the route in its tooltip; "net" or
   "relay" caption in warning/error only on a costly path. *Rejected:* 7B
   (permanent "LAN" caption is noise).
8. **8B Pollen quick-settings tile** "Butternut", route as subtitle, lit
   while the route spends data; tap opens details. Butternut serves the
   route (how it reaches the phone peer) as JSON on the trusted networks.
   **Plus 8C** (the user picked both, later the same day): a silent
   notification while the route spends data ("Butternut over mobile data ·
   0.9 GB today"), cleared when back on LAN. Event-driven: a
   ConnectivityManager network callback (PendingIntent, survives process
   death) re-checks butternut's `/routes` on network change; no polling
   loop. *Rejected:* 8A widget (refresh loop + home-screen spot).

Volume: `tailscale0` added to vnstat; tailnet addresses counted as their own
class per peer and program (never quota themselves; their quota cost is
tailscaled's public UDP).

## Round 3: every network (decided by the user, 2026-12-06: `9A 10A 11A`)

The collector always counted on every network and tagged each minute with
its connection; only the views filtered to the quota. Now the quota is one
lens among the networks.

9. **9A Every network.** The bar number is today's internet use on every
   network (office days are no longer "0.0G"). The colour still follows the
   quota verdict. The tooltip lists the networks used today (quota marked)
   when one of them is off quota, then the quota verdict. *Rejected:* 9B
   (the quota number with the total in the tooltip, near zero all day at
   the office).
10. **10A Network filter.** One row of chips (Every network, home · quota,
    then each other connection that carried traffic in 30 days) switches
    every tile, chart and tab. The quota keeps its cycle tiles and burn-up;
    the other views look back 30 days, with a by-network table and a quota
    cycle tile. The choice is remembered in the browser. *Rejected:* 10B
    (bars show networks or users, not both; wide tables), 10C (threads
    stay quota-only).
11. **11A Typical cost.** A panel above the threads, from the last 60 days
    on every network: median GB per thread with the 90th percentile, GB per
    hour with traffic, MB of Claude API traffic per million tokens, and
    medians by project (split into "with CI or docker" and "code only" when
    a project has both). Shown from 5 threads on. *Rejected:* 11B (totals
    only).

Project names come from the thread's directory (`…/worktrees/<repo>/…`),
not T3's project id.
