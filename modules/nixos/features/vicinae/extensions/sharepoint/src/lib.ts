// The SharePoint CLI, as the launcher sees it. Everything here is reading
// state or calling `sharepoint` (and rclone/du for browsing and the cache);
// the logic lives in the CLI and sharepoint-core.
import { execFile } from "node:child_process";
import { existsSync } from "node:fs";
import { readdir, readFile, stat } from "node:fs/promises";
import { homedir } from "node:os";
import { basename, dirname, join } from "node:path";
import { pathToFileURL } from "node:url";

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
// remotes.json's entries (round-2 fields may be missing on older ones).
export type Library = {
	site: string;
	library: string;
	web_url: string | null;
	site_url?: string | null;
	project?: string | null;
	drive_id?: string | null;
};
export type Project = {
	slug: string;
	dir: string;
	site_url: string | null;
	site_name: string | null;
	libraries: { remote: string; dir: string; mounted: boolean }[];
	copies: string[];
	writable: string[];
};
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
	// Where each library is mounted (its project folder, or mount_dir/<remote>).
	mount_paths: Record<string, string>;
	projects: Project[];
};
export type Site = { id: string; name: string; web_url: string | null };
export type Change = { backup: string; stamp: string; op: "+" | "*" | "-"; path: string };
export type Version = { path: string; stamp: string; size: number };
export type Entry = { Path: string; Name: string; Size: number; ModTime: string; IsDir: boolean };
// `open --json`: what a link, path or name points at.
export type OpenInfo = {
	kind: "file" | "folder" | null;
	name: string | null;
	remote: string | null;
	rel: string | null;
	local: string | null;
	web_url: string | null;
	versions_url: string | null;
	modified: string | null;
	modified_by: string | null;
	size: number | null;
	site: string | null;
	library: string | null;
	drive_id: string | null;
	site_id: string | null;
	copies: string[];
	connected: boolean;
};
// `search --json`: connected libraries first, Graph's ranking within each.
export type SearchHit = {
	name: string | null;
	web_url: string | null;
	modified: string | null;
	modified_by: string | null;
	drive_id: string | null;
	connected: boolean;
	remote: string | null;
	rel: string | null;
	local: string | null;
};
// `sent --json`: queued drafts first ({waiting: true}), then sends, newest first.
export type Waiting = {
	waiting: true;
	draft: string;
	remote: string | null;
	path: string | null;
	name: string;
	note: string | null;
	queued_at: string | null;
	expired: boolean;
};
export type Sent = {
	waiting?: false;
	id: string;
	time: string;
	draft: string;
	remote: string;
	path: string;
	name: string;
	item_id: string | null;
	version_before: string | null;
	version_after: string | null;
	note: string | null;
	by: string | null;
	size_before: number | null;
	size_after: number | null;
	new_file: boolean;
	as_copy: boolean;
	undone: boolean;
	// The version the send replaced (absent on older lines).
	replaced_modified?: string | null;
	replaced_by?: string | null;
};
// `writable --json`: folders agents may write in ('' = the whole library).
export type Writable = { remote: string; path: string; added: string | null; nix: boolean };
// `writable --check <remote:path> [--dir] --json`: the core's answer.
export type WriteCheck = { allowed: boolean; entry: Writable | null; nix: boolean; exact: boolean; why: string | null };
// `project-plan <site> --json`: where add-project would put a site.
export type ProjectPlan = { slug: string | null; dir: string | null; exists: boolean };
// `edit --json`.
export type Draft = { draft: string; remote: string; path: string; write: { allowed: boolean }; mine: string | null };

// ------------------------------------------------------------ running things

