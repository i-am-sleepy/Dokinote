// Pure logic for the managed blocks Dokinote writes into notes (no Obsidian API, so it runs under node for tests).
// Mirrors annot-model NoteMarkdown.parseBlocks / reorder; golden cases in test/golden.json were produced by the Kotlin code.

export interface Block {
  id: string;
  /** Offset of the `%% dk:begin` line. */
  start: number;
  /** Offset just after the `%% dk:end %%` text (the line break is not included). */
  end: number;
  /** Text between the begin and end lines, line breaks as \n, without trailing blank lines. */
  body: string;
  /** PDF page the block came from (header `p=`), 0 when unknown. */
  page: number;
}

const LINK = /dokinote:\/\/open\?[^\s)\]>"']+/g;
const BEGIN = /^%% dk:begin (.*) %%\s*$/;
const END = "%% dk:end %%";

/** The managed blocks of a note, in file order. */
export function parseBlocks(note: string): Block[] {
  const out: Block[] = [];
  let pos = 0;
  let open: Record<string, string> | null = null;
  let openStart = 0;
  let bodyStart = 0;
  while (pos <= note.length) {
    let eol = note.indexOf("\n", pos);
    if (eol < 0) eol = note.length;
    const line = note.substring(pos, eol).replace(/\r+$/, "");
    if (open === null) {
      const m = BEGIN.exec(line);
      if (m) {
        open = {};
        for (const part of m[1].split(" ")) {
          const i = part.indexOf("=");
          if (i >= 0) open[part.substring(0, i)] = part.substring(i + 1);
        }
        openStart = pos;
        bodyStart = Math.min(eol + 1, note.length);
      }
    } else if (line.trimEnd() === END) {
      const id = open["id"];
      if (id !== undefined) {
        const body = note.substring(Math.min(bodyStart, pos), pos).replace(/\r\n/g, "\n").replace(/\n+$/, "");
        out.push({ id, start: openStart, end: pos + line.length, body, page: parseInt(open["p"] ?? "", 10) || 0 });
      }
      open = null;
    }
    pos = eol + 1;
  }
  return out;
}

function trimNewlines(s: string): string {
  return s.replace(/[\r\n]+$/, "");
}

/**
 * Rearranges the blocks to follow `ids` (unknown ids are ignored, unlisted blocks keep their order after the listed
 * ones). A block travels with the free text below it up to the next block; text above the first block stays on top.
 * Unchanged when the order already matches or when ids repeat.
 */
export function reorder(note: string, ids: string[]): string {
  const blocks = parseBlocks(note);
  if (blocks.length < 2) return note;
  const present = blocks.map((b) => b.id);
  if (new Set(present).size !== present.length) return note;
  const listed: string[] = [];
  for (const id of ids) if (present.includes(id) && !listed.includes(id)) listed.push(id);
  const full = [...listed, ...present.filter((id) => !listed.includes(id))];
  if (full.length === present.length && full.every((id, i) => id === present[i])) return note;
  const chunk = new Map<string, string>();
  blocks.forEach((b, k) => {
    const end = k + 1 < blocks.length ? blocks[k + 1].start : note.length;
    chunk.set(b.id, trimNewlines(note.substring(b.start, end)));
  });
  let out = "";
  const head = trimNewlines(note.substring(0, blocks[0].start));
  if (head.length > 0) out += head + "\n\n";
  full.forEach((id, k) => {
    out += chunk.get(id)!;
    out += k === full.length - 1 ? "\n" : "\n\n";
  });
  return out;
}

/** The note after moving the block of `id` to index `to` (0-based, in the order of the blocks); null when nothing changes. */
export function moveBlockTo(note: string, id: string, to: number): string | null {
  const ids = parseBlocks(note).map((b) => b.id);
  const i = ids.indexOf(id);
  if (i < 0) return null;
  const j = Math.max(0, Math.min(ids.length - 1, to));
  if (i === j) return null;
  ids.splice(i, 1);
  ids.splice(j, 0, id);
  const next = reorder(note, ids);
  return next === note ? null : next;
}

/** A short plain-text look at a block for lists: no block id, no callout marker, links reduced to their label. */
export function preview(body: string): string {
  return body
    .replace(/\r\n/g, "\n")
    .split("\n")
    .map((l) => {
      if (l.startsWith("> ")) l = l.substring(2);
      else if (l.startsWith(">")) l = l.substring(1);
      if (l.startsWith("[!quote] ")) l = l.substring(9);
      return l;
    })
    .join("\n")
    .replace(/\[([^\]]*)\]\(dokinote:\/\/[^)]*\)/g, "[$1]")
    .replace(/<\/?(mark|u|s|code)(\s[^>]*)?>/g, "")
    .replace(/&#(\d{1,5});/g, (_, n) => String.fromCharCode(Number(n)))
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&amp;/g, "&")
    .replace(/\s*\^dk-[A-Za-z0-9]+\s*$/, "")
    .replace(/\n{3,}/g, "\n\n")
    .trim();
}

/** The document id in a block's page links, or null. */
export function docOf(body: string): string | null {
  const m = /dokinote:\/\/open\?doc=([^&)\s]+)/.exec(body);
  return m ? m[1] : null;
}

/** The first dokinote:// link of a block (the one that opens the PDF at it), or null. */
export function firstLink(body: string): string | null {
  const m = body.match(LINK);
  return m ? m[0] : null;
}

/** The block the offset belongs to: the last block that starts at or before it (a block owns the text below it). */
export function blockAt(note: string, offset: number): Block | null {
  let found: Block | null = null;
  for (const b of parseBlocks(note)) {
    if (b.start <= offset) found = b;
    else break;
  }
  return found;
}

/** The note after moving the block of `id` one place up (-1) or down (+1); null when it cannot move. */
export function moveBlock(note: string, id: string, delta: -1 | 1): string | null {
  const ids = parseBlocks(note).map((b) => b.id);
  const i = ids.indexOf(id);
  const j = i + delta;
  if (i < 0 || j < 0 || j >= ids.length) return null;
  [ids[i], ids[j]] = [ids[j], ids[i]];
  const next = reorder(note, ids);
  return next === note ? null : next;
}

/** The smallest single replacement that turns `a` into `b`: replace a[from, to) with `text`. */
export function diffRange(a: string, b: string): { from: number; to: number; text: string } {
  let p = 0;
  const max = Math.min(a.length, b.length);
  while (p < max && a.charCodeAt(p) === b.charCodeAt(p)) p++;
  let s = 0;
  while (s < max - p && a.charCodeAt(a.length - 1 - s) === b.charCodeAt(b.length - 1 - s)) s++;
  return { from: p, to: a.length - s, text: b.substring(p, b.length - s) };
}

/**
 * The dokinote:// link to open for the cursor at `offset`: one on the cursor's own line, else the first one of the
 * block. Null when the block has none.
 */
export function linkAt(note: string, offset: number): string | null {
  const ls = note.lastIndexOf("\n", offset - 1) + 1;
  let le = note.indexOf("\n", offset);
  if (le < 0) le = note.length;
  const onLine = note.substring(ls, le).match(LINK);
  if (onLine) return onLine[0];
  const b = blockAt(note, offset);
  if (!b) return null;
  const inBlock = note.substring(b.start, b.end).match(LINK);
  return inBlock ? inBlock[0] : null;
}

/** Offset of the begin line of the block with this annotation id, or -1. */
export function blockStart(note: string, id: string): number {
  const b = parseBlocks(note).find((x) => x.id === id);
  return b ? b.start : -1;
}
