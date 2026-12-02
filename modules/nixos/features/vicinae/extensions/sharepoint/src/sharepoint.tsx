// "SharePoint" (frame 1A): whatever needs you first, then the offline copies,
// mounts, backups and libraries; typing also searches file names in the
// libraries (the nightly index). Every action calls the `sharepoint` CLI.
import {
	Action,
	ActionPanel,
	Alert,
	Clipboard,
	Color,
	confirmAlert,
	Icon,
	List,
	open,
	showToast,
	Toast,
} from "@vicinae/api";
import { type ReactNode, useEffect, useState } from "react";
import { BackupsView } from "./backups";
import { Connect } from "./connect";
import {
	ago,
	bytes,
	type Copy,
	cacheTotal,
	coreAct,
	errorText,
	type Hit,
	linkOf,
	run,
	type Status,
	searchIndex,
	signIn,
	splitSource,
	status,
} from "./lib";
import { CacheView, FolderBrowser, LinkActions, shortcut, withToast } from "./ui";

type Problem = { key: string; title: string; subtitle: string; fix: ReactNode; detail?: string };

const signInAction = (title = "Sign In Again") => (
	<Action
		title={title}
		icon={Icon.Key}
		onAction={() =>
			withToast("Opening the Microsoft sign-in…", async () => {
				await signIn();
				return "Finish signing in in the browser";
			})
		}
	/>
);

// While copies are paused (metered link) a plain `sharepoint sync` would be
// skipped by the unit's pause check: go past it once, as the notification's
// "Copy now anyway" does, for this one copy.
const syncAction = (name: string, reload: () => void, paused = false) => (
	<Action
		title={paused ? "Copy Again Now (Past the Pause)" : "Copy Again Now"}
		icon={Icon.ArrowClockwise}
		shortcut={shortcut("r")}
		onAction={async () => {
			await withToast(`Copying ${name}…`, async () => {
				if (paused) await coreAct("once", `copy:${name}`);
				else await run(["sync", name]);
				return paused ? `Copying ${name} now, though copies are paused` : `Copying ${name} in the background`;
			});
			reload();
		}}
	/>
);

function problems(s: Status, reload: () => void, openBackups: ReactNode): Problem[] {
	const out: Problem[] = [];
	// One sign-in serves every library: one row, however many it stops.
	const signedOut = Object.entries(s.remotes).filter(([, v]) => v.state === "signin");
	if (signedOut.length > 0) {
		const since = signedOut.map(([, v]) => v.checked).sort()[0] ?? null;
		out.push({
			key: "signin",
			title: "Sign in to SharePoint again",
			subtitle: `${signedOut.map(([r]) => r).join(", ")} · since ${ago(since)}`,
			fix: signInAction(),
		});
	}
	for (const [r, v] of Object.entries(s.remotes)) {
		if (v.state === "error")
			out.push({
				key: `error:${r}`,
				title: `${r}: can't be reached`,
				subtitle: v.error ?? "error",
				fix: (
					<Action
						title="Check Again"
						icon={Icon.ArrowClockwise}
						onAction={async () => {
							await withToast(`Checking ${r}…`, () => run(["check"]).then(() => "Every library answers"));
							reload();
						}}
					/>
				),
			});
	}
	for (const [n, c] of Object.entries(s.copies)) {
		if (c.state !== "failed" || c.error_class === "signin") continue; // sign-in lives on the remote
		const guard = c.error_class === "delete-guard";
		out.push({
			key: `copy:${n}`,
			title: guard ? `${n} stopped itself: ${c.deleted} files would be deleted` : `${n} failed`,
			subtitle: `${c.error_class ?? "error"}, last good ${ago(c.last_ok)}`,
			detail: c.error ?? undefined,
			fix: guard ? (
				<Action
					title="Copy Anyway"
					icon={Icon.ArrowClockwise}
					onAction={async () => {
						const ok = await confirmAlert({
							title: `Copy ${n} past the delete guard?`,
							message: "Files removed or renamed on SharePoint are removed here too (set aside first, kept 30 days).",
							primaryAction: { title: "Copy Anyway", style: Alert.ActionStyle.Destructive },
						});
						if (ok) await withToast(`Copying ${n}…`, () => coreAct("force", `delete-guard:${n}`).then(() => `Copying ${n}`));
						reload();
					}}
				/>
			) : (
				syncAction(n, reload, s.paused)
			),
		});
	}
	for (const [n, b] of Object.entries(s.backups)) {
		const used = b.bytes_current + b.bytes_versions;
		const full = b.budget_bytes ? used / b.budget_bytes : 0;
		if (b.state === "failed" || full >= 0.8)
			out.push({
				key: `backup:${n}`,
				title: b.state === "failed" ? `Backup ${n} failed` : `Backup ${n} nearly full`,
				subtitle: b.state === "failed" ? (b.error_class ?? "error") : `${Math.round(full * 100)}% of its budget`,
				detail: b.error ?? undefined,
				fix: openBackups,
			});
	}
	if (s.paused && (s.paused_by ?? "metered") === "metered")
		out.push({
			key: "paused",
			title: "Copying paused on a metered link",
			subtitle: "copies wait for an unmetered link",
			fix: (
				<Action
					title="Copy Now Anyway"
					icon={Icon.ArrowClockwise}
					onAction={() => withToast("Copying…", () => coreAct("force-all", "paused").then(() => "Copying all now"))}
				/>
			),
		});
	return out;
}

