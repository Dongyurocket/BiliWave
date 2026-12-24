#!/usr/bin/env node
/* SPDX-License-Identifier: MIT */
/**
 * Batch C4 离线单测：曲库智能合集分组、搜索命中、最近加入去重、断点续播与多选三态。
 *
 * 设计约定：
 * - 零外部依赖，仅用 Node 原生 `node:assert` / `node:fs` / `node:path` / `node:url`；
 * - 被测函数是 `web/app.js` 中 `BILIWAVE_COLLECTION_ENGINE` 标记块内的纯函数，
 *   本脚本直接从源码抽取该块并在独立 `vm` 上下文求值，因此与浏览器运行的是同一份代码；
 * - 不读写仓库 `data/`，不访问网络，可在任意目录重复运行。
 *
 * 运行：`node tests/web/test_library_collections.mjs`
 */

import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { fileURLToPath } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(HERE, "..", "..");
const APP_JS = path.join(REPO_ROOT, "web", "app.js");

const START_MARK = "// ===== BILIWAVE_COLLECTION_ENGINE_START =====";
const END_MARK = "// ===== BILIWAVE_COLLECTION_ENGINE_END =====";

/** 从 `web/app.js` 抽取合集引擎纯函数块并求值。 */
function loadCollectionEngine() {
  const source = fs.readFileSync(APP_JS, "utf8");
  const startIdx = source.indexOf(START_MARK);
  const endIdx = source.indexOf(END_MARK);
  assert.ok(startIdx >= 0, `web/app.js 缺少起始标记：${START_MARK}`);
  assert.ok(endIdx > startIdx, `web/app.js 缺少结束标记：${END_MARK}`);
  const block = source.slice(startIdx + START_MARK.length, endIdx);

  const exported = [
    "COLLECTION_PROGRESS_KEY",
    "COLLECTION_PROGRESS_INTERVAL_MS",
    "COLLECTION_PROGRESS_TAIL_SEC",
    "LONG_AUDIO_RESUME_SEC",
    "COLLECTION_MIN_GROUP_SIZE",
    "COLLECTION_PART_SEARCH_MIN",
    "collectionGroupKey",
    "sortCollectionMembers",
    "deriveCollectionTitle",
    "collectionAggregate",
    "trackMatchesLibrarySearch",
    "collectionMatchesLibrarySearch",
    "isCollectionLibraryView",
    "formatClock",
    "formatCollectionDuration",
    "formatCollectionPartLabel",
    "formatCollectionResumeLine",
    "parseCollectionProgress",
    "serializeCollectionProgress",
    "normalizeCollectionProgressEntry",
    "getCollectionResumeState",
    "buildCollectionProgressEntry",
    "shouldTrackCollectionProgress",
    "isCollectionTailReached",
    "shouldSaveCollectionProgress",
    "advanceCollectionProgressAtEnd",
    "computeCollectionSelectionState",
    "buildFeaturedShelfEntries",
    "groupTracksForLibrary",
  ];

  const sandbox = { exports: {} };
  const code = `"use strict";\n${block}\n;globalThis.__ENGINE__ = { ${exported.join(", ")} };`;
  vm.createContext(sandbox);
  vm.runInContext(code, sandbox, { filename: "app.js#collection-engine" });

  const engine = sandbox.__ENGINE__;
  exported.forEach((name) => {
    assert.ok(engine[name] !== undefined, `合集引擎缺少导出：${name}`);
  });
  // `vm` 上下文有独立的 Array/Object 内建构造器，跨 realm 的 deepEqual 会因原型不同而失败。
  // 这里把引擎产出的复合值统一「本地化」，让断言语义聚焦在结构本身。
  return localizeEngine(engine);
}

function localizeValue(value, seen = new WeakMap()) {
  if (value === null || typeof value !== "object") return value;
  if (seen.has(value)) return seen.get(value);
  if (Array.isArray(value)) {
    const out = [];
    seen.set(value, out);
    value.forEach((item) => out.push(localizeValue(item, seen)));
    return out;
  }
  if (value instanceof Set) {
    const out = new Set();
    seen.set(value, out);
    value.forEach((item) => out.add(localizeValue(item, seen)));
    return out;
  }
  if (value instanceof Map) {
    const out = new Map();
    seen.set(value, out);
    value.forEach((item, key) => out.set(key, localizeValue(item, seen)));
    return out;
  }
  const out = {};
  seen.set(value, out);
  Object.keys(value).forEach((key) => {
    out[key] = localizeValue(value[key], seen);
  });
  return out;
}

