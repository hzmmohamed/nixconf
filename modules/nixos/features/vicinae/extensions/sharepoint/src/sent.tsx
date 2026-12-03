// "Sent by Agents" (frame 8B, What you see): what waits for Word to close,
// then what agents sent today and earlier this week, with Undo. Reads
// `sharepoint sent --json`; Undo and "Send as a Copy" are CLI verbs.
import { Action, ActionPanel, Alert, Color, confirmAlert, Icon, List } from "@vicinae/api";
import { type ReactNode, useEffect, useState } from "react";
import {
	bytes,
	errorText,
	linkOf,
	type Sent,
	type Status,
	sameDay,
	sendAsCopy,
	sent,
	showInFolder,
	status,
	undo,
	type Waiting,
	when,
} from "./lib";
import { shortcut, withToast } from "./ui";

const undoable = (e: Sent) => !e.new_file && !e.as_copy && !!e.version_before;

function crumbs(s: Status | null, remote: string | null, path: string | null): string {
	const site = (remote && s?.libraries[remote]?.site) || remote || "?";
	return [site, ...(path ?? "").split("/").filter(Boolean).slice(0, -1)].join(" › ");
}

function replaced(e: Sent): string {
	if (e.new_file) return "Nothing: a new file";
	if (e.as_copy) return "Nothing: sent beside the original, as a copy";
	if (e.replaced_modified)
		return `The version of ${when(e.replaced_modified)}${e.replaced_by ? ` by ${e.replaced_by}` : ""}, kept on SharePoint`;
	return e.version_before ? `Version ${e.version_before}, kept on SharePoint` : "Unknown";
}

function undoText(e: Sent): string {
	if (e.undone) return "Undone: the earlier version is the current one again. The agent's version stays in the history.";
	if (!undoable(e)) return "Undo would be a delete: remove the file on SharePoint if it should go.";
	const v = e.replaced_modified ? `${when(e.replaced_modified)} version` : "earlier version";
	return `Undo puts the ${v} back as the current one. The agent's version stays in the history.`;
}

function SentItem(props: { e: Sent; s: Status | null; reload: () => void }): ReactNode {
	const { e, s } = props;
	const url = s ? linkOf(s, e.remote, e.path) : null;
	const today = sameDay(e.time);
	const time = when(e.time);
	return (
		<List.Item
			title={e.name}
			subtitle={crumbs(s, e.remote, e.path)}
			icon={e.undone ? Icon.ArrowCounterClockwise : Icon.Upload}
			accessories={[
				{
					text: e.undone
						? { value: `${today ? time.replace("today ", "") : time.split(" ")[0]}, undone`, color: Color.Orange }
						: today
							? time.replace("today ", "")
							: time,
				},
			]}
			detail={
				<List.Item.Detail
					markdown={`**${e.name}** · ${e.undone ? "Undone" : "Sent"}\n\n${time} · ${crumbs(s, e.remote, e.path)}`}
					metadata={
						<List.Item.Detail.Metadata>
							<List.Item.Detail.Metadata.Label title="Note" text={e.note || "(none)"} />
							<List.Item.Detail.Metadata.Label title="By" text={e.by || "?"} />
							<List.Item.Detail.Metadata.Label title="Replaced" text={replaced(e)} />
							<List.Item.Detail.Metadata.Label
								title="Size"
								text={e.size_before != null ? `${bytes(e.size_before)} → ${bytes(e.size_after)}` : bytes(e.size_after)}
							/>
							<List.Item.Detail.Metadata.Label title="Working copy" text={e.draft} />
							<List.Item.Detail.Metadata.Separator />
							<List.Item.Detail.Metadata.Label title="Undo" text={undoText(e)} />
						</List.Item.Detail.Metadata>
					}
				/>
			}
			actions={
				<ActionPanel>
					{!!url && <Action.OpenInBrowser title="Open on SharePoint" url={url} />}
					{undoable(e) && !e.undone && (
						<Action
							title="Undo"
							icon={Icon.ArrowCounterClockwise}
							style="destructive"
							shortcut={shortcut("z")}
							onAction={async () => {
								const ok = await confirmAlert({
									title: `Undo the agent's send of ${e.name}?`,
									message: undoText(e),
									primaryAction: { title: "Undo", style: Alert.ActionStyle.Destructive },
								});
								if (!ok) return;
								await withToast(`Undoing ${e.name}…`, () => undo(e.id));
								props.reload();
							}}
						/>
					)}
					<Action title="Show the Working Copy" icon={Icon.Folder} onAction={() => showInFolder(e.draft)} />
				</ActionPanel>
			}
		/>
	);
}

