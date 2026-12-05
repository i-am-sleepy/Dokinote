// `node esbuild.config.mjs`          -> main.js (the plugin bundle, loaded by Obsidian)
// `node esbuild.config.mjs --test`   -> .testbuild/*.test.js (run by `node --test`)
import esbuild from "esbuild";
import { readdirSync } from "node:fs";

const testing = process.argv.includes("--test");
if (testing) {
  const entries = readdirSync("test").filter((f) => f.endsWith(".test.ts")).map((f) => `test/${f}`);
  await esbuild.build({
    entryPoints: entries,
    outdir: ".testbuild",
    bundle: true,
    platform: "node",
    format: "cjs",
    target: "node20",
    alias: { obsidian: "./test/obsidian-stub.ts" },
    logLevel: "info",
  });
} else {
  await esbuild.build({
    entryPoints: ["src/main.ts"],
    outfile: "main.js",
    bundle: true,
    format: "cjs",
    target: "es2020",
    platform: "browser",
    external: ["obsidian", "electron", "@codemirror/*", "@lezer/*"],
    treeShaking: true,
    minify: true,
    logLevel: "info",
  });
}
