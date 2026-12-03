// "SharePoint" (frames 1A, 7A, 11B): whatever needs you first, then the
// offline copies, mounts, backups and libraries, grouped by project when
// there are projects. A pasted SharePoint link (or one on the clipboard)
// is looked up once and lands on the local file; typing a name also
// searches SharePoint and the nightly index. Every action calls the
// `sharepoint` CLI.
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
import { type ReactNode, useEffect, useRef, useState } from "react";
import { BackupsView } from "./backups";
import { Connect } from "./connect";
import {
	ago,
	bytes,
	CommandError,
	type Copy,
	cacheTotal,
	coreAct,
	type Entry,
	errorText,
	type Hit,
	isSharePointLink,
	type Library,
	linkOf,
	listFolder,
	type OpenInfo,
	openLink,
	run,
	type SearchHit,
	type Sent,
	type Status,
	search,
	searchIndex,
	sent,
	signIn,
	splitSource,
	status,
	type Waiting,
	when,
	type Writable,
	writable,
	writeCheck,
} from "./lib";
import { AddProject } from "./add-project";
import { SentView } from "./sent";
import { CacheView, FolderBrowser, FoundActions, FoundDetail, LinkActions, shortcut, withToast } from "./ui";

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

// ------------------------------------------------------------ a pasted link (7A)

type Looked = { code: number; info?: OpenInfo; error?: string };
type Lookups = Map<string, Looked>;

// `open <link> --json`, once per link while the command is open.
function useLookup(text: string, cache: Lookups): [Looked | null, (x: Looked) => void] {
	const [r, setR] = useState<Looked | null>(cache.get(text) ?? null);
	useEffect(() => {
		const hit = cache.get(text);
		if (hit) return setR(hit);
		setR(null);
		let live = true;
		openLink(text)
			.then(
				({ code, info }): Looked => ({ code, info }),
				(e): Looked => ({ code: e instanceof CommandError && e.code !== null ? e.code : 1, error: errorText(e) }),
			)
			.then((x) => {
				cache.set(text, x);
				if (live) setR(x);
			});
		return () => {
			live = false;
		};
	}, [text]);
	return [
		r,
		(x) => {
			cache.set(text, x);
			setR(x);
		},
	];
}

const folderOf = (info: OpenInfo) =>
	info.kind === "folder" ? (info.rel ?? "") : (info.rel ?? "").split("/").slice(0, -1).join("/");

// The other items of the file's folder (a folder link: its contents).
function SameFolder(props: { info: OpenInfo; s: Status; common: ReactNode }): ReactNode {
	const { info, s } = props;
	const remote = info.remote ?? "";
	const folder = folderOf(info);
	const [entries, setEntries] = useState<Entry[]>([]);
	useEffect(() => {
		listFolder(remote, folder).then(setEntries, () => setEntries([]));
	}, [remote, folder]);
	const mount = s.mount_paths?.[remote] ?? null;
	const others = entries.filter((e) => info.kind === "folder" || e.Name !== info.name);
	if (others.length === 0) return null;
	return (
		<List.Section title={info.kind === "folder" ? "In this folder" : "Same folder"}>
			{others.map((e) => {
				const rel = [folder, e.Name].filter(Boolean).join("/");
				const sib: OpenInfo = {
					...info,
					kind: e.IsDir ? "folder" : "file",
					name: e.Name,
					rel,
					local: mount ? `${mount}/${rel}` : null,
					copies: [],
					web_url: linkOf(s, remote, rel),
					versions_url: null,
					modified: e.ModTime,
					modified_by: null,
					size: e.IsDir ? null : e.Size,
				};
				return (
					<List.Item
						key={e.Path}
						title={e.Name}
						icon={e.IsDir ? Icon.Folder : Icon.BlankDocument}
						accessories={[{ text: when(e.ModTime) }]}
						detail={<FoundDetail info={sib} />}
						actions={
							<ActionPanel>
								<ActionPanel.Section>
									<FoundActions info={sib} s={s} />
								</ActionPanel.Section>
								{props.common}
							</ActionPanel>
						}
					/>
				);
			})}
		</List.Section>
	);
}