/** 包装每个导出函数：入参原样透传，返回值本地化。 */
function localizeEngine(engine) {
  const wrapped = {};
  Object.keys(engine).forEach((key) => {
    const value = engine[key];
    if (typeof value !== "function") {
      wrapped[key] = localizeValue(value);
      return;
    }
    wrapped[key] = (...args) => localizeValue(value(...args));
  });
  return wrapped;
}

const E = loadCollectionEngine();

// ===================== Fixtures =====================

let seq = 0;
/** 构造一条 B 站曲目。 */
function track(overrides = {}) {
  seq += 1;
  return {
    id: overrides.id || `tr_${String(seq).padStart(4, "0")}`,
    source: "bilibili",
    bvid: "BV1aa411c7aa",
    cid: 1000 + seq,
    page: 1,
    title: `曲目 ${seq}`,
    artist: "某 UP 主",
    album: "",
    cover: "https://i0.hdslb.com/cover.jpg",
    coverProxy: `/api/cover/tr_${seq}`,
    duration: 240,
    sourceUrl: "https://www.bilibili.com/video/BV1aa411c7aa",
    favorite: false,
    cached: false,
    trimStart: 0,
    trimEnd: 0,
    playCount: 0,
    addedAt: 1_700_000_000,
    ...overrides,
  };
}

/** 构造一部多 P 有声书：P1..Pn，album 可指定。 */
function multiPart({ bvid, count, album = "", titlePrefix = "第", addedAtBase = 1_700_000_000, duration = 1800 } = {}) {
  return Array.from({ length: count }, (_, i) => track({
    id: `tr_${bvid}_p${i + 1}`,
    bvid,
    cid: 5000 + i,
    page: i + 1,
    title: `${titlePrefix}${i + 1}章`,
    album,
    duration,
    addedAt: addedAtBase + i,
  }));
}

const tests = [];
function test(name, fn) {
  tests.push({ name, fn });
}

// ===================== 1. 归组键与成组门槛 =====================

test("同 bvid ≥ 2 自动归为 1 个合集节点", () => {
  const parts = multiPart({ bvid: "BV1multi001", count: 5, album: "三体全集有声书" });
  const units = E.groupTracksForLibrary(parts, parts, { view: "all" });

  assert.equal(units.length, 1, "5 个分 P 应折叠为 1 个展示单元");
  const unit = units[0];
  assert.equal(unit.type, "collection");
  assert.equal(unit.groupKey, "bvid:BV1multi001");
  assert.equal(unit.title, "三体全集有声书");
  assert.equal(unit.totalCount, 5);
  assert.equal(unit.members.length, 5);
  assert.equal(unit.aggregate.duration, 5 * 1800, "合集时长应为成员时长之和");
  assert.equal(unit.aggregate.addedAt, 1_700_000_000 + 4, "合集 added 取 max(addedAt)");
});

test("单 P（同 bvid 仅 1 条）不成组，保持普通单曲", () => {
  const single = track({ bvid: "BV1single01", page: 1, album: "某张专辑" });
  const units = E.groupTracksForLibrary([single], [single], { view: "all" });

  assert.equal(units.length, 1);
  assert.equal(units[0].type, "track");
  assert.equal(units[0].track.id, single.id);
  assert.equal(units[0].groupKey, "bvid:BV1single01", "仍保留候选 groupKey 供后续升格");
});

test("拆章与原视频分桶隔离：chapter:<bvid> 与 bvid:<bvid> 互不串组", () => {
  const original = track({ id: "tr_origin", bvid: "BV1chapter1", page: 1, title: "整段原视频", duration: 7200 });
  const chapters = Array.from({ length: 3 }, (_, i) => track({
    id: `tr_ch${i + 1}`,
    bvid: "BV1chapter1",
    page: 1,
    title: `第${i + 1}章`,
    isChapter: true,
    trimStart: i * 1200,
    trimEnd: (i + 1) * 1200,
    duration: 1200,
  }));
  const all = [original, ...chapters];
  const units = E.groupTracksForLibrary(all, all, { view: "all" });

  assert.equal(units.length, 2, "原视频 1 条 + 拆章合集 1 个");
  const chapterUnit = units.find((u) => u.type === "collection");
  const originalUnit = units.find((u) => u.type === "track");
  assert.ok(chapterUnit, "拆章应自成合集");
  assert.equal(chapterUnit.groupKey, "chapter:BV1chapter1");
  assert.equal(chapterUnit.members.length, 3);
  assert.ok(originalUnit, "原视频不应被并入拆章合集");
  assert.equal(originalUnit.track.id, "tr_origin");
});

