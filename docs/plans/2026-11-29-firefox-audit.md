# Firefox audit (2026-11-29)

Report only: nothing in the Nix config was changed. Each recommendation in
§6 has a severity, its trade-off and a snippet; the user picks which to
apply.

Method: read every module that touches Firefox (`rg -il firefox modules`),
evaluated the effective policies and the home-manager profile on butternut
and hazel (`nix eval`, no builds), and checked every policy and pref named
here against the current sources:

- Policies: `mozilla/policy-templates` `docs/index.md` (master, fetched
  2026-11-29), and `Policies.sys.mjs` for how each policy is applied.
- Prefs and behaviour: `mozilla-firefox/firefox` main (163.0a1) for
  `StaticPrefList.yaml`, `all.js`, `firefox.js`, `nsHTTPSOnlyUtils.cpp`,
  `nsMixedContentBlocker.cpp` and the bounce tracking protection sources.
- **Pinned Firefox: 160.0** (`programs.firefox.package.version`, butternut
  and hazel; the home-manager profile uses the same store path). Every
  policy recommended below has a "Compatibility" of Firefox 149 or older, so
  160 supports them all. Code citations are from 163.0a1. The paths cited
  (HTTPS-Only exceptions, BTP allowlist) are long-standing, but they could
  differ slightly in 160.
- No Firefox profile data (`~/.mozilla`) was read. Anything that depends on
  runtime state is listed in §7 as a check for the user.

## 1. Summary

The setup is sound: a small, deliberate policy set (telemetry and studies
off, HTTPS-Only on, Firefox's own DoH off so MagicDNS and `captive` work,
Safe Browsing kept), Nix-pinned extensions, declarative containers, and a
separate hardened throwaway browser in a VM. The weak spots are mostly what
is **not** declared:

1. **Two `tailscale serve` port collisions on peacelily** (not a Firefox
   setting, but it breaks browser flows): T3 Code and Immich both publish
   HTTPS :443, and OpenCode and diary-brain both publish :8443. Whichever
   unit runs last owns the port, and two apps sharing one origin also share
   cookies and storage. peacelily hasn't been redeployed with this config
   yet, so fix it before that deploy.
2. **Firefox's built-in password manager is still on.** KeePassXC is the
   intended vault, but nothing turns Firefox's off. Saved logins without a
   primary password can be read by any process running as the user, which
   includes the coding agents on butternut and hazel.
3. **The bounce-tracking exemption for the tailnet only works by accident.**
   Firefox exempts the whole site `tail1a9f7c.ts.net` because photos-client
   allows Immich's origin. T3 Code, OpenCode and diary-brain are covered
   only for that reason.
4. **HTTPS-Only stops at every plain-HTTP tailnet service** (LibreChat,
   llama-swap, Qdrant, Grafana, the dictation lab from hazel). Firefox
   upgrades `http://peacelily:3080`, the upgrade fails, and you get an
   interstitial until you click through. The click-through is runtime state
   only. LibreChat on plain HTTP also isn't a secure context, so microphone
   and clipboard APIs are blocked there.
5. **`ai-client` is imported by no host**, so its ManagedBookmarks never
   reach Firefox, and its URLs hardcode `peacelily`.
6. **No agent read-deny on `~/.mozilla`** (`preferences.agents.deny.paths`
   covers `~/.ssh` and the KeePassXC data, but not browser profiles). That
   gap covers cookies, history and logins, which is personal activity data.

## 2. Current setup

### 2.1 Modules

