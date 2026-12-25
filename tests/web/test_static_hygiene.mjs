/* SPDX-License-Identifier: MIT */
/**
 * BW-093 Web 静态卫生检查（零外部依赖，标准 node:test 文件）。
 *
 * 运行：`node --test tests/web/*.mjs` 会自动纳入本文件。
 *
 * 防线：
 *   1. web/style.css 中每一个 `var(--...)` 引用都能在 :root / [data-theme=...]
 *      的声明里找到定义，或自带 fallback（防止 --border-subtle / --surface-input
 *      之类未定义变量回归）。
 *   2. web/style.css 的顶层选择器不出现新增的重复规则块（现有历史覆盖允许基线
 *      内的重复，重复计数超基线或完全相同的重复块都会失败）。
 *   3. web/app.js / web/js/core.js / web/js/modals.js 中每一处
 *      BiliWaveModals.<prop> / BiliWaveCore.<prop> 引用（含可选链与解构）
 *      都必须是 modals.js / core.js 真实导出的成员 —— 永久阻断 BW-005
 *      （BiliWaveModals.confirm 不存在）一类缺陷。
 *   4. web/ 与 tests/web/ 零出现 GLOSSARY 禁用的歧义词（用码点构造，避免本文件
 *      自身成为命中项）；web/index.html 的脚本/样式引用只允许本地文件。
 */

import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(HERE, "..", "..");
const WEB_DIR = path.join(REPO_ROOT, "web");
const TESTS_WEB_DIR = path.join(REPO_ROOT, "tests", "web");

const APP_JS = path.join(WEB_DIR, "app.js");
const CORE_JS = path.join(WEB_DIR, "js", "core.js");
const MODALS_JS = path.join(WEB_DIR, "js", "modals.js");
const STYLE_CSS = path.join(WEB_DIR, "style.css");
const INDEX_HTML = path.join(WEB_DIR, "index.html");

const readText = (file) => fs.readFileSync(file, "utf8");

/**
 * 去掉 CSS 注释（不影响引号内的字符串；style.css 没有 data URL）。
 */
