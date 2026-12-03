// "Add a SharePoint Project" (frame 11A, A new project): paste a site's
// link, tick its libraries (Space), Enter runs `sharepoint add-project`,
// which connects and mounts them in one project folder.
import { Action, ActionPanel, Color, Icon, List, open } from "@vicinae/api";
import { existsSync } from "node:fs";
import { type ReactNode, useEffect, useState } from "react";
import {
	addProject,
	CommandError,
	errorText,
	libraries,
	notSignedIn,
	type ProjectPlan,
	projectPlan,
	type Site,
	type Status,
	signIn,
	siteUrlOf,
	sites,
	status,
} from "./lib";
import { Done, withToast } from "./ui";

// SharePoint's own libraries, not a project's files (as add-project skips them).
const SYSTEM = ["Site Assets", "Form Templates", "Style Library", "Site Pages", "Preservation Hold Library"];
const same = (a: string | null | undefined, b: string | null | undefined) =>
	!!a && !!b && a.replace(/\/+$/, "").toLowerCase() === b.replace(/\/+$/, "").toLowerCase();

type Loaded =
	| { site: string; libs: Site[]; s: Status | null; plan: ProjectPlan | null }
	| { error: string; signin: boolean };

// The core's plan (`project-plan`): the folder add-project will use.
function where(plan: ProjectPlan | null): string {
	if (!plan) return "?";
	if (!plan.dir) return "No projects folder: each library is mounted on its own";
	return plan.exists ? `${plan.dir}/ (adds to it)` : `${plan.dir}/`;
}

