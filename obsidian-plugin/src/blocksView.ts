import { ItemView, Menu, Notice, TFile, WorkspaceLeaf } from "obsidian";
import { docOf, firstLink, moveBlockTo, parseBlocks, preview, reorder } from "./blocks";
import { RowRect, dragPlan, moved } from "./drag";
import { openNoteAt } from "./nav";

export const BLOCKS_VIEW = "dokinote-blocks";
const GAP = 6;

interface Row {
  id: string;
  text: string;
  doc: string | null;
  page: number;
  link: string | null;
}

interface Drag {
  index: number;
  target: number;
  startY: number;
  startScroll: number;
  lastY: number;
  rows: HTMLElement[];
  rects: RowRect[];
  handle: HTMLElement;
  pointerId: number;
  raf: number;
}

/**
 * The Note view of the Dokinote app, inside Obsidian: the extracts of the open note in file order, with the page, a short
 * look at each and (when the note mixes PDFs) the book. Drag the handle or use the menu to move one; the note file is
 * rewritten at once. Tap a row to go to that spot in the note, "Open in Dokinote" to go to the PDF.
 */
export class BlocksView extends ItemView {
  private file: TFile | null = null;
  private rows: Row[] = [];
  private titles = new Map<string, string>();
  private stamp = "";
  private drag: Drag | null = null;
  private titleEl!: HTMLElement;
  private subEl!: HTMLElement;
  private scrollEl!: HTMLElement;
  private listEl!: HTMLElement;

  constructor(leaf: WorkspaceLeaf) {
    super(leaf);
  }

  getViewType(): string {
    return BLOCKS_VIEW;
  }

  getDisplayText(): string {
    return "Dokinote blocks";
  }

  getIcon(): string {
    return "list-ordered";
  }

  async onOpen(): Promise<void> {
    const root = this.contentEl;
    root.empty();
    root.addClass("dokinote-blocks");
    const head = root.createDiv({ cls: "dokinote-blocks-head" });
    this.titleEl = head.createDiv({ cls: "dokinote-blocks-title" });
    this.subEl = head.createDiv({ cls: "dokinote-blocks-sub" });
    this.scrollEl = root.createDiv({ cls: "dokinote-blocks-scroll" });
    this.listEl = this.scrollEl.createDiv({ cls: "dokinote-blocks-list" });

    this.file = this.initialFile();
    this.registerEvent(
      this.app.workspace.on("file-open", (f) => {
        if (f && f.extension === "md" && f !== this.file) {
          this.file = f;
          void this.reload();
        }
      }),
    );
    this.registerEvent(
      this.app.vault.on("modify", (f) => {
        if (f === this.file) void this.reload();
      }),
    );
    // Changes made by another app are not always reported as events: look at the file now and then.
    this.registerInterval(window.setInterval(() => void this.checkStamp(), 2000));
    await this.reload();
  }

  async onClose(): Promise<void> {
    this.stopDrag();
  }

  private initialFile(): TFile | null {
    const active = this.app.workspace.getActiveFile();
    if (active && active.extension === "md") return active;
    for (const l of this.app.workspace.getLeavesOfType("markdown")) {
      const f = (l.view as { file?: TFile }).file;
      if (f) return f;
    }
    return null;
  }

  private async checkStamp(): Promise<void> {
    if (!this.file || this.drag) return;
    try {
      const st = await this.app.vault.adapter.stat(this.file.path);
      const now = st ? `${st.mtime}:${st.size}` : "";
      if (now !== this.stamp) await this.reload();
    } catch {
      // next time
    }
  }

  async reload(): Promise<void> {
    if (this.drag) return;
    const f = this.file;
    if (!f) {
      this.rows = [];
      this.render();
      return;
    }
    try {
      const text = await this.app.vault.read(f);
      const st = await this.app.vault.adapter.stat(f.path);
      this.stamp = st ? `${st.mtime}:${st.size}` : "";
      this.rows = parseBlocks(text).map((b) => ({
        id: b.id,
        text: preview(b.body),
        doc: docOf(b.body),
        page: b.page,
        link: firstLink(b.body),
      }));
      this.render();
      await this.loadTitles();
    } catch {
      // the file is being written: the next event or poll shows it
    }
  }

  /** Book titles are looked up (from the vault's records) only when the note mixes several PDFs. */
  private async loadTitles(): Promise<void> {
    const docs = new Set(this.rows.map((r) => r.doc).filter((d): d is string => !!d));
    if (docs.size < 2) return;
    let added = false;
    for (const d of docs) {
      if (this.titles.has(d)) continue;
      try {
        const o = JSON.parse(await this.app.vault.adapter.read(`.dokinote/docs/${d}.json`));
        this.titles.set(d, typeof o.title === "string" && o.title ? o.title : "Another PDF");
      } catch {
        this.titles.set(d, "Another PDF");
      }
      added = true;
    }
    if (added && !this.drag) this.render();
  }

