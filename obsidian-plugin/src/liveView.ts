import { ItemView, Notice, TFile, WorkspaceLeaf } from "obsidian";
import { blockStart } from "./blocks";
import { LIVE_DIR, LiveState, STATE_PATH, openLink, parseState, quadPoints } from "./live";

export const VIEW_TYPE = "dokinote-live";
const SVG = "http://www.w3.org/2000/svg";

/**
 * Shows the page the Dokinote app is on (a picture the app writes into `.dokinote/live`) with the dotted passages and
 * the current selection drawn over it. Tap a dotted passage to open its block in the note. Polls the small state file.
 */
export class LiveView extends ItemView {
  private lastText = "";
  private imgRev = -1;
  private blobUrl: string | null = null;
  private titleEl!: HTMLElement;
  private statusEl!: HTMLElement;
  private stageEl!: HTMLElement;
  private imgEl!: HTMLImageElement;
  private svgEl!: SVGSVGElement;
  private selTextEl!: HTMLElement;
  private openBtn!: HTMLButtonElement;
  private state: LiveState | null = null;
  private busy = false;

  constructor(leaf: WorkspaceLeaf) {
    super(leaf);
  }

  getViewType(): string {
    return VIEW_TYPE;
  }

  getDisplayText(): string {
    return "Dokinote live";
  }

  getIcon(): string {
    return "book-open";
  }

  async onOpen(): Promise<void> {
    const root = this.contentEl;
    root.empty();
    root.addClass("dokinote-live");
    const head = root.createDiv({ cls: "dokinote-live-head" });
    const text = head.createDiv({ cls: "dokinote-live-headtext" });
    this.titleEl = text.createDiv({ cls: "dokinote-live-title" });
    this.statusEl = text.createDiv({ cls: "dokinote-live-status" });
    this.openBtn = head.createEl("button", { text: "Open in Dokinote", cls: "dokinote-live-open" });
    this.openBtn.addEventListener("click", () => {
      const link = this.state ? openLink(this.state) : null;
      if (link) window.open(link);
    });
    this.stageEl = root.createDiv({ cls: "dokinote-live-stage" });
    this.imgEl = this.stageEl.createEl("img", { cls: "dokinote-live-page" });
    this.svgEl = document.createElementNS(SVG, "svg");
    this.svgEl.setAttribute("viewBox", "0 0 1 1");
    this.svgEl.setAttribute("preserveAspectRatio", "none");
    this.svgEl.addClass("dokinote-live-overlay");
    this.stageEl.appendChild(this.svgEl);
    this.selTextEl = root.createDiv({ cls: "dokinote-live-seltext" });
    this.render(null);
    this.registerInterval(window.setInterval(() => void this.poll(), 700));
    void this.poll();
  }

  async onClose(): Promise<void> {
    if (this.blobUrl) URL.revokeObjectURL(this.blobUrl);
    this.blobUrl = null;
  }

  private async poll(): Promise<void> {
    if (this.busy) return;
    this.busy = true;
    try {
      const a = this.app.vault.adapter;
      if (!(await a.exists(STATE_PATH))) {
        this.lastText = "";
        this.render(null);
        return;
      }
      const text = await a.read(STATE_PATH);
      if (text === this.lastText) return;
      const s = parseState(text);
      if (s === null) return; // half-written or foreign: keep what is shown, try again
      if (s.active && s.img && s.img.rev !== this.imgRev) {
        try {
          const buf = await a.readBinary(`${LIVE_DIR}/${s.img.file}`);
          const url = URL.createObjectURL(new Blob([buf], { type: "image/jpeg" }));
          this.imgEl.src = url;
          if (this.blobUrl) URL.revokeObjectURL(this.blobUrl);
          this.blobUrl = url;
          this.imgRev = s.img.rev;
        } catch {
          return; // the picture is being replaced; the next poll gets it
        }
      }
      this.lastText = text;
      this.render(s);
    } catch {
      // vault momentarily unreadable: next poll
    } finally {
      this.busy = false;
    }
  }

  private render(s: LiveState | null): void {
    this.state = s;
    const on = s !== null && s.active;
    this.stageEl.toggleClass("is-hidden", !on);
    this.openBtn.toggleClass("is-hidden", !(s && openLink(s)));
    this.selTextEl.toggleClass("is-hidden", !(on && s!.sel));
    if (!on) {
      this.titleEl.setText("Dokinote live");
      this.statusEl.setText(
        s === null
          ? "Waiting for Dokinote. Open a PDF there and switch on “Live to Obsidian” (PDF menu or Settings)."
          : "Live to Obsidian is off in Dokinote.",
      );
      this.svgEl.replaceChildren();
      return;
    }
    const st = s!;
    this.titleEl.setText(st.title || "Dokinote");
    this.statusEl.setText(`Page ${st.page} of ${st.pages} · updated ${new Date().toLocaleTimeString()}`);
    if (st.img && st.img.w > 0) this.stageEl.style.setProperty("--dk-aspect", `${st.img.w} / ${st.img.h}`);
    this.drawOverlay(st);
    this.selTextEl.setText(st.sel ? st.sel.text : "");
  }

  private drawOverlay(st: LiveState): void {
    this.svgEl.replaceChildren();
    for (const m of st.marks) {
      for (const q of m.quads) {
        const hit = document.createElementNS(SVG, "polygon");
        hit.setAttribute("points", quadPoints(q));
        hit.addClass("dokinote-live-mark");
        hit.addEventListener("click", () => void this.openBlock(m.note || st.note, m.block));
        this.svgEl.appendChild(hit);
        // The dotted underline along the lower edge of the quad.
        const line = document.createElementNS(SVG, "line");
        line.setAttribute("x1", String(q[4]));
        line.setAttribute("y1", String(q[5]));
        line.setAttribute("x2", String(q[6]));
        line.setAttribute("y2", String(q[7]));
        line.addClass("dokinote-live-dots");
        this.svgEl.appendChild(line);
      }
    }
    if (st.sel) {
      for (const q of st.sel.quads) {
        const p = document.createElementNS(SVG, "polygon");
        p.setAttribute("points", quadPoints(q));
        p.addClass("dokinote-live-sel");
        this.svgEl.appendChild(p);
      }
    }
  }

  /** Opens the note and scrolls to the block of the tapped passage. */
  private async openBlock(path: string | null, blockId: string): Promise<void> {
    if (!path) {
      new Notice("This passage has no note yet.");
      return;
    }
    const file = this.app.vault.getAbstractFileByPath(path);
    if (!(file instanceof TFile)) {
      new Notice(`Note not found: ${path}`);
      return;
    }
    const text = await this.app.vault.cachedRead(file);
    const at = blockStart(text, blockId);
    const line = at < 0 ? 0 : text.substring(0, at).split("\n").length - 1;
    // Reuse a tab that already shows the note; never replace this view.
    let leaf: WorkspaceLeaf | null = null;
    for (const l of this.app.workspace.getLeavesOfType("markdown")) {
      if ((l.view as { file?: TFile }).file?.path === file.path) leaf = l;
    }
    if (!leaf) leaf = this.app.workspace.getLeaf("tab");
    await leaf.openFile(file, { eState: { line } });
    await this.app.workspace.revealLeaf(leaf);
  }
}