function stripCssComments(cssText) {
  return cssText.replace(/\/\*[\s\S]*?\*\//g, "");
}

/**
 * 极简顶层 CSS 规则解析器：只返回 depth 0 的规则块（@media 等 at-rule 原样
 * 作为一个块返回，调用方按 selector 是否以 @ 开头过滤）。
 *
 * 返回：{ selector: string, body: string }[]
 */
function parseTopLevelCssRules(cssText) {
  const text = stripCssComments(cssText);
  const rules = [];
  let depth = 0;
  let buffer = "";
  let current = null;
  let i = 0;

  while (i < text.length) {
    const ch = text[i];

    if (ch === '"' || ch === "'") {
      // 跳过引号内的字符（含转义），避免把字符串中的 { } 当结构字符。
      const quote = ch;
      let j = i + 1;
      while (j < text.length) {
        if (text[j] === "\\") {
          j += 2;
          continue;
        }
        if (text[j] === quote) break;
        j += 1;
      }
      if (depth === 0) buffer += text.slice(i, j + 1);
      i = j + 1;
      continue;
    }

    if (ch === "{") {
      if (depth === 0) {
        current = { selector: buffer.trim().replace(/\s+/g, " "), bodyStart: i + 1 };
      }
      depth += 1;
      buffer = "";
      i += 1;
      continue;
    }

    if (ch === "}") {
      depth -= 1;
      if (depth === 0 && current) {
        rules.push({
          selector: current.selector,
          body: text.slice(current.bodyStart, i),
        });
        current = null;
      }
      buffer = "";
      i += 1;
      continue;
    }

    if (depth === 0) buffer += ch;
    i += 1;
  }

  return rules;
}

/** 从 :root / [data-theme=...] 选中的顶层规则块中收集 --custom-property 定义名。 */
function collectThemeScopedCustomProperties(cssText) {
  const names = new Set();
  for (const rule of parseTopLevelCssRules(cssText)) {
    if (rule.selector.startsWith("@")) continue;
    if (!/:root|data-theme/i.test(rule.selector)) continue;
    for (const match of rule.body.matchAll(/(--[a-zA-Z0-9_-]+)\s*:/g)) {
      names.add(match[1]);
    }
  }
  return names;
}

/**
 * 收集所有 `var(--name[, fallback])` 引用。逐字符扫描括号配对，支持嵌套
 * var(...) fallback；返回 { name, hasFallback }[]。
 */
function collectCssVarReferences(cssText) {
  const text = stripCssComments(cssText);
  const refs = [];
  let searchFrom = 0;

  while (searchFrom < text.length) {
    const start = text.indexOf("var(", searchFrom);
    if (start < 0) break;
    let i = start + 4;
    let depth = 1;
    let firstTopLevelComma = -1;
    let quote = null;
    while (i < text.length && depth > 0) {
      const ch = text[i];
      if (quote) {
        if (ch === "\\") i += 1;
        else if (ch === quote) quote = null;
      } else if (ch === '"' || ch === "'") {
        quote = ch;
      } else if (ch === "(") {
        depth += 1;
      } else if (ch === ")") {
        depth -= 1;
        if (depth === 0) break;
      } else if (ch === "," && depth === 1 && firstTopLevelComma < 0) {
        firstTopLevelComma = i;
      }
      i += 1;
    }

    const inner = text.slice(start + 4, i);
    const namePart = (firstTopLevelComma >= 0 ? inner.slice(0, firstTopLevelComma - (start + 4)) : inner).trim();
    if (/^--[a-zA-Z0-9_-]+$/.test(namePart)) {
      refs.push({ name: namePart, hasFallback: firstTopLevelComma >= 0 });
    }
    searchFrom = i + 1;
  }

  return refs;
}

/** 从 `global.<name> = Object.freeze({ ... })` 字面量抽取导出成员名。 */
function collectFrozenExports(source, exportName) {
  const anchor = `global.${exportName} = Object.freeze({`;
  const anchorIndex = source.indexOf(anchor);
  assert.ok(anchorIndex >= 0, `${exportName}: 找不到 Object.freeze 导出块`);

  const braceStart = source.indexOf("{", anchorIndex);
  let depth = 0;
  let braceEnd = -1;
  for (let i = braceStart; i < source.length; i += 1) {
    if (source[i] === "{") depth += 1;
    else if (source[i] === "}") {
      depth -= 1;
      if (depth === 0) {
        braceEnd = i;
        break;
      }
    }
  }
  assert.ok(braceEnd > braceStart, `${exportName}: 导出字面量未闭合`);

  const body = source.slice(braceStart + 1, braceEnd).replace(/\/\*[\s\S]*?\*\//g, "");
  const members = body
    .split(",")
    .map((entry) => entry.trim())
    .filter(Boolean)
    .map((entry) => entry.split(/\s*:\s*/)[0].trim());

  for (const member of members) {
    assert.match(member, /^[A-Za-z_$][\w$]*$/, `${exportName}: 无法解析导出成员 ${JSON.stringify(member)}`);
  }
  return new Set(members);
}

/**
 * 抽取源码中对 BiliWaveModals / BiliWaveCore 的成员访问：
 *   window.BiliWaveModals.confirmAction(...)
 *   BiliWaveCore?.isImeComposing
 * 以及 `const { a, b } = window.BiliWaveCore;` 解构。
 */
function collectBiliWaveMemberReferences(source) {
  const refs = [];
  const memberRe = /(?<![\w$])(?:window\s*\.\s*)?(BiliWaveModals|BiliWaveCore)\s*(?:\?\.|\.)\s*([A-Za-z_$][\w$]*)/g;
  for (const match of source.matchAll(memberRe)) {
    refs.push({ object: match[1], member: match[2], raw: match[0].trim() });
  }

  const destructureRe = /(?:const|let|var)\s*\{([^{}]*)\}\s*=\s*(?:window\s*\.\s*)?(BiliWaveModals|BiliWaveCore)\s*;/g;
  for (const match of source.matchAll(destructureRe)) {
    for (const rawEntry of match[1].split(",")) {
      const entry = rawEntry.trim();
      if (!entry) continue;
      const member = entry.split(/\s*[:=]\s*/)[0].trim().replace(/^\.\.\./, "");
      if (/^[A-Za-z_$][\w$]*$/.test(member)) {
        refs.push({ object: match[2], member, raw: `${match[2]}.${member} (destructured)` });
      }
    }
  }
  return refs;
}

// ===========================================================================
// 1. CSS 自定义属性：不得引用未定义的 var(--...)
// ===========================================================================

test("BW-093 static hygiene: style.css 的每个 var(--...) 都在 :root / [data-theme] 定义或带 fallback", () => {
  const cssText = readText(STYLE_CSS);
  const defined = collectThemeScopedCustomProperties(cssText);
  const refs = collectCssVarReferences(cssText);

  assert.ok(refs.length > 0, "style.css 应存在 var(--...) 引用");
  assert.ok(defined.size > 0, "style.css 应存在 :root / [data-theme] 自定义属性定义");

  const unresolved = [...new Set(refs.filter((ref) => !ref.hasFallback && !defined.has(ref.name)).map((ref) => ref.name))].sort();
  assert.deepEqual(
    unresolved,
    [],
    `style.css 引用了未在 :root / [data-theme] 定义的 CSS 变量（无 fallback）：${unresolved.join(", ") || "(none)"}`,
  );

  // 审计中曾丢失的两个 token 必须有明确 :root 定义（防再次回归）。
  for (const token of ["--border-subtle", "--surface-input"]) {
    assert.ok(defined.has(token), `style.css 缺少 ${token} 的 :root/[data-theme] 定义`);
  }
});

// ===========================================================================
// 2. CSS 顶层选择器：不得新增重复规则块
// ===========================================================================

// 历史遗留的顶层选择器重复（均为追加式覆盖，逐条审查过）。新出现的重复项一律失败。
const KNOWN_DUPLICATE_TOP_LEVEL_SELECTOR_COUNTS = new Map([
  [".qn-anchor", 2],
  [".hires-anchor", 2],
  [".qn-trigger", 2],
  [".hires-btn", 2],
  [".sheet-title-row", 2],
  [".sq-head", 2],
  [".sq-item", 2],
  [".import-shortcut-hint", 2],
]);

test("BW-093 static hygiene: style.css 顶层选择器无新增重复规则块回归", () => {
  const cssText = readText(STYLE_CSS);
  const topRules = parseTopLevelCssRules(cssText).filter((rule) => !rule.selector.startsWith("@"));
  assert.ok(topRules.length > 100, "style.css 顶层规则数量异常");

  const counts = new Map();
  for (const rule of topRules) counts.set(rule.selector, (counts.get(rule.selector) || 0) + 1);
  const actual = [...counts].filter(([, count]) => count > 1).sort(([a], [b]) => a.localeCompare(b));

  const unexpected = actual.filter(([selector, count]) => {
    const allowed = KNOWN_DUPLICATE_TOP_LEVEL_SELECTOR_COUNTS.get(selector);
    return allowed === undefined || count > allowed;
  });
  assert.deepEqual(
    unexpected,
    [],
    `发现未登记的新增重复顶层选择器块：${unexpected.map(([s, n]) => `${s} x${n}`).join(", ")}`,
  );

  // 同选择器 + 同声明体的完全重复块（复制粘贴事故）永远不允许。
  const exactKeys = new Set();
  for (const rule of topRules) {
    const normalizedBody = rule.body.replace(/\s+/g, " ").trim();
    const key = `${rule.selector}||${normalizedBody}`;
    assert.equal(exactKeys.has(key), false, `style.css 存在完全重复的顶层规则块：${rule.selector}`);
    exactKeys.add(key);
  }
});

// ===========================================================================
// 3. BiliWaveModals / BiliWaveCore 导出成员与引用一致（BW-005 类缺陷）
// ===========================================================================

test("BW-093 static hygiene: BiliWaveModals / BiliWaveCore 的每处引用都是真实导出成员", () => {
  const modalsExports = collectFrozenExports(readText(MODALS_JS), "BiliWaveModals");
  const coreExports = collectFrozenExports(readText(CORE_JS), "BiliWaveCore");

  assert.ok(modalsExports.has("confirmAction"), "BiliWaveModals 必须导出 confirmAction");
  assert.equal(modalsExports.has("confirm"), false, "BW-005: BiliWaveModals 不得存在不存在的 confirm 成员");

  const files = [
    ["web/app.js", readText(APP_JS)],
    ["web/js/core.js", readText(CORE_JS)],
    ["web/js/modals.js", readText(MODALS_JS)],
  ];
  const missing = [];
  let totalRefs = 0;
  for (const [file, source] of files) {
    for (const ref of collectBiliWaveMemberReferences(source)) {
      totalRefs += 1;
      const exported = ref.object === "BiliWaveModals" ? modalsExports : coreExports;
      if (!exported.has(ref.member)) {
        missing.push(`${file}: ${ref.raw}`);
      }
    }
  }

  assert.ok(totalRefs > 0, "应能发现 BiliWaveModals / BiliWaveCore 的成员引用");
  assert.deepEqual(missing, [], `引用了未导出的 BiliWaveModals/BiliWaveCore 成员：\n${missing.join("\n")}`);
});

test("BW-093 static hygiene: 成员引用检测器能捕获 BW-005 式 BiliWaveModals.confirm 误用", () => {
  const modalsExports = collectFrozenExports(readText(MODALS_JS), "BiliWaveModals");
  const probe = 'window.BiliWaveModals.confirm({ title: "确认" });';
  const missing = collectBiliWaveMemberReferences(probe).filter((ref) => !modalsExports.has(ref.member));
  assert.equal(missing.length, 1);
  assert.equal(missing[0].member, "confirm");
});

// ===========================================================================
// 4. 禁用术语扫描 + index.html 仅本地资源
// ===========================================================================

// 用码点构造禁用词（GLOSSARY.md 的「三列表」术语红线），避免本测试文件自身命中。
const BANNED_TERM = String.fromCodePoint(0x64ad, 0x653e, 0x5217, 0x8868);

function walkFiles(dir) {
  const out = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) out.push(...walkFiles(full));
    else if (entry.isFile()) out.push(full);
  }
  return out;
}