  private render(): void {
    this.titleEl.setText(this.file ? this.file.basename : "Dokinote blocks");
    this.listEl.empty();
    if (!this.file) {
      this.subEl.setText("Open a note that Dokinote wrote.");
      return;
    }
    if (this.rows.length === 0) {
      this.subEl.setText("No Dokinote extracts in this note.");
      return;
    }
    const docs = new Set(this.rows.map((r) => r.doc).filter((d) => !!d));
    const mixed = docs.size > 1;
    this.subEl.setText(`${this.rows.length} extract${this.rows.length === 1 ? "" : "s"} · drag the handle to move one`);
    this.rows.forEach((r, i) => {
      const row = this.listEl.createDiv({ cls: "dokinote-blocks-row" });
      const handle = row.createDiv({ cls: "dokinote-blocks-handle", text: "≡" });
      handle.setAttribute("aria-label", "Drag to move");
      handle.addEventListener("pointerdown", (e) => this.startDrag(e, i, handle));
      const main = row.createDiv({ cls: "dokinote-blocks-main" });
      const where = [mixed && r.doc ? this.titles.get(r.doc) ?? "…" : "", r.page > 0 ? `p. ${r.page}` : ""].filter(Boolean).join(" · ");
      if (where) main.createDiv({ cls: "dokinote-blocks-meta", text: where });
      main.createDiv({ cls: "dokinote-blocks-text", text: r.text });
      main.addEventListener("click", () => void openNoteAt(this.app, this.file?.path ?? null, r.id));
      const more = row.createDiv({ cls: "dokinote-blocks-more", text: "⋮" });
      more.setAttribute("aria-label", "More");
      more.addEventListener("click", (e) => this.menu(e, i));
    });
  }

  private menu(e: MouseEvent, i: number): void {
    const last = this.rows.length - 1;
    const r = this.rows[i];
    const m = new Menu();
    m.addItem((it) => it.setTitle("Move to top").setIcon("arrow-up-to-line").setDisabled(i === 0).onClick(() => void this.moveTo(r.id, 0)));
    m.addItem((it) => it.setTitle("Move up").setIcon("arrow-up").setDisabled(i === 0).onClick(() => void this.moveTo(r.id, i - 1)));
    m.addItem((it) => it.setTitle("Move down").setIcon("arrow-down").setDisabled(i === last).onClick(() => void this.moveTo(r.id, i + 1)));
    m.addItem((it) => it.setTitle("Move to bottom").setIcon("arrow-down-to-line").setDisabled(i === last).onClick(() => void this.moveTo(r.id, last)));
    if (r.link) {
      const link = r.link;
      m.addSeparator();
      m.addItem((it) => it.setTitle("Open in Dokinote").setIcon("external-link").onClick(() => window.open(link)));
    }
    m.showAtMouseEvent(e);
  }

  /** Moves the extract to index `to` and rewrites the note. */
  private async moveTo(id: string, to: number): Promise<void> {
    const from = this.rows.findIndex((r) => r.id === id);
    if (from < 0 || from === to || !this.file) return;
    this.rows = moved(this.rows, from, to);
    this.render();
    await this.write(this.rows.map((r) => r.id));
  }

  private async write(ids: string[]): Promise<void> {
    const f = this.file;
    if (!f) return;
    try {
      await this.app.vault.process(f, (data) => reorder(data, ids));
    } catch {
      new Notice("Could not move the extract.");
    }
    await this.reload();
  }

  // ------------------------------------------------------------------ dragging

  private startDrag(e: PointerEvent, index: number, handle: HTMLElement): void {
    if (this.drag || this.rows.length < 2) return;
    e.preventDefault();
    const rows = Array.from(this.listEl.children) as HTMLElement[];
    this.drag = {
      index,
      target: index,
      startY: e.clientY,
      startScroll: this.scrollEl.scrollTop,
      lastY: e.clientY,
      rows,
      rects: rows.map((r) => ({ top: r.offsetTop, h: r.offsetHeight })),
      handle,
      pointerId: e.pointerId,
      raf: 0,
    };
    handle.setPointerCapture(e.pointerId);
    rows[index].addClass("is-dragging");
    handle.addEventListener("pointermove", this.onMove);
    handle.addEventListener("pointerup", this.onUp);
    handle.addEventListener("pointercancel", this.onUp);
    this.drag.raf = window.requestAnimationFrame(this.tick);
  }

  private onMove = (e: PointerEvent): void => {
    if (!this.drag) return;
    this.drag.lastY = e.clientY;
    this.apply();
  };

  private onUp = (): void => {
    const d = this.drag;
    if (!d) return;
    const { index, target } = d;
    this.stopDrag();
    if (target !== index) void this.moveTo(this.rows[index].id, target);
    else this.render();
  };

  /** Keeps scrolling while the finger is near the top or bottom edge of the list. */
  private tick = (): void => {
    const d = this.drag;
    if (!d) return;
    const r = this.scrollEl.getBoundingClientRect();
    const zone = 64;
    let speed = 0;
    if (d.lastY < r.top + zone) speed = -Math.min(16, (r.top + zone - d.lastY) / 4);
    else if (d.lastY > r.bottom - zone) speed = Math.min(16, (d.lastY - (r.bottom - zone)) / 4);
    if (speed !== 0) {
      this.scrollEl.scrollTop += speed;
      this.apply();
    }
    d.raf = window.requestAnimationFrame(this.tick);
  };

  private apply(): void {
    const d = this.drag;
    if (!d) return;
    const dy = d.lastY - d.startY + (this.scrollEl.scrollTop - d.startScroll);
    const plan = dragPlan(d.rects, d.index, dy, GAP);
    d.target = plan.target;
    d.rows.forEach((el, i) => {
      el.style.transform = i === d.index ? `translateY(${dy}px)` : plan.shifts[i] ? `translateY(${plan.shifts[i]}px)` : "";
    });
  }

  private stopDrag(): void {
    const d = this.drag;
    if (!d) return;
    window.cancelAnimationFrame(d.raf);
    d.handle.removeEventListener("pointermove", this.onMove);
    d.handle.removeEventListener("pointerup", this.onUp);
    d.handle.removeEventListener("pointercancel", this.onUp);
    try {
      d.handle.releasePointerCapture(d.pointerId);
    } catch {
      // already released
    }
    d.rows.forEach((el) => {
      el.style.transform = "";
      el.removeClass("is-dragging");
    });
    this.drag = null;
  }
}
