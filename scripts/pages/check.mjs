// PROJ-15 AC-6: every page in light and dark mode has no WCAG 2.2 A/AA violation found by axe-core,
// passes the W3C Nu HTML checker without errors, and shows a visible focus when tabbing through it.
//
//   BASE_URL=http://localhost:8080 node check.mjs [url-list-file]
//
// The URL list (one path per line, e.g. written by PagesE2EIT) is optional; the pages reachable from
// "/" (same origin, at most PAGES_MAX, default 60) are always added. Pages answering 4xx are checked
// too: the error pages are pages. Browser: PAGES_BROWSER_CHANNEL (e.g. "chrome") or Playwright's
// Chromium, falling back to the installed Google Chrome.
import { readFileSync, writeFileSync, mkdtempSync, rmSync, existsSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { execFileSync } from "node:child_process";
import { createRequire } from "node:module";
import { chromium } from "playwright-core";
import AxeBuilder from "@axe-core/playwright";

const require = createRequire(import.meta.url);
const base = (process.env.BASE_URL ?? "").replace(/\/$/, "");
if (!base) {
  console.error("BASE_URL is not set");
  process.exit(2);
}
const max = Number(process.env.PAGES_MAX ?? 60);
const TAGS = ["wcag2a", "wcag2aa", "wcag21a", "wcag21aa", "wcag22a", "wcag22aa"];

const listed = [];
const file = process.argv[2];
if (file && existsSync(file)) {
  for (const line of readFileSync(file, "utf8").split("\n")) {
    if (line.trim()) listed.push(line.trim());
  }
}

/** The same-origin page links of an HTML text (no static files, no API, no byte downloads). */
function links(html) {
  const out = [];
  for (const m of html.matchAll(/href="([^"]+)"/g)) {
    let href = m[1].replaceAll("&amp;", "&");
    if (href.startsWith(base)) href = href.slice(base.length);
    if (!href.startsWith("/") || href.startsWith("//")) continue;
    if (/^\/(static|v1|artifacts|openapi\.json|dcat|livez|readyz|health)/.test(href)) continue;
    out.push(href);
  }
  return out;
}

/** One page per kind of path, so that a large catalogue does not make the run long. */
function shape(path) {
  return path.replace(/[0-9a-f]{64}/g, "<hex>").replace(/\?.*$/, "?…");
}

async function collect() {
  const pages = new Map();
  const seenShapes = new Map();
  const queue = ["/", ...listed];
  while (queue.length && pages.size < max) {
    const path = queue.shift();
    if (pages.has(path)) continue;
    const isListed = listed.includes(path);
    const key = shape(path);
    if (!isListed && (seenShapes.get(key) ?? 0) >= 2) continue;
    const response = await fetch(base + path, { redirect: "manual" });
    if (response.status >= 300 && response.status < 400) {
      const location = response.headers.get("location");
      if (location) queue.push(location.startsWith(base) ? location.slice(base.length) : location);
      continue;
    }
    const html = await response.text();
    if (!(response.headers.get("content-type") ?? "").startsWith("text/html")) continue;
    pages.set(path, { status: response.status, html });
    seenShapes.set(key, (seenShapes.get(key) ?? 0) + 1);
    queue.push(...links(html));
  }
  return pages;
}

async function launch() {
  const channel = process.env.PAGES_BROWSER_CHANNEL;
  if (channel) return chromium.launch({ channel });
  try {
    return await chromium.launch();
  } catch (e) {
    return chromium.launch({ channel: "chrome" });
  }
}

const problems = [];
const pages = await collect();
console.log(`pages: ${pages.size} (${[...pages.keys()].join(", ")})`);

// --- W3C HTML checker ---
const dir = mkdtempSync(join(tmpdir(), "ofc-pages-"));
const files = [];
let i = 0;
for (const [path, page] of pages) {
  const name = join(dir, `page-${i++}.html`);
  writeFileSync(name, page.html);
  files.push([name, path]);
}
const vnu = require("vnu-jar");
const report = execFileSync(
  "java",
  ["-jar", vnu, "--format", "json", "--stdout", "--exit-zero-always", ...files.map((f) => f[0])],
  { encoding: "utf8", maxBuffer: 64 * 1024 * 1024 },
);
const byFile = new Map(files.map(([name, path]) => [name.split("/").pop(), path]));
for (const message of JSON.parse(report).messages) {
  if (message.type === "error" || (message.type === "info" && message.subType === "warning" && process.env.PAGES_STRICT)) {
    problems.push(`HTML ${byFile.get(String(message.url).split("/").pop()) ?? message.url}:${message.lastLine ?? "?"}: ${message.message}`);
  }
}
rmSync(dir, { recursive: true, force: true });

// --- axe-core, light and dark, and keyboard focus ---
const browser = await launch();
try {
  for (const scheme of ["light", "dark"]) {
    const context = await browser.newContext({ colorScheme: scheme, viewport: { width: 1280, height: 900 } });
    const page = await context.newPage();
    const errors = [];
    page.on("console", (m) => {
      // the status of an error page is reported by the browser as a failed resource; nothing else may appear
      if (m.type() === "error" && !/status of 4\d\d/.test(m.text())) errors.push(m.text());
    });
    page.on("pageerror", (e) => errors.push(e.message));
    for (const path of pages.keys()) {
      await page.goto(base + path, { waitUntil: "load" });
      const result = await new AxeBuilder({ page }).withTags(TAGS).analyze();
      for (const v of result.violations) {
        const targets = v.nodes.slice(0, 3).map((n) => n.target.join(" ")).join(" | ");
        problems.push(`axe ${scheme} ${path}: ${v.id} (${v.impact}): ${v.help} at ${targets}`);
      }
      if (scheme === "light") {
        // keyboard: the first focusable elements get the focus in order and show an outline
        for (let tab = 0; tab < 6; tab++) {
          await page.keyboard.press("Tab");
          const focus = await page.evaluate(() => {
            const el = document.activeElement;
            if (!el || el === document.body) return null;
            const style = getComputedStyle(el);
            return { tag: el.tagName, text: (el.textContent ?? "").trim().slice(0, 30), outline: style.outlineStyle, width: parseFloat(style.outlineWidth) };
          });
          if (!focus) {
            problems.push(`focus ${path}: Tab ${tab + 1} reached no element`);
            break;
          }
          if (focus.outline === "none" || !(focus.width > 0)) {
            problems.push(`focus ${path}: no visible focus on ${focus.tag} "${focus.text}"`);
          }
        }
      }
    }
    for (const e of errors) problems.push(`console ${scheme}: ${e}`);
    await context.close();
  }
} finally {
  await browser.close();
}

if (problems.length) {
  console.error(`${problems.length} problem(s):`);
  for (const p of problems) console.error("  " + p);
  process.exit(1);
}
console.log(`ok: ${pages.size} pages, light and dark, no axe violation, no HTML error, visible focus`);