test("显式 collectionId 优先于 bvid，且可跨 BV 归组", () => {
  const a = track({ id: "tr_ca", bvid: "BV1colA", collectionId: "bili_season_9" });
  const b = track({ id: "tr_cb", bvid: "BV1colB", collectionId: "bili_season_9" });
  const units = E.groupTracksForLibrary([a, b], [a, b], { view: "all" });

  assert.equal(units.length, 1);
  assert.equal(units[0].type, "collection");
  assert.equal(units[0].groupKey, "col:bili_season_9");
});

test("非 B 站来源的单曲不收进 bvid 桶", () => {
  const local = track({ id: "tr_local1", source: "local", bvid: "", title: "本地曲目" });
  const units = E.groupTracksForLibrary([local], [local], { view: "all" });

  assert.equal(units.length, 1);
  assert.equal(units[0].type, "track");
  assert.equal(units[0].groupKey, "");
});

// ===================== 2. 组内排序 =====================

test("多 P 组内默认 page ASC 正序（与 addedAt 乱序无关）", () => {
  const shuffled = [
    track({ id: "tr_p3", bvid: "BV1order001", page: 3, addedAt: 100 }),
    track({ id: "tr_p1", bvid: "BV1order001", page: 1, addedAt: 300 }),
    track({ id: "tr_p2", bvid: "BV1order001", page: 2, addedAt: 200 }),
  ];
  const units = E.groupTracksForLibrary(shuffled, shuffled, { view: "all" });

  assert.equal(units.length, 1);
  assert.deepEqual(units[0].members.map((m) => m.page), [1, 2, 3]);
});

test("同 page 时按 addedAt ASC 稳定排序", () => {
  const members = [
    track({ id: "tr_b", bvid: "BV1order002", page: 2, addedAt: 200 }),
    track({ id: "tr_a", bvid: "BV1order002", page: 2, addedAt: 100 }),
  ];
  const sorted = E.sortCollectionMembers(members, "bvid:BV1order002");
  assert.deepEqual(sorted.map((m) => m.id), ["tr_a", "tr_b"]);
});

test("拆章组内默认 trimStart ASC 正序", () => {
  const chapters = [
    track({ id: "tr_c3", bvid: "BV1chap002", isChapter: true, trimStart: 2400, page: 1 }),
    track({ id: "tr_c1", bvid: "BV1chap002", isChapter: true, trimStart: 0, page: 1 }),
    track({ id: "tr_c2", bvid: "BV1chap002", isChapter: true, trimStart: 1200, page: 1 }),
  ];
  const sorted = E.sortCollectionMembers(chapters, "chapter:BV1chap002");
  assert.deepEqual(sorted.map((m) => m.id), ["tr_c1", "tr_c2", "tr_c3"]);
});

test("reverseKeys 支持单合集倒序，且不影响其他合集", () => {
  const a = multiPart({ bvid: "BV1revA", count: 3, album: "合集甲" });
  const b = multiPart({ bvid: "BV1revB", count: 3, album: "合集乙" });
  const all = [...a, ...b];
  const units = E.groupTracksForLibrary(all, all, {
    view: "all",
    reverseKeys: new Set(["bvid:BV1revA"]),
  });

  const unitA = units.find((u) => u.groupKey === "bvid:BV1revA");
  const unitB = units.find((u) => u.groupKey === "bvid:BV1revB");
  assert.deepEqual(unitA.members.map((m) => m.page), [3, 2, 1]);
  assert.deepEqual(unitB.members.map((m) => m.page), [1, 2, 3]);
  assert.equal(unitA.reverse, true);
  assert.equal(unitB.reverse, false);
});

// ===================== 3. 合集标题推导 =====================

test("标题优先级：collectionTitle 最高", () => {
  const members = [
    track({ id: "tr_t1", bvid: "BV1title01", page: 1, album: "专辑名", collectionTitle: "显式合集名" }),
    track({ id: "tr_t2", bvid: "BV1title01", page: 2, album: "专辑名" }),
  ];
  assert.equal(E.deriveCollectionTitle(members), "显式合集名");
});

