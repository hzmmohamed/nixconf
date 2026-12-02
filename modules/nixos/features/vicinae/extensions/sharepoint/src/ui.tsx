// Views shared by the three commands: the library folder browser, the cache
// list, a "done" screen (vicinae 0.23's toasts carry no actions), and toasts.
import { Action, ActionPanel, Icon, List, showToast, Toast } from "@vicinae/api";
import { type ReactNode, useEffect, useState } from "react";
import {
	bytes,
	type CachedFile,
	type Entry,
	errorText,
	largestCached,
	linkOf,
	listFolder,
	run,
	type Status,
	slug,
	status,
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

// One folder of a library, online (rclone lsjson), one level at a time.
export function FolderBrowser(props: { remote: string; path?: string }): ReactNode {
	const path = props.path ?? "";
	const [s, setS] = useState<Status | null>(null);
	const [entries, setEntries] = useState<Entry[] | null>(null);
	const [error, setError] = useState<string | null>(null);
	useEffect(() => {
		Promise.all([status(), listFolder(props.remote, path)])
			.then(([st, es]) => {
				setS(st);
				setEntries(es);
			})
			.catch((e) => setError(errorText(e)));
	}, [props.remote, path]);
	const at = (p: string) => [path, p].filter(Boolean).join("/");
	const title = [props.remote, ...path.split("/").filter(Boolean)].join(" › ");
	const offline = (p: string) =>
		s && (
			<Action
				title="Keep This Folder Offline"
				icon={Icon.Download}
				shortcut={shortcut("k")}
				onAction={() => keepOffline(s, props.remote, p)}
			/>
		);
	return (
		<List isLoading={!entries && !error} navigationTitle={title} searchBarPlaceholder={`Filter ${title}`}>
			{error && <List.EmptyView title="Couldn't list this folder" description={error} icon={Icon.Warning} />}
			{path && s && (
				<List.Section title="This folder">
					<List.Item
						title={path.split("/").pop() ?? path}
						subtitle={title}
						icon={Icon.Folder}
						actions={
							<ActionPanel>
								{offline(path)}
								<LinkActions url={linkOf(s, props.remote, path)} />
							</ActionPanel>
						}
					/>
				</List.Section>
			)}
			<List.Section title={title}>
				{entries?.map((e) => (
					<List.Item
						key={e.Path}
						title={e.Name}
						icon={e.IsDir ? Icon.Folder : Icon.BlankDocument}
						accessories={e.IsDir ? [] : [{ text: bytes(e.Size) }, { text: e.ModTime.slice(0, 10) }]}
						actions={
							<ActionPanel>
								{e.IsDir && (
									<Action.Push
										title="Open Folder"
										icon={Icon.Folder}
										target={<FolderBrowser remote={props.remote} path={at(e.Name)} />}
									/>
								)}
								{e.IsDir && offline(at(e.Name))}
								{s && <LinkActions url={linkOf(s, props.remote, at(e.Name))} />}
							</ActionPanel>
						}
					/>
				))}
			</List.Section>
		</List>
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
