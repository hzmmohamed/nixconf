// The SharePoint CLI, as the launcher sees it. Everything here is reading
// state or calling `sharepoint` (and rclone/du for browsing and the cache);
// the logic lives in the CLI and sharepoint-core.
import { execFile } from "node:child_process";
import { existsSync } from "node:fs";
import { readdir, readFile, stat } from "node:fs/promises";
import { homedir } from "node:os";
import { basename, join } from "node:path";

// ------------------------------------------------------------ state formats

export type Remote = { state: "ok" | "signin" | "error" | "unset"; checked: string | null; error: string | null };
export type Copy = {
	kind: "nix" | "adhoc";
	source: string;
	dir: string;
	state: "ok" | "running" | "failed" | "paused" | "never";
	last_ok: string | null;
	last_attempt: string | null;
	duration_s: number;
	transferred: number;
	bytes: number;
	deleted: number;
	edits_set_aside: number;
	error_class: string | null;
	error: string | null;
};
export type Backup = {
	source: string;
	dir: string;
	state: "ok" | "running" | "failed" | "never";
	last_ok: string | null;
	last_attempt: string | null;
	duration_s: number;
	bytes_current: number;
	bytes_versions: number;
	budget_bytes: number | null;
	keep_days: number;
	versions: number;
	oldest_version: string | null;
	added: number;
	changed: number;
	deleted: number;
	error_class: string | null;
	error: string | null;
};
export type Library = { site: string; library: string; web_url: string | null };
export type Status = {
	version: number;
	updated: string | null;
	paused: boolean;
	paused_by?: string | null;
	remotes: Record<string, Remote>;
	copies: Record<string, Copy>;
	backups: Record<string, Backup>;
	// Added live by `status --json`:
	mounts: Record<string, "active" | "inactive">;
	mount_dir: string;
	libraries: Record<string, Library>;
};
export type Site = { id: string; name: string; web_url: string | null };
export type Change = { backup: string; stamp: string; op: "+" | "*" | "-"; path: string };
export type Version = { path: string; stamp: string; size: number };
export type Entry = { Path: string; Name: string; Size: number; ModTime: string; IsDir: boolean };

// ------------------------------------------------------------ running things

// Exit code and stderr of a failed command (`sharepoint` exits 3 when not signed in).
export class CommandError extends Error {
	code: number | null;
	constructor(message: string, code: number | null) {
		super(message);
		this.code = code;
	}
}

function candidates(cmd: string): string[] {
	const user = process.env.USER ?? "";
	return [
		cmd,
		...(user ? [`/etc/profiles/per-user/${user}/bin/${cmd}`] : []),
		join(homedir(), ".nix-profile", "bin", cmd),
		`/run/current-system/sw/bin/${cmd}`,
	];
}

export function exec(cmd: string, args: string[], timeout = 120_000): Promise<string> {
	const tries = candidates(cmd);
	return new Promise((resolve, reject) => {
		const attempt = (i: number) => {
			execFile(tries[i], args, { timeout, maxBuffer: 64 * 1024 * 1024 }, (err, stdout, stderr) => {
				if (err && (err as NodeJS.ErrnoException).code === "ENOENT" && i + 1 < tries.length)
					return attempt(i + 1);
				if (err) {
					const code = typeof err.code === "number" ? err.code : null;
					return reject(new CommandError(stderr.trim() || err.message, code));
				}
				resolve(stdout);
			});
		};
		attempt(0);
	});
}

export const run = (args: string[], timeout?: number) => exec("sharepoint", args, timeout);

export async function status(): Promise<Status> {
	return JSON.parse(await run(["status", "--json"])) as Status;
}

// The only sign-in path: the user asked for it. Detached, as the
// notification's "Sign in" does: rclone opens Microsoft's page in the browser.
// The CLI by absolute path: the user manager's PATH may lack the profiles.
export async function signIn(): Promise<void> {
	const cli = candidates("sharepoint").find((c) => c.includes("/") && existsSync(c)) ?? "sharepoint";
	await exec("systemd-run", ["--user", "--collect", "--quiet", "--", cli, "login"]);
}

// A notification-style fix that the CLI has no verb for (sharepoint-core act).
export async function coreAct(action: string, problem: string): Promise<void> {
	await exec("sharepoint-core", ["act", action, problem]);
}

export async function sites(): Promise<Site[]> {
	return JSON.parse(await run(["sites", "--json"])) as Site[];
}

export async function libraries(site: string): Promise<Site[]> {
	return JSON.parse(await run(["libraries", site, "--json"])) as Site[];
}

export async function listFolder(remote: string, path: string): Promise<Entry[]> {
	const out = await exec("rclone", ["lsjson", "--max-depth", "1", `${remote}:${path}`]);
	return (JSON.parse(out) as Entry[]).sort(
		(a, b) => Number(b.IsDir) - Number(a.IsDir) || a.Name.localeCompare(b.Name),
	);
}

export async function changes(since = "7d"): Promise<Change[]> {
	return JSON.parse(await run(["changes", "--since", since, "--json"])) as Change[];
}

export async function versions(backup: string, query: string): Promise<Version[]> {
	return JSON.parse(await run(["versions", backup, query])) as Version[];
}