test("无 album 时用最长公共前缀兜底并清洗末尾分隔符", () => {
  const members = [
    track({ title: "三体全集 第一章 红岸基地", album: "" }),
    track({ title: "三体全集 第二章 发射", album: "" }),
    track({ title: "三体全集 第三章 三体世界", album: "" }),
  ];
  const title = E.deriveCollectionTitle(members);
  assert.equal(title, "三体全集", "应截取公共前缀并去掉末尾的「第」等分集标记与分隔符");

  const withSep = [
    track({ title: "有声书全集·第一章", album: "" }),
    track({ title: "有声书全集·第二章", album: "" }),
  ];
  assert.equal(E.deriveCollectionTitle(withSep), "有声书全集", "应清洗末尾的「·」分隔符");

  // 公共前缀裁剪后不足 4 字符时按规范回退到 P1 清洗标题。
  const tooShort = [
    track({ title: "有声书·第一章", album: "" }),
    track({ title: "有声书·第二章", album: "" }),
  ];
  assert.equal(E.deriveCollectionTitle(tooShort), "有声书·第一章", "前缀不足 4 字符应回退首条标题");
});

test("公共前缀不足 4 字符时回退到 P1 清洗标题", () => {
  const members = [
    track({ title: "P01 序章 开端", album: "" }),
    track({ title: "P02 序章 转折", album: "" }),
  ];
  const title = E.deriveCollectionTitle(members);
  assert.equal(title, "序章 开端", "应剥离 P01 前缀后取首条清洗标题");
});

test("完全无标题信息时回退 bvid", () => {
  const members = [
    track({ title: "", bvid: "BV1fallback", album: "" }),
    track({ title: "", bvid: "BV1fallback", album: "" }),
  ];
  assert.equal(E.deriveCollectionTitle(members), "BV1fallback");
});

// ===================== 4. 搜索行为 =====================

test("搜索命中合集名时保留整集", () => {
  const parts = multiPart({ bvid: "BV1search01", count: 4, album: "三体全集有声书" });
  const visible = parts.filter((t) => E.trackMatchesLibrarySearch(t, "三体"));
  const units = E.groupTracksForLibrary(parts, visible, { view: "all", search: "三体" });

  assert.equal(units.length, 1);
  assert.equal(units[0].type, "collection");
  assert.equal(units[0].searchScope, "collection");
  assert.equal(units[0].members.length, 4, "命中合集名应保留全部分 P");
  assert.equal(units[0].partial, false);
});

test("搜索仅命中部分分 P 时自动展开并只显示命中分 P", () => {
  const parts = multiPart({ bvid: "BV1search02", count: 6, album: "三体全集有声书" });
  const visible = parts.filter((t) => E.trackMatchesLibrarySearch(t, "第3章"));
  assert.equal(visible.length, 1);

  const units = E.groupTracksForLibrary(parts, visible, { view: "all", search: "第3章" });
  assert.equal(units.length, 1);
  const unit = units[0];
  assert.equal(unit.type, "collection", "命中分 P 仍应保留合集节点以便「显示全部 N 集」");
  assert.equal(unit.searchScope, "parts");
  assert.equal(unit.partial, true);
  assert.equal(unit.members.length, 1);
  assert.equal(unit.matchedCount, 1);
  assert.equal(unit.totalCount, 6);
});

test("搜索命中 UP 主 / bvid 时同样保留整集", () => {
  const parts = multiPart({ bvid: "BV1search03", count: 3, album: "" });
  parts.forEach((t) => { t.artist = "喜马搬运工"; });
  const byArtist = E.groupTracksForLibrary(parts, parts, { view: "all", search: "喜马" });
  assert.equal(byArtist[0].searchScope, "collection");

  const byBvid = E.groupTracksForLibrary(parts, parts, { view: "all", search: "bv1search03" });
  assert.equal(byBvid[0].searchScope, "collection");
  assert.equal(byBvid[0].members.length, 3);
});

test("搜索无命中时返回空单元列表", () => {
  const parts = multiPart({ bvid: "BV1search04", count: 3, album: "三体全集" });
  const units = E.groupTracksForLibrary(parts, [], { view: "all", search: "不存在的关键词" });
  assert.deepEqual(units, []);
});

test("搜索命中单曲（非合集）时保持普通单曲行", () => {
  const a = track({ id: "tr_singleA", bvid: "BV1soloA", title: "晴天" });
  const b = track({ id: "tr_singleB", bvid: "BV1soloB", title: "稻香" });
  const all = [a, b];
  const visible = all.filter((t) => E.trackMatchesLibrarySearch(t, "晴天"));
  const units = E.groupTracksForLibrary(all, visible, { view: "all", search: "晴天" });

  assert.equal(units.length, 1);
  assert.equal(units[0].type, "track");
  assert.equal(units[0].track.id, "tr_singleA");
});

