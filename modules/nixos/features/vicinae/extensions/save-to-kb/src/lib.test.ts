// node --test src/lib.test.ts (Node ≥ 23 strips the types). Not part of the
// extension: tsconfig excludes it (the .ts import needs Node, not tsc).
import assert from "node:assert/strict";
import { chmod, mkdtemp, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { addArgs, fallbackName, linkOf, problems, runKb, save, titleOf } from "./lib.ts";

test("linkOf takes a lone http(s) URL only", () => {
	assert.equal(linkOf("  https://example.org/a?b=1#c \n"), "https://example.org/a?b=1#c");
	assert.equal(linkOf("http://example.org"), "http://example.org");
	assert.equal(linkOf("ftp://example.org/x"), null);
	assert.equal(linkOf("javascript:alert(1)"), null);
	assert.equal(linkOf("example.org"), null);
	assert.equal(linkOf("see https://example.org"), null);
	assert.equal(linkOf("https://a.org\nhttps://b.org"), null);
	assert.equal(linkOf(""), null);
	assert.equal(linkOf(undefined), null);
});

test("titleOf reads <title>, decoded and on one line", () => {
	assert.equal(titleOf("<html><head><title>Hello</title></head></html>"), "Hello");
	assert.equal(titleOf('<TITLE data-x="1">\n  Tom &amp; Jerry &#8211; &quot;Cats&quot; &#x27;99\n</TITLE>'), "Tom & Jerry – \"Cats\" '99");
	assert.equal(titleOf("<title>a &lt;b&gt; &nbsp;c</title>"), "a <b> c");
	assert.equal(titleOf("<title>   </title>"), null);
	assert.equal(titleOf("<p>no title</p>"), null);
});

test("fallbackName is host and path", () => {
	assert.equal(fallbackName("https://www.example.org/docs/intro/?x=1#y"), "www.example.org/docs/intro");
	assert.equal(fallbackName("https://example.org/"), "example.org");
	assert.equal(fallbackName("https://example.org/a%20b"), "example.org/a b");
});

test("problems: a why first, then a link and a name", () => {
	assert.deepEqual(problems({ link: "https://e.org", name: "E", why: "  " }), { why: "Say why it's worth keeping" });
	assert.deepEqual(problems({ link: "e.org", name: "", why: "because" }), {
		link: "An http(s) link",
		name: "A name",
	});
	assert.deepEqual(problems({ link: "https://e.org", name: "E", why: "because" }), {});
});

test("addArgs keeps the why off the command line", () => {
	assert.deepEqual(addArgs("Tom & Jerry", "https://e.org"), ["add", "Item", "Tom & Jerry", "--url", "https://e.org", "--why", "-"]);
});

test("save trims, passes the why on stdin, and returns the name", async () => {
	const calls: [string[], string][] = [];
	const name = await save({ link: " https://e.org ", name: " E ", why: " worth it \n" }, async (args, stdin) => {
		calls.push([args, stdin]);
		return "";
	});
	assert.equal(name, "E");
	assert.deepEqual(calls, [[["add", "Item", "E", "--url", "https://e.org", "--why", "-"], "worth it"]]);
});

test("save refuses without a why and never runs kb", async () => {
	await assert.rejects(
		save({ link: "https://e.org", name: "E", why: "" }, async () => assert.fail("ran kb")),
		/why/,
	);
});

test("runKb pipes stdin and reports kb's own error", async () => {
	const dir = await mkdtemp(join(tmpdir(), "save-to-kb-"));
	const fake = join(dir, "kb");
	await writeFile(
		fake,
		'#!/bin/sh\nwhy=$(cat)\nif [ "$3" = fail ]; then echo "kb: this device is not enrolled" >&2; exit 1; fi\nprintf "%s|" "$@"; printf "why=%s" "$why"\n',
	);
	await chmod(fake, 0o755);
	assert.equal(await runKb(["add", "Item", "x", "--why", "-"], "the why", fake), "add|Item|x|--why|-|why=the why");
	await assert.rejects(runKb(["add", "Item", "fail"], "w", fake), { message: "kb: this device is not enrolled" });
});