test("BW-093 static hygiene: web/ 与 tests/web/ 零出现 GLOSSARY 禁用歧义术语", () => {
  const hits = [];
  for (const file of [...walkFiles(WEB_DIR), ...walkFiles(TESTS_WEB_DIR)]) {
    const text = fs.readFileSync(file, "utf8");
    const count = text.split(BANNED_TERM).length - 1;
    if (count > 0) hits.push(`${path.relative(REPO_ROOT, file)}: ${count}`);
  }
  assert.deepEqual(hits, [], `发现 GLOSSARY.md 禁用的歧义术语：\n${hits.join("\n")}`);
});

test("BW-093 static hygiene: web/index.html 的脚本与样式只引用本地文件，无外部 CDN URL", () => {
  const html = readText(INDEX_HTML);
  const refs = [];

  for (const tagMatch of html.matchAll(/<(script|link)\b[^>]*>/gi)) {
    const tag = tagMatch[0];
    const kind = tagMatch[1].toLowerCase();
    if (kind === "script") {
      const src = tag.match(/\bsrc\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))/i);
      if (src) refs.push({ tag: "script", url: src[1] ?? src[2] ?? src[3] });
      else assert.fail(`index.html 发现内联 script（零构建静态资源要求）：${tag.slice(0, 120)}`);
    } else {
      const href = tag.match(/\bhref\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))/i);
      const rel = tag.match(/\brel\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))/i);
      const relValue = (rel ? rel[1] ?? rel[2] ?? rel[3] : "").toLowerCase();
      if (relValue.includes("stylesheet") && href) refs.push({ tag: "link", url: href[1] ?? href[2] ?? href[3] });
    }
  }

  assert.ok(refs.length >= 4, `index.html 应至少引用 core.js / modals.js / app.js / style.css，实际 ${refs.length}`);
  for (const ref of refs) {
    assert.equal(/^(?:[a-z][a-z0-9+.-]*:|\/\/)/i.test(ref.url), false, `index.html 出现外部 URL：${ref.url}`);
    assert.ok(ref.url.startsWith("/") || ref.url.startsWith("./") || !ref.url.includes("://"), `非本地引用：${ref.url}`);
    const localPath = path.join(WEB_DIR, ref.url.replace(/^\/+/, "").split("?")[0]);
    assert.ok(fs.existsSync(localPath), `index.html 引用的本地文件不存在：${ref.url} -> ${localPath}`);
  }

  // 无 CDN 常用域；把 http(s) 只当作文本链接（GitHub/space 文案）不算，必须不在 src/href 里。
  assert.equal(/\b(?:cdn|unpkg|jsdelivr|cdnjs|googleapis|gstatic)\b/i.test(html), false, "index.html 不应出现 CDN 域名");
});
