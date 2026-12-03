// Views shared by the commands: the library folder browser (with "let
// agents write", 9A), the cache list, what a link or a search found (7A), a
// "done" screen (vicinae 0.23's toasts carry no actions), and toasts.
import { Action, ActionPanel, Color, Icon, List, open, showToast, Toast, useNavigation } from "@vicinae/api";
import { type ReactNode, useEffect, useState } from "react";
import {
	agentText,
	allowWrite,
	bytes,
	type CachedFile,
	denyWrite,
	editCopy,
	type Entry,
	errorText,
	largestCached,
	linkOf,
	listFolder,
	localOf,
	type OpenInfo,
	run,
	type Status,
	showInFolder,
	signIn,
	slug,
	status,
	when,
	type Writable,
	writable,
	writeRule,
} from "./lib";

export const shortcut = (key: string) => ({ modifiers: ["ctrl" as const], key: key as never });

// Run fn under an animated toast; its result is the success title.
export async function withToast(title: string, fn: () => Promise<string>): Promise<boolean> {
	const toast = await showToast({ style: Toast.Style.Animated, title });
	try {
		toast.title = await fn();
		toast.style = Toast.Style.Success;
		return true;
	} catch (e) {
		toast.message = errorText(e);
		toast.title = `${title.replace(/…$/, "")} failed`;
		toast.style = Toast.Style.Failure;
		return false;
	}
}

// Open on SharePoint + Copy link, for anything with a web address.
export function LinkActions(props: { url: string | null }): ReactNode {
	if (!props.url) return null;
	return (
		<>
			<Action.OpenInBrowser title="Open on SharePoint" url={props.url} shortcut={shortcut("o")} />
			<Action.CopyToClipboard title="Copy Link" content={props.url} shortcut={shortcut("l")} />
		</>
	);
}

// A finished step and what can follow it.
export function Done(props: { title: string; subtitle?: string; actions: ReactNode }): ReactNode {
	return (
		<List navigationTitle={props.title}>
			<List.Item title={props.title} subtitle={props.subtitle} icon={Icon.CheckCircle} actions={props.actions} />
		</List>
	);
}

// `sharepoint copy <name> <remote>:<path>`, the name from the folder's,
// made unique among the existing copies.
export async function keepOffline(s: Status, remote: string, path: string): Promise<void> {
	const base = slug(path.split("/").pop() || remote, "folder");
	let name = base;
	for (let i = 2; name in s.copies; i++) name = `${base}-${i}`;
	await withToast(`Keeping ${name} offline…`, async () => {
		await run(["copy", name, `${remote}:${path}`]);
		return `${name}: first copy started`;
	});
}

// ------------------------------------------------------------ agents may write (9A)

const norm = (p: string) => p.split("/").filter(Boolean).join("/");
// The hand-made (or host config) entry for exactly this folder.
const exactRule = (ws: Writable[], remote: string, path: string) =>
	ws.find((x) => x.remote === remote && norm(x.path).toLowerCase() === norm(path).toLowerCase()) ?? null;

// "First time only: one more sign-in": the folder is allowed, then the
// write sign-in opens in the browser (the user's step, never an agent's).
function FirstWriteSignIn(props: { remote: string; path: string; name: string; onDone: () => void }): ReactNode {
	const { pop } = useNavigation();
	return (
		<List navigationTitle={`Let agents write in ${props.name}`} isShowingDetail>
			<List.Section title="First time only: one more sign-in">
				<List.Item
					title={`Let agents write in ${props.name}`}
					subtitle="Step 1 of 1 · opens Microsoft's page in the browser"
					icon={Icon.Key}
					detail={
						<List.Item.Detail
							markdown="Microsoft cannot limit this sign-in to one folder. The limit to the folders you allow is kept by this PC."
							metadata={
								<List.Item.Detail.Metadata>
									<List.Item.Detail.Metadata.Label title="Now" text="This PC can read your SharePoint and change nothing." />
									<List.Item.Detail.Metadata.Label
										title="Added"
										text="A second sign-in, used only when an agent sends a file. Microsoft will ask for “Have full access to all files you have access to”."
									/>
									<List.Item.Detail.Metadata.Label
										title="Kept apart"
										text="Browsing, copies and backups keep the read-only sign-in. A stray delete in a folder still cannot reach SharePoint."
									/>
								</List.Item.Detail.Metadata>
							}
						/>
					}
					actions={
						<ActionPanel>
							<Action
								title="Sign In to Allow Writing"
								icon={Icon.Key}
								onAction={async () => {
									const ok = await withToast(`Letting agents write in ${props.name}…`, async () => {
										await allowWrite(props.remote, props.path);
										await signIn(true);
										return "Finish signing in in the browser";
									});
									props.onDone();
									if (ok) pop();
								}}
							/>
						</ActionPanel>
					}
				/>
			</List.Section>
		</List>
	);
}

