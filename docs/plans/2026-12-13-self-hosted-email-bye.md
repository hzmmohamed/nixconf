# Self-hosted email with bye — research and plan (2026-12-13)

Goal: move personal mail (today: Gmail, `personal` account in
`modules/nixos/features/email.nix`) and calendar off Google, onto
[bye](https://github.com/chr33s/bye), a HEY-style mail + calendar app running
entirely in your own Cloudflare account.

Status: **decided: trial from a pinned commit; domain to be bought.** The
scaffold `~/personal/bye-deploy` exists locally (not on GitHub yet).
Nothing has been created in Cloudflare.

Research was done against bye `main` @ `41860a45` (2026-11-22). The hosted
onboarding page `https://bye.chr33s.dev` was checked on 2026-12-13.

## TL;DR

- **You can't install bye through the hosted onboarding today.** Its own status
  API says `"pinnedRelease": null, "releaseProblem": "no Bye release is pinned
  for onboarding yet"`. The repo has no tags and no releases, and
  `infra/onboarding/release-pin.ts` is `null`. The "Continue with Cloudflare"
  button leads to an install that can't be finished.
- The project says it hasn't been validated against Cloudflare.
  `readme.md`: "Alchemy v2 beta defines the deployment, which has not yet been
  run against Cloudflare". `infra/onboarding/README.md`: "It has not been run
  against Cloudflare". Every OAuth scope is `verified: false`. On the other
  hand, `jmap-release-profile.md` claims "Cloudflare dev-stage evidence", so
  the docs contradict each other.
- **There is no IMAP or POP, and no import of historical mail. Both are excluded
  by design** (spec §2, "fresh-start approach like HEY"). Gmail history can't
  be moved into bye. Thunderbird, imapnotify and the bar mail widget can't read
  a bye mailbox. Only bye's own clients can: the PWA, CLI/TUI and RN apps. bye
  speaks JMAP, but only for its own clients over OAuth PKCE.
- Sending personal mail relies on Cloudflare Email Service (`send_email`),
  which needs Workers Paid. The repo's `todo.md` P0 still lists "Get written
  provider approval" for personal sending.
- **Recommendation:** treat bye as a **trial on a spare subdomain**, not as the
  de-Google destination yet. If you want to try it anyway, deploy it from a
  pinned commit in a **separate private repo** with your own scoped API token,
  not through the hosted OAuth onboarding. Gmail stays primary until bye has
  tagged releases and a real-account run on record.

## 1. What bye is and how mature it is

| Signal | Value |
|---|---|
| Stars / commits | ≈92 / 24. Commits are large squashes ("update: packages", "inplement: jmap") |
| Last push | 2026-11-22 |
| Releases / tags | none |
| Hosted onboarding | live UI, but no release pinned, so it can't install |
| License | MIT |
| Stack | TypeScript, Effect v4, **Alchemy `2.0.0-beta.87`** (beta IaC), Node 24, pnpm |
| Maintainers | one person (chr33s) |
| Self-declared P0 blockers (`todo.md`) | provider approval for personal, forwarding and newsletter sending; evidence on a real account (SMTP retry, Message-ID threading in Gmail/Outlook, customer-zone onboarding); native app store submission |

Architecture, in brief. Email Routing → MailCore Worker `email()` → ingress
journal DO → original saved to R2 → queue → parse/sanitize → per-mailbox SQLite
Durable Object. Search uses a per-mailbox FTS5 DO. Calendar uses a per-account
DO. Outbound goes through a transport router to Cloudflare `send_email`. Other
pieces: a ClamAV scanner container and a MIME container for messages over
8 MB, the Workflows engine for exports and erasure, and a cron every 5 min for
recovery.

The design is serious and well specified (a 257 KB spec, runbooks, restore
drills). But that's paper. The deployment path is the least proven part.

## 2. Risks

**Data durability and backups.**
- Mail lives in your account: originals in R2, mailbox state in DO SQLite, the
  control plane in D1. Cloudflare's storage is durable, but **nothing backs it
  up outside the account**. "Off-account critical backups exist" is an open P0
  gate (spec §13 P0.4).
- A `.eml` archive alone can't restore rules, screener decisions or notes (spec
  §12). Restore drills exist as scripts (`infra/drills/`) but have no recorded
  runs.
- D1 Time Travel gives 30-day point-in-time restore on paid. R2 has no
  versioning by default. A bad migration or `alchemy destroy` can lose mail.
