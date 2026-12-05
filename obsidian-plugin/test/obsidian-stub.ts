// Just enough of the Obsidian API for the glue tests (the real one only exists inside Obsidian).
export const notices: string[] = [];
export class Notice {
  constructor(message: string) {
    notices.push(message);
  }
}
export class TFile {
  path = "";
}
export class Menu {}
export class WorkspaceLeaf {}
export class ItemView {
  contentEl: any = {};
  constructor(public leaf: WorkspaceLeaf) {}
}
export class Plugin {
  commands = new Map<string, any>();
  events: { name: string; cb: (...a: any[]) => void }[] = [];
  views = new Map<string, unknown>();
  ribbon: string[] = [];
  app: any = {
    workspace: {
      on: (name: string, cb: (...a: any[]) => void) => ({ name, cb }),
    },
  };
  addCommand(c: any) {
    this.commands.set(c.id, c);
  }
  addRibbonIcon(icon: string) {
    this.ribbon.push(icon);
  }
  registerView(type: string, f: unknown) {
    this.views.set(type, f);
  }
  registerEvent(e: { name: string; cb: (...a: any[]) => void }) {
    this.events.push(e);
  }
}
