/* Shared by the private phone view and the read-only, cookie-free guest view. */
window.VRView = (() => {
  const DAY = 86400000;
  const platforms = { pico: 'PICO', quest: 'Quest', pcvr: 'PCVR', android: 'Android' };
  const palette = ['#e9efed','#b3ead2','#69d5a9','#17ac7c','#007252'];
  const level = ms => !(ms > 0) ? 0 : ms < 1800000 ? 1 : ms < 3600000 ? 2 : ms < 7200000 ? 3 : 4;
  const pad = n => String(n).padStart(2, '0');
  const iso = ms => new Date(ms).toISOString().slice(0, 10);
  const dateLabel = date => Number(date.slice(5, 7)) + '月' + Number(date.slice(8)) + '日';
  function duration(ms) {
    if (ms > 0 && ms < 60000) return '< 1 分钟';
    const m = Math.round(ms / 60000);
    return (m >= 60 ? Math.floor(m / 60) + ' 小时' : '') +
      (m % 60 || !m ? (m >= 60 ? ' ' : '') + m % 60 + ' 分钟' : '');
  }
  function add(parent, tag, cls, text) {
    const el = document.createElement(tag);
    if (cls) el.className = cls;
    if (text != null) el.textContent = text;
    parent.append(el);
    return el;
  }

  // Draw the same small night landscape on the profile and the exported card.
  function landscape(ctx) {
    ctx.save();
    const glow = ctx.createRadialGradient(438, 119, 10, 438, 119, 360);
    glow.addColorStop(0, '#40b798'); glow.addColorStop(.48, '#1d6263'); glow.addColorStop(1, '#102d31');
    ctx.fillStyle = glow; ctx.fillRect(0, 0, 620, 300);
    for (let i = 1; i < 70; i++) {
      const x = (i * 241) % 616, y = (i * i * 47) % 138;
      ctx.fillStyle = i % 2 ? '#b6f8d4a8' : '#ffffff70';
      ctx.fillRect(x, y, 1.5, 1.5);
      if (i % 11 === 0) { ctx.fillRect(x-3,y,8,1.3); ctx.fillRect(x,y-3,1.3,8); }
    }
    ctx.fillStyle = '#c2fbd9';
    ctx.beginPath(); ctx.arc(444, 117, 62, 0, Math.PI*2); ctx.fill();
    for (const r of [78,104,137]) {
      ctx.strokeStyle = '#adffe033'; ctx.lineWidth = 1;
      ctx.beginPath(); ctx.arc(444,117,r,0,Math.PI*2); ctx.stroke();
    }
    function ridge(points, color) {
      ctx.beginPath();
      for (const [x,y] of points) ctx.lineTo(x,y);
      ctx.lineTo(620,300); ctx.lineTo(0,300); ctx.closePath();
      ctx.fillStyle = color; ctx.fill();
    }
    ridge([[0,170],[185,119],[230,141],[279,99],[298,119],[327,111],[351,138],[385,121],[413,141],[462,103],[506,137],[546,100],[620,162]], '#4aab94');
    ridge([[0,95],[132,120],[204,155],[262,131],[298,152],[346,158],[383,184],[403,178],[457,145],[476,151],[542,109],[554,118],[620,84]], '#226e66');
    ridge([[0,146],[132,98],[254,148],[287,178],[309,173],[360,197],[427,200],[481,178],[530,166],[575,134],[620,121]], '#17494b');
    ctx.fillStyle = '#388678'; ctx.fillRect(250,200,370,100);
    for (let i=0; i<46; i++) {
      ctx.fillStyle = i%3 ? '#a8efbb80' : '#15434780';
      ctx.fillRect(381+(i*47)%94,202+i*2,6+(i*13)%38,1.6);
    }
    ridge([[0,115],[189,136],[243,181],[297,202],[378,223],[287,232],[438,253],[538,300],[620,300]], '#102d31');
    ridge([[0,300],[326,300],[474,261],[415,242],[547,216],[501,206],[553,187],[620,168]], '#102d31');
    for (const [x,y,h] of [[259,198,69],[285,207,42],[314,216,31],[551,212,60],[571,201,91],[606,202,73],[530,209,32]]) {
      ctx.fillStyle = '#102d31';
      for (let i=0; i<4; i++) {
        ctx.beginPath(); ctx.moveTo(x,y-h+i*h*.19);
        ctx.lineTo(x-h*(.09+i*.031),y-h*.56+i*h*.19);
        ctx.lineTo(x+h*(.09+i*.031),y-h*.56+i*h*.19); ctx.fill();
      }
    }
    const fade = ctx.createLinearGradient(0,0,335,0);
    fade.addColorStop(0,'#102d31'); fade.addColorStop(1,'#102d3100');
    ctx.fillStyle = fade; ctx.fillRect(0,0,335,300);
    ctx.restore();
  }

  function ranking(parent, apps) {
    const head = add(parent, 'div', 'between');
    add(head, 'h2', '', '最常玩');
    add(head, 'span', 'muted', apps.length + ' 款应用');
    if (!apps.length) return add(parent, 'p', 'blank', '暂时没有游戏记录');
    const list = add(parent, 'ol', 'rank-list');
    const more = add(parent, 'button', 'more');
    let count = 0;
    function next() {
      for (const app of apps.slice(count, count + 6)) {
        const item = add(list, 'li', 'rank-item');
        add(item, 'span', '', pad(++count));
        const row = add(item, 'div', 'rank-game');
        const info = add(row, 'div', 'rank-info');
        add(info, 'strong', '', app.appName);
        add(info, 'b', '', duration(app.totalMs));
        add(add(row, 'div', 'track'), 'i').style.width = Math.max(1, app.totalMs / apps[0].totalMs * 100) + '%';
        const tags = Object.keys(platforms).filter(k => app[k+'Ms'] > 0).map(k => platforms[k]);
        tags.push(/^\d{4}-/.test(app.lastDate) ? '上次 ' + app.lastDate : '历史存量');
        add(row, 'div', 'muted', tags.join(' · '));
      }
      more.hidden = count === apps.length;
      more.textContent = '查看更多（剩余 ' + (apps.length-count) + ' 款）';
    }
    more.onclick = next;
    next();
  }

  function dayDetails(parent, day) {
    const clock = ms => new Date(ms + day.tzOffsetMinutes * 60000).toISOString().slice(11,16);
    const list = add(parent, 'ul');
    for (const app of day.apps) {
      const row = add(list, 'li');
      const info = add(row, 'div', 'rank-info');
      add(info, 'strong', '', app.appName);
      add(info, 'b', '', duration(app.totalMs));
      if (!day.showTimes) continue;
      let remainder = app.totalMs;
      for (const s of app.sessions) {
        const line = add(row, 'div', 'slot');
        const tomorrow = iso(s.endTimeMs + day.tzOffsetMinutes*60000) > day.date ? '次日 ' : '';
        add(line, 'time', '', clock(s.startTimeMs) + ' – ' + tomorrow + clock(s.endTimeMs));
        add(line, 'em', '', platforms[s.platform] || '其他');
        add(line, 'span', '', duration(s.durationMs));
        remainder -= s.durationMs;
      }
      if (remainder > 0) add(row, 'div', 'slot', '另有 ' + duration(remainder) + ' 仅记录了日期');
    }
    if (!day.showTimes && day.apps.length) add(parent, 'p', 'muted', '玩家仅公开了每天的合计时长。');
  }

  function activity(parent, data, getDay, onRevoked) {
    const head = add(parent, 'div', 'between');
    add(head, 'h2', '', '游玩日历');
    const legend = add(head, 'div', 'legend', '少');
    for (const color of palette) add(legend, 'i').style.backgroundColor = color;
    legend.append('多');
    const scroll = add(parent, 'div', 'scroll');
    const grid = add(scroll, 'div', 'calendar');
    const start = Date.parse(data.startDate), end = Date.parse(data.today);
    const first = start - ((new Date(start).getUTCDay() + 6) % 7) * DAY;
    const days = new Map(data.heatmap.map(b => [b.date, b.totalMs]));
    const active = [...days.keys()].sort();
    const cells = new Map();
    add(grid, 'span','weekday');
    for (const label of ['一','','三','','五','','日']) add(grid,'span','weekday',label);
    for (let week=first; week<=end; week+=7*DAY) {
      const month = new Date(week + 6*DAY);
      add(grid,'span','month', month.getUTCDate() <= 7 && end-week >= 2*DAY ? month.getUTCMonth()+1+'月' : '');
      for (let d=week; d<week+7*DAY; d+=DAY) {
        if (d<start || d>end) { add(grid,'span'); continue; }
        const date = iso(d), ms = days.get(date) || 0;
        const cell = add(grid,'button','cell');
        cell.style.backgroundColor = palette[level(ms)];
        cell.title = date + ' · ' + duration(ms);
        cell.setAttribute('aria-label',cell.title);
        cell.onclick = () => select(date);
        cells.set(date,cell);
      }
    }
    add(parent, 'p', 'muted activity-note', '近 26 周 · 点击日期查看当天玩了什么');
    const section = add(parent,'section','day');
    const title = add(section,'div','between day-head');
    const label = add(title,'h3');
    const controls = add(title,'div','actions');
    const prev = add(controls,'button','','‹'), next = add(controls,'button','','›');
    prev.setAttribute('aria-label','上一个游玩日'); next.setAttribute('aria-label','下一个游玩日');
    const body = add(section,'div');
    body.setAttribute('aria-live','polite');
    let request = 0;
    async function select(date) {
      const seq = ++request;
      for (const [key,cell] of cells) cell.setAttribute('aria-pressed', String(date===key));
      const selected = cells.get(date);
      const rect = selected.getBoundingClientRect(), box = scroll.getBoundingClientRect();
      if (rect.left < box.left + rect.width || rect.right > box.right) scroll.scrollLeft += rect.left - box.left - box.width*.65;
      const before = active.filter(d=>d<date).pop(), after = active.find(d=>d>date);
      prev.disabled = !before; next.disabled = !after;
      prev.onclick = () => select(before); next.onclick = () => select(after);
      label.textContent = (date===data.today ? '今天' : dateLabel(date)) + ' · ' + duration(days.get(date) || 0);
      body.replaceChildren();
      if (!days.get(date)) return add(body,'p','blank','这天没有游玩记录');
      body.textContent = '正在读取记录…';
      try {
        const day = await getDay(date);
        if (request !== seq || !parent.isConnected) return;
        body.replaceChildren();
        dayDetails(body, day);
      } catch(e) {
        if (request !== seq || !parent.isConnected) return;
        if (e.status===404 && onRevoked) return onRevoked();
        body.textContent = '无法加载当天记录。';
        add(body,'button','','重试').onclick = () => select(date);
      }
    }
    scroll.scrollLeft = scroll.scrollWidth;
    select(active.at(-1) || data.today);
  }

  function render(root, data, getDay, onRevoked) {
    root.replaceChildren();
    root.setAttribute('aria-busy','false');
    const hero = add(root,'section','hero');
    const canvas = add(hero,'canvas');
    canvas.width = 1240; canvas.height = 600; canvas.setAttribute('aria-hidden','true');
    const ctx = canvas.getContext('2d');
    ctx.scale(2,2); landscape(ctx);
    add(hero,'h1','',data.displayName);
    add(hero,'div','hero-label','累计 VR 时长');
    const total = add(hero,'div','total');
    for (const part of duration(data.summary.totalMs).split(' ')) {
      if (part === '<' || /^\d+$/.test(part)) total.append(part);
      else add(total,'small','',part);
    }
    const row = add(hero,'div','metric-row');
    for (const [key,value] of [['近 7 天',duration(data.summary.last7DaysMs)],['近 26 周活跃',data.summary.activeDays+' 天'],['最长连续',data.summary.longestStreak+' 天']])
      add(add(row,'div','metric',key),'strong','',value);
    const columns = add(root,'div','columns');
    activity(add(columns,'div','panel'),data,getDay,onRevoked);
    ranking(add(columns,'section','panel'),data.apps);
    const tz = Math.abs(data.tzOffsetMinutes);
    const zone = 'UTC' + (data.tzOffsetMinutes >= 0 ? '+' : '−') + pad(Math.floor(tz/60)) + ':' + pad(tz%60);
    const footer = add(root,'footer','','统计日期 ' + data.today + ' · ' + zone);
    if (data.summary.legacyMs) add(footer,'div','','累计含 ' + duration(data.summary.legacyMs) + ' 历史存量，日历只显示有日期的记录。');
  }
  function message(root, title, text, retry) {
    root.replaceChildren();
    root.setAttribute('aria-busy','false');
    const panel = add(root,'div','panel blank');
    add(panel,'h2','',title); add(panel,'p','',text);
    if (retry) add(panel,'button','','重新加载').onclick = retry;
  }
  async function guest(root) {
    const id = location.pathname.slice(3);
    const expired = () => {
      document.title = '链接已失效 · VRTime';
      message(root,'访客主页链接已失效','请向玩家索取新的链接或分享海报。');
    };
    if (!/^[A-Za-z0-9_-]{32}$/.test(id)) return expired();
    async function get(path) {
      const r = await fetch('/api/v1/public/' + id + path, { credentials:'omit', cache:'no-store', redirect:'error' });
      if (!r.ok) throw Object.assign(new Error(), {status:r.status});
      return r.json();
    }
    try {
      const data = await get('');
      document.title = data.displayName + ' 的 VR 时光 · VRTime';
      render(root, data, date => get('/day?date=' + date), expired);
    } catch(e) {
      if (e.status === 404) expired();
      else message(root, '暂时无法打开主页', '请检查网络后重试。', () => guest(root));
    }
  }
  if (location.pathname.startsWith('/p/')) {
    const root = document.getElementById('profile');
    guest(root);
    window.addEventListener('pageshow', e => { if (e.persisted) guest(root); });
  }
  return {render, message, duration, landscape, level};
})();