// Ctrl W / "Stop Agents Writing Here", for one folder of a library.
function WriteActions(props: {
	s: Status;
	ws: Writable[];
	remote: string;
	path: string;
	reload: () => void;
}): ReactNode {
	const { push } = useNavigation();
	const { s, ws, remote, path } = props;
	const name = path.split("/").pop() || s.libraries[remote]?.library || remote;
	const exact = exactRule(ws, remote, path);
	const covered = writeRule(ws, remote, path, true);
	return (
		<>
			{!covered && (
				<Action
					title="Let Agents Write in This Folder"
					icon={Icon.Pencil}
					shortcut={shortcut("w")}
					onAction={async () => {
						if (s.write_signed_in === false)
							return push(<FirstWriteSignIn remote={remote} path={path} name={name} onDone={props.reload} />);
						await withToast(`Letting agents write in ${name}…`, () => allowWrite(remote, path));
						props.reload();
					}}
				/>
			)}
			{exact && !exact.nix && (
				<Action
					title="Stop Agents Writing Here"
					icon={Icon.Stop}
					style="destructive"
					onAction={async () => {
						await withToast(`Stopping agents writing in ${name}…`, () => denyWrite(remote, path));
						props.reload();
					}}
				/>
			)}
		</>
	);
}

function agentsText(ws: Writable[], remote: string, path: string, isDir: boolean): string {
	const r = writeRule(ws, remote, path, isDir);
	if (!r) return "May read. May not write.";
	const via = norm(r.path) === norm(isDir ? path : path.split("/").slice(0, -1).join("/")) ? "" : ` (allowed in ${r.path || "the whole library"})`;
	return `May write${via}: replace and add files, through sharepoint edit, then send.${r.nix ? " Set in the host config." : ""}`;
}

function FolderDetail(props: { ws: Writable[]; remote: string; path: string; e?: Entry; summary: string }): ReactNode {
	const isDir = !props.e || props.e.IsDir;
	const allowed = writeRule(props.ws, props.remote, props.path, isDir);
	return (
		<List.Item.Detail
			markdown={
				isDir && !allowed ? "You can take it back at any time. Files already sent stay." : undefined
			}
			metadata={
				<List.Item.Detail.Metadata>
					<List.Item.Detail.Metadata.Label title={props.e?.Name ?? props.summary} text={props.summary} />
					{props.e && !props.e.IsDir && (
						<List.Item.Detail.Metadata.Label title="Size" text={`${bytes(props.e.Size)}, changed ${when(props.e.ModTime)}`} />
					)}
					<List.Item.Detail.Metadata.Label title="Agents" text={agentsText(props.ws, props.remote, props.path, isDir)} />
					{isDir && !allowed && (
						<List.Item.Detail.Metadata.Label
							title="If allowed"
							text="Agents may replace and add files here and in the folders below. Never delete, never rename."
						/>
					)}
					{isDir && (
						<List.Item.Detail.Metadata.Label title="Colleagues" text="See each change in the file's version history, under your name" />
					)}
				</List.Item.Detail.Metadata>
			}
		/>
	);
}