function copyLabel(c: Copy): { text: string; color?: Color } {
	switch (c.state) {
		case "running":
			return { text: "copying now", color: Color.Blue };
		case "failed":
			return { text: `failed, ${ago(c.last_ok)}`, color: Color.Red };
		case "paused":
			return { text: `on hold, ${ago(c.last_ok)}`, color: Color.Orange };
		case "never":
			return { text: "not copied yet" };
		default:
			return { text: ago(c.last_ok) };
	}
}

// `sharepoint where <dir>`: the copy's SharePoint address, computed by the core.
async function whereLink(dir: string): Promise<string | null> {
	return (JSON.parse(await run(["where", dir])) as { web_url: string | null }).web_url;
}

function CopyItem(props: { name: string; c: Copy; s: Status; reload: () => void; common: ReactNode }): ReactNode {
	const { name, c, s } = props;
	const [remote, path] = splitSource(c.source);
	const label = copyLabel(c);
	const web = (f: (url: string) => Promise<void>) => async () => {
		const url = await whereLink(c.dir).catch(() => null);
		if (url) await f(url);
		else await showToast({ style: Toast.Style.Failure, title: `No SharePoint address known for ${remote}` });
	};
	return (
		<List.Item
			title={name}
			subtitle={`${c.kind === "adhoc" ? "ad hoc" : "nix"} · ${remote} › ${path}`}
			keywords={[remote, path]}
			icon={Icon.Folder}
			accessories={[{ text: label.color ? { value: label.text, color: label.color } : label.text }]}
			detail={
				<List.Item.Detail
					metadata={
						<List.Item.Detail.Metadata>
							<List.Item.Detail.Metadata.Label title="State" text={label.text} />
							<List.Item.Detail.Metadata.Label title="On this PC" text={c.dir} />
							<List.Item.Detail.Metadata.Label title="On SharePoint" text={`${remote} › ${path}`} />
							<List.Item.Detail.Metadata.Label title="Kind" text={c.kind === "adhoc" ? "ad hoc" : "host config (nix)"} />
							<List.Item.Detail.Metadata.Separator />
							<List.Item.Detail.Metadata.Label title="Last good copy" text={c.last_ok ? `${ago(c.last_ok)}, ${c.last_ok.slice(0, 16).replace("T", " ")}` : "never"} />
							<List.Item.Detail.Metadata.Label title="Last run" text={`${c.transferred} copied (${bytes(c.bytes)}), ${c.deleted} removed, ${c.duration_s} s`} />
							{c.edits_set_aside > 0 && (
								<List.Item.Detail.Metadata.Label title="Local edits set aside" text={String(c.edits_set_aside)} />
							)}
							{c.error && <List.Item.Detail.Metadata.Label title="Error" text={c.error} />}
							<List.Item.Detail.Metadata.Separator />
							<List.Item.Detail.Metadata.Label title="Note" text="One-way copy: edits made here are replaced at the next copy. Change files on SharePoint or in Teams." />
						</List.Item.Detail.Metadata>
					}
				/>
			}
			actions={
				<ActionPanel>
					<ActionPanel.Section>
						<Action.Open title="Open Folder" target={c.dir} icon={Icon.Folder} />
						<Action title="Open on SharePoint" icon={Icon.Globe01} shortcut={shortcut("o")} onAction={web(open)} />
						<Action title="Copy Link" icon={Icon.Link} shortcut={shortcut("l")} onAction={web((u) => Clipboard.copy(u))} />
						{syncAction(name, props.reload, s.paused)}
						{s.remotes[remote]?.state === "signin" && signInAction()}
						{c.kind === "adhoc" && (
							<Action
								title="Stop Keeping Offline"
								icon={Icon.Stop}
								style="destructive"
								onAction={async () => {
									const ok = await confirmAlert({
										title: `Stop keeping ${name} offline?`,
										message: `Its files stay in ${c.dir}; they just stop being updated.`,
										primaryAction: { title: "Stop", style: Alert.ActionStyle.Destructive },
									});
									if (!ok) return;
									await withToast(`Stopping ${name}…`, async () => {
										await run(["uncopy", name]);
										return `${name} stopped; its files stay`;
									});
									props.reload();
								}}
							/>
						)}
					</ActionPanel.Section>
					{props.common}
				</ActionPanel>
			}
		/>
	);
}

