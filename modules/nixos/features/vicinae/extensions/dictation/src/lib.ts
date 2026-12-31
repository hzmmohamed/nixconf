// The Dictation page's data and words. Everything comes from `dictate`
// (drafts --json, settings) and goes back through it; how a paste went is
// told by dictation's own panel, not here.
import { execFile, spawn } from "node:child_process";

// Nix puts dictate's store path here at build time (dictation.nix); from a
// checkout it is the one on PATH.
export const DICTATE = "dictate";

export type Draft = {
	id: string;
	status: "recording" | "transcribing" | "pending" | "interrupted" | "done" | "cancelled";
	duration: number;
	lang: string;
	started: string | null;
	text: string;
	app: string;
	tier: string;
	delivered: string | null;
	kept_until: number | null;
	parts: number;
	missing: number;
};
export type Mics = {
	preferred: string | null;
	current: { name: string | null; label: string };
	inputs: { name: string; label: string; kind: string }[];
};
export type Settings = { lang: string; now: string; mode: string; tier: string; mic: Mics };

// ------------------------------------------------------------ calls

const env = { ...process.env, DICTATE_QUIET: "1" }; // the page says it itself

export function run(...args: string[]): Promise<string> {
	return new Promise((resolve, reject) => {
		execFile(DICTATE, args, { env, maxBuffer: 64 * 1024 * 1024 }, (err, stdout, stderr) =>
			err ? reject(new Error(stderr.trim().split("\n").pop()?.replace(/^dictate: /, "") || err.message)) : resolve(stdout.trim()),
		);
	});
}

// Outlives the page: pasting waits until the launcher has given the focus back.
export function start(args: string[]): void {
	spawn(DICTATE, args, { detached: true, stdio: "ignore" }).unref();
}

export const drafts = async () => JSON.parse(await run("drafts", "--json")) as Draft[];
export const settings = async () => JSON.parse(await run("settings")) as Settings;

// ------------------------------------------------------------ words

const LANGUAGES: Record<string, string> = {
	keyboard: "Follows the keyboard",
	mixed: "Mixed",
	auto: "Mixed",
	en: "English",
	ar: "Arabic",
};

export function languageName(code: string): string {
	if (LANGUAGES[code]) return LANGUAGES[code];
	try {
		return new Intl.DisplayNames(["en"], { type: "language" }).of(code) ?? code;
	} catch {
		return code;
	}
}

// The language a dictation was most likely meant in, when it was the wrong one.
export const other = (lang: string) => (lang === "ar" ? "en" : "ar");

export function length(sec: number): string {
	const s = Math.round(sec);
	return s < 60 ? `${s} s` : `${Math.round(s / 60)} min`;
}

const DAYS = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
const MONTHS = "January February March April May June July August September October November December".split(" ");
const midnight = (d: Date) => new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();

// "14:31" today, "Thu 17:05" this week, else "3 Nov 09:00".
export function when(iso: string | null, now = new Date()): string {
	// "+0200" -> "+02:00": strict parsers want the colon.
	const d = new Date((iso ?? "").replace(/([+-]\d\d)(\d\d)$/, "$1:$2"));
	if (Number.isNaN(d.getTime())) return "";
	const time = `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`;
	const days = Math.round((midnight(now) - midnight(d)) / 86400000);
	if (days <= 0) return time;
	return days < 7 ? `${DAYS[d.getDay()]} ${time}` : `${d.getDate()} ${MONTHS[d.getMonth()].slice(0, 3)} ${time}`;
}

const waits = (d: Draft) => d.status === "pending" || d.status === "interrupted";

export function title(d: Draft): string {
	const text = d.text.split(/\s+/).filter(Boolean).join(" ");
	if (text) return text;
	return `${d.status !== "interrupted" && d.parts > d.missing ? "No words recognised" : "Not transcribed yet"} · ${length(d.duration)}`;
}

export function sections(all: Draft[]): { waiting: Draft[]; recent: Draft[] } {
	return { waiting: all.filter(waits), recent: all.filter((d) => d.status === "done" || d.status === "cancelled") };
}

export function matches(d: Draft, query: string): boolean {
	const hay = `${title(d)} ${d.app}`.toLowerCase();
	return query
		.toLowerCase()
		.split(/\s+/)
		.every((w) => hay.includes(w));
}

export function facts(d: Draft, now = new Date()): [string, string][] {
	const until = d.kept_until ? new Date(d.kept_until * 1000) : null;
	const recorded = when(d.started, now);
	let how: [string, string];
	if (d.status === "cancelled") how = ["Not pasted", "You cancelled it"];
	else if (d.status === "interrupted") how = ["Not pasted", "The recording broke off"];
	else if (d.status === "pending" && d.missing)
		how = ["Not pasted", d.parts > 1 ? `${d.missing} of ${d.parts} parts are missing` : "The text is missing"];
	else if (d.status === "pending") how = ["Not pasted", d.text ? "The window didn't take it" : "No words recognised"];
	else if (d.delivered === "clipboard") how = ["Copied", "To the clipboard"];
	else how = d.app ? ["Pasted into", d.app] : ["Pasted", "Yes"];
	return [
		how,
		["Recorded", `${/^\d\d:/.test(recorded) ? "Today " : ""}${recorded} · ${length(d.duration)}`],
		["Language", languageName(d.lang)],
		["Kind", d.tier === "work" ? "Work" : "Personal"],
		["Kept until", until ? `${until.getDate()} ${MONTHS[until.getMonth()]}` : "You paste or discard it"],
	];
}

// The text exactly as it was said, in a view that reads markdown.
export const markdown = (text: string) => text.replace(/[\\`*_{}[\]()#+!|<>~]/g, "\\$&").replace(/^(\s*)([-\d]+)([.)\s])/gm, (_, a, b, c) => (b === "-" ? `${a}\\-${c}` : `${a}${b}\\${c}`));

// ------------------------------------------------------------ actions

export function pasteArgs(d: Draft): string[] {
	const what = d.status !== "pending" ? "paste" : d.missing ? "retry" : d.text ? "paste" : "again";
	return ["act", what, d.id, "--show", "--delay", "0.4"];
}

// The launcher cuts a long value without a mark.
export const clip = (text: string, n: number) => (text.length <= n ? text : `${text.slice(0, n - 1).trimEnd()}…`);

export type Choice = { id: string; title: string; note: string; chosen: boolean };

export function micRows(m: Mics): Choice[] {
	return [
		{ id: "auto", title: "Automatic", note: m.preferred ? "" : `now ${m.current.label}`, chosen: !m.preferred },
		...m.inputs.map((i) => ({
			id: i.name,
			title: i.label,
			note: i.kind === "headset" ? "Bluetooth headset" : "",
			chosen: i.name === m.preferred,
		})),
	];
}