// One folder of a library, online (rclone lsjson), one level at a time.
export function FolderBrowser(props: { remote: string; path?: string }): ReactNode {
	const path = props.path ?? "";
	const [s, setS] = useState<Status | null>(null);
	const [ws, setWs] = useState<Writable[]>([]);
	const [entries, setEntries] = useState<Entry[] | null>(null);
	const [error, setError] = useState<string | null>(null);
	const [tick, setTick] = useState(0);
	const reload = () => setTick((t) => t + 1);
	useEffect(() => {
		Promise.all([status(), listFolder(props.remote, path), writable().catch(() => [] as Writable[])])
			.then(([st, es, w]) => {
				setS(st);
				setEntries(es);
				setWs(w);
			})
			.catch((e) => setError(errorText(e)));
	}, [props.remote, path, tick]);
	const at = (p: string) => [path, p].filter(Boolean).join("/");
	const library = s?.libraries[props.remote];
	const title = [library ? `${library.site} › ${library.library}` : props.remote, ...path.split("/").filter(Boolean)].join(
		" › ",
	);
	const offline = (p: string) =>
		s && (
			<Action
				title="Keep This Folder Offline"
				icon={Icon.Download}
				shortcut={shortcut("k")}
				onAction={() => keepOffline(s, props.remote, p)}
			/>
		);
	const writes = (p: string) => s && <WriteActions s={s} ws={ws} remote={props.remote} path={p} reload={reload} />;
	const mayWrite = (p: string) => {
		const x = exactRule(ws, props.remote, p);
		return x ? [{ tag: { value: "agents may write", color: Color.Orange } }] : [];
	};
	const allowing = ws.filter((x) => x.remote === props.remote).length;
	const folders = entries?.filter((e) => e.IsDir).length ?? 0;
	const summary = `${folders} folders, ${(entries?.length ?? 0) - folders} files`;
	return (
		<List
			isLoading={!entries && !error}
			isShowingDetail={!!entries?.length}
			navigationTitle={title}
			searchBarPlaceholder={`Filter ${title}`}
		>
			{error && <List.EmptyView title="Couldn't list this folder" description={error} icon={Icon.Warning} />}
			{s && entries && (
				<List.Section title="This folder">
					<List.Item
						title={path.split("/").pop() || library?.library || props.remote}
						subtitle={title}
						icon={Icon.Folder}
						accessories={mayWrite(path)}
						detail={<FolderDetail ws={ws} remote={props.remote} path={path} summary={summary} />}
						actions={
							<ActionPanel>
								{offline(path)}
								<LinkActions url={linkOf(s, props.remote, path)} />
								{writes(path)}
							</ActionPanel>
						}
					/>
				</List.Section>
			)}
			<List.Section
				title={title}
				subtitle={allowing ? `${allowing} folder${allowing === 1 ? "" : "s"} allow${allowing === 1 ? "s" : ""} agents to write` : undefined}
			>
				{entries?.map((e) => (
					<List.Item
						key={e.Path}
						title={e.Name}
						icon={e.IsDir ? Icon.Folder : Icon.BlankDocument}
						accessories={e.IsDir ? mayWrite(at(e.Name)) : [{ text: bytes(e.Size) }, { text: e.ModTime.slice(0, 10) }]}
						detail={<FolderDetail ws={ws} remote={props.remote} path={at(e.Name)} e={e} summary={title} />}
						actions={
							<ActionPanel>
								{e.IsDir && (
									<Action.Push
										title="Open Folder"
										icon={Icon.Folder}
										target={<FolderBrowser remote={props.remote} path={at(e.Name)} />}
									/>
								)}
								{s && <LinkActions url={linkOf(s, props.remote, at(e.Name))} />}
								{e.IsDir && offline(at(e.Name))}
								{e.IsDir && writes(at(e.Name))}
							</ActionPanel>
						}
					/>
				))}
			</List.Section>
		</List>
	);
}

// ------------------------------------------------------------ what a link found (7A)

const crumbsOf = (info: OpenInfo) =>
	[info.site, info.library, ...(info.rel ?? "").split("/").filter(Boolean).slice(0, -1)].filter(Boolean).join(" › ");