| Module | What it sets |
|---|---|
| `features/firefox.nix` (via `desktop`, so hazel and butternut) | System `programs.firefox.enable` + `policies`: `Cookies.Allow = ["https://login.microsoftonline.com"]` (M365 hidden-iframe token renewal under Total Cookie Protection), `DisableTelemetry`, `DisableFirefoxStudies`, `HttpsOnlyMode = "enabled"`, `DNSOverHTTPS.Enabled = false`. home-manager profile `hfahmi` (legacy `~/.mozilla/firefox` path): extensions keepassxc-browser, multi-account-containers, tree-style-tab, ublock-origin, zotero-connector (firefox-addons input, locked 2026-11-15); `containersForce` with Personal/Work/Banking/Shopping (ids 1–4) + Facebook (6). No `settings`, so no `user.js`. Persists `~/.mozilla` (data) and `~/.cache/mozilla` (cache). `SUPER+d f` keymap (dead on Sway). |
| `features/photos-client.nix` (hazel, butternut) | `Cookies.Allow += [Immich externalDomain]` (from the `photos` registry role → `https://peacelily.tail1a9f7c.ts.net`), PR #48. The Photos launcher itself opens Chromium `--app`. |
| `features/ai-client.nix` | `ManagedBookmarks` "AI": `http://peacelily:3080`, `:9292`, `:6333/dashboard`; whisper-cpp. **Not imported by any host.** |
| `features/untrusted-browser.nix` (hazel) | Separate NixOS system `untrusted-vm`: Firefox in cage, tmpfs root, its own erofs store, tap network with no LAN, tailnet or host access. Policies in §5. |
| `features/mime-defaults.nix` | `firefox.desktop` is the default browser (http/https/html handlers), so `xdg-open` from `captive`, dictation-lab's launcher, etc. lands in Firefox. |
| `features/sway-workspaces.nix` | `app_id` `firefox` goes to workspace 4. |
| `features/vicinae.nix` | Launcher favourite + `ff` alias; `.mozilla` excluded from file indexing. |
| `features/swayidle.nix` | Fullscreen Firefox inhibits idle. |
| `features/sway.nix` | Wayland session env; PiP floating rule; xdg-desktop-portal-wlr chooser (Firefox screen share). |
| `features/vault.nix` | KeePassXC with browser integration; the comment says Firefox gets the extension in firefox.nix. home-manager installs the native-messaging host (`nativeMessagingHosts = [keepassxc]` in the eval). |

### 2.2 Effective policies (`nix eval`, butternut = hazel)

```json
{
  "Cookies": { "Allow": ["https://login.microsoftonline.com", "https://peacelily.tail1a9f7c.ts.net"] },
  "DNSOverHTTPS": { "Enabled": false },
  "DisableAppUpdate": true,          // added by nixpkgs' wrapper
  "DisableFirefoxStudies": true,
  "DisableTelemetry": true,
  "ExtensionSettings": {},
  "HttpsOnlyMode": "enabled",
  "Preferences": {}
}
```

The policies come from `/etc/firefox/policies/policies.json` and from the
nixpkgs wrapper. home-manager's own `policies` is `{}`.

## 3. Findings by area

