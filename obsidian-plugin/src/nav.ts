import { App, Notice, TFile, WorkspaceLeaf } from "obsidian";
import { blockStart } from "./blocks";

/** Opens a note and scrolls to the block of `blockId`; reuses a tab that already shows the note. */
export async function openNoteAt(app: App, path: string | null, blockId: string): Promise<void> {
  if (!path) {
    new Notice("This passage has no note yet.");
    return;
  }
  const file = app.vault.getAbstractFileByPath(path);
  if (!(file instanceof TFile)) {
    new Notice(`Note not found: ${path}`);
    return;
  }
  const text = await app.vault.read(file);
  const at = blockStart(text, blockId);
  const line = at < 0 ? 0 : text.substring(0, at).split("\n").length - 1;
  let leaf: WorkspaceLeaf | null = null;
  for (const l of app.workspace.getLeavesOfType("markdown")) {
    if ((l.view as { file?: TFile }).file?.path === file.path) leaf = l;
  }
  if (!leaf) leaf = app.workspace.getLeaf("tab");
  await leaf.openFile(file, { eState: { line } });
  await app.workspace.revealLeaf(leaf);
}
