// "SharePoint Backups" (frame 5A): each backup against its budget, what
// changed this week, and kept versions found by name and restored.
import { Action, ActionPanel, Color, Icon, List, showInFileBrowser, useNavigation } from "@vicinae/api";
import { existsSync } from "node:fs";
import { type ReactNode, useEffect, useState } from "react";
import {
	ago,
	type Backup,
	bytes,
	type Change,
	changes,
	errorText,
	restore,
	run,
	type Status,
	status,
	type Version,
	versions,
} from "./lib";
import { Done, shortcut, withToast } from "./ui";

const NEARLY_FULL = 0.8;
const OP = { "+": "added", "*": "changed", "-": "deleted" } as const;

const used = (b: Backup) => b.bytes_current + b.bytes_versions;
const ratio = (b: Backup) => (b.budget_bytes ? used(b) / b.budget_bytes : 0);
const day = (iso: string) => new Date(iso).toLocaleDateString(undefined, { weekday: "short", day: "numeric", month: "short" });
const dirOf = (p: string) => p.split("/").slice(0, -1).join(" › ") || "(top)";

function progressIcon(r: number) {
	const icon =
		r >= 0.875
			? Icon.CircleProgress100
			: r >= 0.625
				? Icon.CircleProgress75
				: r >= 0.375
					? Icon.CircleProgress50
					: r >= 0.125
						? Icon.CircleProgress25
						: Icon.Circle;
	return { source: icon, tintColor: r >= NEARLY_FULL ? Color.Orange : Color.Green };
}

function BackupDetail(props: { name: string; b: Backup; week: Change[] }): ReactNode {
	const { b } = props;
	const r = ratio(b);
	const count = (op: string) => props.week.filter((c) => c.backup === props.name && c.op === op).length;
	const L = List.Item.Detail.Metadata.Label;
	return (
		<List.Item.Detail
			markdown={
				r >= NEARLY_FULL
					? "**Nearly full.** Current files are never dropped to save space; only the oldest earlier versions are. Raise the budget in the config, or leave folders out."
					: "A backup is for getting files back: it keeps what SharePoint changed or deleted. Agents read the offline copies, never this."
			}
			metadata={
				<List.Item.Detail.Metadata>
					<L
						title="State"
						text={
							b.state === "failed"
								? { value: `failed: ${b.error ?? b.error_class ?? "error"}`, color: Color.Red }
								: r >= NEARLY_FULL
									? { value: "Nearly full", color: Color.Orange }
									: b.state === "running"
										? "backing up now"
										: "healthy"
						}
					/>
					<L title="Last backup" text={b.last_ok ? `${ago(b.last_ok)}, took ${Math.round(b.duration_s / 60)} min` : "never"} />
					<L
						title="Space"
						text={b.budget_bytes ? `${bytes(used(b))} of ${bytes(b.budget_bytes)}, ${Math.round(r * 100)}% of its budget` : `${bytes(used(b))}, no budget`}
					/>
					<L title="Current files" text={bytes(b.bytes_current)} />
					<L title="Earlier versions" text={`${bytes(b.bytes_versions)} in ${b.versions} runs, kept ${b.keep_days} days`} />
					<L title="Oldest kept" text={b.oldest_version ?? "none yet"} />
					<L title="Kept on" text={b.dir} />
					<List.Item.Detail.Metadata.Separator />
					<L title="This week" text={`${count("*")} changed, ${count("+")} added, ${count("-")} deleted on SharePoint`} />
				</List.Item.Detail.Metadata>
			}
		/>
	);
}

function Restored(props: { dest: string }): ReactNode {
	return (
		<Done
			title={`Restored ${props.dest.split("/").pop()}`}
			subtitle={props.dest}
			actions={
				<ActionPanel>
					<Action title="Open Folder" icon={Icon.Folder} onAction={() => showInFileBrowser(props.dest, { select: true })} />
					<Action.Open title="Open File" target={props.dest} />
				</ActionPanel>
			}
		/>
	);
}