export function AddProject(): ReactNode {
	const [text, setText] = useState("");
	const [loaded, setLoaded] = useState<Loaded | null>(null);
	const [picked, setPicked] = useState<Set<string>>(new Set());
	// The project folder once added (null: the CLI printed none).
	const [doneDir, setDoneDir] = useState<string | null | undefined>(undefined);
	const siteUrl = siteUrlOf(text);

	useEffect(() => {
		setLoaded(null);
		if (!siteUrl) return;
		let live = true;
		Promise.all([libraries(siteUrl), sites().catch(() => []), status().catch(() => null)]).then(
			([libs, all, s]) => {
				if (!live) return;
				const name =
					all.find((x) => same(x.web_url, siteUrl))?.name ?? decodeURIComponent(siteUrl.split("/").pop() ?? siteUrl);
				const connected = new Set(Object.values(s?.libraries ?? {}).map((l) => l.web_url?.toLowerCase()));
				setPicked(new Set(libs.filter((l) => !SYSTEM.includes(l.name) && !connected.has(l.web_url?.toLowerCase())).map((l) => l.name)));
				projectPlan(siteUrl, name).then(
					(plan) => live && setLoaded({ site: name, libs, s, plan }),
					() => live && setLoaded({ site: name, libs, s, plan: null }),
				);
			},
			(e) => live && setLoaded({ error: errorText(e), signin: notSignedIn(e) || (e instanceof CommandError && e.code === 6) }),
		);
		return () => {
			live = false;
		};
	}, [siteUrl]);

	const ok = loaded && "libs" in loaded ? loaded : null;
	const connectedUrl = (l: Site) =>
		Object.values(ok?.s?.libraries ?? {}).some((x) => same(x.web_url, l.web_url));
	const chosen = ok ? ok.libs.filter((l) => picked.has(l.name)) : [];
	const toggle = (n: string) =>
		setPicked((p) => {
			const q = new Set(p);
			if (q.has(n)) q.delete(n);
			else q.add(n);
			return q;
		});
	const signedIn = ok?.s ? Object.values(ok.s.remotes).some((r) => r.state === "ok") : true;

	const detail = !!ok && !!siteUrl && (
		<List.Item.Detail
			markdown={`**${ok.site}** · New project\n\nOne step. The folder is there in about 5 seconds; files download when opened.`}
			metadata={
				<List.Item.Detail.Metadata>
					<List.Item.Detail.Metadata.Label title="Creates" text={where(ok.plan)} />
					<List.Item.Detail.Metadata.Label
						title="Inside"
						text={chosen.length ? `${chosen.map((l) => l.name).join(", ")} (read-only), drafts, AGENTS.md` : "Nothing chosen yet"}
					/>
					<List.Item.Detail.Metadata.Label title="Offline" text="Nothing yet: add folders later" />
					<List.Item.Detail.Metadata.Label title="Agents may write" text="Nowhere yet" />
					<List.Item.Detail.Metadata.Label
						title="Sign-in"
						text={signedIn ? "Already signed in" : { value: "Sign in first (Ctrl K)", color: Color.Orange }}
					/>
				</List.Item.Detail.Metadata>
			}
		/>
	);

	const add = async () => {
		if (!ok || !siteUrl) return;
		if (chosen.length === 0) {
			await withToast("Adding the project…", async () => {
				throw new Error("No library chosen: Space ticks one");
			});
			return;
		}
		let dir: string | null = null;
		const done = await withToast(`Adding ${ok.site}…`, async () => {
			dir = await addProject(siteUrl, chosen.map((l) => l.name));
			return `Added ${ok.site}`;
		});
		// Offered only when the CLI named the folder and it is there.
		if (done) setDoneDir(dir && existsSync(dir) ? dir : null);
	};
	if (doneDir !== undefined && ok)
		return (
			<Done
				title={`Added ${ok.site}`}
				subtitle={doneDir ?? undefined}
				actions={<ActionPanel>{!!doneDir && <Action title="Open the Project Folder" icon={Icon.Folder} onAction={() => open(doneDir)} />}</ActionPanel>}
			/>
		);

	const actions = (l?: Site) => (
		<ActionPanel>
			<Action title="Add Project" icon={Icon.Plus} onAction={add} />
			{l && !connectedUrl(l) && (
				<Action
					title={picked.has(l.name) ? "Skip This Library" : "Browse This Library"}
					icon={picked.has(l.name) ? Icon.Circle : Icon.CheckCircle}
					shortcut={{ modifiers: [], key: "space" }}
					onAction={() => toggle(l.name)}
				/>
			)}
			{!signedIn && (
				<Action
					title="Sign In"
					icon={Icon.Key}
					onAction={() => withToast("Opening the Microsoft sign-in…", () => signIn().then(() => "Finish signing in in the browser"))}
				/>
			)}
		</ActionPanel>
	);

	return (
		<List
			isLoading={!!siteUrl && loaded === null}
			isShowingDetail={!!ok}
			onSearchTextChange={setText}
			throttle
			searchBarPlaceholder="Paste the link of a SharePoint site"
			navigationTitle={ok ? `${ok.libs.length} libraries on this site · ${chosen.length} chosen` : "Add a project"}
		>
			<List.EmptyView
				title={text && !siteUrl ? "Not a site link" : "Paste a SharePoint site's link"}
				description="Any link into the site works: its home page, a library, a file. Each library becomes a folder in the project, read-only."
				icon={Icon.Link}
			/>
			{loaded && "error" in loaded && (
				<List.Section title="Project site">
					<List.Item
						title={loaded.signin ? "Sign in to SharePoint first" : "Couldn't list the site's libraries"}
						subtitle={loaded.error}
						icon={{ source: Icon.Warning, tintColor: Color.Orange }}
						actions={
							<ActionPanel>
								{loaded.signin && (
									<Action
										title="Sign In"
										icon={Icon.Key}
										onAction={() =>
											withToast("Opening the Microsoft sign-in…", () => signIn().then(() => "Finish in the browser, then paste again"))
										}
									/>
								)}
							</ActionPanel>
						}
					/>
				</List.Section>
			)}
			{ok && (
				<List.Section title="Project site">
					<List.Item title={ok.site} subtitle="from the pasted link" icon={Icon.Building} detail={detail} actions={actions()} />
				</List.Section>
			)}
			{ok && (
				<List.Section title="Its libraries" subtitle="Space toggles a library">
					{ok.libs.map((l) => {
						const conn = connectedUrl(l);
						const on = picked.has(l.name);
						return (
							<List.Item
								key={l.id}
								title={l.name}
								icon={conn || on ? Icon.CheckCircle : Icon.Circle}
								accessories={[
									{
										text: conn
											? "connected already"
											: on
												? { value: "browse", color: Color.Green }
												: "skip",
									},
								]}
								detail={detail}
								actions={actions(l)}
							/>
						);
					})}
				</List.Section>
			)}
		</List>
	);
}

export default function Command(): ReactNode {
	return <AddProject />;
}