- Mitigation if we go ahead: a scheduled **MBOX + ICS + vCard export** (spec
  A04, `bye` CLI) to butternut/maple, kept with restic. Gmail stays the
  archive of record during the trial.

**Abandonment.** If the single maintainer stops, everything keeps running,
since it's your Workers. But you inherit an unmaintained Alchemy-beta stack,
and the following break with nobody to fix them:
- Cloudflare runtime and compatibility-date drift.
- Container image rebuilds.
- Alchemy beta API changes.
- The **push gateway** (`push.<DOMAIN>`, chr33s's account, the only holder of
  the FCM/APNs keys). Native app push would stop.

Exit path: MBOX export, then any IMAP host. Keep that path tested.

**Cloudflare cost** (pricing pages, 2026-12):
- **Workers Paid is required:** $5 per month minimum. DO+SQLite, Queues,
  Workflows, Cron, Containers and `send_email` to arbitrary recipients aren't
  on Free (bye's `infra/RUNBOOK.md` agrees).
- Containers have no free tier but get included usage on Paid (≈25 GiB-h of
  memory, 375 vCPU-min). The ClamAV scanner and sigmirror are the wildcard: a
  ClamAV that stays warm can burn through the included hours. Check the bill
  after a week.
- Email Service: about 3,000 sends included, then about $0.35 per 1k (from a
  third-party summary; confirm on Cloudflare's pricing page).
- For one person's mail, expect **about $5–8/month**, mostly the base fee. A
  domain is about $10/year at cost via Cloudflare Registrar.

**Trust: hosted OAuth onboarding vs. deploying it yourself.**
- The hosted flow gives chr33s's onboarding Worker an OAuth token for the
  following, for as long as you stay connected:
  - Workers, KV, D1, R2, Queues, Containers and Secrets Store write
  - zone read
  - Workers Routes
- That token is stored sealed in **their** Durable Object (key
  `BYE_ONBOARDING_KEYS`, held by them). In practice it covers everything
  bye stores: Workers write lets them deploy code that reads your DOs and R2.
  The no-DNS/MX promise is real, but it's not the scope that matters.
- The deployer Worker and container stay in your account after install.
  Rotating their key "makes existing deployers refuse"; the deployer itself
  holds no credentials.
- Images are copied from Bye's GHCR packages, so there's no pin you can review
  yourself.
- `Disconnect` revokes the token but leaves the resources in place.
- Upgrades: "nothing upgrades automatically". A new pinned release shows up as
  a reviewed plan.

**Recommended instead: a reproducible deploy.**
- A private repo `bye-deploy` (not this public nixconf). It holds:
  - a flake dev shell with Node 24 and pnpm 12 (bye pins these in
    `.mise.toml`)
  - bye as a submodule pinned to a reviewed commit
  - a `.envrc` that reads secrets from sops
- `STAGE=dev-<id> pnpm deploy:plan`, then `pnpm run deploy`, with your own API
  token scoped to this one account.
- The recovery-kit equivalents (DKIM private key, `SESSION_KEY`, VAPID key,
  `BOOTSTRAP_TOKEN`) live in sops in that repo, never in nixconf.
- Upgrades: bump the submodule, read the diff, plan, deploy.
- Stage: **`staging`**.
  - `dev-*` stages are non-persistent (automation may destroy them) and
    mail-sandboxed: with `MAIL_SANDBOX_DOMAINS` set, every recipient outside
    those domains is rejected.
  - bye's `guard-stage.ts` lets `staging` and `prod` deploy only when
    `CI=true` (or from onboarding), so that each shared stage has one writer.
    `bye-deploy` is that single writer and sets `CI=true` in its wrapper
    (`scripts/bye-stage`).
  - `prod` additionally needs a verified release manifest, which doesn't exist
    yet.

## 3. Inbound and outbound mail

**You need a domain on Cloudflare.**
- Onboarding (and the stack) need an active zone in the account.
- An address on `workers.dev` isn't possible.
- Inbound needs Cloudflare Email Routing, which needs the zone's MX records.

**Setup order (bye `infra/RUNBOOK.md` "MX cutover" and "Incoming email for an
onboarding installation"):**
1. Add or buy the domain on Cloudflare (Registrar or a transfer; nameservers on
   Cloudflare).
2. Deploy bye with the app on a hostname like `mail.<domain>`. This only adds
   the Worker custom domain.
3. In bye, go to **Review mail setup** (Part B). Choose either:
   - **Manual records:** enable Email Routing on the zone, then add a
     catch-all → Worker `<name>` (MailCore). Email Routing publishes the MX
     records itself.
   - **Automatic:** give bye a token limited to the zone with Zone → DNS Edit,
     Email Routing Rules Edit and Zone Settings Edit.
4. DNS records:
   - **SPF:** `v=spf1 include:_spf.mx.cloudflare.net ~all`
   - **DKIM:** `bye1._domainkey` TXT with bye's generated public key
   - **DMARC:** `_dmarc` `v=DMARC1; p=none; rua=mailto:…`, moving to
     `quarantine` after two clean weeks
   - Optional: MTA-STS and TLS-RPT
5. Verify: send from another mailbox to `bye-verify-<token>@<zone>`.
   The domain goes `active` only after that message arrives.

**Use a subdomain for the trial** (for example `bye.<domain>`, with MX on the
subdomain). The domain apex stays free for a mature provider later, and
nothing is lost if bye goes away.

**Outbound today:**
- Personal sends go through Cloudflare Email Service (`send_email`, DKIM
  `bye1`) only if `MAIL_TRAFFIC_CLASSES` includes `personal`. Onboarding sets
  it; a manual deploy sets it in the stage env.
- It needs Workers Paid. On Free, sends to unverified recipients fail with
  `E_RECIPIENT_PLAN_RESTRICTED`.
- The sending domain must be onboarded to Email Service.
- Cloudflare Email Service is still beta. Its sending quotas and reputation
  are Cloudflare's shared pool.
- Threading in Gmail and Outlook is still an open evidence item in bye.

**Home ISP and Cloudflare's 188.114.96.0/22.** On 2026-12-13 (orchard, via
hazel's resolver), these resolved outside the dropped range:

| Name | Addresses |
|---|---|
| `bye.chr33s.dev` | 104.21.70.40, 172.67.219.113 |
| `api.cloudflare.com` | 104.19.192.x |
| `dash.cloudflare.com` | 104.17.110/111.184 |
| `registry.cloudflare.com` | 104.18.8/9.144 |

So the APIs and onboarding are reachable from home. **Your own bye hostname is
unknown until it exists.** Free-plan zones usually get 104.21/172.67, but
188.114.96–99 does occur. After deploy, check from home:

```bash
dig +short mail.<domain>; curl -m5 -sI https://mail.<domain>/.well-known/bye-instance
```

If it lands in 188.114.96.0/22:
- **butternut:** pin it the same way as the arr hosts
  (`hosts/butternut/network.nix` `networking.hosts`).
- **hazel and the phone:** those go to the ISP directly, so a
  `networking.hosts` pin doesn't cover them. Use either:
  - a Tailscale split-DNS override for that name (`infra/tailscale`), or
  - a `preferences`-level hosts entry on hazel. wildflower only gets it via
    Tailscale DNS.

Inbound SMTP is Cloudflare-to-Cloudflare and isn't affected.

## 4. De-Google path

**Mail history.**
- bye has no import, so Gmail history stays in Gmail or moves to an offline
  archive.
- Export it with Google Takeout (MBOX) or `mbsync`, using the existing
  `email-oauth2 personal` token, into a maildir on butternut. Index it with
  notmuch or mu for search.
- That archive also covers the case where bye fails.

**Live mail during migration.**
- Gmail → Settings → Forwarding to `you@bye.<domain>`. This needs Gmail's
  confirmation mail, which proves inbound works. Keep "keep Gmail's copy".
- Tell contacts the new address over weeks. Don't delete the Gmail account; it
  keeps receiving from stragglers and as an OAuth identity.
- bye's "external identities" (send-as Gmail through the Gmail API, spec
  `ExternalIdentityTransport`) is listed but "added only when its own key is
  set" (todo P1). Don't rely on it.

**Calendar.**
- Google Calendar → Settings → Export (ICS) → bye calendar **ICS import**
  (spec C05).
- Or, during the overlap, subscribe bye to the Google secret ICS URL (it's
  read-only).
- Invitations: bye sends iTIP replies through the mailbox.

**Clients.**
- **Linux (hazel, butternut):** the bye **PWA** (README: "Linux uses the PWA")
  in Firefox, plus the `bye` CLI/TUI (Node; package it in `bye-deploy` or as an
  `nx` run).
- Thunderbird, `imapnotify` and the waybar/Noctalia mail widget keep working
  for **work** (Outlook) and for Gmail during the overlap, but can't see bye.
- A bye unread count would need a small poller against bye's API or JMAP
  (`bye` CLI), feeding `$XDG_RUNTIME_DIR/mail-unread/bye.count`. That's a
  follow-up, not part of this plan.
- **Android (wildflower):**
  - There's no Play Store build (store submission is an open P0).
  - Options: the PWA (Web Push, signed with your instance's VAPID key, which
    works without chr33s's gateway), or a self-built APK. A self-built APK has
    no push unless it's built with Firebase config for Bye's gateway.
  - **The PWA is the realistic choice.**

## 5. Plan (if you approve the trial)

1. **Domain.** Pick or buy a domain on Cloudflare. Upgrade the account to
   Workers Paid. *(You do this.)*
2. **`bye-deploy` repo.** Private. bye pinned to `41860a45` (or the first
   tag). It has a flake dev shell, a sops file with an API token scoped to the
   one account (Workers/KV/D1/R2/Queues/Containers/Secrets Store, Zone read and
   Workers Routes on the one zone), and the generated secrets. *(I write it;
   you create the token via `request_secret`.)*
3. `pnpm install --frozen-lockfile && pnpm verify`. Then
   `STAGE=dev-<id> pnpm deploy:plan`. Review the plan together.
4. You run the deploy (`pnpm run deploy`). I record the created resources in
   that repo.
5. Check reachability from home (188.114.96.0/22); pin if needed.
6. First account via `BOOTSTRAP_TOKEN`. Use an address of 5 or more
   characters (4 or fewer are a paid product).
7. Incoming email on the **subdomain**: Email Routing, catch-all → MailCore,
   SPF/DKIM/DMARC, the verify message.
8. Set up a Gmail → bye forward, and an ICS subscription or import.
9. Backups: a nightly `bye` export (MBOX/ICS/vCard) to butternut under restic,
   plus a Gmail `mbsync` archive.
10. After 4–6 weeks, decide: keep bye and move the apex and contacts over, or
    tear it down. Teardown means `alchemy destroy` on the stage after a final
    export, then remove the Email Routing rule and the DNS records.

**Alternative, if what you really want is de-Google with low risk.** Put a
mature host on the domain apex: Fastmail, Migadu or Purelymail (IMAP/JMAP and
CalDAV, works with Thunderbird and the existing widget). Run bye only on a
subdomain as a toy. I'd write that as its own plan.

## Decisions (2026-12-13)

- **D1 — domain:** none yet. **Buy one** via Cloudflare Registrar. bye goes on
  `bye.<domain>`; the apex stays free.
- **D2 — path:** **trial from a pinned commit** in a private `bye-deploy` repo
  (`~/personal/bye-deploy`). Gmail stays primary and forwards to bye.

## Progress

- [x] Research, plan (this file)
- [x] `~/personal/bye-deploy`, local only (no GitHub remote yet). Contents:
  - a flake dev shell: nodejs_24 = 24.22.3, corepack → pnpm 12.21.0, sops
  - `bye/` submodule at `41860a45`
  - `.sops.yaml` (primary age key)
  - `env/staging.env` (non-secret config)
  - `scripts/bye-stage plan|deploy` (sops exec-env, `CI=true`)
- [ ] **User:** buy the domain and upgrade to Workers Paid
- [ ] Secrets generator against bye `infra/policies/check-config.ts`, then the
  user creates the API token and runs it
- [ ] `scripts/bye-stage plan` (user runs; review together), then `deploy`
- [ ] Reachability from home, first account, incoming mail, Gmail forward,
  calendar, backups (steps 5–9)

## Sources

- bye repo @ `41860a45`: `readme.md`, `todo.md`, `spec.md` §2/§12/§13,
  `infra/onboarding/README.md`, `infra/RUNBOOK.md`, `infra/COST_MODEL.md`,
  `jmap-release-profile.md`; `https://bye.chr33s.dev/api/status`
- [Workers pricing](https://developers.cloudflare.com/workers/platform/pricing/),
  [Containers pricing](https://developers.cloudflare.com/containers/pricing/),
  [DO SQLite billing](https://developers.cloudflare.com/changelog/2026-01-07-durable-objects-sqlite-storage-billing),
  [Email Service pricing](https://developers.cloudflare.com/email-service/platform/pricing/),
  [Email Sending](https://developers.cloudflare.com/email-routing/email-sending/)
