import { Editor, Menu, Notice, Plugin } from "obsidian";
import { blockAt, diffRange, linkAt, moveBlock, moveBlockTo } from "./blocks";
import { BLOCKS_VIEW, BlocksView } from "./blocksView";
import { LiveView, VIEW_TYPE } from "./liveView";

/** One place up (-1), one place down (1), or all the way. */
type Move = -1 | 1 | "top" | "bottom";

export default class DokinotePlugin extends Plugin {
  async onload(): Promise<void> {
    this.registerView(VIEW_TYPE, (leaf) => new LiveView(leaf));
    this.registerView(BLOCKS_VIEW, (leaf) => new BlocksView(leaf));
    this.addRibbonIcon("list-ordered", "Dokinote blocks", () => void this.show(BLOCKS_VIEW, "side"));
    this.addRibbonIcon("book-open", "Dokinote live view", () => void this.show(VIEW_TYPE, "side"));

    this.addCommand({ id: "open-blocks", name: "Open blocks panel (side panel)", callback: () => void this.show(BLOCKS_VIEW, "side") });
    this.addCommand({ id: "open-blocks-tab", name: "Open blocks panel (tab)", callback: () => void this.show(BLOCKS_VIEW, "tab") });
    this.addCommand({ id: "open-live", name: "Open live view (side panel)", callback: () => void this.show(VIEW_TYPE, "side") });
    this.addCommand({ id: "open-live-tab", name: "Open live view (tab)", callback: () => void this.show(VIEW_TYPE, "tab") });
    this.addCommand({
      id: "move-extract-up",
      name: "Move extract up",
      editorCheckCallback: (checking, editor) => this.moveCommand(checking, editor, -1),
    });
    this.addCommand({
      id: "move-extract-down",
      name: "Move extract down",
      editorCheckCallback: (checking, editor) => this.moveCommand(checking, editor, 1),
    });
    this.addCommand({
      id: "move-extract-top",
      name: "Move extract to top",
      editorCheckCallback: (checking, editor) => this.moveCommand(checking, editor, "top"),
    });
    this.addCommand({
      id: "move-extract-bottom",
      name: "Move extract to bottom",
      editorCheckCallback: (checking, editor) => this.moveCommand(checking, editor, "bottom"),
    });
    this.addCommand({
      id: "open-in-dokinote",
      name: "Open in Dokinote",
      editorCheckCallback: (checking, editor) => this.openCommand(checking, editor),
    });

    // The same three in the editor's context menu (long press on mobile), only where the cursor is in an extract.
    this.registerEvent(
      this.app.workspace.on("editor-menu", (menu: Menu, editor: Editor) => {
        if (!blockAt(editor.getValue(), editor.posToOffset(editor.getCursor()))) return;
        menu.addItem((i) => i.setTitle("Move extract up").setIcon("arrow-up").onClick(() => this.move(editor, -1)));
        menu.addItem((i) => i.setTitle("Move extract down").setIcon("arrow-down").onClick(() => this.move(editor, 1)));
        menu.addItem((i) => i.setTitle("Move extract to top").setIcon("arrow-up-to-line").onClick(() => this.move(editor, "top")));
        menu.addItem((i) => i.setTitle("Move extract to bottom").setIcon("arrow-down-to-line").onClick(() => this.move(editor, "bottom")));
        if (linkAt(editor.getValue(), editor.posToOffset(editor.getCursor()))) {
          menu.addItem((i) => i.setTitle("Open in Dokinote").setIcon("external-link").onClick(() => this.open(editor)));
        }
      }),
    );
  }

  onunload(): void {
    // Views are closed by Obsidian; nothing else is held.
  }

  private async show(type: string, where: "side" | "tab"): Promise<void> {
    const ws = this.app.workspace;
    const existing = ws.getLeavesOfType(type)[0];
    if (existing) {
      await ws.revealLeaf(existing);
      return;
    }
    const leaf = where === "tab" ? ws.getLeaf("tab") : ws.getRightLeaf(false) ?? ws.getLeaf("tab");
    await leaf.setViewState({ type, active: true });
    await ws.revealLeaf(leaf);
  }

  private moveCommand(checking: boolean, editor: Editor, delta: Move): boolean {
    const here = blockAt(editor.getValue(), editor.posToOffset(editor.getCursor()));
    if (!here) return false;
    if (!checking) this.move(editor, delta);
    return true;
  }

  private openCommand(checking: boolean, editor: Editor): boolean {
    const link = linkAt(editor.getValue(), editor.posToOffset(editor.getCursor()));
    if (!link) return false;
    if (!checking) this.open(editor);
    return true;
  }

  /** Moves the extract under the cursor (with the text below it) one place, as the app's Note view does. */
  private move(editor: Editor, delta: Move): void {
    const note = editor.getValue();
    const here = blockAt(note, editor.posToOffset(editor.getCursor()));
    if (!here) {
      new Notice("Put the cursor in an extract first.");
      return;
    }
    const next = delta === "top" ? moveBlockTo(note, here.id, 0) : delta === "bottom" ? moveBlockTo(note, here.id, Number.MAX_SAFE_INTEGER) : moveBlock(note, here.id, delta);
    if (next === null) {
      new Notice(delta === "top" || delta === -1 ? "Already at the top." : "Already at the bottom.");
      return;
    }
    // Replace only what changed, so the editor keeps its undo history and scroll position.
    const d = diffRange(note, next);
    editor.replaceRange(d.text, editor.offsetToPos(d.from), editor.offsetToPos(d.to));
    // Put the cursor on the moved extract's first line.
    const moved = next.indexOf(`%% dk:begin id=${here.id} `);
    if (moved >= 0) editor.setCursor(editor.offsetToPos(moved));
  }

  private open(editor: Editor): void {
    const link = linkAt(editor.getValue(), editor.posToOffset(editor.getCursor()));
    if (link) window.open(link);
    else new Notice("This extract has no link to the PDF.");
  }
}
