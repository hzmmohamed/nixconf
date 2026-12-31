// OpenCode 2 server plugin: the same pushes as Claude's hooks, through
// agent-notify (agent-common.nix): "OpenCode needs input - <project>" for an
// approval or a question, "OpenCode done - <project>" when a top-level
// session that ran a while goes idle (agent-notify owns the threshold).
// agent-notify takes Claude-style hook JSON on stdin and picks the project
// label (repo · branch) from `cwd`.
// Spec: docs/plans/2026-11-17-opencode-integration.md §7.6. Never throws.
import { Plugin } from "@opencode/plugin"

const AGENT_NOTIFY = "@agentNotify@"

export default Plugin.define({
  id: "agent-notify",
  async setup(ctx) {
    const dir = ctx.location.directory
    const controller = new AbortController()
    const busySince = new Map<string, number>()

    const notify = (hook: Record<string, unknown>) => {
      try {
        const p = Bun.spawn([AGENT_NOTIFY], { stdin: "pipe", stdout: "ignore", stderr: "ignore" })
        p.stdin.write(JSON.stringify({ agent: "OpenCode", cwd: dir, ...hook }))
        p.stdin.end()
      } catch {}
    }
    // Subagent sessions report to their parent, not to the user.
    const topLevel = async (sessionID: string) => {
      try {
        const s: any = await ctx.session.get({ sessionID })
        return !s?.parentID
      } catch {
        return true
      }
    }

    void (async () => {
      try {
        const events = ctx.event.subscribe({
          types: ["permission.asked", "form.created", "session.status"],
          signal: controller.signal,
        })
        for await (const e of events as AsyncIterable<any>) {
          // Every loaded location sees the whole stream: keep our own.
          if (e.location?.directory && e.location.directory !== dir) continue
          const d = e.data ?? {}
          if (e.type === "session.status") {
            // busy → (retry →) idle: one turn.
            const t = d.status?.type
            if (t === "busy" && !busySince.has(d.sessionID)) busySince.set(d.sessionID, Date.now())
            if (t !== "idle") continue
            const since = busySince.get(d.sessionID)
            busySince.delete(d.sessionID)
            // agent-notify drops turns shorter than its notifyDoneAfter.
            if (since !== undefined && (await topLevel(d.sessionID)))
              notify({ hook_event_name: "Stop", started: Math.floor(since / 1000) })
          } else if (e.type === "permission.asked") {
            // A subagent's approval waits on the user too.
            const what = d.message ?? [d.action, ...(d.resources ?? [])].filter(Boolean).join(" ")
            notify({ hook_event_name: "Notification", message: `Approve ${what}`.slice(0, 200) })
          } else if (e.type === "form.created") {
            notify({ hook_event_name: "Notification", message: d.form?.title || "OpenCode has a question" })
          }
        }
      } catch {}
    })()
    return () => controller.abort()
  },
})