function WaitingItem(props: { w: Waiting; s: Status | null; reload: () => void }): ReactNode {
	const { w, s } = props;
	const url = s && w.remote && w.path ? linkOf(s, w.remote, w.path) : null;
	const what = w.expired ? "queued over a week: not retried" : "open in Word";
	return (
		<List.Item
			title={w.name}
			subtitle={crumbs(s, w.remote, w.path)}
			icon={{ source: Icon.Clock, tintColor: Color.Orange }}
			accessories={[{ text: { value: what, color: Color.Orange } }]}
			detail={
				<List.Item.Detail
					markdown={`**${w.name}** · Waiting\n\n${
						w.expired
							? "It waited over a week and is no longer retried. Send it as a copy, or ask the agent to send it again."
							: "It is open in Word on someone's PC. It will be sent when they close it, or send it as a copy."
					}`}
					metadata={
						<List.Item.Detail.Metadata>
							<List.Item.Detail.Metadata.Label title="Note" text={w.note || "(none)"} />
							<List.Item.Detail.Metadata.Label title="Waiting since" text={when(w.queued_at)} />
							<List.Item.Detail.Metadata.Label title="Working copy" text={w.draft} />
						</List.Item.Detail.Metadata>
					}
				/>
			}
			actions={
				<ActionPanel>
					{!!url && <Action.OpenInBrowser title="Open on SharePoint" url={url} />}
					<Action
						title="Send as a Copy"
						icon={Icon.Upload}
						onAction={async () => {
							await withToast(`Sending ${w.name} as a copy…`, () =>
								sendAsCopy(w.draft, w.note || "sent as a copy from the launcher").then(
									(o) => o.split("\n").find((l) => l.startsWith("sent")) ?? "Sent as a copy",
								),
							);
							props.reload();
						}}
					/>
					<Action title="Show the Working Copy" icon={Icon.Folder} onAction={() => showInFolder(w.draft)} />
				</ActionPanel>
			}
		/>
	);
}

export function SentView(): ReactNode {
	const [rows, setRows] = useState<(Waiting | Sent)[] | null>(null);
	const [s, setS] = useState<Status | null>(null);
	const [error, setError] = useState<string | null>(null);
	const [tick, setTick] = useState(0);
	const reload = () => setTick((t) => t + 1);
	useEffect(() => {
		status().then(setS, () => setS(null));
		sent().then(
			(xs) => {
				setRows(xs);
				setError(null);
			},
			(e) => {
				setRows([]);
				setError(errorText(e));
			},
		);
	}, [tick]);
	const waiting = (rows ?? []).filter((x): x is Waiting => x.waiting === true);
	const sends = (rows ?? []).filter((x): x is Sent => x.waiting !== true);
	const today = sends.filter((e) => sameDay(e.time));
	const earlier = sends.filter((e) => !sameDay(e.time));
	const undone = sends.filter((e) => e.undone).length;
	const title = `${sends.length} sent this week · ${waiting.length} waiting · ${undone} undone`;
	return (
		<List isLoading={rows === null} isShowingDetail={(rows?.length ?? 0) > 0} navigationTitle={title} searchBarPlaceholder="Filter what agents sent">
			<List.EmptyView
				title={error ? "Couldn't read what agents sent" : "Nothing sent by agents this week"}
				description={error ?? "Agents send through sharepoint edit, then sharepoint send, only in folders you allow."}
				icon={error ? Icon.Warning : Icon.Upload}
			/>
			{waiting.length > 0 && (
				<List.Section title="Waiting">
					{waiting.map((w) => (
						<WaitingItem key={w.draft} w={w} s={s} reload={reload} />
					))}
				</List.Section>
			)}
			{today.length > 0 && (
				<List.Section title="Sent by agents today">
					{today.map((e) => (
						<SentItem key={e.id} e={e} s={s} reload={reload} />
					))}
				</List.Section>
			)}
			{earlier.length > 0 && (
				<List.Section title="Earlier this week">
					{earlier.map((e) => (
						<SentItem key={e.id} e={e} s={s} reload={reload} />
					))}
				</List.Section>
			)}
		</List>
	);
}

export default function Command(): ReactNode {
	return <SentView />;
}
