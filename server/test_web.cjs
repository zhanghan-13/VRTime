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
});

test("a slow day response cannot replace the selected game's totals or sessions", async () => {
  const app = dashboard();
  app.switchUser();
  const stale = app.run('loadDay("2026-12-19")');
  app.element("hm-game").value = "b";
  await app.run(`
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
  assert.match(app.run("paths[0]"), /overview.*platform=quest/);
  assert.match(app.run("paths.at(-1)"), /day.*platform=pico/);
});