function useRestore() {
	const { push } = useNavigation();
	return async (backup: string, path: string, version?: string) => {
		let dest = "";
		const ok = await withToast(`Restoring ${path.split("/").pop()}…`, async () => {
			dest = await restore(backup, path, version);
			return `Restored to ${dest}`;
		});
		if (ok) push(<Restored dest={dest} />);
	};
}

function VersionsOf(props: { backup: string; path: string; vs: Version[] }): ReactNode {
	const doRestore = useRestore();
	return (
		<List navigationTitle={props.path.split("/").pop()}>
			<List.Section title={`Kept versions of ${props.path}`}>
				{props.vs.map((v) => (
					<List.Item
						key={v.stamp}
						title={v.stamp.replace("T", " ")}
						icon={Icon.Clock}
						accessories={[{ text: bytes(v.size) }]}
						actions={
							<ActionPanel>
								<Action title="Restore This Version" icon={Icon.Download} onAction={() => doRestore(props.backup, v.path, v.stamp)} />
							</ActionPanel>
						}
					/>
				))}
			</List.Section>
		</List>
	);
}

function ChangesIn(props: { title: string; rows: Change[] }): ReactNode {
	return (
		<List navigationTitle={props.title} searchBarPlaceholder="Filter files">
			<List.Section title={`${props.rows.length} files changed on SharePoint this week`}>
				{props.rows.map((c, i) => (
					<List.Item
						key={`${i}:${c.path}`}
						title={c.path.split("/").pop() ?? c.path}
						subtitle={OP[c.op]}
						icon={c.op === "-" ? Icon.Trash : c.op === "+" ? Icon.Plus : Icon.Pencil}
						accessories={[{ text: day(c.stamp) }]}
					/>
				))}
			</List.Section>
		</List>
	);
}

type Hit = { backup: string; path: string; vs: Version[]; deleted: boolean };

