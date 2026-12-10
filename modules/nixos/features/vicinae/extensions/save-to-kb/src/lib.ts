// "Save to kb": the pure parts (which clipboard text is a link, a page's
// title, the name when there is none, the form's checks, kb's argv) and the
// one process call, `kb add Item <name> --url <link> --why -`, the why on
// stdin so it never shows in a process list.
import { spawn } from "node:child_process";

// The kb binary. Nix puts kb's store path here at build time (kb.nix);
// from a checkout it is the one on PATH.
export const KB = "kb";

export type Fields = { link: string; name: string; why: string };

// The text, trimmed, when it is one http(s) URL and nothing else.
export function linkOf(text: string | undefined): string | null {
	const t = (text ?? "").trim();
	if (!t || /\s/.test(t)) return null;
	try {
		const u = new URL(t);
		return u.protocol === "http:" || u.protocol === "https:" ? t : null;
	} catch {
		return null;
	}
}

const ENTITIES: Record<string, string> = { amp: "&", lt: "<", gt: ">", quot: '"', apos: "'", nbsp: " " };

// The page's first <title>, entities decoded, whitespace collapsed.
export function titleOf(html: string): string | null {
	const m = /<title\b[^>]*>([\s\S]*?)<\/title>/i.exec(html);
	if (!m) return null;
	const text = m[1]
		.replace(/&(#x[0-9a-f]+|#\d+|[a-z]+);/gi, (all, e: string) => {
			if (e[0] !== "#") return ENTITIES[e.toLowerCase()] ?? all;
			const code = e[1] === "x" || e[1] === "X" ? parseInt(e.slice(2), 16) : parseInt(e.slice(1), 10);
			return code > 0 && code <= 0x10ffff ? String.fromCodePoint(code) : all;
		})
		.replace(/\s+/g, " ")
		.trim();
	return text || null;
}

// When the title can't be had: host + path, without the trailing slash.
export function fallbackName(link: string): string {
	const u = new URL(link);
	let path = u.pathname.replace(/\/+$/, "");
	try {
		path = decodeURIComponent(path);
	} catch {
		// keep it encoded
	}
	return u.host + path;
}

// What stops a save, per field. No save without a why.
export function problems(f: Fields): Partial<Record<keyof Fields, string>> {
	const out: Partial<Record<keyof Fields, string>> = {};
	if (!f.why.trim()) out.why = "Say why it's worth keeping";
	if (!linkOf(f.link)) out.link = "An http(s) link";
	if (!f.name.trim()) out.name = "A name";
	return out;
}

export const addArgs = (name: string, link: string) => ["add", "Item", name, "--url", link, "--why", "-"];

// Run kb with stdin; its stdout, or its stderr as the error.
export function runKb(args: string[], stdin: string, bin = KB): Promise<string> {
	return new Promise((resolve, reject) => {
		const p = spawn(bin, args, { stdio: ["pipe", "pipe", "pipe"] });
		let out = "";
		let err = "";
		p.stdout.on("data", (d) => (out += d));
		p.stderr.on("data", (d) => (err += d));
		p.on("error", reject);
		p.on("close", (code) => (code === 0 ? resolve(out) : reject(new Error(err.trim() || `kb exited with ${code}`))));
		p.stdin.end(stdin);
	});
}

// Check, then `kb add`; the saved name.
export async function save(f: Fields, run: typeof runKb = runKb): Promise<string> {
	const bad = Object.values(problems(f));
	if (bad.length) throw new Error(bad.join("; "));
	const name = f.name.trim();
	await run(addArgs(name, f.link.trim()), f.why.trim());
	return name;
}
