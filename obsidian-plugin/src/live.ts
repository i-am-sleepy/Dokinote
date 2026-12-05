// The state file the Dokinote app writes while "Live to Obsidian" is on (format: docs/tracks/PDF_NOTES_PLUGIN.md).
// Pure parsing, so it can be tested under node.

export interface LiveMark {
  id: string;
  /** Annotation id of the note block this passage is in (the list for list items). */
  block: string;
  /** Vault-relative path of the note it went into; empty when unknown. */
  note: string;
  role: string;
  /** Page-normalised quads: ul, ur, ll, lr as x,y pairs. */
  quads: number[][];
}

export interface LiveState {
  active: boolean;
  at: number;
  docId: string | null;
  title: string;
  pages: number;
  /** 1-based. */
  page: number;
  img: { file: string; rev: number; w: number; h: number } | null;
  note: string | null;
  sel: { text: string; quads: number[][] } | null;
  marks: LiveMark[];
}

export const LIVE_DIR = ".dokinote/live";
export const STATE_PATH = `${LIVE_DIR}/state.json`;

function quads(v: unknown): number[][] {
  if (!Array.isArray(v)) return [];
  const out: number[][] = [];
  for (const q of v) {
    if (Array.isArray(q) && q.length === 8 && q.every((n) => typeof n === "number" && isFinite(n))) out.push(q as number[]);
  }
  return out;
}

function str(v: unknown, d = ""): string {
  return typeof v === "string" ? v : d;
}

/** Null for anything that is not a version 1 state file. */
export function parseState(text: string): LiveState | null {
  let o: any;
  try {
    o = JSON.parse(text);
  } catch {
    return null;
  }
  if (!o || typeof o !== "object" || o.v !== 1) return null;
  const at = typeof o.at === "number" ? o.at : 0;
  if (o.active !== true) {
    return { active: false, at, docId: null, title: "", pages: 0, page: 0, img: null, note: null, sel: null, marks: [] };
  }
  const img =
    o.img && typeof o.img.file === "string" && typeof o.img.rev === "number"
      ? { file: o.img.file as string, rev: o.img.rev as number, w: Number(o.img.w) || 0, h: Number(o.img.h) || 0 }
      : null;
  const marks: LiveMark[] = [];
  if (Array.isArray(o.marks)) {
    for (const m of o.marks) {
      if (m && typeof m.id === "string") {
        marks.push({ id: m.id, block: str(m.block, m.id), note: str(m.note), role: str(m.role), quads: quads(m.quads) });
      }
    }
  }
  const sel = o.sel && typeof o.sel.text === "string" ? { text: o.sel.text as string, quads: quads(o.sel.quads) } : null;
  return {
    active: true,
    at,
    docId: o.doc && typeof o.doc.id === "string" ? o.doc.id : null,
    title: str(o.doc?.title),
    pages: Number(o.doc?.pages) || 0,
    page: Number(o.page) || 1,
    img,
    note: typeof o.note === "string" && o.note ? o.note : null,
    sel,
    marks,
  };
}

/** Points of one quad as an SVG polygon string (corners in drawing order: ul, ur, lr, ll). */
export function quadPoints(q: number[]): string {
  return `${q[0]},${q[1]} ${q[2]},${q[3]} ${q[6]},${q[7]} ${q[4]},${q[5]}`;
}

/** The dokinote:// link that opens the PDF at the page shown. */
export function openLink(s: LiveState): string | null {
  return s.docId ? `dokinote://open?doc=${encodeURIComponent(s.docId)}&page=${s.page}` : null;
}
