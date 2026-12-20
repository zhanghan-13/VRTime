// The dashboard owns authentication, filters, day groups, sharing and merge actions.
// Use the same controls and data in the headset layout, without a connection to ADB.
export function mountHeadset() {
  const $ = id => document.getElementById(id);
  const layout = document.querySelector(".layout");
  const tabs = {
    overview: ["总览热力图", "游玩总览", '<rect x="3" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="3" width="7" height="7" rx="1.5"/><rect x="3" y="14" width="7" height="7" rx="1.5"/><rect x="14" y="14" width="7" height="7" rx="1.5"/>'],
    apps: ["应用时长", "应用时长排行", '<path d="M4 5h16M4 12h16M4 19h10"/>'],
    sync: ["账号与同步", "账号与同步", '<path d="M3 11a9 9 0 0 1 16-5l2 2m0-5v5h-5M21 13a9 9 0 0 1-16 5l-2-2m0 5v-5h5"/>'],
    about: ["关于", "关于 VRTime", '<circle cx="12" cy="12" r="9"/><path d="M12 11v5m0-9v.5"/>']
  };
  layout.insertAdjacentHTML("beforeend", `
    <aside id="hs-rail">
      <nav aria-label="头显版导航">${Object.entries(tabs).map(([id,[name,,icon]]) => `
        <button data-tab="${id}"><svg viewBox="0 0 24 24" aria-hidden="true">${icon}</svg>${name}</button>`).join("")}
      </nav>
      <div id="hs-foot">
        <div class="box" id="hs-device"></div>
        <a class="btn" href="/">返回网页版</a>
      </div>
    </aside>
    <main id="hs-main">
      <header><h1 id="hs-heading"></h1><div id="hs-controls"></div></header>
      <div id="hs-notice" role="status" hidden><button>关闭</button></div>
      <section id="hs-overview"></section>
      <section id="hs-apps" hidden>
        <div class="box hs-tools">
          <input type="search" id="hs-search" aria-label="搜索 VR 游戏名称或包名" placeholder="搜索 VR 游戏名称或包名…">
          <div id="hs-sort" role="group" aria-label="应用排序">
            <button class="btn" data-key="totalMs" aria-pressed="true">按总时长</button>
            <button class="btn" data-key="sessionCount" aria-pressed="false">按游玩次数</button>
            <button class="btn" data-key="recent" aria-pressed="false">按最近游玩</button>
          </div>
        </div>
        <div class="hs-columns">
          <div id="hs-list" class="box" aria-label="应用列表"></div>
          <div id="hs-detail" class="box" aria-live="polite"></div>
        </div>
      </section>
      <section id="hs-sync" hidden>
        <div class="box"><div class="section-head"><h2>已同步设备</h2><button class="btn" id="hs-refresh">刷新云端记录</button></div>
          <div id="hs-devices"></div>
          <p class="muted">这里显示已上传到云端的记录。开启使用情况权限、扫描本机历史或上传未同步的记录，请在头显上打开 VRTime。</p>
        </div>
        <div id="hs-backup" class="box"><h2>导出游玩记录</h2></div>
      </section>
      <section id="hs-about" hidden>
        <div class="box"><h2>VRTime · 头显版</h2>
          <p>在浏览器中使用头显布局，查看 PICO、Meta Quest 和 SteamVR 的云端记录。用鼠标点选日期、展开时段，或在「应用时长」中查看跨平台统计。</p>
          <p>此页面不会远程控制头显。合并游戏、修改分享设置会更新当前账号。</p>
          <div class="controls"><a class="btn" href="/">返回网页版</a><a class="btn" href="/mobile/">手机版</a>
            <a class="btn" href="https://github.com/zhanghan-13/VRTime" target="_blank" rel="noopener">GitHub ↗</a></div>
        </div>
      </section>
    </main>`);

  const brand = layout.querySelector(".brand");
  $("devices-line").hidden = true;
  brand.querySelector("h1").insertAdjacentHTML("afterend", "<small>VR 游玩时长记录</small>");
  $("hs-rail").prepend(brand);
  $("hs-overview").append(...layout.querySelectorAll(".stats-grid, .heatmap-box, .split"));
  $("hs-sync").prepend(layout.querySelector(".account-bar"));
  $("hs-backup").append($("btn-export-json"), $("btn-export-csv"));
  $("hs-notice").prepend($("status-msg"));
  $("hs-notice").querySelector("button").onclick = () => $("hs-notice").hidden = true;
  $("hs-controls").append($("btn-refresh"), $("filter-seg"));
  $("btn-refresh").textContent = "刷新数据";
  $("hs-refresh").onclick = () => $("btn-refresh").click();
  $("s-streak").previousElementSibling.textContent = "当前连续打卡";
  $("s-stream").previousElementSibling.textContent = "PCVR 串流占比";
  const topHeader = $("apps-list").previousElementSibling;
  topHeader.innerHTML = '<h2>最常游玩应用</h2><button class="day-detail-link">查看全部 →</button>';
  topHeader.querySelector("button").onclick = () => navigate("apps");

  const search = $("hs-search"), list = $("hs-list"), detail = $("hs-detail");
  const sorts = [...$("hs-sort").children];
  let selected = "", sort = "totalMs", offset = 0;
  function navigate(tab) {
    if (!Object.hasOwn(tabs, tab)) tab = "overview";
    $("hs-heading").textContent = tabs[tab][1];
    $("hs-controls").hidden = tab !== "overview" && tab !== "apps";
    for (const button of $("hs-rail").querySelectorAll("nav button")) {
      const active = button.dataset.tab === tab;
      button.setAttribute("aria-pressed", active);
      $("hs-" + button.dataset.tab).hidden = !active;
    }
    if (tab === "apps") revealSelection();
    if (tab === "overview") {
      const cell = $("hm-grid").querySelector(".selected");
      const scroll = layout.querySelector(".heatmap-scroll");
      if (cell) scroll.scrollLeft = cell.offsetLeft - scroll.clientWidth * .75;
    }
  }
  $("hs-rail").querySelectorAll("nav button").forEach(button => {
    button.onclick = () => navigate(button.dataset.tab);
  });
  function revealSelection() {
    list.querySelector('[aria-pressed="true"]')?.scrollIntoView({ block: "nearest" });
  }
  const dateTime = ms => new Date(ms + offset * 60000).toISOString().slice(0,16).replace("T", " ");
  function syncInfo(dev) {
    return dev.lastSyncAtMs ? "上次同步 " + dateTime(dev.lastSyncAtMs).slice(5) : "尚未同步";
  }
  function update({ devices }, zone) {
    offset = zone ?? -new Date().getTimezoneOffset();
    const device = devices.find(d => d.platform === "pico" || d.platform === "quest");
    $("hs-device").innerHTML = `<div class="muted">最近同步的头显</div>
      <strong>${esc(device?.deviceName || "暂无头显")}</strong>
      <span>@${esc(currentUser.username)} · 云端记录</span>
      <small>${device ? syncInfo(device) : "在头显上登录同一账号即可同步"}</small>`;
    $("hs-devices").innerHTML = devices.map(d => `
      <div class="hs-row"><strong>${esc(d.deviceName)}</strong><span class="muted">${syncInfo(d)}</span></div>`
    ).join("") || '<p class="muted">暂无已同步设备</p>';
    renderList();
  }
  function reset() {
    selected = search.value = "";
    sort = "totalMs";
    sorts.forEach(b => b.setAttribute("aria-pressed", b.dataset.key === sort));
    list.replaceChildren();
    detail.replaceChildren();
    $("hs-devices").replaceChildren();
    $("hs-device").textContent = token ? "正在读取云端记录…" : "尚未登录";
    navigate("overview");
  }

  function tags(a) {
    return (a.category === "streaming" ? '<span class="tag tag-stream">串流</span>' : "")
      + (a.platformCount > 1 ? `<span class="tag tag-multi">跨${a.platformCount}端</span>` : "");
  }
  function platforms(a) {
    return [
      ["Meta Quest", a.questMs, "var(--quest)"], ["PICO", a.picoMs, "var(--pico)"],
      ["PCVR / Steam 串流", a.pcvrMs, "var(--stream)"], ["其他 VR", a.androidMs, "var(--accent)"]
    ].filter(([,ms]) => ms > 0);
  }
  function renderTop(apps) {
    const top = $("apps-list");
    top.innerHTML = apps.slice(0, 5).map((a,i) => `
      <button data-index="${i}">
        <span class="hs-row"><strong>${esc(a.appName)}${tags(a)}</strong><span class="muted">${fmtMs(a.totalMs)}</span></span>
        <span class="bar-track">${platforms(a).map(([,ms,color]) =>
          `<span style="background:${color};width:${100 * ms / apps[0].totalMs}%"></span>`).join("")}</span>
      </button>`).join("") || '<div class="empty">当前筛选下暂无记录</div>';
    top.querySelectorAll("button").forEach(b => b.onclick = () => openApp(+b.dataset.index));
  }
  function openApp(index) {
    selected = allAppsCache[index].canonicalId;
    search.value = "";
    renderList();
    navigate("apps");
  }
  function renderList() {
    const q = search.value.trim().toLowerCase();
    const rows = allAppsCache.map((a,i) => ({ a, i })).filter(({a}) =>
      [a.appName, ...a.packages].some(text => text.toLowerCase().includes(q)));
    const metric = a => sort === "recent" ? a.recentSessions?.[0]?.startTimeMs || 0 : a[sort];
    rows.sort((x,y) => metric(y.a) - metric(x.a));
    list.innerHTML = rows.map(({a,i}) => `
      <button data-index="${i}">
        <span class="hs-row"><strong>${esc(a.appName)}${tags(a)}${a.legacyMs ? '<span class="tag">含存量</span>' : ""}</strong><b>${fmtMs(a.totalMs)}</b></span>
        <span class="hs-row muted"><span>${platforms(a).map(([p,ms]) => p.split(" /")[0]+" "+fmtMs(ms)).join(" · ")}</span>
          <span>${a.sessionCount ? a.sessionCount + " 次 · " + esc(a.lastDate) : "历史存量"}</span></span>
      </button>`).join("");
    if (!rows.length) {
      list.innerHTML = `<div class="empty">${q ? "未找到匹配的应用" : "当前筛选下暂无记录"}</div>`;
      detail.replaceChildren();
      return;
    }
    const item = rows.find(({a}) => a.canonicalId === selected) || rows[0];
    select(item.i);
    revealSelection();
  }
  function select(index) {
    const a = allAppsCache[index];
    selected = a.canonicalId;
    for (const button of list.children) button.setAttribute("aria-pressed", +button.dataset.index === index);
    const recent = a.recentSessions || [];
    detail.innerHTML = `
      <div class="hs-row"><div><h2>${esc(a.appName)}${tags(a)}</h2><span class="muted">${esc(a.packageName)}</span></div>
        <button class="btn" id="hs-merge">管理合并</button></div>
      <div class="hs-metrics">
        <div><span class="muted">跨平台总时长</span><strong>${fmtMs(a.totalMs)}</strong></div>
        <div>${a.legacyMs ? `<span class="muted">精确 / 历史存量</span><strong>${fmtMs(a.exactMs)} / ${fmtMs(a.legacyMs)}</strong>`
          : `<span class="muted">平均单次</span><strong>${fmtMs(a.exactMs / (a.sessionCount || 1))}</strong>`}</div>
      </div>
      <h3>各平台游玩时长分布</h3>
      ${platforms(a).map(([title,ms,color]) => {
        const pct = Math.round(100 * ms / a.totalMs);
        return `<div class="hs-row"><span><i class="plat-dot" style="background:${color}"></i>${title}</span><span>${fmtMs(ms)} (${pct}%)</span></div>
          <div class="bar-track"><span style="width:${pct}%;background:${color}"></span></div>`;
      }).join("")}
      <h3>最近游玩会话</h3>
      ${recent.map(s => {
        const from = dateTime(s.startTimeMs), to = dateTime(s.endTimeMs);
        return `<div class="hs-row hs-session"><span>${from} – ${to.startsWith(from.slice(0,10)) ? to.slice(11) : to}
          <span class="tag tag-${["quest","pico","pcvr"].includes(s.platform) ? s.platform : "multi"}">${esc(s.deviceName || s.platform)}</span></span>
          <b>${fmtMs(s.durationMs)}</b></div>`;
      }).join("") || '<p class="muted">暂无逐次游玩记录</p>'}`;
    $("hs-merge").onclick = () => openGameModal(index);
    detail.scrollTop = 0;
  }
  list.onclick = e => {
    const button = e.target.closest("button");
    if (!button) return;
    select(+button.dataset.index);
    if (matchMedia("(max-width: 759px)").matches) detail.scrollIntoView({block:"start"});
  };
  search.oninput = renderList;
  for (const button of sorts) button.onclick = () => {
    sort = button.dataset.key;
    sorts.forEach(b => b.setAttribute("aria-pressed", b === button));
    renderList();
  };
  function status(error) {
    $("hs-notice").hidden = false;
    $("hs-notice").classList.toggle("error", error);
  }
  // A browser may restore this page from its back/forward cache after logout.
  function checkOwner() {
    if ((localStorage.getItem("vrtime_token") || "") !== token) {
      resetDashboard();
      location.reload();
    }
  }
  window.addEventListener("storage", checkOwner);
  window.addEventListener("pageshow", checkOwner);
  checkOwner();
  reset();
  return { openApp, renderTop, update, reset, status };
}
