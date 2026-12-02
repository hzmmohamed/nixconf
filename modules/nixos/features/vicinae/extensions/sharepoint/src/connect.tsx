// "Connect SharePoint Library" (frame 6A): sign in (only when asked), pick
// the site, pick the library, name it, `sharepoint add`.
import { Action, ActionPanel, Form, Icon, List, useNavigation } from "@vicinae/api";
import { type ReactNode, useEffect, useState } from "react";
import { errorText, libraries, notSignedIn, run, type Site, signIn, sites, slug } from "./lib";
import { Done, FolderBrowser, withToast } from "./ui";

const READ_ONLY = "Read-only: this PC can read your SharePoint files, never change them";

// Same default as `sharepoint add`: the site's slug, plus the library's
// unless it is the site's main one.
function defaultName(site: Site, library: string): string {
	const base = site.id === "onedrive" ? "onedrive" : slug(site.name, "site");
	return ["Documents", "Shared Documents", "OneDrive"].includes(library) ? base : `${base}-${slug(library)}`;
}

function Connected(props: { remote: string; site: string; library: string }): ReactNode {
	const { remote } = props;
	return (
		<Done
			title={`Connected ${remote}`}
			subtitle={`${props.site} › ${props.library} · read-only`}
			actions={
				<ActionPanel>
					<Action
						title="Mount Now"
						icon={Icon.HardDrive}
						onAction={() =>
							withToast(`Mounting ${remote}…`, () => run(["mount", remote]).then((o) => o.trim() || "Mounted"))
						}
					/>
					<Action.Push title="Keep a Folder Offline" icon={Icon.Download} target={<FolderBrowser remote={remote} />} />
				</ActionPanel>
			}
		/>
	);
}

function NameStep(props: { site: Site; library: Site }): ReactNode {
	const { push } = useNavigation();
	const [error, setError] = useState<string | undefined>();
	const submit = async (v: Form.Values) => {
		const name = String(v.name ?? "").trim();
		if (!/^[a-z0-9][a-z0-9_-]*$/.test(name)) {
			setError("Lowercase letters, digits, - and _");
			return;
		}
		const ok = await withToast(`Connecting ${name}…`, async () => {
			await run(["add", name, props.site.id, props.library.name]);
			return `Connected ${name}`;
		});
		if (ok) push(<Connected remote={name} site={props.site.name} library={props.library.name} />);
	};
	return (
		<Form
			navigationTitle={`Connect ${props.library.name}`}
			actions={
				<ActionPanel>
					<Action.SubmitForm title="Connect" onSubmit={submit} />
				</ActionPanel>
			}
		>
			<Form.Description title="Library" text={`${props.library.name}, in ${props.site.name}`} />
			<Form.TextField
				id="name"
				title="Name here"
				defaultValue={defaultName(props.site, props.library.name)}
				error={error}
				onChange={() => setError(undefined)}
				info="The library's name on this PC: its mount folder, and the prefix of copies (<name>:<folder>)"
			/>
			<Form.Description text={READ_ONLY} />
		</Form>
	);
}

function LibraryStep(props: { site: Site }): ReactNode {
	const [libs, setLibs] = useState<Site[] | null>(null);
	const [error, setError] = useState<string | null>(null);
	useEffect(() => {
		libraries(props.site.id).then(setLibs, (e) => setError(errorText(e)));
	}, [props.site.id]);
	return (
		<List isLoading={!libs && !error} navigationTitle={props.site.name} searchBarPlaceholder="Filter libraries">
			{error && <List.EmptyView title="Couldn't list the libraries" description={error} icon={Icon.Warning} />}
			<List.Section title={`Step 3 of 3: libraries in ${props.site.name}`}>
				{libs?.map((l) => (
					<List.Item
						key={l.id}
						title={l.name}
						subtitle={l.web_url ?? undefined}
						icon={Icon.Folder}
						actions={
							<ActionPanel>
								<Action.Push title="Pick This Library" target={<NameStep site={props.site} library={l} />} />
							</ActionPanel>
						}
					/>
				))}
			</List.Section>
		</List>
	);
}

export function Connect(): ReactNode {
	const [list, setList] = useState<Site[] | null>(null);
	const [signedIn, setSignedIn] = useState<boolean | null>(null);
	const [error, setError] = useState<string | null>(null);
	const load = () => {
		setError(null);
		sites().then(
			(xs) => {
				setSignedIn(true);
				setList(xs);
			},
			(e) => {
				// Exit 3: no valid sign-in. Anything else is an error, never "no sites".
				if (notSignedIn(e)) setSignedIn(false);
				else setError(errorText(e));
				setList([]);
			},
		);
	};
	useEffect(load, []);
	const refresh = <Action title="Refresh" icon={Icon.ArrowClockwise} onAction={load} />;
	return (
		<List isLoading={list === null} navigationTitle="Connect a library" searchBarPlaceholder="Filter sites">
			<List.Section title="Step 1 of 3: sign in">
				<List.Item
					title={signedIn === false ? "Sign in to Microsoft" : signedIn ? "Signed in" : "Checking the sign-in…"}
					subtitle={READ_ONLY}
					icon={signedIn ? Icon.CheckCircle : Icon.Key}
					actions={
						<ActionPanel>
							{signedIn === false && (
								<Action
									title="Sign In"
									icon={Icon.Key}
									onAction={async () => {
										await withToast("Opening the Microsoft sign-in…", async () => {
											await signIn();
											return "Finish in the browser, then Refresh";
										});
									}}
								/>
							)}
							{refresh}
						</ActionPanel>
					}
				/>
			</List.Section>
			{error && (
				<List.Section title="Step 2 of 3: sites you can open">
					<List.Item
						title="Couldn't list the sites"
						subtitle={error}
						icon={Icon.Warning}
						actions={<ActionPanel>{refresh}</ActionPanel>}
					/>
				</List.Section>
			)}
			{signedIn && (
				<List.Section title="Step 2 of 3: sites you can open" subtitle={`${list?.length ?? 0} sites`}>
					{list?.map((site) => (
						<List.Item
							key={site.id}
							title={site.name}
							subtitle={site.web_url ?? "personal work files"}
							icon={site.id === "onedrive" ? Icon.Person : Icon.Building}
							actions={
								<ActionPanel>
									<Action.Push title="Pick This Site" target={<LibraryStep site={site} />} />
									{refresh}
								</ActionPanel>
							}
						/>
					))}
				</List.Section>
			)}
		</List>
	);
}

export default function Command(): ReactNode {
	return <Connect />;
}