// ===================== 5. 筛选视图退化 =====================

test("「显示全部 N 集」覆盖后恢复整集展示", () => {
  const parts = multiPart({ bvid: "BV1showall", count: 6, album: "三体全集有声书" });
  const visible = parts.filter((t) => E.trackMatchesLibrarySearch(t, "第3章"));

  const partial = E.groupTracksForLibrary(parts, visible, { view: "all", search: "第3章" });
  assert.equal(partial[0].members.length, 1, "默认只显示命中的分 P");
  assert.equal(partial[0].autoExpand, true, "命中部分分 P 时应自动展开");

  const shownAll = E.groupTracksForLibrary(parts, visible, {
    view: "all",
    search: "第3章",
    showAllKeys: new Set(["bvid:BV1showall"]),
  });
  assert.equal(shownAll[0].members.length, 6, "覆盖后应恢复整集");
  assert.equal(shownAll[0].showAllOverride, true);
  assert.equal(shownAll[0].partial, false);
});

test("我喜欢视图中合集仅命中 1 条时退化为普通单曲并附带合集名", () => {
  const parts = multiPart({ bvid: "BV1fav0001", count: 5, album: "三体全集" });
  parts[2].favorite = true;
  const visible = parts.filter((t) => t.favorite);
  const units = E.groupTracksForLibrary(parts, visible, { view: "favorites" });

  assert.equal(units.length, 1);
  assert.equal(units[0].type, "track");
  assert.equal(units[0].track.id, parts[2].id);
  assert.equal(units[0].albumHint, "三体全集", "退化单曲应附带合集名副标");
});

test("我喜欢视图中合集命中 ≥ 2 条时保持合集节点并记录命中数", () => {
  const parts = multiPart({ bvid: "BV1fav0002", count: 6, album: "三体全集" });
  parts[0].favorite = true;
  parts[3].favorite = true;
  const visible = parts.filter((t) => t.favorite);
  const units = E.groupTracksForLibrary(parts, visible, { view: "favorites" });

  assert.equal(units.length, 1);
  assert.equal(units[0].type, "collection");
  assert.equal(units[0].matchedCount, 2);
  assert.equal(units[0].totalCount, 6);
});

test("自建歌单视图（pl_*）保持平铺，不启用合集折叠", () => {
  const parts = multiPart({ bvid: "BV1pl00001", count: 4, album: "三体全集" });
  const units = E.groupTracksForLibrary(parts, parts, { view: "pl_abc123" });

  assert.equal(units.length, 4, "歌单视图保留用户手工排序的平铺列表");
  assert.ok(units.every((u) => u.type === "track"));
  assert.deepEqual(units.map((u) => u.position), [0, 1, 2, 3]);
});

test("collectionOnly 只保留合集单元", () => {
  const parts = multiPart({ bvid: "BV1only0001", count: 3, album: "合集甲" });
  const single = track({ id: "tr_only_single", bvid: "BV1only0002" });
  const all = [...parts, single];
  const units = E.groupTracksForLibrary(all, all, { view: "all", collectionOnly: true });

  assert.equal(units.length, 1);
  assert.equal(units[0].type, "collection");
});

// ===================== 6. 外层排序聚合 =====================

test("外层排序使用合集聚合值（added=max / played=sum / duration=sum / title=合集名）", () => {
  const parts = multiPart({ bvid: "BV1agg0001", count: 3, album: "合集甲", addedAtBase: 100, duration: 600 });
  parts.forEach((t, i) => { t.playCount = i + 1; });
  const solo = track({ id: "tr_agg_solo", bvid: "BV1agg0002", title: "单曲乙", addedAt: 200, duration: 100, playCount: 10 });
  const all = [...parts, solo];

  const byAdded = E.groupTracksForLibrary(all, all, { view: "all", order: "added" });
  assert.equal(byAdded[0].type, "track", "单曲 addedAt=200 晚于合集聚合值 102，最近添加应把单曲排前");
  assert.equal(byAdded[0].track.id, "tr_agg_solo");
  assert.equal(byAdded[1].type, "collection");
  assert.equal(byAdded[1].aggregate.addedAt, 102, "合集 added 取 max(addedAt)");

  const byPlayed = E.groupTracksForLibrary(all, all, { view: "all", order: "played" });
  assert.equal(byPlayed[0].type, "track", "单曲 playCount=10 高于合集 sum=6");
  assert.equal(byPlayed[1].aggregate.playCount, 6);

  const byDuration = E.groupTracksForLibrary(all, all, { view: "all", order: "duration" });
  assert.equal(byDuration[0].type, "collection");
  assert.equal(byDuration[0].aggregate.duration, 1800);

  const byTitle = E.groupTracksForLibrary(all, all, { view: "all", order: "title" });
  assert.equal(byTitle[0].aggregate.title, "单曲乙");
});