export default function Command(): ReactNode {
	const [s, setS] = useState<Status | null>(null);
	const [error, setError] = useState<string | null>(null);
	const [cache, setCache] = useState<number | null>(null);
	const [query, setQuery] = useState("");
	const [hits, setHits] = useState<Hit[]>([]);

	const reload = () => {
		status().then(
			(st) => {
				setS(st);
				setError(null);
			},
			(e) => setError(errorText(e)),
		);
		cacheTotal().then(setCache);
	};
	useEffect(reload, []);
	useEffect(() => {
		if (query.trim().length < 2) return setHits([]);
		searchIndex(query.trim()).then(setHits, () => setHits([]));
	}, [query]);

	const q = query.trim().toLowerCase();
	const match = (...xs: (string | null | undefined)[]) => !q || xs.some((x) => x?.toLowerCase().includes(q));

	const common = (
		<ActionPanel.Section>
			<Action title="Refresh" icon={Icon.ArrowClockwise} shortcut={{ modifiers: ["ctrl", "shift"], key: "r" }} onAction={reload} />
			<Action.Push title="Show Cache" icon={Icon.HardDrive} target={<CacheView total={cache} />} />
			<Action.Push title="Connect a Library" icon={Icon.Plus} target={<Connect />} />
		</ActionPanel.Section>
	);
	const openBackups = <Action.Push title="Open Backups" icon={Icon.HardDrive} target={<BackupsView />} />;

	if (!s)
		return (
			<List isLoading={!error}>
				{error && (
					<List.EmptyView
						title="Couldn't read the SharePoint status"
						description={error}
						icon={Icon.Warning}
						actions={<ActionPanel>{common}</ActionPanel>}
					/>
				)}
			</List>
		);

	const issues = problems(s, reload, openBackups).filter((p) => match(p.title, p.subtitle));
	const copies = Object.entries(s.copies)
		.filter(([n, c]) => match(n, c.source))
		.sort(([a], [b]) => a.localeCompare(b));
	const mounts = Object.entries(s.mounts).filter(([n]) => match(n));
	const libs = Object.entries(s.libraries).filter(([r, l]) => match(r, l.site, l.library));
	const backups = Object.values(s.backups);
	const used = backups.reduce((n, b) => n + b.bytes_current + b.bytes_versions, 0);
	const budget = backups.reduce((n, b) => n + (b.budget_bytes ?? 0), 0);
	const lastBackup = backups.map((b) => b.last_ok).sort().pop() ?? null;

	return (
		<List
			isShowingDetail={copies.length > 0 && hits.length === 0}
			onSearchTextChange={setQuery}
			throttle
			searchBarPlaceholder="Search copies, libraries and files"
			navigationTitle={`SharePoint · cache ${cache === null ? "?" : bytes(cache)}`}
		>
			<List.EmptyView
				title={q ? "Nothing matches" : "No library connected yet"}
				icon={Icon.Cloud}
				actions={<ActionPanel>{common}</ActionPanel>}
			/>
			{issues.length > 0 && (
				<List.Section title="Needs you">
					{issues.map((p) => (
						<List.Item
							key={p.key}
							title={p.title}
							subtitle={p.subtitle}
							icon={{ source: Icon.Warning, tintColor: Color.Orange }}
							detail={p.detail && <List.Item.Detail markdown={p.detail} />}
							actions={
								<ActionPanel>
									<ActionPanel.Section>{p.fix}</ActionPanel.Section>
									{common}
								</ActionPanel>
							}
						/>
					))}
				</List.Section>
			)}
			{copies.length > 0 && (
				<List.Section title="Offline copies">
					{copies.map(([n, c]) => (
						<CopyItem key={n} name={n} c={c} s={s} reload={reload} common={common} />
					))}
				</List.Section>
			)}
			{mounts.length > 0 && (
				<List.Section title="Mounts" subtitle="files download when opened">
					{mounts.map(([n, state]) => (
						<List.Item
							key={n}
							title={n}
							subtitle={`${s.mount_dir}/${n}`}
							icon={Icon.HardDrive}
							accessories={[{ text: state === "active" ? "mounted" : { value: "not mounted", color: Color.Orange } }]}
							actions={
								<ActionPanel>
									<ActionPanel.Section>
										<Action.Open title="Open Folder" target={`${s.mount_dir}/${n}`} icon={Icon.Folder} />
										<LinkActions url={linkOf(s, n, "")} />
									</ActionPanel.Section>
									{common}
								</ActionPanel>
							}
						/>
					))}
				</List.Section>
			)}
			{backups.length > 0 && match("backups") && (
				<List.Section title="Backups, whole libraries">
					<List.Item
						title={Object.keys(s.backups).join(", ")}
						subtitle={`last ${ago(lastBackup)}`}
						icon={Icon.HardDrive}
						accessories={[{ text: budget ? `${bytes(used)} of ${bytes(budget)}` : bytes(used) }]}
						actions={
							<ActionPanel>
								<ActionPanel.Section>{openBackups}</ActionPanel.Section>
								{common}
							</ActionPanel>
						}
					/>
				</List.Section>
			)}
			{libs.length > 0 && (
				<List.Section title="Libraries, browsed online">
					{libs.map(([r, l]) => {
						const st = s.remotes[r]?.state;
						return (
							<List.Item
								key={r}
								title={l.library}
								subtitle={`${l.site} · ${r}`}
								icon={Icon.Cloud}
								accessories={[
									{
										text:
											st === "signin"
												? { value: "signed out", color: Color.Red }
												: st === "error"
													? { value: "error", color: Color.Red }
													: "connected",
									},
								]}
								actions={
									<ActionPanel>
										<ActionPanel.Section>
											<Action.Push title="Browse" icon={Icon.Folder} target={<FolderBrowser remote={r} />} />
											{s.mounts[r] !== "active" && (
												<Action
													title="Mount in the File Manager"
													icon={Icon.HardDrive}
													onAction={async () => {
														await withToast(`Mounting ${r}…`, () => run(["mount", r]).then((o) => o.trim() || "Mounted"));
														reload();
													}}
												/>
											)}
											<LinkActions url={l.web_url} />
											{st === "signin" && signInAction()}
										</ActionPanel.Section>
										{common}
									</ActionPanel>
								}
							/>
						);
					})}
				</List.Section>
			)}
			{hits.length > 0 && (
				<List.Section title="Files in the libraries" subtitle={hits.length >= 50 ? "first 50" : undefined}>
					{hits.map((h) => (
						<List.Item
							key={`${h.remote}:${h.path}`}
							title={h.path.split("/").pop() ?? h.path}
							subtitle={[h.remote, ...h.path.split("/").slice(0, -1)].join(" › ")}
							icon={Icon.BlankDocument}
							actions={
								<ActionPanel>
									<ActionPanel.Section>
										<LinkActions url={linkOf(s, h.remote, h.path)} />
									</ActionPanel.Section>
									{common}
								</ActionPanel>
							}
						/>
					))}
				</List.Section>
			)}
		</List>
	);
}