| Area | Current state | Assessment |
|---|---|---|
| Tracking protection / ETP | Not declared. Firefox default is Standard: `network.cookie.cookieBehavior = 5` (Total Cookie Protection) for normal and private windows. The category is whatever was picked in the UI. | TCP is on by default, which is good. The ETP category is runtime state (§7). BTP only **purges** under Strict (see 4.1), so if purging happened, the profile is on Strict and that isn't in Nix. |
| Telemetry | `DisableTelemetry`, `DisableFirefoxStudies`. | Good. Not covered: `DisableRemoteImprovements` (Fx 148; remote pref/feature rollouts between updates, which bypass the Nix pin), new-tab sponsored content (`FirefoxHome`), `UserMessaging` recommendations. Firefox Suggest is US-only, so it doesn't apply here. |
| HTTPS | `HttpsOnlyMode = "enabled"` (default on, the user can turn it off). | Right choice for the public web. It collides with the plain-HTTP tailnet services (4.2). In Firefox's code, only `localhost`, `::1`, loopback IPs and RFC1918/link-local **IP literals** are exempt. Hostnames such as `peacelily` and `*.ts.net`, and CGNAT `100.64/10` IPs, are upgraded. HTTPS-*First* would have exempted single-label names; HTTPS-*Only* doesn't. |
| DNS | `DNSOverHTTPS.Enabled = false`, not locked. | Correct for this fleet: resolved + MagicDNS already go out over DoH, and `captive` needs Firefox on system DNS. Unlocked means TRR can be turned on in Settings. That would send tailnet names to a public resolver (they fail with TRR-only) and break `captive`. Lock it (R9). |
| Safe Browsing | On (default). | Keep it (comment in firefox.nix). Optional: `browser.safebrowsing.downloads.remote.enabled` sends metadata for executable downloads to Google. Low value to change, since uBlock and the untrusted VM cover the risky downloads. |
| Cookies / partitioning | TCP default; `Cookies.Allow` for M365 + Immich. | `Cookies.Allow` adds a per-origin `cookie` ALLOW permission. That exempts the origin from third-party partitioning, from BTP purges (by **base domain**, 4.1) and, in current Firefox, from clear-on-shutdown. |
| Extensions | 5 AMO-signed add-ons copied into the profile's `extensions/` dir by home-manager (`extensions.force = false`). No `ExtensionSettings` policy. | Pinned by the flake, but these are profile sideloads, not policy installs: the user can disable or remove them (uBlock included), and any other add-on can be installed. They are also new to Firefox when first seen (home-manager notes `extensions.autoDisableScopes = 0` is needed to enable them automatically). AMO auto-update can replace the pinned versions. Four of the five have `<all_urls>` access (keepassxc-browser, uBlock, MAC, Zotero), which is expected for what they do. MAC also has `management` and `history`. |
| Sandbox | Default content sandbox; `security.allowUserNamespaces = true`; nothing weakens it. | Fine. No action. |
| Updates | `DisableAppUpdate` (nixpkgs); the version is the nixpkgs pin. | Firefox updates arrive through `nix flake update` + deploy. Security fixes wait for that, so keep flake updates regular. Extension updates aren't pinned in the same way (R8). |
| Passwords | Firefox password manager **on** (default `signon.rememberSignons = true`); KeePassXC via keepassxc-browser. | Two managers compete to save logins. Firefox's `logins.json` + `key4.db` without a primary password is readable by any process running as the user. Turn it off deliberately (R2). |
| Autofill | Address/card autofill at defaults. | Card autofill belongs in KeePassXC as well; turn it off with R2. |
| WebRTC | Defaults: mDNS host-candidate obfuscation on. | Until a site gets camera/mic permission, local IPs are hidden. Once granted (Teams calls), host candidates include the LAN and **tailnet 100.x** addresses. Low risk (the peers are your call partners and Microsoft's TURN servers). `media.peerconnection.ice.default_address_only` would limit candidates to the default-route interface. Optional (R13). |
| DRM | EME default (prompt, Widevine downloaded by Firefox at runtime). | Widevine is a Google binary outside the Nix pin. Leave it on if you use streaming in Firefox; otherwise set `EncryptedMediaExtensions = {Enabled = false; Locked = true;}`. |
| Prefetch / speculative | Defaults: DNS prefetch, link prefetch, URL-bar and hover speculative connects all on. | Small privacy leak (connections to sites you only hovered or typed partway). It also costs data on the phone hotspot. Optional (R12). |
| Fingerprinting | Defaults (Strict adds FPP if the profile is on Strict). No `privacy.resistFingerprinting`. | Right trade-off: RFP breaks timezones, canvas and window sizing. No change. |
| Containers | home-manager `containers` + `containersForce`; MAC extension. | Good. Note: `Cookies.Allow` and HttpAllowlist permissions apply in every container (`permissions.isolateBy.userContext` is false by default). BTP tracks each container separately. |
| GPC | Off (default). | `privacy.globalprivacycontrol.enabled` can be set through the Preferences policy. Sends the opt-out signal, with no breakage (R11). |
| AI features | Defaults (Fx 160 has the sidebar chatbot, link previews, smart tab groups). | Your choice. `AIControls` (Fx 149+) can block them, or the sidebar chatbot could point at your own LibreChat (`browser.ml.chat.provider`). Nice-to-have (R14). |
| Locked vs unlocked | Nothing is locked. | Nothing here strictly needs locking (single user). Two are worth it: `DNSOverHTTPS` (a silent breakage path) and the password manager (consistency). The rest can stay user-overridable. |

## 4. Issues: flows the current settings break, or could break

### 4.1 Worked example: bounce tracking protection on `*.ts.net` (fixed in #48)

**What happened.** Immich at `https://peacelily.tail1a9f7c.ts.net`
redirects before any click (`/` → `/photos` or the login page). Firefox's
bounce tracking protection (BTP) classified `tail1a9f7c.ts.net` as a bounce
tracker. It would have purged the site's cookies, and with them the
session, if there was no user interaction within the grace period (1 h).

**How it works (Firefox source):**

- `ts.net` is on the Public Suffix List (Tailscale's entry), so the BTP
  "site" is `tail1a9f7c.ts.net`. **Every tailnet HTTPS service (Immich, T3
  Code, OpenCode, diary-brain, the future `svc:photos`) is one site to
  BTP.** One bounce anywhere classifies all of them, and one purge clears
  all of them.
- `RecordStatefulBounces` skips the initial and final site of a redirect
  chain. A same-origin `/` → `/photos` alone therefore shouldn't classify.
  The chain must have passed through the tailnet site and ended somewhere
  else, for example a reopened container tab (upstream is still fixing
  container-retargeted loads, bug 2054941) or an auth hop. Whatever the
  trigger, an exemption is the right fix: guessing the chain is fragile.
- `privacy.bounceTrackingProtection.mode` defaults to **3 (dry run)** on
  release builds. Purging (mode 1) comes from ETP **Strict** (`btp` is in
  `browser.contentblocking.features.strict`). This profile is therefore on
  Strict, or the pref was flipped by hand, and neither is declared in Nix.
- The BTP allowlist (`BounceTrackingAllowList`) includes any `cookie`
  permission with ALLOW and checks it **per base domain**
  (`CheckForBaseDomain`). The `Cookies.Allow` policy creates that
  permission. So the single photos-client entry exempts the whole
  `tail1a9f7c.ts.net` site.

**What's still fragile:** T3 Code (`https://butternut.…`, pairing links
that redirect, websockets), OpenCode (`:8443`) and diary-brain are exempt
only because photos-client is imported and the photos role exists. Remove
photos-client from a host, or point `photos` at a host outside the tailnet,
and they lose the exemption. R3 makes this explicit and derives it from the
registry.

**Same pattern elsewhere:** SSO hubs that redirect without user input once
you're signed in (Microsoft login, AWS IAM Identity Center for
`aws sso login`, GitHub OAuth). Each gets user activation when you type a
password, which protects it for 45 days
(`bounceTrackingActivationLifetimeSec`). A purge happens only after 45 days
of silent SSO. If an SSO starts asking you to sign in "for no reason", add
its origin to `Cookies.Allow`, as for M365.