// ===================== 7. 最近加入去重 =====================

test("最近加入按单曲/合集单元去重，同封面不再霸屏", () => {
  const parts = multiPart({ bvid: "BV1feat001", count: 8, album: "三体全集" });
  const others = [
    track({ id: "tr_feat_b", bvid: "BV1feat002", title: "单曲乙", addedAt: 1_700_000_100 }),
    track({ id: "tr_feat_c", bvid: "BV1feat003", title: "单曲丙", addedAt: 1_700_000_090 }),
    track({ id: "tr_feat_d", bvid: "BV1feat004", title: "单曲丁", addedAt: 1_700_000_080 }),
  ];
  const all = [...parts, ...others];
  const units = E.groupTracksForLibrary(all, all, { view: "all", order: "added" });
  const shelf = E.buildFeaturedShelfEntries(units, 4);

  assert.equal(shelf.length, 4, "应取 4 个展示单元");
  assert.equal(shelf.filter((u) => u.type === "collection").length, 1, "合集整体只占 1 个位置");
  assert.equal(shelf.filter((u) => u.type === "track").length, 3, "其余位置由单曲补齐");
  const ids = shelf.filter((u) => u.type === "track").map((u) => u.track.id);
  assert.equal(new Set(ids).size, ids.length, "不应出现重复单曲");
  assert.ok(!ids.some((id) => parts.some((p) => p.id === id)), "合集成员不应单独出现在书架里");
});

test("最近加入在合集不足 4 项时用单曲补齐", () => {
  const parts = multiPart({ bvid: "BV1feat005", count: 3, album: "合集甲" });
  const solo = track({ id: "tr_feat_solo", bvid: "BV1feat006", title: "单曲" });
  const all = [...parts, solo];
  const units = E.groupTracksForLibrary(all, all, { view: "all" });
  const shelf = E.buildFeaturedShelfEntries(units, 4);

  assert.equal(shelf.length, 2);
  assert.equal(shelf.filter((u) => u.type === "collection").length, 1);
  assert.equal(shelf.filter((u) => u.type === "track").length, 1);
});

// ===================== 8. 断点续播 =====================

test("断点续播：保存 → 序列化 → 读取往返一致", () => {
  const parts = multiPart({ bvid: "BV1prog001", count: 5 });
  const target = parts[2];
  const entry = E.buildCollectionProgressEntry({
    track: target,
    currentTime: 872.4,
    duration: 1845,
    updatedAt: 1_766_450_000,
  });
  assert.deepEqual(entry, {
    lastTrackId: target.id,
    lastPage: 3,
    lastPositionSec: 872.4,
    lastDurationSec: 1845,
    updatedAt: 1_766_450_000,
  });

  const serialized = E.serializeCollectionProgress({ "bvid:BV1prog001": entry });
  const restored = E.parseCollectionProgress(serialized);
  assert.deepEqual(restored["bvid:BV1prog001"], entry, "JSON 往返应保持字段一致");

  const resume = E.getCollectionResumeState(restored, "bvid:BV1prog001", parts);
  assert.equal(resume.hasProgress, true);
  assert.equal(resume.finished, false);
  assert.equal(resume.lastTrackId, target.id);
  assert.equal(resume.lastPage, 3);
  assert.equal(resume.positionSec, 872.4);
  assert.equal(resume.resumeIndex, 2, "续播应定位到第 3 个分 P");
  assert.equal(E.formatCollectionResumeLine(resume), "上次听到 P3 · 14:32");
});

test("断点续播：无进度时从 P1 开始", () => {
  const parts = multiPart({ bvid: "BV1prog002", count: 4 });
  const resume = E.getCollectionResumeState({}, "bvid:BV1prog002", parts);
  assert.equal(resume.hasProgress, false);
  assert.equal(resume.resumeIndex, 0);
  assert.equal(E.formatCollectionResumeLine(resume), "");
});

test("断点续播：损坏的 localStorage 内容被安全忽略", () => {
  assert.deepEqual(E.parseCollectionProgress("{not json"), {});
  assert.deepEqual(E.parseCollectionProgress("null"), {});
  assert.deepEqual(E.parseCollectionProgress("[]"), {});
  assert.deepEqual(E.parseCollectionProgress({ bad: { lastTrackId: "" } }), {});
});

