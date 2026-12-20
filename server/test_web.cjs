// From the repository root: node --test server/test_web.cjs
const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const html = fs.readFileSync(path.join(__dirname, "web", "index.html"), "utf8");
const script = html.match(/<script>([\s\S]+?)<\/script>/)[1];

// Run the real inline dashboard script with one controllable, offline HTTP response.
function dashboard() {
  const elements = new Map();
  function element(id) {
    if (!elements.has(id)) elements.set(id, { style: {}, classList: { add() {}, remove() {} } });
    return elements.get(id);
  }
  let resolve, reject;
  const pending = new Promise((ok, fail) => { resolve = ok; reject = fail; });
  const storage = new Map([["vrtime_token", "old"]]);
  const context = vm.createContext({
    document: { getElementById: element, querySelectorAll: () => [] },
    window: { location: { hostname: "example.invalid" } },
    localStorage: {
      getItem: key => storage.get(key),
      setItem: (key, value) => storage.set(key, value),
      removeItem: key => storage.delete(key),
    },
    fetch: async url => url === "/api/v1/emulator/status" ? { json: async () => ({}) } : pending,
  });
  const run = code => vm.runInContext(code, context);
  const ready = run(script);
  const switchUser = () => run('token = "new"; currentUser = {username: "Bob"}; localStorage.setItem("vrtime_token", token)');
  return { run, ready, element, switchUser, resolve, reject, stored: () => storage.get("vrtime_token") };
}

const unauthorized = { ok: false, status: 401, json: async () => ({ error: "expired" }) };

test("a delayed session check cannot clear a new login", async () => {
  const app = dashboard();
  app.switchUser();
  app.resolve(unauthorized);
  await app.ready;
  assert.equal(app.stored(), "new");
  assert.equal(app.run("currentUser.username"), "Bob");
});

test("logout clears the UI immediately and its late response cannot log out the next account", async () => {
  const app = dashboard();
  const logout = app.element("btn-logout").onclick();
  assert.equal(app.stored(), undefined);
  app.switchUser();
  app.resolve({ ok: true, status: 200, json: async () => ({ user: { username: "Alice" } }) });
  await Promise.all([app.ready, logout]);
  assert.equal(app.stored(), "new");
  assert.equal(app.run("currentUser.username"), "Bob");
});

test("an offline dashboard keeps credentials for retry", async () => {
  const app = dashboard();
  app.reject(new Error("offline"));
  await app.ready;
  assert.equal(app.stored(), "old");
});

test("switching accounts cancels an export waiting on the previous account", async () => {
  const app = dashboard();
  const download = app.run('downloadExport("json")');
  app.switchUser();
  let blobRead = false;
  app.resolve({ ok: true, json: async () => ({}), blob: async () => { blobRead = true; } });
  await Promise.all([app.ready, download]);
  assert.equal(blobRead, false);
});

test("an expired session clears previously loaded games", async () => {
  const app = dashboard();
  app.run('allAppsCache = [{appName: "Previous"}]');
  app.run('selectedYear = 2024; selectedGame = "previous"; yearSlot.textContent = "2024 年"');
  Object.assign(app.element("hm-game"), { hidden: false, title: "Previous", onchange() {} });
  app.element("hm-summary").textContent = "活跃 1 天 · 1h";
  app.resolve(unauthorized);
  await app.ready;
  assert.equal(app.stored(), undefined);
  assert.equal(app.run("allAppsCache.length"), 0);
  assert.equal(app.element("hm-game").hidden, true);
  assert.equal(app.element("hm-game").title, "");
  assert.equal(app.element("hm-game").onchange, null);
  assert.equal(app.element("hm-summary").textContent, "");
  assert.equal(app.element("hm-year").textContent, "");
  assert.equal(app.run("selectedYear"), undefined);
  assert.equal(app.run("selectedGame"), "");
});