### 4.2 Services the browser opens

Origins from the registry and the feature configs (`nix eval`):

| Service | Origin | Host | Issue under current settings |
|---|---|---|---|
| Immich | `https://peacelily.tail1a9f7c.ts.net` (443) | peacelily | Exempt from BTP (#48). **Port 443 clash with T3 Code on peacelily** (4.3). |
| T3 Code | `https://<host>.tail1a9f7c.ts.net/` (443) | butternut, hazel, peacelily | Exempt from BTP only as a side effect of photos-client (4.1). wss works. On peacelily it clashes with Immich. |
| OpenCode web | `https://<host>.tail1a9f7c.ts.net:8443` | butternut, hazel, peacelily | **Clashes with diary-brain on peacelily** (4.3). |
| diary-brain API | `https://peacelily.tail1a9f7c.ts.net:8443` | peacelily | Used by the Grove app, not a browser. Port baked into Grove and the ACL. Clashes with OpenCode. |
| LibreChat | `http://peacelily:3080` | peacelily | HTTPS-Only upgrade fails, so an interstitial appears until clicked through. **Not a secure context**: `getUserMedia` (mic) and `navigator.clipboard` are blocked, so copy buttons can fail. (Firefox has no Web Speech recognition anyway, so "browser STT" won't work in Firefox at all.) Cookies: `NODE_ENV` is unset, so LibreChat doesn't set `Secure` cookies. Login over HTTP works (checked). |
| llama-swap UI | `http://peacelily:9292` | peacelily | HTTPS-Only interstitial. |
| Qdrant dashboard | `http://peacelily:6333/dashboard` | peacelily | HTTPS-Only interstitial; the API key is typed into an HTTP page (encrypted by WireGuard on the wire, so acceptable). |
| Grafana | `http://peacelily:3000` | peacelily | HTTPS-Only interstitial; no bookmark. |
| Dictation lab | `http://butternut.tail1a9f7c.ts.net:8181` from hazel; `http://127.0.0.1:8181` on butternut | butternut | From hazel: HTTPS-Only interstitial (launcher uses `xdg-open`). On butternut: loopback, exempt. Shares the BTP site with the HTTPS services (cookies are not port- or scheme-isolated for that purpose). |
| Syncthing GUI | `http://127.0.0.1:8384` | butternut, hazel | Loopback, exempt. No issue. |
| `captive` | `http://neverssl.com` | any | Upgraded to `https://neverssl.com`, which a portal intercepts or neverssl doesn't serve, so an interstitial appears before the portal (R10). |
| Immich launcher | Chromium `--app` | — | Not Firefox; not affected. |

Certificates on `*.ts.net`: `tailscale serve` uses real Let's Encrypt
certificates for the FQDN, so there are no exceptions to manage. The short
name over HTTPS (`https://peacelily`) has no valid certificate, so
bookmarks and links should use the FQDN (they already do in every module).
No HSTS is involved. There is no mixed content today (no HTTPS page loads
plain-HTTP tailnet resources). One would appear if LibreChat moved to HTTPS
while still calling an `http://` TTS URL from the browser, which it
doesn't: Kokoro is called server-side.

### 4.3 Side finding: `tailscale serve` port collisions on peacelily

Evaluated on peacelily: `immich-tailscale-serve` (`--https=443`), `t3code`
(`--tailscale-serve-port 443`, hardcoded in `agent-t3code.nix`),
`opencode-tailscale-serve` (8443) and `diary-brain-tailscale-serve` (8443).
`tailscale serve --bg --https=N` replaces whatever is mounted at `/` on N,
so after a reboot each port goes to whichever unit ran last. In the browser
this shows up as the wrong app at a bookmarked URL, and two apps sharing
one origin's cookies and localStorage. Grove and the ACL pin diary-brain to
8443, and `checks/immich-vm.nix` pins Immich to 443. OpenCode and T3 Code
therefore have to move, or Immich moves to `svc:photos` as already planned
(R1).

## 5. Main profile vs the untrusted VM

| Policy | Main (`firefox.nix`) | Untrusted VM | Comment |
|---|---|---|---|
| Telemetry / studies | off | off | same |
| Firefox Accounts | allowed | `DisableFirefoxAccounts` | main: your choice (Sync) |
| Password manager | **on** | `PasswordManagerEnabled = false`, `OfferToSaveLogins = false` | the VM is stricter, with KeePassXC as the reason on main (R2) |
| HTTPS-Only | enabled | enabled | same |
| DoH | off (system DoH via MagicDNS) | Quad9 DoH, `Fallback = true` | both right for their network |
| Extensions | home-manager sideload, unlocked | `ExtensionSettings` `force_installed` from a `file://` store path | the VM's pattern is the stronger one (R8) |
| Onboarding / first-run | defaults | `UserMessaging.SkipOnboarding`, `OverrideFirstRunPage`, `NoDefaultBookmarks`, `DontCheckDefaultBrowser` | cosmetic |
| Downloads | default | fixed to the 9p outbox, no prompt | VM-specific |
| Locked prefs | none | `browser.warnOnQuit*` locked off | VM-specific |

The VM is consistent with its purpose. Two additions would fit it: the
`DisableRemoteImprovements`/`UserMessaging` set from R7, and
`EncryptedMediaExtensions.Enabled = false` (otherwise Widevine is
re-downloaded into tmpfs on every launch if a site asks for it). Neither
matters much for a throwaway session.

## 6. Recommendations (prioritised)

Snippets assume the file's existing header; new arguments (`self`, `lib`)
are shown where needed. Hostnames come from the registry (`self.hosts`,
`self.tailnet.domain`) or the server's own config, never literals.

### R1 · high · Resolve the peacelily `tailscale serve` port clashes (4.3)

Trade-off: none for privacy. OpenCode on peacelily moves to a new port, and
its links change once.

`modules/nixos/hosts/peacelily/configuration.nix` (inside the host module,
which needs `lib` in its arguments):

```nix
# 8443 is diary-brain's (Grove + ACL pin it); OpenCode moves.
preferences.agents.opencode.tailscaleServePort = 8444;

# One `tailscale serve` HTTPS port per service: a second `--https=N` silently
# replaces the first. 443 is T3 Code's (agent-t3code hardcodes it).
assertions = let
  ports = [
    443
    config.preferences.immich.tailscaleServePort
    config.preferences.agents.opencode.tailscaleServePort
    config.services.diary-brain.tailscaleServePort
  ];
in [
  {
    assertion = lib.length ports == lib.length (lib.unique ports);
    message = "peacelily: two services share a tailscale serve HTTPS port: ${toString ports}";
  }
];
```

As written, the assertion fails today on 443 (T3 + Immich). That is the
point: it forces the 443 decision before the deploy. Options, in order of
preference:

- (a) Move Immich to `svc:photos` now (planned in
  `2026-11-22-photos-immich-design.md`; peacelily already has tags). The
  Service has its own name, `photos.<tailnet>`: same BTP site, no port.
- (b) Give `agent-t3code.nix` a `server.tailscaleServePort` option (it
  replaces the literal in `--tailscale-serve-port 443`, `t3HostUrl` and the
  `url` default) and set it on peacelily.
- (c) Set `preferences.immich.tailscaleServePort` to another port.
  photos-client follows `externalDomain` automatically; update the
  `immich-vm` check.

Then drop `443` from the list or replace it with the new option.

### R2 · high · Turn off Firefox's password manager and card autofill; KeePassXC only

Trade-off: no Firefox "save password?" prompts, and `about:logins` is gone.
**First** open `about:logins` yourself and export or move any saved logins
into KeePassXC (once the policy applies, `about:logins` is blocked; the
files stay in the profile until you delete them).

`modules/nixos/features/firefox.nix`, in `programs.firefox.policies`:

```nix
# KeePassXC (features/vault.nix) is the only password store. Firefox's own
# logins.json has no primary password here, so any process running as the
# user (agents included) could read it.
PasswordManagerEnabled = false;
OfferToSaveLogins = false;
AutofillCreditCardEnabled = false;
```

### R3 · medium · Exempt the tailnet from BTP explicitly, derived from the registry (4.1)

Trade-off: cookies on your own tailnet are never purged or partitioned.
Nothing is lost: these are your services.

`modules/nixos/features/firefox.nix` (add `self` and `lib`):

```nix
{inputs, self, ...}: {
  flake.nixosModules.firefox = {
    config,
    lib,
    pkgs,
    ...
  }: let
    user = config.preferences.user.name;
    # Every NixOS host's tailnet HTTPS name (registry hosts with an sshd, so
    # not the phone). Bounce tracking protection treats all of
    # <tailnet>.ts.net as one site (ts.net is a public suffix) and exempts a
    # site with any cookie ALLOW permission, so redirects on one service
    # (Immich, T3 pairing links) can't get the whole tailnet's sessions
    # purged.
    tailnetOrigins =
      lib.mapAttrsToList (n: h: "https://${h.tailnetName or n}.${self.tailnet.domain}")
      (lib.filterAttrs (_: h: h ? sshPort) self.hosts);
  in {
    programs.firefox.policies = {
      Cookies.Allow = ["https://login.microsoftonline.com"] ++ tailnetOrigins;
      # …
```

Keep photos-client's entry: it still matters if Immich gets a non-443 port
or `svc:photos`. Duplicates are harmless.

### R4 · medium · Agents: read-deny the browser profiles

Trade-off: none for agent work. `~/.mozilla` holds cookies (session
tokens), history and logins, which is personal activity data under the
guidelines.

`modules/nixos/features/agent-common.nix`, in the
`preferences.agents.deny.paths` default list:

```nix
# Browser profiles: cookies, history, sessions, logins.
"~/.mozilla"
"~/.config/chromium"
```

(Text and path denies only, so this is defense in depth: a shell `cat` can
still get past it, as the option's description already says.)

### R5 · medium · HTTPS-Only: allow-list the plain-HTTP tailnet services (and wire up `ai-client`)

Trade-off: those origins load over HTTP without the interstitial. Wire
security is WireGuard's, so the only exposure is a spoofed MagicDNS answer
for a tailnet name, which is minimal. Everything else stays HTTPS-Only.
`HttpAllowlist` (Fx 127) creates the same `https-only-load-insecure`
permission as clicking "Continue to HTTP site", but declared.

1. `modules/hosts-registry.nix`: add a role to peacelily: `roles = [… "ai"];`
   (document `ai` = LibreChat/llama-swap host, read by `ai-client`).
2. Replace `modules/nixos/features/ai-client.nix`:

```nix
{self, ...}: {
  # AI bookmarks + HTTPS-Only exceptions for the AI host's plain-HTTP UIs
  # (registry role `ai`; ports from that host's own config). Desktop hosts.
  flake.nixosModules.ai-client = {
    config,
    lib,
    pkgs,
    ...
  }: let
    aiHost =
      lib.findFirst (n: lib.elem "ai" (self.hosts.${n}.roles or [])) null
      (lib.attrNames self.hosts);
    srv = self.nixosConfigurations.${aiHost}.config;
    name = self.hosts.${aiHost}.tailnetName or aiHost;
    url = port: "http://${name}.${self.tailnet.domain}:${toString port}";
    ports =
      {
        LibreChat = lib.toInt srv.services.librechat.env.PORT;
        llama-swap = srv.services.llama-swap.port;
        Qdrant = srv.services.qdrant.settings.service.http_port;
      }
      // lib.optionalAttrs srv.services.grafana.enable {
        Grafana = srv.services.grafana.settings.server.http_port;
      };
  in {
    config = lib.mkMerge [
      {
        assertions = [
          {
            assertion = aiHost != null;
            message = "ai-client: no host in modules/hosts-registry.nix has the `ai` role.";
          }
        ];
        environment.systemPackages = [pkgs.whisper-cpp];
      }
      (lib.mkIf (aiHost != null && config.preferences.desktop.enable) {
        programs.firefox.policies = {
          ManagedBookmarks =
            [{toplevel_name = "AI";}]
            ++ lib.mapAttrsToList (n: p: {
              name = n;
              url = url p + lib.optionalString (n == "Qdrant") "/dashboard";
            })
            ports;
          # Both spellings: HttpAllowlist entries are exact origins.
          HttpAllowlist = lib.concatMap (p: [(url p) "http://${name}:${toString p}"]) (lib.attrValues ports);
        };
      })
    ];
  };
}
```

3. Import `self.nixosModules.ai-client` in `hosts/hazel/configuration.nix`
   and `hosts/butternut/configuration.nix`. ManagedBookmarks show on the
   bookmarks toolbar only.
4. Dictation lab (hazel opens `http://butternut.<tailnet>:8181`):
   `modules/nixos/features/dictation.nix`, as one more element of the
   `config = lib.mkMerge [ … ]` list:

```nix
# The lab is plain HTTP on the tailnet: no HTTPS-Only interstitial.
(lib.mkIf (cfg.labUrl != null && lib.hasPrefix "http://" cfg.labUrl && config.programs.firefox.enable) {
  programs.firefox.policies.HttpAllowlist = [cfg.labUrl];
})
```

### R6 · medium · LibreChat over HTTPS (secure context)

Trade-off: one more `tailscale serve` port. In return, mic and clipboard
work, and the HttpAllowlist entry for LibreChat can go.

`modules/nixos/features/ai-server.nix`, next to the LibreChat config
(the same shape as `immich-tailscale-serve`; 3443 is free on peacelily):

```nix
systemd.services.librechat-tailscale-serve = lib.mkIf config.services.tailscale.enable {
  description = "Tailscale Serve for LibreChat";
  after = ["tailscaled.service" "tailscaled-autoconnect.service" "tailscaled-set.service"];
  wants = ["tailscaled.service"];
  wantedBy = ["multi-user.target"];
  serviceConfig = {
    Type = "oneshot";
    RemainAfterExit = true;
  };
  path = [config.services.tailscale.package pkgs.coreutils];
  script = ''
    for _ in $(seq 60); do
      if tailscale serve --bg --https=3443 http://127.0.0.1:${config.services.librechat.env.PORT}; then
        exit 0
      fi
      sleep 5
    done
    echo "tailscale serve failed (logged in? HTTPS certificates enabled for the tailnet?)" >&2
    exit 1
  '';
};
```

Make 3443 an option if you take this, add it to R1's assertion, and point
the ai-client bookmark at
`https://${name}.${self.tailnet.domain}:3443`. LibreChat's cookies aren't
`Secure` today (`NODE_ENV` unset), so they work on both origins.

Interim alternative with no server change:
`Preferences."dom.securecontext.allowlist" = {Value = "<aiHost>,<aiHost>.<tailnet>"; Status = "default";}`.
It treats **every** HTTP port on those hosts as a secure context, so it is
broader than serving HTTPS.

### R7 · low · Fewer phone-home paths (remote improvements, sponsored content, recommendations)

Trade-off: none. These features don't serve you.

`firefox.nix` policies:

```nix
# Remote pref/feature rollouts between updates: the Nix pin is the update path.
DisableRemoteImprovements = true; # Fx 148
FirefoxHome = {
  SponsoredTopSites = false;
  SponsoredStories = false;
};
UserMessaging = {
  ExtensionRecommendations = false;
  FeatureRecommendations = false;
  MoreFromMozilla = false;
  SkipOnboarding = true;
};
```

### R8 · low · Make the security-relevant extensions policy-installed

Trade-off: uBlock and KeePassXC-Browser can't be removed or disabled from
the UI, and AMO can't update them past the flake pin. Updates then come
only with `nix flake update` (uBlock's filter lists still update on their
own).

`firefox.nix`: install them like the untrusted VM does, and drop the two
from `extensions.packages` so each is installed only once:

```nix
ExtensionSettings = let
  addons = inputs.firefox-addons.packages.${pkgs.stdenv.hostPlatform.system};
  xpi = a: "file://${a}/share/mozilla/extensions/{ec8030f7-c20a-464f-9b0e-13a3a9e97384}/${a.addonId}.xpi";
  force = a: {
    ${a.addonId} = {
      installation_mode = "force_installed";
      install_url = xpi a;
      updates_disabled = true;
    };
  };
in
  force addons.ublock-origin // force addons.keepassxc-browser;
```

(`addonId` is a passthru on the firefox-addons packages:
`uBlock0@raymondhill.net`, `keepassxc-browser@keepassxc.org`. Check the
`.xpi` path in the store before applying; the VM uses the same layout.)
The stricter variant adds `"*".installation_mode = "blocked"` and installs
all five through policy. That blocks ad-hoc installs, so it's a judgment
call.

For the three that stay as home-manager sideloads,
`profiles.${user}.settings."extensions.autoDisableScopes" = 0;` enables
newly added ones automatically.

### R9 · low · Lock Firefox's DoH off

Trade-off: TRR can't be turned on from Settings. Today it is off but
unlocked.

```nix
DNSOverHTTPS = {
  Enabled = false;
  Locked = true; # tailnet names and `captive` need system DNS
};
```

### R10 · low · `captive`: no HTTPS-Only stop on the portal probe page

Trade-off: `http://neverssl.com` always loads over HTTP, which is its whole
purpose.

`modules/nixos/features/dns.nix`: bind the URL once and reuse it:

```nix
captiveUrl = "http://neverssl.com"; # in the let; the script uses url=''${1:-${captiveUrl}}
# …
programs.firefox.policies.HttpAllowlist =
  lib.mkIf (nm.enable && config.programs.firefox.enable) [captiveUrl];
```

### R11 · nice-to-have · Global Privacy Control

```nix
Preferences."privacy.globalprivacycontrol.enabled" = {
  Value = true;
  Status = "default";
};
```

No breakage; a legal opt-out signal where it is honoured.

### R12 · nice-to-have · Fewer speculative connections (privacy + hotspot data)

Trade-off: a few ms slower first loads.

```nix
NetworkPrediction = false; # DNS prefetch
Preferences = {
  "network.prefetch-next" = { Value = false; Status = "default"; };
  "network.http.speculative-parallel-limit" = { Value = 0; Status = "default"; };
  "browser.urlbar.speculativeConnect.enabled" = { Value = false; Status = "default"; };
  "browser.places.speculativeConnect.enabled" = { Value = false; Status = "default"; };
};
```

### R13 · nice-to-have · WebRTC: only the default-route address once camera/mic is granted

Trade-off: rare call setups that need a secondary interface fail over to
TURN.

```nix
Preferences."media.peerconnection.ice.default_address_only" = {
  Value = true;
  Status = "default";
};
```

### R14 · nice-to-have · Declare the ETP category and the AI features

- If the profile is on Strict (4.1 suggests it is):
  `EnableTrackingProtection = { Value = true; Category = "strict"; BaselineExceptions = true; ConvenienceExceptions = false; };`
  (`Category` locks the category in the UI. `BaselineExceptions` (Fx 145)
  keeps Mozilla's fixes for major-site breakage.) If you're on Standard,
  declare `Category = "standard"` instead, or leave it unset.
- AI: `AIControls = { Default.Value = "blocked"; Translations.Value = "available"; };`
  (Fx 149+; translations run on-device), or point the sidebar at LibreChat:
  `Preferences."browser.ml.chat.provider" = { Value = "<LibreChat URL from R5/R6>"; Status = "default"; };`.

## 7. What Nix doesn't manage (runtime state)

Lives in the profile, persisted by impermanence (`~/.mozilla`), and
overridable in the UI:

- ETP category (Standard/Strict/Custom), per-site ETP exceptions, BTP's
  classification and user-activation store.
- HTTPS-Only on/off (`"enabled"` is only a default) and every click-through
  exception.
- Saved logins (`logins.json`/`key4.db`), primary password, form history,
  autofill entries.
- Firefox Sync sign-in and what it syncs (Sync can also pull prefs from
  another device).
- Extension settings (uBlock filter lists and "My filters", KeePassXC
  connection keys, MAC site→container assignments, TST tree state).
  home-manager writes only `containers.json` (forced) and the extension
  files.
- Permissions granted in the UI (camera, mic, notifications), cookie
  exceptions added through "Manage Exceptions".
- Widevine/OpenH264 plugin downloads.

Checks for the user (in the browser; agents must not read the profile):

1. `about:policies`: after a deploy, every policy above shows as Active
   with no errors.
2. `about:preferences#privacy`: note the ETP category, so R14 declares what
   you actually use.
3. `about:logins`: anything saved? Move it to KeePassXC before R2.
4. `about:addons`: all five extensions enabled; no unexpected ones.

## 8. Sources

- Policy templates: <https://github.com/mozilla/policy-templates/blob/master/docs/index.md>
  (Cookies, HttpsOnlyMode, HttpAllowlist, EnableTrackingProtection,
  DNSOverHTTPS, PasswordManagerEnabled, OfferToSaveLogins,
  AutofillCreditCardEnabled, ExtensionSettings, ExtensionUpdate,
  DisableRemoteImprovements, FirefoxHome, UserMessaging, NetworkPrediction,
  EncryptedMediaExtensions, AIControls, ManagedBookmarks, Preferences
  prefixes).
- Firefox source (mozilla-firefox/firefox main, 163.0a1):
  `dom/security/nsHTTPSOnlyUtils.cpp` (`LoopbackOrLocalException`,
  HTTPS-First's `UnknownPublicSuffixException`), `netwerk/dns/DNS.cpp`
  (`IsIPAddrLocal`), `dom/security/nsMixedContentBlocker.cpp`
  (`dom.securecontext.allowlist`),
  `toolkit/components/antitracking/bouncetrackingprotection/`
  (`nsIBounceTrackingProtection.idl` modes, `BounceTrackingAllowList`,
  `RecordStatefulBounces`), `modules/libpref/init/StaticPrefList.yaml`
  (BTP mode 3 on release, grace period 3600 s, activation lifetime 45 d),
  `browser/app/profile/firefox.js` (`cookieBehavior = 5`; Strict features
  include `btp`), `browser/components/enterprisepolicies/Policies.sys.mjs`.
- Public Suffix List: `ts.net`, `*.c.ts.net` (Tailscale).
- home-manager `modules/programs/firefox/mkFirefoxModule.nix` (profile
  extension sideloading, `autoDisableScopes` note).