// What a link points at: the item, or why not (not connected, no access,
// no sign-in), and the actions of frame 7A.
function LinkSections(props: {
	text: string;
	title: string;
	note: string;
	s: Status;
	cache: Lookups;
	reload: () => void;
	common: ReactNode;
	sameFolder?: boolean;
}): ReactNode {
	const { text, s } = props;
	const [r, set] = useLookup(text, props.cache);
	// The core says whether agents may write there (the one item shown).
	const [agents, setAgents] = useState<string | undefined>();
	const found = r?.code === 0 ? r.info : undefined;
	useEffect(() => {
		setAgents(undefined);
		if (!found?.remote) return;
		writeCheck(found.remote, found.rel ?? "", found.kind === "folder").then(
			(c) => setAgents(c.allowed ? "may write" : "read only"),
			() => setAgents(undefined),
		);
	}, [found?.remote, found?.rel]);
	const browser = (url: string) => <Action.OpenInBrowser title="Open in Browser" url={url} shortcut={shortcut("o")} />;
	const wrap = (item: ReactNode, extra?: ReactNode) => (
		<>
			<List.Section title={props.title}>{item}</List.Section>
			{extra}
		</>
	);
	if (!r)
		return wrap(<List.Item title="Looking up the link…" subtitle={text} icon={Icon.Clock} />);
	const info = r.info;
	if (r.code === 0 && info)
		return wrap(
			<List.Item
				title={info.name ?? text}
				subtitle={info.site ?? undefined}
				icon={info.kind === "folder" ? Icon.Folder : Icon.BlankDocument}
				accessories={[{ text: info.copies.length ? "offline copy" : "on this PC" }]}
				detail={<FoundDetail info={info} agents={agents} note={props.note} />}
				actions={
					<ActionPanel>
						<ActionPanel.Section>
							<FoundActions info={info} s={s} />
						</ActionPanel.Section>
						{props.common}
					</ActionPanel>
				}
			/>,
			props.sameFolder && info.remote ? <SameFolder info={info} s={s} common={props.common} /> : null,
		);
	if (r.code === 3 && info)
		return wrap(
			<List.Item
				title={info.name ?? text}
				subtitle={info.site ?? undefined}
				icon={info.kind === "folder" ? Icon.Folder : Icon.BlankDocument}
				accessories={[{ text: { value: "not connected", color: Color.Orange } }]}
				detail={
					<FoundDetail
						info={info}
						note="Enter connects this library for browsing (read-only) and shows the file. About 5 seconds. Remove it again from Actions."
					/>
				}
				actions={
					<ActionPanel>
						<ActionPanel.Section>
							<Action
								title="Connect and Show"
								icon={Icon.Plus}
								onAction={async () => {
									let res: Looked | null = null;
									await withToast(`Connecting ${info.library ?? "the library"}…`, async () => {
										const x = await openLink(text, true);
										res = { code: x.code, info: x.info };
										return x.code === 0 ? `Connected ${info.library ?? ""}`.trim() : "Still not connected";
									});
									if (res) set(res);
									props.reload();
								}}
							/>
							{browser(info.web_url ?? text)}
						</ActionPanel.Section>
						{props.common}
					</ActionPanel>
				}
			/>,
		);
	if (r.code === 6)
		return wrap(
			<List.Item
				title="Sign in to SharePoint first"
				subtitle={r.error}
				icon={{ source: Icon.Key, tintColor: Color.Orange }}
				actions={
					<ActionPanel>
						<ActionPanel.Section>
							{signInAction("Sign In")}
							{browser(text)}
						</ActionPanel.Section>
						{props.common}
					</ActionPanel>
				}
			/>,
		);
	return wrap(
		<List.Item
			title={r.code === 4 ? "No access through this link" : "Couldn't look up the link"}
			subtitle={r.error}
			icon={{ source: Icon.Warning, tintColor: Color.Orange }}
			detail={<List.Item.Detail markdown={r.error ?? ""} />}
			actions={
				<ActionPanel>
					<ActionPanel.Section>{browser(text)}</ActionPanel.Section>
					{props.common}
				</ActionPanel>
			}
		/>,
	);
}