test("断点续播：集尾自动推进到下一 P 的 0 秒", () => {
  const parts = multiPart({ bvid: "BV1prog003", count: 4, duration: 1800 });
  const entry = E.buildCollectionProgressEntry({
    track: parts[0],
    currentTime: 1800,
    duration: 1800,
    updatedAt: 1_700_000_500,
  });
  assert.equal(E.isCollectionTailReached(entry.lastPositionSec, entry.lastDurationSec), true);

  const advanced = E.advanceCollectionProgressAtEnd(entry, parts, 1_700_000_600);
  assert.equal(advanced.lastTrackId, parts[1].id, "应推进到 P2");
  assert.equal(advanced.lastPage, 2);
  assert.equal(advanced.lastPositionSec, 0);
  assert.equal(advanced.lastDurationSec, 1800);
  assert.equal(advanced.updatedAt, 1_700_000_600);

  const resume = E.getCollectionResumeState({ "bvid:BV1prog003": advanced }, "bvid:BV1prog003", parts);
  assert.equal(resume.resumeIndex, 1);
  assert.equal(resume.positionSec, 0);
});

test("断点续播：最后一 P 播完标记已播完，续播回到 P1", () => {
  const parts = multiPart({ bvid: "BV1prog004", count: 3, duration: 900 });
  const last = parts[2];
  const entry = E.buildCollectionProgressEntry({
    track: last,
    currentTime: 900,
    duration: 900,
    updatedAt: 1_700_000_700,
  });
  const finishedEntry = E.advanceCollectionProgressAtEnd(entry, parts, 1_700_000_800);
  assert.equal(finishedEntry.lastTrackId, last.id, "最后一 P 播完保持在最后一 P");
  assert.equal(finishedEntry.lastPositionSec, 900);

  const resume = E.getCollectionResumeState({ "bvid:BV1prog004": finishedEntry }, "bvid:BV1prog004", parts);
  assert.equal(resume.finished, true);
  assert.equal(resume.resumeIndex, 0, "已播完的合集再次续播应从 P1 重新开始");
  assert.equal(resume.positionSec, 0);
  assert.equal(E.formatCollectionResumeLine(resume), "已播完");
});

test("断点续播：5 秒节流判定", () => {
  const interval = E.COLLECTION_PROGRESS_INTERVAL_MS;
  assert.equal(interval, 5000);
  assert.equal(E.shouldSaveCollectionProgress(0, 1000), false);
  assert.equal(E.shouldSaveCollectionProgress(0, 5000), true);
  assert.equal(E.shouldSaveCollectionProgress(10_000, 14_999), false);
  assert.equal(E.shouldSaveCollectionProgress(10_000, 15_000), true);
});

test("断点续播：仅合集分 P 或 ≥600s 长音频参与记录", () => {
  assert.equal(E.LONG_AUDIO_RESUME_SEC, 600);
  assert.equal(E.shouldTrackCollectionProgress(track({ duration: 200 }), "bvid:BV1x"), true);
  assert.equal(E.shouldTrackCollectionProgress(track({ duration: 200 }), ""), false);
  assert.equal(E.shouldTrackCollectionProgress(track({ duration: 600 }), ""), true);
  assert.equal(E.shouldTrackCollectionProgress(track({ duration: 900 }), ""), true);
  assert.equal(E.shouldTrackCollectionProgress(track({ duration: 900, isPreview: true }), "bvid:BV1x"), false);
});

test("断点续播：距结尾 ≤5s 判定与时间格式化", () => {
  assert.equal(E.COLLECTION_PROGRESS_TAIL_SEC, 5);
  assert.equal(E.isCollectionTailReached(1795, 1800), true);
  assert.equal(E.isCollectionTailReached(1794, 1800), false);
  assert.equal(E.isCollectionTailReached(0, 0), false);
  assert.equal(E.formatClock(872), "14:32");
  assert.equal(E.formatClock(3725), "1:02:05");
  assert.equal(E.formatCollectionPartLabel(3), "P03");
  assert.equal(E.formatCollectionDuration(86 * 1800), "43 小时");
  assert.equal(E.formatCollectionDuration(600), "10 分钟");
});

// ===================== 9. 多选三态 =====================

