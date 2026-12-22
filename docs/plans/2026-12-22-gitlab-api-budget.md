# gitlab.com API budget (2026-12-22)

## Problem

gitlab.com's free plan allows each user 100 API requests per minute
(`burst_traffic_per_user_free_plan`), counted per user across every token.
`glab api -i user` showed `Ratelimit-Observed` at 91–94 late in each minute
while no one was using GitLab by hand. RouteLab's `release-codebuild` job
needs CodeBuild to register a runner as the user who authorised the
CodeConnections link, and that registration failed twice ("API limit reached
error from GitLab while creating runner"). The RouteLab side is moving that
link to a bot user (routelab-monorepo MR !457).

## Measurement (butternut, local process sampling, no extra API calls)

All `glab` processes were sampled for 2 minutes: 179 calls, **178 from the
T3 Code server**, 1 from an agent, and none from an IDE. That is ~89/min.

| Call family | in 2 min |
|---|---|
| `api graphql` (POST) | 70 |
| MR detail `merge_requests/N?include_diverged_commits_count=true` (!456, !458: ~every 12 s each) | 22 |
| Linked issues #115–#121, ~6–9 calls per issue read (iids, notes ×2, label events, related MRs, closed_by, award_emoji) | ~49 |
| `api user` | 9 |
| `mr list --source-branch <b> --all` (one per thread branch) | ~14 |
| One-off reads of older MRs (startup backfill) | ~15 |

The one long-lived connection to gitlab.com belongs to root (most likely
`gitlab-runner`, `check_interval = 3`). It authenticates with the runner
token, so it should not count against the user's budget (not verified).

## Why T3 Code uses so much

Source: `~/experiments/t3code` at b3803e53f3. The file:line references come
from a read-only trace of that source.

1. **Summary reads skip the cache.** `getChangeRequestSummary`
   (`packages/source-control-gitlab/src/server/GitLabPullRequestProvider.ts:374-391`)
   calls `cli.getMergeRequestDetail` directly instead of going through the
   provider's 60 s cache (`:101`, `:133-143`). Preview (`:368-372`) and
   activity (`:447`) are uncached too. One detail read is 1 REST call plus
   about 4 GraphQL calls: label permission (every time), pipeline stages,
   and maintainer-edits or source-branch
   (`GitLabPullRequestCli.ts:2455-2504`, `:1679-1698`, `:2061-2077`).
2. **Each turn end clears every cache.** `refreshAfterTurn` →
   `refreshProjectState` (`apps/server/src/pullRequest/PullRequestService.ts:4510-4619`)
   clears all provider and project caches, then tells clients to refresh, and
   every client re-reads the PRs it shows. With ~10 agent threads active, the
   caches rarely survive, so call volume grows with agent activity.
3. **The PR sync loop** (`apps/server/src/orchestration-v2/PullRequestSyncReactor.ts:1031-1035`)
   reads the summary of every open linked MR on unsettled threads every
   minute, and every 5 minutes once an MR has been quiet for 30 minutes.
   It runs with no client connected.
4. **Issue reads** (`GitLabIssueTracker.ts:492-560`) cost ~9 calls, and each
   one asks for `user` with no cache (`:265-281`). They are marked
   interactive, so they never honour the rate-limit pause
   (`apps/server/src/issue/IssueService.ts:96`).
5. **No header-based backoff.** GitLab responses carry `RateLimit-Remaining`
   and `RateLimit-Reset`, but T3 reads neither. It detects a 429 only from
   glab's stderr text (`apps/server/src/vcs/VcsProcess.ts:209-217`), then
   pauses 30 s, doubling to 15 min (`packages/source-control-core/src/server/SourceControlRateLimit.ts`).
6. **Caches are keyed per worktree.** They key on cwd/workspaceRoot, so
   threads in different worktrees that point at the same MR do not share
   results.

None of these intervals is configurable. `backgroundActivity` in
`~/.t3/userdata/settings.json` only gates git fetch and `mr list`.
`watch_pull_request` is cheap: one GraphQL fingerprint per MR every 2 min.

## Done in nixconf (branch fix/gitlab-api-budget)

- **glab budget guard** (`modules/nixos/features/agent-common/glab-budget.sh`,
  option `preferences.agents.glabBudget.perMinute`, default 60).
  - Every `glab` call on the machine is counted in a sliding 60 s window,
    under a lock.
  - Calls without a terminal (T3, agents) are refused once the window holds
    60. The refusal prints `HTTP 429 Too Many Requests (local glab budget …)`,
    so T3 classifies it as rate-limited and backs off.
  - Terminal calls are counted but never refused.
  - `glab-budget` prints the current window.
  - Limits: it counts invocations, not HTTP requests, and sees only one
    machine. Isolated T3 projects (`agent-t3code/_isolation.nix`) use plain
    `pkgs.glab` with their own logins and are not guarded.
- **Agent guidelines**, new section "Forge API budget": use
  `watch_pull_request` instead of polling loops; poll at most every 2 min;
  back off on a 429.

## Proposed fixes in T3 Code (upstream)

In order of impact:

1. Route summary, preview and activity reads through the provider's TTL
   cache, and key that cache by (host, project, MR), not by cwd.
2. At turn end, invalidate only the PRs whose branch the turn pushed, not
   every cache. Debounce the refresh sent to clients.
3. Cache `user` per host and account (10 min), the way the PR viewer lookup
   is cached. Fetch label permission and other per-project capabilities once
   per project, not on every detail read.
4. Read `RateLimit-Remaining`/`RateLimit-Reset` (`glab api -i`, or the
   GraphQL response headers). Throttle background work before the limit is
   hit, not after a 429. Make issue reads honour the pause.
5. Add a background-activity setting for the PR sync interval, so
   `battery-saver` also slows forge polling.

## Not recommended

- **A second token for the same user.** gitlab.com counts the limit per
  user, so a second token draws on the same 100/min.
- **A bot user for T3.** It would get its own budget, but T3's MR actions
  would then show as the bot. Revisit only if the guard and the upstream
  fixes are not enough.

## Things only the user can do

- Deploy butternut (and the other agent hosts) to get the guard.
- Settle or archive threads whose MRs are merged, and unlink issues you no
  longer need shown. Both reduce polling at once, without a deploy.