// A search hit's link, looked up on its own screen.
function LinkView(props: { text: string; s: Status }): ReactNode {
	const cache = useRef<Lookups>(new Map()).current;
	return (
		<List isShowingDetail navigationTitle="SharePoint">
			<LinkSections
				text={props.text}
				title="Found on SharePoint"
				note="Nothing is downloaded until you open the file."
				s={props.s}
				cache={cache}
				reload={() => undefined}
				common={null}
				sameFolder
			/>
		</List>
	);
}

// ------------------------------------------------------------ search by name (7A)

function siteOfUrl(url: string | null): string | null {
	const m = url?.match(/\/(?:sites|teams)\/([^/?#]+)/i);
	return m ? decodeURIComponent(m[1]) : null;
}

function hitInfo(h: SearchHit, s: Status): OpenInfo {
	const lib: Library | undefined = h.remote ? s.libraries[h.remote] : undefined;
	return {
		kind: /\.[A-Za-z0-9]{1,6}$/.test(h.name ?? "") ? "file" : "folder",
		name: h.name,
		remote: h.remote,
		rel: h.rel,
		local: h.local,
		web_url: h.web_url,
		versions_url: null,
		modified: h.modified,
		modified_by: h.modified_by,
		size: null,
		site: lib?.site ?? siteOfUrl(h.web_url),
		library: lib?.library ?? null,
		drive_id: h.drive_id,
		site_id: null,
		copies: [],
		connected: h.connected && !!h.local,
	};
}

function HitItem(props: { h: SearchHit; s: Status; common: ReactNode }): ReactNode {
	const { h, s } = props;
	const info = hitInfo(h, s);
	const lookUp = !!h.web_url && (
		<Action.Push title="Show" icon={Icon.MagnifyingGlass} target={<LinkView text={h.web_url} s={s} />} />
	);
	return (
		<List.Item
			title={h.name ?? "?"}
			subtitle={info.site ?? undefined}
			icon={info.kind === "folder" ? Icon.Folder : Icon.BlankDocument}
			accessories={[{ text: when(h.modified) }]}
			detail={<FoundDetail info={info} />}
			actions={
				<ActionPanel>
					<ActionPanel.Section>
						{info.local ? <FoundActions info={info} s={s} /> : lookUp}
						{!info.local && !!h.web_url && (
							<Action.OpenInBrowser title="Open in Browser" url={h.web_url} shortcut={shortcut("o")} />
						)}
					</ActionPanel.Section>
					{props.common}
				</ActionPanel>
			}
		/>
	);
}

// A file of the nightly index, where its library is mounted.
function indexInfo(h: Hit, s: Status): OpenInfo {
	const lib: Library | undefined = s.libraries[h.remote];
	const mount = s.mount_paths?.[h.remote];
	return {
		kind: "file",
		name: h.path.split("/").pop() ?? h.path,
		remote: h.remote,
		rel: h.path,
		local: mount ? `${mount}/${h.path}` : null,
		web_url: linkOf(s, h.remote, h.path),
		versions_url: null,
		modified: null,
		modified_by: null,
		size: null,
		site: lib?.site ?? null,
		library: lib?.library ?? h.remote,
		drive_id: null,
		site_id: null,
		copies: [],
		connected: true,
	};
}

// ------------------------------------------------------------ libraries

function LibraryItem(props: {
	r: string;
	l: Library;
	s: Status;
	ws: Writable[];
	inProject: boolean;
	reload: () => void;
	common: ReactNode;
}): ReactNode {
	const { r, l, s } = props;
	const st = s.remotes[r]?.state;
	const dir = s.mount_paths?.[r] ?? `${s.mount_dir}/${r}`;
	const mounted = s.mounts[r] === "active";
	const allowed = props.ws.filter((x) => x.remote === r).map((x) => x.path || "the whole library");
	return (
		<List.Item
			title={props.inProject ? l.library : `${l.site} · ${l.library}`}
			subtitle={props.inProject ? undefined : r}
			keywords={[r, l.site, l.library]}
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
			detail={
				<List.Item.Detail
					metadata={
						<List.Item.Detail.Metadata>
							<List.Item.Detail.Metadata.Label title="On this PC" text={mounted ? dir : `${dir} (not mounted)`} />
							<List.Item.Detail.Metadata.Label title="On SharePoint" text={`${l.site} › ${l.library}`} />
							<List.Item.Detail.Metadata.Label title="Agents may write" text={allowed.length ? allowed.join(", ") : "nowhere"} />
						</List.Item.Detail.Metadata>
					}
				/>
			}
			actions={
				<ActionPanel>
					<ActionPanel.Section>
						{mounted && <Action.Open title="Open Folder" target={dir} icon={Icon.Folder} />}
						<Action.Push title="Browse" icon={Icon.Folder} target={<FolderBrowser remote={r} />} />
						{!mounted && (
							<Action
								title="Mount in the File Manager"
								icon={Icon.HardDrive}
								onAction={async () => {
									await withToast(`Mounting ${r}…`, () => run(["mount", r]).then((o) => o.trim() || "Mounted"));
									props.reload();
								}}
							/>
						)}
						<LinkActions url={l.web_url} />
						{st === "signin" && signInAction()}
					</ActionPanel.Section>
					{props.common}
				</ActionPanel>
			}
		/>
	);
}

// ------------------------------------------------------------ the command

export default function Command(): ReactNode {
	const [s, setS] = useState<Status | null>(null);
	const [error, setError] = useState<string | null>(null);
	const [cache, setCache] = useState<number | null>(null);
	const [query, setQuery] = useState("");
	const [hits, setHits] = useState<Hit[]>([]);
	const [found, setFound] = useState<SearchHit[] | null>(null);
	const [searchError, setSearchError] = useState<{ code: number | null; text: string } | null>(null);
	const [ws, setWs] = useState<Writable[]>([]);
	const [journal, setJournal] = useState<(Waiting | Sent)[]>([]);
	const [clip, setClip] = useState<string | null>(null);
	const lookups = useRef<Lookups>(new Map()).current;
	const searchSeq = useRef(0);

	const reload = () => {
		status().then(
			(st) => {
				setS(st);
				setError(null);
			},
			(e) => setError(errorText(e)),
		);
		cacheTotal().then(setCache);
		writable().then(setWs, () => setWs([]));
		sent().then(setJournal, () => setJournal([]));
	};
	useEffect(reload, []);
	// The clipboard, read once: a SharePoint link on it is offered at the top.
	useEffect(() => {
		Clipboard.readText().then(
			(t) => setClip(t?.trim() || null),
			() => setClip(null),
		);
	}, []);

	const text = query.trim();
	const isLink = !!s && isSharePointLink(text, s);
	useEffect(() => {
		if (isLink || text.length < 2) return setHits([]);
		searchIndex(text).then(setHits, () => setHits([]));
	}, [text, isLink]);
	// Names of three letters or more also go to SharePoint's search (the
	// search bar is throttled; a late answer for an older text is dropped).
	useEffect(() => {
		const seq = ++searchSeq.current;
		setSearchError(null);
		if (isLink || text.length < 3) return setFound(null);
		setFound(null);
		search(text).then(
			(xs) => seq === searchSeq.current && setFound(xs),
			(e) => {
				if (seq !== searchSeq.current) return;
				setFound([]);
				setSearchError({ code: e instanceof CommandError ? e.code : null, text: errorText(e) });
			},
		);
	}, [text, isLink]);

	const q = text.toLowerCase();
	const match = (...xs: (string | null | undefined)[]) => !q || xs.some((x) => x?.toLowerCase().includes(q));

	const common = (
		<ActionPanel.Section>
			<Action title="Refresh" icon={Icon.ArrowClockwise} shortcut={{ modifiers: ["ctrl", "shift"], key: "r" }} onAction={reload} />
			<Action.Push title="Sent by Agents" icon={Icon.Upload} target={<SentView />} />
			<Action.Push title="Show Cache" icon={Icon.HardDrive} target={<CacheView total={cache} />} />
			<Action.Push title="Connect a Library" icon={Icon.Plus} target={<Connect />} />
			<Action.Push title="Add a Project" icon={Icon.Plus} target={<AddProject />} />
		</ActionPanel.Section>
	);
	const openBackups = <Action.Push title="Open Backups" icon={Icon.HardDrive} target={<BackupsView />} />;

	if (!s)
		return (
			<List isLoading={!error} searchBarPlaceholder="Search, or paste a SharePoint link">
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

	const navigationTitle = `SharePoint · cache ${cache === null ? "?" : bytes(cache)}`;
	if (isLink)
		return (
			<List isShowingDetail onSearchTextChange={setQuery} throttle searchBarPlaceholder="Search, or paste a SharePoint link" navigationTitle={navigationTitle}>
				<LinkSections
					key={text}
					text={text}
					title="From the pasted link"
					note="Found from the link. Nothing is downloaded until you open the file."
					s={s}
					cache={lookups}
					reload={reload}
					common={common}
					sameFolder
				/>
			</List>
		);

	const clipLink = !text && clip && isSharePointLink(clip, s) ? clip : null;
	const issues = problems(s, reload, openBackups).filter((p) => match(p.title, p.subtitle));
	const projects = s.projects ?? [];
	const projectRemotes = new Set(projects.flatMap((p) => p.libraries.map((l) => l.remote)));
	const projectCopies = new Set(projects.flatMap((p) => p.copies));
	const copies = Object.entries(s.copies)
		.filter(([n, c]) => match(n, c.source))
		.sort(([a], [b]) => a.localeCompare(b));
	const mounts = Object.entries(s.mounts).filter(([n]) => match(n) && !projectRemotes.has(n));
	const libs = Object.entries(s.libraries).filter(([r, l]) => match(r, l.site, l.library));
	const backups = Object.values(s.backups);
	const used = backups.reduce((n, b) => n + b.bytes_current + b.bytes_versions, 0);
	const budget = backups.reduce((n, b) => n + (b.budget_bytes ?? 0), 0);
	const lastBackup = backups.map((b) => b.last_ok).sort().pop() ?? null;
	const waiting = journal.filter((x): x is Waiting => x.waiting === true).length;
	const sentCount = journal.length - waiting;
	const connectedHits = found?.filter((h) => h.connected) ?? [];
	const otherHits = found?.filter((h) => !h.connected) ?? [];
	const looseCopies = copies.filter(([n]) => !projectCopies.has(n));
	const looseLibs = libs.filter(([r]) => !projectRemotes.has(r));
	const copyItem = ([n, c]: [string, Copy]) => <CopyItem key={n} name={n} c={c} s={s} reload={reload} common={common} />;
	const libItem = (inProject: boolean) => ([r, l]: [string, Library]) => (
		<LibraryItem key={r} r={r} l={l} s={s} ws={ws} inProject={inProject} reload={reload} common={common} />
	);

	return (
		<List
			isShowingDetail={!!clipLink || copies.length > 0 || libs.length > 0 || hits.length > 0 || (found?.length ?? 0) > 0}
			isLoading={text.length >= 3 && found === null}
			onSearchTextChange={setQuery}
			throttle
			searchBarPlaceholder="Search, or paste a SharePoint link"
			navigationTitle={projects.length ? `${projects.length} projects · cache ${cache === null ? "?" : bytes(cache)}` : navigationTitle}
		>
			<List.EmptyView
				title={q ? "Nothing matches" : "No library connected yet"}
				icon={Icon.Cloud}
				actions={<ActionPanel>{common}</ActionPanel>}
			/>
			{!!clipLink && (
				<LinkSections
					key={clipLink}
					text={clipLink}
					title="Copied link"
					note="You copied this link. It is only looked up when you open this command."
					s={s}
					cache={lookups}
					reload={reload}
					common={common}
				/>
			)}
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
			{journal.length > 0 && match("sent by agents") && (
				<List.Section title="Agents">
					<List.Item
						title="Sent by agents"
						subtitle={`${sentCount} sent this week · ${waiting} waiting`}
						icon={Icon.Upload}
						accessories={waiting ? [{ text: { value: `${waiting} waiting`, color: Color.Orange } }] : []}
						actions={
							<ActionPanel>
								<ActionPanel.Section>
									<Action.Push title="Show What Agents Sent" icon={Icon.Upload} target={<SentView />} />
								</ActionPanel.Section>
								{common}
							</ActionPanel>
						}
					/>
				</List.Section>
			)}
			{projects.map((p) => {
				const pl = libs.filter(([r]) => p.libraries.some((x) => x.remote === r));
				const pc = copies.filter(([n]) => p.copies.includes(n));
				if (pl.length + pc.length === 0) return null;
				return (
					<List.Section key={p.slug} title={p.site_name ?? p.slug} subtitle={p.dir}>
						{pl.map(libItem(true))}
						{pc.map(copyItem)}
					</List.Section>
				);
			})}
			{looseCopies.length > 0 && <List.Section title="Offline copies">{looseCopies.map(copyItem)}</List.Section>}
			{mounts.length > 0 && (
				<List.Section title="Mounts" subtitle="files download when opened">
					{mounts.map(([n, state]) => {
						const dir = s.mount_paths?.[n] ?? `${s.mount_dir}/${n}`;
						return (
							<List.Item
								key={n}
								title={n}
								subtitle={dir}
								icon={Icon.HardDrive}
								accessories={[{ text: state === "active" ? "mounted" : { value: "not mounted", color: Color.Orange } }]}
								actions={
									<ActionPanel>
										<ActionPanel.Section>
											<Action.Open title="Open Folder" target={dir} icon={Icon.Folder} />
											<LinkActions url={linkOf(s, n, "")} />
										</ActionPanel.Section>
										{common}
									</ActionPanel>
								}
							/>
						);
					})}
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
			{looseLibs.length > 0 && (
				<List.Section title="Libraries, browsed online">{looseLibs.map(libItem(false))}</List.Section>
			)}
			{connectedHits.length > 0 && (
				<List.Section title="On SharePoint · connected libraries">
					{connectedHits.map((h, i) => (
						<HitItem key={`c${i}:${h.web_url}`} h={h} s={s} common={common} />
					))}
				</List.Section>
			)}
			{otherHits.length > 0 && (
				<List.Section title="In sites not connected yet">
					{otherHits.map((h, i) => (
						<HitItem key={`o${i}:${h.web_url}`} h={h} s={s} common={common} />
					))}
				</List.Section>
			)}
			{searchError && (
				<List.Section title="On SharePoint">
					<List.Item
						title={searchError.code === 6 ? "Sign in to search SharePoint" : "SharePoint's search failed"}
						subtitle={searchError.text}
						icon={{ source: Icon.Warning, tintColor: Color.Orange }}
						actions={
							<ActionPanel>
								{searchError.code === 6 && <ActionPanel.Section>{signInAction("Sign In")}</ActionPanel.Section>}
								{common}
							</ActionPanel>
						}
					/>
				</List.Section>
			)}
			{hits.length > 0 && (
				<List.Section title="Files in the libraries" subtitle={hits.length >= 50 ? "first 50" : "nightly index"}>
					{hits.map((h) => {
						const info = indexInfo(h, s);
						return (
							<List.Item
								key={`${h.remote}:${h.path}`}
								title={info.name ?? h.path}
								subtitle={[h.remote, ...h.path.split("/").slice(0, -1)].join(" › ")}
								icon={Icon.BlankDocument}
								detail={<FoundDetail info={info} />}
								actions={
									<ActionPanel>
										<ActionPanel.Section>
											<FoundActions info={info} s={s} />
										</ActionPanel.Section>
										{common}
									</ActionPanel>
								}
							/>
						);
					})}
				</List.Section>
			)}
		</List>
	);
}