// Restored file's path (~/Restored/<backup>/...).
export async function restore(backup: string, path: string, version?: string): Promise<string> {
	return (await run(["restore", backup, path, ...(version ? ["--version", version] : [])])).trim();
}

export const errorText = (e: unknown) => (e instanceof Error ? e.message : String(e));
export const notSignedIn = (e: unknown) => e instanceof CommandError && e.code === 3;

// ------------------------------------------------------------ formatting

export function ago(iso: string | null, now: number = Date.now()): string {
	if (!iso) return "never";
	const t = Date.parse(iso);
	if (Number.isNaN(t)) return "never";
	const s = Math.max(0, Math.round((now - t) / 1000));
	if (s < 60) return "just now";
	if (s < 3600) return `${Math.floor(s / 60)} min ago`;
	if (s < 86400) return `${Math.floor(s / 3600)} h ago`;
	return `${Math.floor(s / 86400)} d ago`;
}

export function bytes(n: number | null | undefined): string {
	if (!n) return "0 B";
	const units = ["B", "KB", "MB", "GB", "TB"];
	let i = 0;
	let v = n;
	while (v >= 1024 && i < units.length - 1) {
		v /= 1024;
		i++;
	}
	return `${v >= 10 || i === 0 ? Math.round(v) : v.toFixed(1)} ${units[i]}`;
}

// Same slug as `sharepoint add` (lowercase, runs of anything else → "-"),
// with a fallback for names that have no Latin letters or digits.
export function slug(s: string, fallback = "library"): string {
	const out = s
		.toLowerCase()
		.replace(/[^a-z0-9]+/g, "-")
		.replace(/^-+|-+$/g, "");
	return out || fallback;
}

// sharepoint-core's web_link: the drive's web address plus the path, each
// segment percent-encoded (Python quote(safe="")), the base kept as given.
function quote(s: string, safe: string): string {
	return Array.from(new TextEncoder().encode(s))
		.map((b) => {
			const c = String.fromCharCode(b);
			return b < 128 && (/[A-Za-z0-9_.\-~]/.test(c) || safe.includes(c))
				? c
				: `%${b.toString(16).toUpperCase().padStart(2, "0")}`;
		})
		.join("");
}

export function webLink(webUrl: string, rel: string): string {
	const base = quote(webUrl.replace(/\/+$/, ""), ":/%");
	return [base, ...rel.split("/").filter(Boolean).map((p) => quote(p, ""))].join("/");
}

export function splitSource(source: string): [string, string] {
	const i = source.indexOf(":");
	return i < 0 ? [source, ""] : [source.slice(0, i), source.slice(i + 1)];
}

// SharePoint web link of <remote>:<path>, or null when the library's address is unknown.
export function linkOf(s: Status, remote: string, path: string): string | null {
	const wu = s.libraries[remote]?.web_url;
	return wu ? webLink(wu, path) : null;
}

// ------------------------------------------------------------ local files

const cacheHome = () => process.env.XDG_CACHE_HOME || join(homedir(), ".cache");
export const vfsDir = () => join(cacheHome(), "rclone-sharepoint", "vfs");
const indexDir = () => join(cacheHome(), "sharepoint", "index");

export async function cacheTotal(): Promise<number | null> {
	if (!existsSync(vfsDir())) return 0;
	try {
		return Number((await exec("du", ["-sb", vfsDir()])).split("\t")[0]);
	} catch {
		return null;
	}
}

export type CachedFile = { remote: string; path: string; size: number };

export async function largestCached(n = 20): Promise<CachedFile[]> {
	const root = vfsDir();
	const out: CachedFile[] = [];
	const walk = async (dir: string) => {
		for (const e of await readdir(dir, { withFileTypes: true }).catch(() => [])) {
			const p = join(dir, e.name);
			if (e.isDirectory()) await walk(p);
			else if (e.isFile()) {
				const rel = p.slice(root.length + 1).split("/");
				out.push({ remote: rel[0], path: rel.slice(1).join("/"), size: (await stat(p)).blocks * 512 });
			}
		}
	};
	await walk(root);
	return out.sort((a, b) => b.size - a.size).slice(0, n);
}

// Nightly `rclone lsf -R --files-only` listings, one per library.
export type Hit = { remote: string; path: string };
let index: Hit[][] | null = null;

export async function searchIndex(query: string, max = 50): Promise<Hit[]> {
	if (!index) {
		const files = await readdir(indexDir()).catch(() => [] as string[]);
		index = await Promise.all(
			files
				.filter((f) => f.endsWith(".txt"))
				.map(async (f) => {
					const remote = basename(f, ".txt");
					const text = await readFile(join(indexDir(), f), "utf8").catch(() => "");
					return text
						.split("\n")
						.filter(Boolean)
						.map((path) => ({ remote, path }));
				}),
		);
	}
	const q = query.toLowerCase();
	const hits: Hit[] = [];
	for (const lib of index)
		for (const h of lib) {
			if (basename(h.path).toLowerCase().includes(q)) hits.push(h);
			if (hits.length >= max) return hits;
		}
	return hits;
}
