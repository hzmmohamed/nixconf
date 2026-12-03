// node --test src/lib.test.ts (Node ≥ 23 strips the types). Not part of the
// extension: tsconfig excludes it (the .ts import needs Node, not tsc).
import assert from "node:assert/strict";
import { test } from "node:test";
import {
	agentText,
	ago,
	isSharePointLink,
	type OpenInfo,
	sameDay,
	siteUrlOf,
	type Status,
	slug,
	webLink,
	when,
	type Writable,
	writeRule,
} from "./lib.ts";

const now = Date.parse("2026-12-02T10:00:00+02:00");
const before = (s: number) => new Date(now - s * 1000).toISOString();

test("ago", () => {
	assert.equal(ago(null, now), "never");
	assert.equal(ago(before(90), now), "1 min ago");
	assert.equal(ago(before(2 * 3600), now), "2 h ago");
	assert.equal(ago(before(3 * 86400), now), "3 d ago");
});

test("slug", () => {
	assert.equal(slug("Field operations"), "field-operations");
	assert.equal(slug("التقارير"), "library");
});

test("webLink matches sharepoint-core's web_link", () => {
	assert.equal(
		webLink("https://t.sharepoint.com/sites/x/Shared%20Documents/", "a b/#1 100%/تقرير.txt"),
		"https://t.sharepoint.com/sites/x/Shared%20Documents/a%20b/%231%20100%25/%D8%AA%D9%82%D8%B1%D9%8A%D8%B1.txt",
	);
});

const withHost = { libraries: { brt: { site: "BRT", library: "Documents", web_url: "https://tfc.sharepoint.example/sites/BRTRingRoad/Shared%20Documents" } } } as unknown as Status;
const none = { libraries: {} } as unknown as Status;

test("isSharePointLink: the core's host rule", () => {
	assert.equal(isSharePointLink("https://tfc.sharepoint.com/sites/X/Shared%20Documents/a.docx", none), true);
	assert.equal(isSharePointLink("  https://tfc.sharepoint.com/:w:/r/sites/X/Shared%20Documents/a.docx?d=w1&csf=1  ", none), true);
	assert.equal(isSharePointLink("https://TFC.SharePoint.com/:f:/s/X/EabC", none), true);
	assert.equal(isSharePointLink("https://example.com/sites/X/a.docx", none), false);
	assert.equal(isSharePointLink("https://sharepoint.com.evil.example/x", none), false);
	assert.equal(isSharePointLink("ftp://tfc.sharepoint.com/x", none), false);
	assert.equal(isSharePointLink("inception report", none), false);
	assert.equal(isSharePointLink("https://tfc.sharepoint.example/sites/BRTRingRoad/Shared%20Documents/x.docx", withHost), true);
	assert.equal(isSharePointLink("https://tfc.sharepoint.example/sites/BRTRingRoad/Shared%20Documents/x.docx", none), false);
});

test("agentText: path, link, age", () => {
	const info = {
		local: "/home/u/work/tfc/brt/Documents/Proposals/a b.docx",
		copies: [] as string[],
		web_url: "https://t.sharepoint.com/sites/x/Shared%20Documents/Proposals/a%20b.docx",
		modified: "2026-12-02T14:02:00Z",
		modified_by: "Salma R.",
	} as OpenInfo;
	assert.equal(
		agentText(info),
		"local /home/u/work/tfc/brt/Documents/Proposals/a b.docx\nlink https://t.sharepoint.com/sites/x/Shared%20Documents/Proposals/a%20b.docx\nchanged 2026-12-02T14:02:00Z by Salma R.",
	);
	// An offline copy comes first; unknowns say so.
	assert.equal(
		agentText({ ...info, copies: ["/home/u/data/sharepoint/p/a b.docx"], web_url: null, modified: null, modified_by: null }),
		"local /home/u/data/sharepoint/p/a b.docx\nlink unknown\nchanged unknown",
	);
});

test("writeRule: segment-wise, case-insensitive, files by their folder", () => {
	const es: Writable[] = [{ remote: "brt", path: "Proposals", added: null, nix: false }];
	assert.equal(writeRule(es, "brt", "proposals/2026", true)?.path, "Proposals");
	assert.equal(writeRule(es, "brt", "Proposals/a.docx", false)?.path, "Proposals");
	assert.equal(writeRule(es, "brt", "Proposals-old", true), null);
	assert.equal(writeRule(es, "brt", "Proposals", false), null); // a file named Proposals at the root
	assert.equal(writeRule(es, "gis", "Proposals", true), null);
	assert.equal(writeRule([{ remote: "brt", path: "", added: null, nix: true }], "brt", "x/y.md", false)?.nix, true);
});

test("siteUrlOf: a site's address from any link into it", () => {
	assert.equal(siteUrlOf("https://t.sharepoint.com/sites/AlexParatransit"), "https://t.sharepoint.com/sites/AlexParatransit");
	assert.equal(
		siteUrlOf("https://t.sharepoint.com/:w:/r/sites/BRT/Shared%20Documents/a.docx?d=1"),
		"https://t.sharepoint.com/sites/BRT",
	);
	assert.equal(siteUrlOf("https://t.sharepoint.com/teams/Ops/Lists/x"), "https://t.sharepoint.com/teams/Ops");
	assert.equal(siteUrlOf("https://t.sharepoint.com/"), null);
	assert.equal(siteUrlOf("not a link"), null);
});

test("when: today, yesterday, this week, older", () => {
	const at = (d: number, h: number, m: number) => new Date(2026, 11, d, h, m).toISOString();
	const n = new Date(2026, 11, 3, 15, 0).getTime(); // Thursday 3 Dec 2026
	assert.equal(when(null, n), "never");
	assert.equal(when(at(3, 14, 2), n), "today 14:02");
	assert.equal(when(at(2, 9, 5), n), "yesterday 09:05");
	assert.equal(when(new Date(2026, 10, 30, 16, 20).toISOString(), n), "Mon 16:20");
	assert.equal(when(new Date(2026, 10, 22, 8, 0).toISOString(), n), "Sun 22 Nov");
	assert.equal(sameDay(at(3, 0, 1), n), true);
	assert.equal(sameDay(at(2, 23, 59), n), false);
});
