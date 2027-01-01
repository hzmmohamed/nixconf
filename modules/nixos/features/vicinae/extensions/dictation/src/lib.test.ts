// node --test src/lib.test.ts (Node ≥ 23 strips the types). Not part of the
// extension: tsconfig excludes it (the .ts import needs Node, not tsc).
import assert from "node:assert/strict";
import { test } from "node:test";
import { clip, type Draft, facts, languageName, length, markdown, matches, micRows, other, pasteArgs, sections, title, when } from "./lib.ts";

const now = new Date(2027, 0, 1, 15, 0);
const at = (...x: [number, number, number, number, number]) => {
	const d = new Date(...x);
	const p = (n: number) => String(n).padStart(2, "0");
	const off = -d.getTimezoneOffset();
	return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}:00${off < 0 ? "-" : "+"}${p(Math.abs(off) / 60 | 0)}${p(Math.abs(off) % 60)}`;
};
const draft = (x: Partial<Draft> = {}): Draft => ({
	id: "a",
	status: "done",
	duration: 42,
	lang: "en",
	started: at(2027, 0, 1, 14, 31),
	text: "First, the budget.",
	app: "T3 Code",
	tier: "work",
	delivered: "pasted",
	kept_until: new Date(2027, 0, 8, 14, 31).getTime() / 1000,
	parts: 2,
	missing: 0,
	...x,
});

test("a draft is named by its words, never by its id", () => {
	assert.equal(title(draft({ text: "One\n two" })), "One two");
	assert.equal(title(draft({ status: "interrupted", text: "", duration: 134 })), "Not transcribed yet · 2 min");
	assert.equal(title(draft({ status: "pending", text: "", parts: 1 })), "No words recognised · 42 s");
	assert.equal(length(59.6), "1 min");
});

test("when", () => {
	assert.equal(when(at(2027, 0, 1, 14, 31), now), "14:31");
	assert.equal(when(at(2026, 11, 31, 17, 5), now), "Thu 17:05");
	assert.equal(when(at(2026, 10, 3, 9, 0), now), "3 Nov 09:00");
	assert.equal(when(null, now), "");
});

test("what is not pasted comes first; one that still runs is not listed", () => {
	const xs = [draft({ id: "r", status: "recording" }), draft({ id: "d" }), draft({ id: "p", status: "pending" }), draft({ id: "c", status: "cancelled" }), draft({ id: "i", status: "interrupted" })];
	const s = sections(xs);
	assert.deepEqual([s.waiting.map((x) => x.id), s.recent.map((x) => x.id)], [["p", "i"], ["d", "c"]]);
});

test("the search reads the whole text", () => {
	assert.ok(matches(draft(), "budget first"));
	assert.ok(matches(draft(), "t3"));
	assert.ok(!matches(draft(), "budget hiring"));
	assert.ok(matches(draft(), "  "));
});

test("Enter pastes; lost parts are tried again first", () => {
	assert.deepEqual(pasteArgs(draft()), ["act", "paste", "a", "--show", "--delay", "0.4"]);
	assert.equal(pasteArgs(draft({ status: "pending", missing: 1 }))[1], "retry");
	assert.equal(pasteArgs(draft({ status: "pending", text: "" }))[1], "again");
	assert.equal(pasteArgs(draft({ status: "interrupted", text: "", parts: 0 }))[1], "paste");
});

test("facts in plain words", () => {
	assert.deepEqual(facts(draft(), now), [
		["Pasted into", "T3 Code"],
		["Recorded", "Today 14:31 · 42 s"],
		["Language", "English"],
		["Kind", "Work"],
		["Kept until", "8 January"],
	]);
	const f = (x: Partial<Draft>) => facts(draft(x), now);
	assert.deepEqual(f({ delivered: "clipboard" })[0], ["Copied", "To the clipboard"]);
	assert.deepEqual(f({ app: "" })[0], ["Pasted", "Yes"]);
	assert.deepEqual(f({ status: "cancelled", delivered: null })[0], ["Not pasted", "You cancelled it"]);
	assert.deepEqual(f({ status: "pending", missing: 2, parts: 7, kept_until: null })[0], ["Not pasted", "2 of 7 parts are missing"]);
	assert.deepEqual(f({ status: "interrupted", kept_until: null })[0], ["Not pasted", "The recording broke off"]);
	assert.deepEqual(f({ status: "pending", text: "", kept_until: null })[0], ["Not pasted", "No words recognised"]);
	assert.deepEqual(f({ status: "pending", kept_until: null }).at(-1), ["Kept until", "You paste or discard it"]);
	assert.equal(f({ lang: "auto" })[2][1], "Mixed");
});

test("a value beside a setting is cut with a mark", () => {
	assert.equal(clip("From the app", 14), "From the app");
	assert.equal(clip("Built-in digital microphone", 14), "Built-in digi…");
});

test("languages", () => {
	assert.equal(languageName("ar"), "Arabic");
	assert.equal(languageName("fr"), "French");
	assert.equal(languageName("keyboard"), "Follows the keyboard");
	assert.equal(other("en"), "ar");
	assert.equal(other("ar"), "en");
});

test("the text is shown as it is, not as markdown", () => {
	assert.equal(markdown("# a *b* [c](d)\n1. e"), "\\# a \\*b\\* \\[c\\]\\(d\\)\n1\\. e");
});

test("microphones: automatic first, the chosen one marked", () => {
	const rows = micRows({
		preferred: "x",
		current: { name: "x", label: "Earbuds" },
		inputs: [{ name: "x", label: "Earbuds", kind: "headset" }, { name: "y", label: "Built-in", kind: "mic" }],
	});
	assert.deepEqual(rows.map((r) => [r.id, r.title, r.chosen]), [["auto", "Automatic", false], ["x", "Earbuds", true], ["y", "Built-in", false]]);
});
