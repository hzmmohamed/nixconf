// "Dictation": what was dictated in the last days, in full, what was not
// pasted yet first; Enter pastes into the window behind the launcher. Below,
// the settings of the next dictation.
import { Action, ActionPanel, Alert, closeMainWindow, confirmAlert, Icon, List, showToast, Toast, useNavigation } from "@vicinae/api";
import { type ReactNode, useEffect, useState } from "react";
import {
	type Choice,
	clip,
	type Draft,
	drafts,
	facts,
	languageName,
	markdown,
	matches,
	micRows,
	other,
	pasteArgs,
	run,
	sections,
	type Settings,
	settings,
	start,
	title,
	when,
} from "./lib";

const ctrl = (key: string) => ({ modifiers: ["ctrl" as const], key: key as never });
const errorText = (e: unknown) => (e instanceof Error ? e.message : String(e));

async function told(work: string, fn: () => Promise<string>): Promise<boolean> {
	const toast = await showToast({ style: Toast.Style.Animated, title: work });
	try {
		toast.title = await fn();
		toast.style = Toast.Style.Success;
		return true;
	} catch (e) {
		toast.title = errorText(e);
		toast.style = Toast.Style.Failure;
		return false;
	}
}

// Dictation's panel says how it went, once the launcher is gone.
async function leaveAnd(args: string[]) {
	start(args);
	await closeMainWindow({ clearRootSearch: true });
}

function DraftItem(props: { d: Draft; reload: () => void }): ReactNode {
	const { d, reload } = props;
	const again = (lang?: string) => leaveAnd(["act", "again", d.id, "--show", ...(lang ? ["--lang", lang] : [])]);
	return (
		<List.Item
			id={d.id}
			title={title(d)}
			accessories={[{ text: when(d.started) }]}
			detail={
				<List.Item.Detail
					markdown={markdown(d.text) || title(d)}
					metadata={
						<List.Item.Detail.Metadata>
							{facts(d).map(([k, v]) => (
								<List.Item.Detail.Metadata.Label key={k} title={k} text={v} />
							))}
						</List.Item.Detail.Metadata>
					}
				/>
			}
			actions={
				<ActionPanel>
					<ActionPanel.Section>
						<Action title={d.text ? "Paste" : "Transcribe and Paste"} icon={Icon.TextCursor} onAction={() => leaveAnd(pasteArgs(d))} />
						{!!d.text && (
							<Action
								title="Copy"
								icon={Icon.CopyClipboard}
								onAction={async () => {
									if (
										await told("Copying…", async () => {
											await run("recover", d.id, "--copy", "--all");
											return "Copied";
										})
									)
										reload();
								}}
							/>
						)}
						<Action
							title="Play the Recording"
							icon={Icon.Play}
							shortcut={ctrl("p")}
							onAction={() => told("Opening the recording…", () => run("play", d.id))}
						/>
					</ActionPanel.Section>
					<ActionPanel.Section>
						<Action title="Transcribe Again" icon={Icon.ArrowClockwise} shortcut={ctrl("r")} onAction={() => again()} />
						<Action
							title={`Transcribe Again as ${languageName(other(d.lang))}`}
							icon={Icon.ArrowClockwise}
							onAction={() => again(other(d.lang))}
						/>
					</ActionPanel.Section>
					<ActionPanel.Section>
						<Action
							title="Discard…"
							icon={Icon.Trash}
							style="destructive"
							shortcut={ctrl("x")}
							onAction={async () => {
								const ok = await confirmAlert({
									title: "Discard this dictation?",
									message: "The recording and its text are deleted for good.",
									primaryAction: { title: "Discard", style: Alert.ActionStyle.Destructive },
								});
								if (!ok) return;
								await told("Discarding…", async () => {
									await run("discard", d.id);
									return "Discarded";
								});
								reload();
							}}
						/>
					</ActionPanel.Section>
				</ActionPanel>
			}
		/>
	);
}

// One setting: its values, the chosen one marked; choosing goes back.
function Pick(props: { title: string; note: string; choices: Choice[]; choose: (id: string) => Promise<unknown>; done: () => void }): ReactNode {
	const { pop } = useNavigation();
	return (
		<List navigationTitle={props.title} searchBarPlaceholder={props.title}>
			<List.Section title={props.note}>
				{props.choices.map((c) => (
					<List.Item
						key={c.id}
						title={c.title}
						icon={c.chosen ? Icon.Checkmark : Icon.Circle}
						accessories={c.note ? [{ text: c.note }] : []}
						actions={
							<ActionPanel>
								<Action
									title="Choose"
									icon={Icon.Checkmark}
									onAction={async () => {
										const ok = await told("Saving…", async () => {
											await props.choose(c.id);
											return `Next dictation: ${c.title}`;
										});
										props.done();
										if (ok) pop();
									}}
								/>
							</ActionPanel>
						}
					/>
				))}
			</List.Section>
		</List>
	);
}

