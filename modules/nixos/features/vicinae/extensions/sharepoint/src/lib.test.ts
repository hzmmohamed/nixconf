// node --test src/lib.test.ts (Node ≥ 23 strips the types). Not part of the
// extension: tsconfig excludes it (the .ts import needs Node, not tsc).
import assert from "node:assert/strict";
import { test } from "node:test";
import { ago, slug, webLink } from "./lib.ts";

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