test("a slow day response cannot replace the selected game's totals or sessions", async () => {
  const app = dashboard();
  app.switchUser();
  const stale = app.run('loadDay("2026-12-19")');
  await app.run(`
    selectedGame = "b";
    api = async () => ({ apps: [
      { canonicalId: "a", appName: "Twin", totalMs: 3600000, streamingMs: 3600000 },
      { canonicalId: "b", appName: "Twin", totalMs: 1200000, streamingMs: 600000 },
    ] });
    loadDay("2026-12-18");
  `);
  app.resolve({ ok: true, json: async () => ({ apps: [] }) });
  await Promise.all([app.ready, stale]);
  assert.equal(app.run("dayGroupsCache.length"), 1);
  assert.equal(app.run("dayGroupsCache[0].canonicalId"), "b");
  assert.equal(app.element("day-heading").textContent, "2026-12-18 游玩记录");
  assert.match(app.element("day-meta").textContent, /共 20m · 1 款应用 · 串流 10m/);
});

test("a failed device switch keeps day requests on the displayed platform", async () => {
  const app = dashboard();
  app.switchUser();
  app.resolve(unauthorized);
  await app.ready;
  await app.run(`
    mode = "pico";
    const paths = [];
    api = async path => { paths.push(path); throw new Error("offline"); };
    loadOverview("quest");
  `);
  await app.run('loadDay("2026-12-19")');
  assert.match(app.run("paths[0]"), /overview.*calendar=annual.*platform=quest/);
  assert.match(app.run("paths.at(-1)"), /day.*calendar=annual.*platform=pico/);
});

test("the calendar keeps a valid year, skips gaps and falls back to the latest game year", async () => {
  const app = dashboard();
  app.resolve(unauthorized);
  await app.ready;
  app.run(`
    const history = { today: "2026-03-01", years: [2025, 2023, 2020],
      calendarGames: [{ id: "one", years: [2023, 2020] }] };
  `);
  assert.equal(app.run('yearFor(history, "one", 2020)'), 2020);
  assert.equal(app.run('yearFor(history, "one", 2025)'), 2023);
  assert.equal(app.run('yearFor(history, "", 2024)'), 2025);
  assert.equal(app.run('yearFor(history, "missing", 2023)'), 2023);
  assert.equal(app.run('yearFor({...history, years: []}, "", 2019)'), 2026);
});

test("a late year cannot replace a newer selection, and changing years does not reload the app ranking", async () => {
  const app = dashboard();
  app.switchUser();
  app.resolve(unauthorized);
  await app.ready;
  const pending = app.run(`
    const draws = [], paths = [];
    const history = { today: "2026-03-01", years: [2026, 2024], calendarGames: [] };
    setupHeatmap = data => draws.push(data.year);
    let finish;
    api = path => {
      paths.push(path);
      if (path.endsWith("year=2024")) return new Promise(resolve => { finish = resolve; });
      return Promise.resolve({...history, year: 2026});
    };
    loadOverview("all", { year: 2024, gameId: "" });
  `);
  await app.run('loadOverview("all", { year: 2026, gameId: "" })');
  app.run("finish({...history, year: 2024})");
  await pending;
  assert.equal(app.run("draws.join()"), "2026");
  assert.equal(app.run("paths.length"), 2);
});

test("a failed calendar request keeps the displayed year and restores the game", async () => {
  const app = dashboard();
  app.switchUser();
  app.resolve(unauthorized);
  await app.ready;
  app.element("hm-year").textContent = "2026 年";
  app.element("hm-game").value = "other";
  await app.run(`
    selectedYear = 2026;
    selectedGame = "current";
    api = async () => { throw new Error("offline"); };
    loadOverview("all", { year: 2024, gameId: "other" });
  `);
  assert.equal(app.run("selectedYear"), 2026);
  assert.equal(app.element("hm-year").textContent, "2026 年");
  assert.equal(app.element("hm-game").value, "current");
  assert.match(app.element("hm-status").textContent, /无法读取 2024/);
});
