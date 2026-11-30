# Fleet monitoring: exploration (2026-11-30)

Status: exploration, no design picked yet. Started from an incident; widened by
the owner to monitoring in general.

## Trigger

2026-11-29: peacelily, at home on the 200 GB-quota Wi-Fi (shared with the
household), ran a Nix build fetching a TensorRT file (expected 5–7 GB). The owner
was out, lost contact with peacelily (tailnet: last seen ~16 h before this note),
and came home to the quota gone. Root cause not yet known: peacelily is still
offline. Its Prometheus (node_exporter, 30 days) likely holds the per-interface
history once it is back.

Two gaps it exposed:

1. **Home is treated as unmetered.** `agent-net` reports "unmetered (home, wlo1)"
   and `hosts-registry.nix` calls home "mains, unmetered", so every metered guard
   (`nx`, agent pull discipline, attn upload policy) was off. Fix regardless of
   what follows: mark the home connection metered (NM `connection.metered`) on
   every host that uses it, peacelily and maple included.
2. **Nothing watches the fleet.** vnstat runs on butternut only; Prometheus +
   Grafana run on peacelily only and watch only peacelily. Nobody is told when a
   host goes dark or starts eating the quota.

## What the owner wants

From anywhere (mostly the phone, often away from home): are peacelily, maple
(future media server, torrents) and the rest **up**, how **reachable/fast**
(latency), how **healthy**, and how much **data** they are using. Seeing this
matters more than notifications; notifications are warn-only (decided: no
throttling or hard caps). Network usage should also reach attn, so it can be
correlated with activity (attn-brain side only: the correlated view is personal
data, open-weight models only).

## The four layers

| Layer | Question | Candidates |
|------|----------|------------|
| Reachability | Is it up? How long does it take to answer? | **Gatus** (YAML checks, fits Nix), Uptime Kuma (configured in its UI: state outside git) |
| Host health | CPU, RAM, disk, GPU, temps, network rate | **Beszel** (hub + tiny agents, mobile-friendly web UI, built-in alerts incl. bandwidth), Prometheus + Grafana (already on peacelily; deep, heavy, poor on a phone), Netdata (phone app needs its paid cloud) |
| Data usage | Who used how many GB today / this month? | vnstat (per interface, long history) + systemd `IPAccounting` (per service: "nix-daemon 180 GB") + a small per-host checker; feeds attn |
| Telling you | Push to the phone while out | **self-hosted ntfy** on the tailnet (phone `wildflower` is on it), ntfy.sh (outside service), KDE Connect (home Wi-Fi only) |

All of beszel (hub + agent), gatus, uptime-kuma, ntfy-sh, netdata and vnstat
have NixOS modules in our pinned nixpkgs (checked by eval).

Phone apps: the official Grafana app is Grafana Cloud only; Netdata's app needs
Netdata Cloud. Beszel and Gatus have no native apps, but their web UIs work on a
phone and install as home-screen apps over the tailnet. That is the realistic
"app".

## The watcher's blind spot

Anything that lives at home goes silent with home: a power cut, the router, or
the quota running out (which is what happened) takes the monitor down with the
monitored, and silence looks like "all fine". Options:

- **Dead-man's switch outside home**: hosts ping an external service
  (healthchecks.io free tier, or self-hosted on fern) every few minutes; if the
  pings stop, *it* pushes to the phone. Outside service sees only check names
  and timing.
- **fern**: on-demand, usually off, so not a watcher.
- **The phone**: ntfy shows "last heard from"; weak, needs you to look.

## Where the hub lives

maple: headless, always on, otherwise idle; monitoring it doesn't compete with
builds or models, and it outlives a busy peacelily. Fallback: butternut (always
on, but it is also the desk and the build server).

## Sketch of a likely shape (not decided)

maple: Beszel hub + Gatus + ntfy. Every host: Beszel agent, vnstat,
`IPAccounting`, a data-usage checker (warn → ntfy, event → attn). Each host pings
an outside dead-man's switch. Grafana stays on peacelily for deep dives only.

## Serverless watcher (owner's direction, 2026-11-30)

Replaces the third-party dead-man's switch: hosts POST a heartbeat (uptime, GB
today/month, top service) to a Lambda function URL (per-host token in sops, no
AWS keys on hosts); DynamoDB keeps the latest + short history; an EventBridge
schedule flags silence or usage over the warn line; the same Lambda serves a
status page. Free-tier scale. Lives in `infra/aws/` (owner applies). Open: the
phone push from outside home (ntfy.sh topic, SNS email, SNS SMS).

## Landscape: object-store / serverless metrics

- **Object-store native, still a process**: OpenData Timeseries (SlateDB, MIT,
  PromQL, remote write, OTLP; single writer per partition, reader separate),
  GreptimeDB (stateless nodes over S3, OTel), Mimir / Thanos (built for big
  clusters). Storage is serverless; compute is not: a writer runs somewhere.
- **Managed serverless**: CloudWatch custom metrics, Amazon Managed Prometheus,
  Cloudflare Workers Analytics Engine. Pay per sample/query.
- **DIY**: Lambda + DynamoDB (or SlateDB on S3 with reserved concurrency 1 for
  its single writer). At a few numbers per host every 5 min, DynamoDB is enough.

Two things that decide it for us:

1. Prometheus is not what costs money here; an always-on box is, and maple is
   one already (Prometheus/Beszel at this scale: a few hundred MB RAM). What
   serverless buys is surviving home going dark.
2. Shipping metrics out of the house spends the metered quota. A heartbeat is
   KB/day; full-resolution remote write from five hosts is far more. So: detail
   stays home, only vital signs go to the cloud.

## Sources

- OpenData Timeseries: https://www.opendata.dev/blog/introducing-timeseries/
- OpenData architecture: https://opendata-site.vercel.app/docs/overview/architecture
- Prometheus alternatives (2026): https://simpleobservability.com/blog/prometheus-alternatives

- Beszel vs Netdata vs Uptime Kuma (2026): https://futurepicker.com/en/beszel-vs-netdata-vs-uptime-kuma-lightweight-server-monitoring-2026-en/
- Homelab monitoring stack overview: https://selfhosting.sh/best/monitoring/
- Grafana mobile app (Cloud only): https://grafana.com/docs/grafana-cloud/platform/mobile-app/get-started/
- Netdata mobile apps: https://www.netdata.cloud/product/mobile-apps
- NixOS `services.beszel.agent`: https://mynixos.com/options/services.beszel.agent
