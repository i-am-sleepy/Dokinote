import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import DokinotePlugin from "../src/main";
import { parseBlocks } from "../src/blocks";
// @ts-ignore (resolved to the stub by the test build)
import { notices } from "obsidian";

interface Golden { note: string }
const note: string = (JSON.parse(readFileSync("test/golden.json", "utf8")) as Golden[])[0].note;

/** An editor with the few calls the plugin makes. */
function fakeEditor(text: string, cursorOffset: number) {
  const e = {
    text,
    cursor: cursorOffset,
    getValue: () => e.text,
    posToOffset: (p: { line: number; ch: number }) => {
      const lines = e.text.split("\n");
      let o = 0;
      for (let i = 0; i < p.line; i++) o += lines[i].length + 1;
      return o + p.ch;
    },
    offsetToPos: (o: number) => {
      const before = e.text.substring(0, o).split("\n");
      return { line: before.length - 1, ch: before[before.length - 1].length };
    },
    getCursor: () => e.offsetToPos(e.cursor),
    setCursor: (p: { line: number; ch: number }) => {
      e.cursor = e.posToOffset(p);
    },
    replaceRange: (text: string, from: { line: number; ch: number }, to: { line: number; ch: number }) => {
      const a = e.posToOffset(from);
      const b = e.posToOffset(to);
      e.text = e.text.substring(0, a) + text + e.text.substring(b);
    },
  };
  return e;
}

async function loaded() {
  const p = new DokinotePlugin({} as any, {} as any) as any;
  await p.onload();
  return p;
}

test("onload registers both views, two ribbon icons, the commands and the editor menu", async () => {
  const p = await loaded();
  assert.deepEqual([...p.views.keys()].sort(), ["dokinote-blocks", "dokinote-live"]);
  assert.equal(p.ribbon.length, 2);
  assert.deepEqual(
    [...p.commands.keys()].sort(),
    ["move-extract-bottom", "move-extract-down", "move-extract-top", "move-extract-up", "open-blocks", "open-blocks-tab", "open-in-dokinote", "open-live", "open-live-tab"],
  );
  assert.equal(p.events[0].name, "editor-menu");
});

test("move to top and to bottom, and the notices at the ends", async () => {
  const p = await loaded();
  const ids = parseBlocks(note).map((b) => b.id);
  const e = fakeEditor(note, parseBlocks(note)[1].start + 3);
  p.commands.get("move-extract-top").editorCheckCallback(false, e);
  assert.deepEqual(parseBlocks(e.text).map((b) => b.id), [ids[1], ids[0], ids[2]]);
  p.commands.get("move-extract-bottom").editorCheckCallback(false, e);
  assert.deepEqual(parseBlocks(e.text).map((b) => b.id), [ids[0], ids[2], ids[1]]);
  notices.length = 0;
  p.commands.get("move-extract-bottom").editorCheckCallback(false, e);
  assert.deepEqual(notices, ["Already at the bottom."]);
  notices.length = 0;
  const top = fakeEditor(note, parseBlocks(note)[0].start);
  p.commands.get("move-extract-top").editorCheckCallback(false, top);
  assert.deepEqual(notices, ["Already at the top."]);
});

test("move up from the free text under the second extract moves that extract and keeps the cursor on it", async () => {
  const p = await loaded();
  const ids = parseBlocks(note).map((b) => b.id);
  const e = fakeEditor(note, note.indexOf("My comment"));
  const cmd = p.commands.get("move-extract-up");
  assert.equal(cmd.editorCheckCallback(true, e), true);
  assert.equal(e.text, note, "checking only asks, it changes nothing");
  cmd.editorCheckCallback(false, e);
  assert.deepEqual(parseBlocks(e.text).map((b) => b.id), [ids[1], ids[0], ids[2]]);
  assert.ok(e.text.startsWith(note.substring(0, note.indexOf("%% dk:begin"))), "the intro above the first block is untouched");
  assert.ok(e.text.substring(e.cursor).startsWith(`%% dk:begin id=${ids[1]} `), "cursor sits on the moved extract");
});

test("move down, then the same extract up again, restores the note", async () => {
  const p = await loaded();
  const e = fakeEditor(note, parseBlocks(note)[0].start + 3);
  p.commands.get("move-extract-down").editorCheckCallback(false, e);
  assert.notEqual(e.text, note);
  p.commands.get("move-extract-up").editorCheckCallback(false, e);
  assert.deepEqual(parseBlocks(e.text).map((b) => b.id), parseBlocks(note).map((b) => b.id));
});

test("outside an extract the move commands are not offered; at the ends they say so", async () => {
  const p = await loaded();
  const intro = fakeEditor(note, 3);
  assert.equal(p.commands.get("move-extract-up").editorCheckCallback(true, intro), false);
  const first = fakeEditor(note, parseBlocks(note)[0].start);
  notices.length = 0;
  p.commands.get("move-extract-up").editorCheckCallback(false, first);
  assert.equal(first.text, note);
  assert.deepEqual(notices, ["Already at the top."]);
});

test("open in Dokinote is offered only where there is a link", async () => {
  const p = await loaded();
  const cmd = p.commands.get("open-in-dokinote");
  assert.equal(cmd.editorCheckCallback(true, fakeEditor(note, 3)), false);
  assert.equal(cmd.editorCheckCallback(true, fakeEditor(note, parseBlocks(note)[1].start + 5)), true);
});