test("多选三态：未选 / 半选 / 全选", () => {
  const ids = ["tr_a", "tr_b", "tr_c"];
  assert.equal(E.computeCollectionSelectionState(new Set(), ids), "none");
  assert.equal(E.computeCollectionSelectionState(new Set(["tr_a"]), ids), "partial");
  assert.equal(E.computeCollectionSelectionState(new Set(["tr_a", "tr_b"]), ids), "partial");
  assert.equal(E.computeCollectionSelectionState(new Set(["tr_a", "tr_b", "tr_c"]), ids), "all");
  assert.equal(E.computeCollectionSelectionState(new Set(["tr_a", "tr_b", "tr_c", "tr_x"]), ids), "all");
  assert.equal(E.computeCollectionSelectionState(new Set(), []), "none");
});

// ===================== 10. 视图与常量边界 =====================

test("仅曲库三视图启用合集折叠", () => {
  assert.equal(E.isCollectionLibraryView("all"), true);
  assert.equal(E.isCollectionLibraryView("favorites"), true);
  assert.equal(E.isCollectionLibraryView("cached"), true);
  assert.equal(E.isCollectionLibraryView("pl_abc"), false);
  assert.equal(E.isCollectionLibraryView("recommend"), false);
  assert.equal(E.isCollectionLibraryView("bili_search"), false);
  assert.equal(E.COLLECTION_PROGRESS_KEY, "biliwave_collection_progress_v1");
  assert.equal(E.COLLECTION_PART_SEARCH_MIN, 15);
});

test("合集删到仅剩 1 条时自然退化为单曲（无需索引表）", () => {
  const parts = multiPart({ bvid: "BV1shrink01", count: 3, album: "合集甲" });
  const remaining = [parts[1]];
  const units = E.groupTracksForLibrary(remaining, remaining, { view: "all" });

  assert.equal(units.length, 1);
  assert.equal(units[0].type, "track");
  assert.equal(units[0].track.id, parts[1].id);
});

test("跨 BV 合集曲目副标题不显示伪 P{n}，真同 BV 多 P 正常显示 P{n}", () => {
  const source = fs.readFileSync(APP_JS, "utf8");
  const extractFn = (name) => {
    const match = source.match(new RegExp(`^  function ${name}\\([^]*?^  }`, "m"));
    assert.ok(match, `缺少函数 ${name}`);
    return match[0];
  };
  const sandbox = { multiPartBvids: new Set() };
  vm.createContext(sandbox);
  vm.runInContext(
    ["isCrossBvCollectionTrack", "formatTrackLibrarySubtitle", "formatQueueTrackSubtitle", "playbackSubtitle"]
      .map(extractFn)
      .join("\n"),
    sandbox,
  );

  const crossBvTrack = track({
    bvid: "BV1cross005",
    page: 5,
    artist: "合集UP",
    collectionId: "bili_season_42",
    collectionTitle: "跨 BV 精选集",
  });
  assert.equal(sandbox.formatTrackLibrarySubtitle(crossBvTrack, ""), "合集UP · BV1cross005");
  assert.equal(sandbox.formatTrackLibrarySubtitle(crossBvTrack, "跨 BV 精选集"), "合集UP · BV1cross005 · 合集：跨 BV 精选集");
  assert.equal(sandbox.formatQueueTrackSubtitle(crossBvTrack), "合集UP");
  assert.equal(sandbox.playbackSubtitle({ ...crossBvTrack, isPreview: true }), "合集UP");

  const trueMultiPart = track({
    bvid: "BV1multi009",
    page: 5,
    artist: "多PUP",
  });
  assert.equal(sandbox.formatTrackLibrarySubtitle(trueMultiPart, ""), "多PUP · BV1multi009 P5");
  assert.equal(sandbox.formatQueueTrackSubtitle(trueMultiPart), "P5 · 多PUP");
  assert.equal(sandbox.playbackSubtitle({ ...trueMultiPart, isPreview: true }), "P5 · 多PUP");
});

// ===================== Runner =====================

let passed = 0;
const failures = [];

for (const { name, fn } of tests) {
  try {
    fn();
    passed += 1;
    console.log(`  PASS  ${name}`);
  } catch (err) {
    failures.push({ name, err });
    console.log(`  FAIL  ${name}`);
    console.log(`        ${err && err.message ? err.message : err}`);
  }
}

console.log("");
console.log(`合集引擎离线单测：${passed}/${tests.length} PASS`);
if (failures.length) {
  console.log(`${failures.length} 项失败：`);
  failures.forEach(({ name, err }) => {
    console.log(`- ${name}`);
    if (err && err.stack) console.log(err.stack.split("\n").slice(0, 4).join("\n"));
  });
  process.exitCode = 1;
} else {
  console.log("全部 PASS");
}