function SettingItems(props: { s: Settings; query: string; reload: () => void }): ReactNode {
	const { s, reload } = props;
	const choice = (now: string) => (id: string, title: string, note = "") => ({ id, title, note, chosen: id === now });
	const lang = choice(s.lang);
	const mode = choice(s.mode);
	const tier = choice(s.tier);
	const mic = s.mic.preferred ? s.mic.current.label : `Automatic: ${s.mic.current.label}`;
	const rows = [
		{
			id: "lang",
			title: "Language",
			icon: Icon.Globe01,
			value: s.lang === "keyboard" ? `Follows the keyboard: ${languageName(s.now)}` : languageName(s.lang),
			short: s.lang === "keyboard" ? "By keyboard" : undefined,
			note: "Language of the next dictations",
			choices: [
				lang("keyboard", "Follows the keyboard", `now ${languageName(s.now)}`),
				lang("en", "English"),
				lang("ar", "Arabic"),
				lang("mixed", "Mixed", "recognised as you speak"),
			],
		},
		{
			id: "input",
			title: "Microphone",
			icon: Icon.Microphone,
			value: mic,
			short: s.mic.preferred ? undefined : "Automatic",
			note: "Microphone of the next dictations",
			choices: micRows(s.mic),
		},
		{
			id: "mode",
			title: "Text appears",
			icon: Icon.TextCursor,
			value: s.mode === "stream" ? "At each pause" : "When you stop",
			note: "When the text of the next dictations appears",
			choices: [mode("batch", "When you stop", "pasted at once"), mode("stream", "At each pause", "typed as you speak")],
		},
		{
			id: "tier",
			title: "Kind",
			icon: Icon.Tag,
			value: s.tier === "auto" ? "From the app" : s.tier === "work" ? "Work" : "Personal",
			note: "Only the next dictation, for 5 minutes",
			choices: [tier("auto", "From the app"), tier("work", "Work"), tier("personal", "Personal")],
		},
	].filter((r) => `${r.title} ${r.value}`.toLowerCase().includes(props.query.trim().toLowerCase()));
	if (!rows.length) return null;
	return (
		<List.Section title="Next dictation">
			{rows.map((r) => (
				<List.Item
					key={r.id}
					id={r.id}
					title={r.title}
					icon={r.icon}
					accessories={[{ text: clip(r.short ?? r.value, 14) }]}
					detail={<List.Item.Detail markdown={`${markdown(r.note)}: **${markdown(r.value)}**`} />}
					actions={
						<ActionPanel>
							<Action.Push
								title="Change"
								icon={r.icon}
								target={<Pick title={r.title} note={r.note} choices={r.choices} choose={(v) => run(r.id, v)} done={reload} />}
							/>
						</ActionPanel>
					}
				/>
			))}
		</List.Section>
	);
}

export default function Dictation(): ReactNode {
	const [all, setAll] = useState<Draft[] | null>(null);
	const [s, setS] = useState<Settings | null>(null);
	const [error, setError] = useState("");
	const [query, setQuery] = useState("");
	const reload = () => {
		drafts().then(setAll, (e) => {
			setAll([]);
			setError(errorText(e));
		});
		settings().then(setS, (e) => setError(errorText(e)));
	};
	useEffect(reload, []);
	const { waiting, recent } = sections((all ?? []).filter((d) => matches(d, query)));
	const item = (d: Draft) => <DraftItem key={d.id} d={d} reload={reload} />;
	return (
		<List
			isShowingDetail
			isLoading={!all || !s}
			filtering={false}
			onSearchTextChange={setQuery}
			searchBarPlaceholder="Search what you dictated"
			navigationTitle="Dictation"
		>
			<List.EmptyView
				title={error ? "Couldn't read the dictations" : query ? "Nothing you dictated matches" : "Nothing dictated yet"}
				description={error}
				icon={error ? Icon.Warning : Icon.Microphone}
			/>
			{waiting.length > 0 && (
				<List.Section title={`Not pasted yet · ${waiting.length}`}>{waiting.map(item)}</List.Section>
			)}
			{recent.length > 0 && <List.Section title="Recent">{recent.map(item)}</List.Section>}
			{s && <SettingItems s={s} query={query} reload={reload} />}
		</List>
	);
}