// Enter shows it in the file manager; the rest as frame 7A lists them.
export function FoundActions(props: { info: OpenInfo; s: Status; reload?: () => void }): ReactNode {
	const { info, s } = props;
	const where = localOf(info);
	const isFile = info.kind !== "folder";
	const folderRel = isFile ? (info.rel ?? "").split("/").slice(0, -1).join("/") : (info.rel ?? "");
	return (
		<>
			{where && (
				<Action title="Show in Folder" icon={Icon.Folder} onAction={() => showInFolder(where).catch(() => open(where))} />
			)}
			{where && (
				<Action
					title={isFile ? "Open the File" : "Open the Folder"}
					icon={Icon.ArrowNe}
					shortcut={shortcut("return")}
					onAction={() => open(where)}
				/>
			)}
			{where && <Action.CopyToClipboard title="Copy Local Path" content={where} shortcut={shortcut("c")} />}
			<Action.CopyToClipboard title="Copy for an Agent" icon={Icon.Terminal} content={agentText(info)} shortcut={shortcut("g")} />
			{info.web_url && <Action.OpenInBrowser title="Open on SharePoint" url={info.web_url} shortcut={shortcut("o")} />}
			{info.versions_url && <Action.OpenInBrowser title="Version History on SharePoint" icon={Icon.Clock} url={info.versions_url} />}
			{info.remote && (
				<Action title="Keep This Folder Offline" icon={Icon.Download} onAction={() => keepOffline(s, info.remote ?? "", folderRel)} />
			)}
			{isFile && info.local && (
				<Action
					title="Edit a Copy"
					icon={Icon.Pencil}
					onAction={async () => {
						let draft = "";
						const ok = await withToast(`Making a working copy of ${info.name}…`, async () => {
							draft = (await editCopy(info.local ?? "")).draft;
							return `Working copy: ${draft}`;
						});
						if (ok && draft) await showInFolder(draft).catch(() => undefined);
					}}
				/>
			)}
		</>
	);
}

export function FoundDetail(props: { info: OpenInfo; ws: Writable[]; note?: string }): ReactNode {
	const { info } = props;
	const changed = info.modified
		? `Changed ${when(info.modified)}${info.modified_by ? ` by ${info.modified_by}` : ""}${info.size != null && info.kind !== "folder" ? ` · ${bytes(info.size)}` : ""}`
		: "";
	const agents =
		info.remote && writeRule(props.ws, info.remote, info.rel ?? "", info.kind === "folder") ? "may write" : "read only";
	const copy = info.copies[0];
	return (
		<List.Item.Detail
			markdown={[`**${info.name ?? ""}** · ${info.connected ? "On this PC" : "Not on this PC"}`, changed, props.note]
				.filter(Boolean)
				.join("\n\n")}
			metadata={
				<List.Item.Detail.Metadata>
					{info.connected && <List.Item.Detail.Metadata.Label title="On this PC" text={localOf(info) ?? "?"} />}
					{copy && info.local && <List.Item.Detail.Metadata.Label title="Also mounted" text={info.local} />}
					<List.Item.Detail.Metadata.Label title="On SharePoint" text={crumbsOf(info) || "?"} />
					{info.connected ? (
						<List.Item.Detail.Metadata.Label title="Offline copy" text={copy ? `Yes: ${copy}` : "No: opens on demand"} />
					) : (
						<List.Item.Detail.Metadata.Label title="Library" text={`${info.library ?? "?"}, not connected yet`} />
					)}
					{info.connected ? (
						<List.Item.Detail.Metadata.Label title="Agents" text={agents} />
					) : (
						<List.Item.Detail.Metadata.Label title="Sign-in" text="Already signed in: no new sign-in" />
					)}
				</List.Item.Detail.Metadata>
			}
		/>
	);
}

// The 20 largest files in the mounts' cache (view only).
export function CacheView(props: { total: number | null }): ReactNode {
	const [files, setFiles] = useState<CachedFile[] | null>(null);
	useEffect(() => {
		largestCached(20).then(setFiles, () => setFiles([]));
	}, []);
	return (
		<List isLoading={!files} navigationTitle={`Cache ${bytes(props.total)}`}>
			<List.EmptyView title="The cache is empty" icon={Icon.HardDrive} />
			<List.Section title="Largest cached files" subtitle="files opened from the mounts">
				{files?.map((f) => (
					<List.Item
						key={`${f.remote}/${f.path}`}
						title={f.path.split("/").pop() ?? f.path}
						subtitle={`${f.remote} › ${f.path.split("/").slice(0, -1).join(" › ")}`}
						icon={Icon.BlankDocument}
						accessories={[{ text: bytes(f.size) }]}
					/>
				))}
			</List.Section>
		</List>
	);
}