export function BackupsView(): ReactNode {
	const [s, setS] = useState<Status | null>(null);
	const [week, setWeek] = useState<Change[]>([]);
	const [error, setError] = useState<string | null>(null);
	const [query, setQuery] = useState("");
	const [hits, setHits] = useState<Hit[] | null>(null);
	const doRestore = useRestore();

	const load = () => {
		status().then(setS, (e) => setError(errorText(e)));
		changes("7d").then(setWeek, () => setWeek([]));
	};
	useEffect(load, []);

	useEffect(() => {
		const q = query.trim();
		if (!s || q.length < 2) return setHits(null);
		Promise.all(
			Object.entries(s.backups).map(async ([name, b]) => {
				const byPath = new Map<string, Version[]>();
				for (const v of await versions(name, q).catch(() => [] as Version[]))
					byPath.set(v.path, [...(byPath.get(v.path) ?? []), v]);
				return [...byPath].map(([path, vs]) => ({
					backup: name,
					path,
					vs,
					deleted: !existsSync(`${b.dir}/current/${path}`),
				}));
			}),
		).then((xs) => setHits(xs.flat().slice(0, 100)));
	}, [query, s]);

	const all = s ? Object.entries(s.backups) : [];
	const total = all.reduce((n, [, b]) => n + used(b), 0);
	const budget = all.reduce((n, [, b]) => n + (b.budget_bytes ?? 0), 0);
	const full = all.filter(([, b]) => ratio(b) >= NEARLY_FULL).map(([n]) => n);
	const title = `Backups ${budget ? `${bytes(total)} of ${bytes(budget)}` : bytes(total)}${full.length ? ` · ${full.join(", ")} nearly full` : ""}`;

	// The week's changes by backup and folder, busiest first.
	const groups = new Map<string, Change[]>();
	for (const c of week) {
		const k = `${c.backup}\t${dirOf(c.path)}`;
		groups.set(k, [...(groups.get(k) ?? []), c]);
	}
	const folders = [...groups].sort((a, b) => b[1].length - a[1].length);
	const summary = (rows: Change[]) =>
		(["*", "+", "-"] as const)
			.map((op) => [rows.filter((c) => c.op === op).length, OP[op]] as const)
			.filter(([n]) => n > 0)
			.map(([n, w]) => `${n} ${w}`)
			.join(", ");

	return (
		<List
			isLoading={!s && !error}
			isShowingDetail={hits === null && all.length > 0}
			onSearchTextChange={setQuery}
			throttle
			navigationTitle={title}
			searchBarPlaceholder="Search backed-up files, deleted ones too"
		>
			{error && <List.EmptyView title="Couldn't read the backups" description={error} icon={Icon.Warning} />}
			{s && all.length === 0 && (
				<List.EmptyView
					title="No backups configured"
					description="Back up whole libraries with preferences.sharepoint.backups in the host config."
					icon={Icon.HardDrive}
				/>
			)}
			{hits !== null ? (
				<List.Section title={hits.length ? `${hits.length} files with kept versions` : "No kept versions match"}>
					{hits.map((h) => (
						<List.Item
							key={`${h.backup}:${h.path}`}
							title={h.path.split("/").pop() ?? h.path}
							subtitle={`${h.backup} › ${dirOf(h.path)}`}
							icon={h.deleted ? Icon.Trash : Icon.BlankDocument}
							accessories={[
								...(h.deleted ? [{ tag: { value: "deleted on SharePoint", color: Color.Red } }] : []),
								{ text: `${h.vs.length} version${h.vs.length === 1 ? "" : "s"}, last ${h.vs[0].stamp.slice(0, 10)}` },
							]}
							actions={
								<ActionPanel>
									<Action title="Restore Last Version" icon={Icon.Download} onAction={() => doRestore(h.backup, h.path, h.vs[0].stamp)} />
									<Action.Push
										title="Pick a Version"
										icon={Icon.Clock}
										shortcut={shortcut("v")}
										target={<VersionsOf backup={h.backup} path={h.path} vs={h.vs} />}
									/>
									{!h.deleted && (
										<Action title="Restore Current File" icon={Icon.Download} onAction={() => doRestore(h.backup, h.path)} />
									)}
								</ActionPanel>
							}
						/>
					))}
				</List.Section>
			) : (
				<>
					<List.Section title="Whole libraries, kept on the backup drive">
						{all.map(([name, b]) => (
							<List.Item
								key={name}
								title={name}
								subtitle={b.last_ok ? `last ${ago(b.last_ok)}` : "never ran"}
								icon={progressIcon(ratio(b))}
								accessories={[
									...(b.state === "failed" ? [{ tag: { value: "failed", color: Color.Red } }] : []),
									...(ratio(b) >= NEARLY_FULL ? [{ tag: { value: "Nearly full", color: Color.Orange } }] : []),
								]}
								detail={<BackupDetail name={name} b={b} week={week} />}
								actions={
									<ActionPanel>
										<Action.Open title="Open Backup Folder" target={b.dir} icon={Icon.Folder} />
										<Action
											title="Back Up Now"
											icon={Icon.ArrowClockwise}
											shortcut={shortcut("r")}
											onAction={() =>
												withToast(`Backing up ${name}…`, () => run(["backup", name]).then(() => `Backing up ${name} in the background`))
											}
										/>
										<Action title="Refresh" icon={Icon.ArrowClockwise} onAction={load} />
									</ActionPanel>
								}
							/>
						))}
					</List.Section>
					{folders.length > 0 && (
						<List.Section title="Changed this week" subtitle={`${week.length} files, read from the nightly backups`}>
							{folders.map(([k, rows]) => {
								const [backup, folder] = k.split("\t");
								return (
									<List.Item
										key={k}
										title={folder}
										subtitle={backup}
										icon={Icon.Folder}
										accessories={[{ text: summary(rows) }]}
										detail={<List.Item.Detail markdown={rows.slice(0, 30).map((c) => `- ${OP[c.op]} ${c.path.split("/").pop()} · ${day(c.stamp)}`).join("\n")} />}
										actions={
											<ActionPanel>
												<Action.Push title="Show Files" icon={Icon.BulletPoints} target={<ChangesIn title={`${backup} › ${folder}`} rows={rows} />} />
											</ActionPanel>
										}
									/>
								);
							})}
						</List.Section>
					)}
				</>
			)}
		</List>
	);
}

export default function Command(): ReactNode {
	return <BackupsView />;
}
