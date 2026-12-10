// "Save to kb": Why (focused first, required), Link (from the clipboard),
// Name (from the page's title, else host + path). Enter runs `kb add`.
import { Action, ActionPanel, Clipboard, closeMainWindow, Form, showToast, Toast } from "@vicinae/api";
import { type ReactNode, useEffect, useState } from "react";
import { fallbackName, type Fields, linkOf, problems, save, titleOf } from "./lib";

// The page's title, or host + path when it can't be had in time.
async function nameFor(link: string, signal: AbortSignal): Promise<string> {
	try {
		const res = await fetch(link, { signal: AbortSignal.any([signal, AbortSignal.timeout(4000)]), redirect: "follow" });
		if (res.ok && (res.headers.get("content-type") ?? "").includes("html")) {
			const title = titleOf((await res.text()).slice(0, 512 * 1024));
			if (title) return title;
		}
	} catch {
		// offline, slow or not a page: the fallback
	}
	return fallbackName(link);
}

export default function SaveToKb(): ReactNode {
	const [f, setF] = useState<Fields>({ link: "", name: "", why: "" });
	const [named, setNamed] = useState(false); // the user typed a name: keep it
	const [loading, setLoading] = useState(false);
	const [errors, setErrors] = useState<Partial<Record<keyof Fields, string>>>({});
	const set = (k: keyof Fields) => (v: string) => {
		setF((old) => ({ ...old, [k]: v }));
		setErrors((e) => ({ ...e, [k]: undefined }));
	};

	useEffect(() => {
		Clipboard.readText().then(
			(t) => {
				const link = linkOf(t);
				if (link) setF((old) => (old.link ? old : { ...old, link }));
			},
			() => undefined,
		);
	}, []);

	const link = linkOf(f.link);
	useEffect(() => {
		if (!link || named) return;
		const ctl = new AbortController();
		setLoading(true);
		nameFor(link, ctl.signal).then((name) => {
			if (ctl.signal.aborted) return;
			setF((old) => ({ ...old, name }));
			setLoading(false);
		});
		return () => {
			ctl.abort();
			setLoading(false);
		};
	}, [link, named]);

	const submit = async () => {
		const bad = problems(f);
		if (Object.keys(bad).length) return setErrors(bad);
		const toast = await showToast({ style: Toast.Style.Animated, title: "Saving to kb…" });
		try {
			const name = await save(f);
			toast.style = Toast.Style.Success;
			toast.title = `Saved ${name}`;
			await closeMainWindow();
		} catch (e) {
			toast.style = Toast.Style.Failure;
			toast.title = "Not saved";
			toast.message = e instanceof Error ? e.message : String(e);
		}
	};

	return (
		<Form
			navigationTitle="Save to kb"
			isLoading={loading}
			actions={
				<ActionPanel>
					<Action.SubmitForm title="Save to kb" onSubmit={submit} />
				</ActionPanel>
			}
		>
			<Form.TextArea
				id="why"
				title="Why"
				placeholder="Why is it worth keeping?"
				autoFocus
				value={f.why}
				onChange={set("why")}
				error={errors.why}
			/>
			<Form.TextField id="link" title="Link" placeholder="https://…" value={f.link} onChange={set("link")} error={errors.link} />
			<Form.TextField
				id="name"
				title="Name"
				placeholder={loading ? "Reading the page's title…" : "A name"}
				value={f.name}
				onChange={(v) => {
					setNamed(true);
					set("name")(v);
				}}
				error={errors.name}
			/>
		</Form>
	);
}