// Exit code, stderr (the message) and stdout of a failed command
// (`sharepoint` exits 3 when not signed in; `open` prints its JSON on 3 too).
export class CommandError extends Error {
	code: number | null;
	stdout: string;
	constructor(message: string, code: number | null, stdout = "") {
		super(message);
		this.code = code;
		this.stdout = stdout;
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

export function exec(
	cmd: string,
	args: string[],
	timeout = 120_000,
	env?: Record<string, string>,
): Promise<string> {
	const tries = candidates(cmd);
	const options = { timeout, maxBuffer: 64 * 1024 * 1024, env: env ? { ...process.env, ...env } : undefined };
	return new Promise((resolve, reject) => {
		const attempt = (i: number) => {
			execFile(tries[i], args, options, (err, stdout, stderr) => {
				if (err && (err as NodeJS.ErrnoException).code === "ENOENT" && i + 1 < tries.length)
					return attempt(i + 1);
				if (err) {
					const code = typeof err.code === "number" ? err.code : null;
					return reject(new CommandError(stderr.trim() || err.message, code, stdout));
				}
				resolve(stdout);
			});
		};
		attempt(0);
	});
}

export const run = (args: string[], timeout?: number, env?: Record<string, string>) =>
	exec("sharepoint", args, timeout, env);

export async function status(): Promise<Status> {
	return JSON.parse(await run(["status", "--json"])) as Status;
}

// The only sign-in path: the user asked for it. Detached, as the
// notification's "Sign in" does: rclone opens Microsoft's page in the browser.
// The CLI by absolute path: the user manager's PATH may lack the profiles.
// `write`: the separate write sign-in (9A), only for agents' sends.
export async function signIn(write = false): Promise<void> {
	const cli = candidates("sharepoint").find((c) => c.includes("/") && existsSync(c)) ?? "sharepoint";
	await exec("systemd-run", ["--user", "--collect", "--quiet", "--", cli, "login", ...(write ? ["--write"] : [])]);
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

// ------------------------------------------------------------ round 2 verbs

// `open <x> --json [--connect]`: exit 0 (found) and 3 (library not
// connected) carry the item; 2 (not a link), 4 (no access), 6 (sign-in
// missing) and 1 reject with a CommandError carrying the code.
export async function openLink(text: string, connect = false): Promise<{ code: number; info: OpenInfo }> {
	const args = ["open", text.trim(), "--json", ...(connect ? ["--connect"] : [])];
	try {
		return { code: 0, info: JSON.parse(await run(args, connect ? 600_000 : 60_000)) as OpenInfo };
	} catch (e) {
		if (e instanceof CommandError && e.code === 3 && e.stdout.trim())
			return { code: 3, info: JSON.parse(e.stdout) as OpenInfo };
		throw e;
	}
}

export async function search(text: string): Promise<SearchHit[]> {
	return JSON.parse(await run(["search", text, "--json"], 60_000)) as SearchHit[];
}

export async function sent(): Promise<(Waiting | Sent)[]> {
	return JSON.parse(await run(["sent", "--json"])) as (Waiting | Sent)[];
}

export const undo = (id: string) => run(["undo", id]).then((o) => o.trim());

export const sendAsCopy = (draft: string, note: string) =>
	run(["send", draft, "-m", note, "--as-copy", "--no-wait"], 600_000).then((o) => o.trim());

// allow-write/deny-write refuse agents: the launcher says it is the user.
const FROM_LAUNCHER = { SHAREPOINT_FROM_LAUNCHER: "1" };
export const allowWrite = (remote: string, path: string) =>
	run(["allow-write", `${remote}:${path}`], undefined, FROM_LAUNCHER).then((o) => o.trim());
export const denyWrite = (remote: string, path: string) =>
	run(["deny-write", `${remote}:${path}`], undefined, FROM_LAUNCHER).then((o) => o.trim());

export async function writable(): Promise<Writable[]> {
	return JSON.parse(await run(["writable", "--json"])) as Writable[];
}

// May agents write remote:path? The core decides (sp_write.allowed).
export async function writeCheck(remote: string, path: string, isDir: boolean): Promise<WriteCheck> {
	const args = ["writable", "--check", `${remote}:${path}`, ...(isDir ? ["--dir"] : []), "--json"];
	return JSON.parse(await run(args)) as WriteCheck;
}

// Exit 0: the write sign-in exists; 6: it doesn't.
export async function writeSignedIn(): Promise<boolean> {
	try {
		await run(["writable", "--signed-in"]);
		return true;
	} catch (e) {
		if (e instanceof CommandError && e.code === 6) return false;
		throw e;
	}
}

export async function projectPlan(siteUrl: string, siteName: string): Promise<ProjectPlan> {
	return JSON.parse(await run(["project-plan", siteUrl, "--site-name", siteName, "--json"])) as ProjectPlan;
}

export async function projects(): Promise<Project[]> {
	return JSON.parse(await run(["projects", "--json"])) as Project[];
}

// add-project's "project <folder>" line, printed only when a library was connected.
export function projectLine(out: string): string | null {
	const line = out
		.split("\n")
		.reverse()
		.find((l) => l.startsWith("project /"));
	return line ? line.slice("project ".length) : null;
}

export async function addProject(link: string, libs: string[]): Promise<string | null> {
	return projectLine(await run(["add-project", link, ...libs.flatMap((l) => ["--library", l])], 900_000));
}

export async function editCopy(path: string): Promise<Draft> {
	return JSON.parse(await run(["edit", path, "--json"], 300_000)) as Draft;
}

// Thunar (or any FileManager1) opens the folder with the item selected;
// without one, the folder itself.
export async function showInFolder(path: string): Promise<void> {
	try {
		await exec("busctl", [
			"--user",
			"call",
			"org.freedesktop.FileManager1",
			"/org/freedesktop/FileManager1",
			"org.freedesktop.FileManager1",
			"ShowItems",
			"ass",
			"1",
			pathToFileURL(path).href,
			"",
		]);
	} catch {
		await exec("xdg-open", [dirname(path)]);
	}
}

// ------------------------------------------------------------ links and rules

// sp_links.is_sharepoint_host: *.sharepoint.com, or the host of a connected
// library's or site's address.
function knownHosts(s: Status): Set<string> {
	const out = new Set<string>();
	for (const l of Object.values(s.libraries ?? {}))
		for (const u of [l?.web_url, l?.site_url]) {
			if (!u) continue;
			try {
				out.add(new URL(u).hostname.toLowerCase());
			} catch {}
		}
	return out;
}

// What the core's `parse` takes for a link (not a local path or a name).
export function isSharePointLink(text: string, s: Status): boolean {
	const t = text.trim();
	if (!t.includes("://") || /\s/.test(t)) return false;
	let u: URL;
	try {
		u = new URL(t);
	} catch {
		return false;
	}
	if (u.protocol !== "http:" && u.protocol !== "https:") return false;
	const host = u.hostname.toLowerCase();
	return host.endsWith(".sharepoint.com") || knownHosts(s).has(host);
}

// A site's address (https://host/sites/<x>) from any link into it, the
// sharing-link form /:w:/r/sites/<x>/… included.
export function siteUrlOf(text: string): string | null {
	let u: URL;
	try {
		u = new URL(text.trim());
	} catch {
		return null;
	}
	const m = u.pathname.replace(/^\/:[a-z]+:\/[a-z]/i, "").match(/^\/(sites|teams)\/([^/]+)/i);
	return m ? `${u.protocol}//${u.host}/${m[1]}/${m[2]}` : null;
}

// Where an agent finds it: the offline copy first, else the mount.
export const localOf = (info: OpenInfo): string | null => info.copies[0] ?? info.local;

// "Copy for an agent": three lines to paste into a thread.
export function agentText(info: OpenInfo): string {
	const changed = info.modified ? `${info.modified}${info.modified_by ? ` by ${info.modified_by}` : ""}` : "unknown";
	return [`local ${localOf(info) ?? "unknown"}`, `link ${info.web_url ?? "unknown"}`, `changed ${changed}`].join("\n");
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

const DAYS = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
const startOfDay = (t: number) => new Date(new Date(t).setHours(0, 0, 0, 0)).getTime();

export function sameDay(iso: string | null, now: number = Date.now()): boolean {
	const t = iso ? Date.parse(iso) : Number.NaN;
	return !Number.isNaN(t) && startOfDay(t) === startOfDay(now);
}

// As the frames write times: "today 14:02", "yesterday 16:48", "Mon 16:20"
// within the week, "Sun 22 Nov" before.
export function when(iso: string | null, now: number = Date.now()): string {
	const t = iso ? Date.parse(iso) : Number.NaN;
	if (Number.isNaN(t)) return "never";
	const d = new Date(t);
	const hm = `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`;
	const days = Math.round((startOfDay(now) - startOfDay(t)) / 86_400_000);
	if (days === 0) return `today ${hm}`;
	if (days === 1) return `yesterday ${hm}`;
	if (days > 1 && days < 7) return `${DAYS[d.getDay()]} ${hm}`;
	return `${DAYS[d.getDay()]} ${d.getDate()} ${MONTHS[d.getMonth()]}`;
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
