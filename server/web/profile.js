/* Shared by the private phone view and the read-only, cookie-free guest view. */
window.VRView = (() => {
  const DAY = 86400000;
  const PAGE_SIZE = 6;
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

  function avatar(node, name, profileId, preview) {
    const initial = Array.from(name.trim() || 'V')[0].toUpperCase();
    node.setAttribute('aria-hidden','true');
    node.textContent = initial;
    if (!profileId && !preview) return;
    const img = new Image();
    img.alt = '';
    img.loading = 'lazy';
    img.onerror = () => img.replaceWith(initial);
    // Browsers can reuse an earlier image within this document even with no-store.
    img.src = preview || '/api/v1/public/' + encodeURIComponent(profileId) + '/avatar?v=' + Date.now();
    node.replaceChildren(img);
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

  function pageControls(header, kind, title, count, go) {
    const pages = Math.ceil(count / PAGE_SIZE);
    if (pages < 2) return () => {};
    const controls = add(header, 'div', 'actions ' + kind + '-nav');
    const label = add(controls, 'span', 'muted ' + kind + '-page');
    label.setAttribute('aria-live', 'polite');
    const prev = add(controls, 'button', kind + '-prev', '‹');
    const next = add(controls, 'button', kind + '-next', '›');
    prev.setAttribute('aria-label', title + '上一页');
    next.setAttribute('aria-label', title + '下一页');
    return index => {
      label.textContent = (index + 1) + ' / ' + pages;
      prev.disabled = index === 0;
      next.disabled = index === pages - 1;
      prev.onclick = () => go(index - 1);
      next.onclick = () => go(index + 1);
    };
  }

  function ranking(parent, apps, isGuest) {
    const header = add(parent, 'div', 'between rank-head');
    const head = isGuest ? add(header, 'div', 'rank-title') : header;
    add(head, 'h2', '', '最常玩');
    add(head, 'span', 'muted', apps.length + ' 款应用');
    if (!apps.length) return add(parent, 'p', 'blank', '暂时没有游戏记录');
    const list = add(parent, 'ol', 'rank-list');
    function append(start) {
      for (let i = start; i < Math.min(start + PAGE_SIZE, apps.length); i++) {
        const app = apps[i];
        const item = add(list, 'li', 'rank-item');
        add(item, 'span', '', pad(i + 1));
        const row = add(item, 'div', 'rank-game');
        const info = add(row, 'div', 'rank-info');
        add(info, 'strong', '', app.appName);
        add(info, 'b', '', duration(app.totalMs));
        add(add(row, 'div', 'track'), 'i').style.width = Math.max(1, app.totalMs / apps[0].totalMs * 100) + '%';
        const tags = Object.keys(platforms).filter(k => app[k+'Ms'] > 0).map(k => platforms[k]);
        if (/^\d{4}-/.test(app.lastDate)) tags.push('上次 ' + app.lastDate);
        else if (!isGuest) tags.push('存量');
        if (tags.length) add(row, 'div', 'muted', tags.join(' · '));
      }
    }
    if (apps.length <= PAGE_SIZE) return append(0);
    if (!isGuest) {
      const more = add(parent, 'button', 'more');
      const next = () => {
        append(list.childElementCount);
        more.hidden = list.childElementCount === apps.length;
        more.textContent = '查看更多（剩余 ' + (apps.length - list.childElementCount) + ' 款）';
      };
      more.onclick = next;
      return next();
    }
    const updatePage = pageControls(header, 'rank', '最常玩', apps.length, page);
    function page(index) {
      updatePage(index);
      list.replaceChildren();
      list.start = 1 + index * PAGE_SIZE;
      append(index * PAGE_SIZE);
    }
    page(0);
  }

  function dayDetails(parent, day, compact) {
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
        if (!compact || s.durationMs !== app.totalMs) add(line, 'span', '', duration(s.durationMs));
        remainder -= s.durationMs;
      }
      if (remainder > 0) add(row, 'div', 'slot', '另有 ' + duration(remainder) + ' 仅记录了日期');
    }
    if (compact && day.apps.length > 2) {
      const more = add(parent, 'button', 'day-more');
      const toggle = expanded => {
        for (const row of [...list.children].slice(2)) row.hidden = !expanded;
        more.setAttribute('aria-expanded', String(expanded));
        more.textContent = expanded ? '收起' : '展开其余 ' + (day.apps.length - 2) + ' 款';
        more.onclick = () => toggle(!expanded);
      };
      toggle(false);
    }
    if (!day.showTimes && day.apps.length) add(parent, 'p', 'muted', '玩家仅公开了每天的合计时长。');
  }

  // Use the calendar totals for collapsed rows. Only the selected date needs a day request.
  function playDays(header, parent, active, days, games, select) {
    const recent = active.slice().reverse();
    const updatePage = pageControls(header, 'day', '游玩记录', recent.length,
      page => select(recent[page * PAGE_SIZE]));
    let page = 0;
    return date => {
      // Empty calendar dates leave the current page and its boundaries intact.
      const index = recent.indexOf(date);
      if (index >= 0) page = Math.floor(index / PAGE_SIZE);
      updatePage(page);
      const start = page * PAGE_SIZE;
      const restoreFocus = parent.contains(document.activeElement);
      parent.replaceChildren();
      let body = index < 0 ? add(parent, 'div', 'day-body') : null;
      for (const key of recent.slice(start, start + PAGE_SIZE)) {
        const row = add(parent, 'div', 'play-day');
        row.dataset.date = key;
        const button = add(row, 'button', 'play-summary');
        const stamp = add(button, 'time', '', dateLabel(key));
        stamp.dateTime = key;
        const selected = key === date;
        const matches = games.filter(g => g.dailyMs[key] > 0);
        button.setAttribute('aria-pressed', String(selected));
        if (selected) {
          row.setAttribute('aria-current', 'date');
          button.setAttribute('aria-disabled', 'true');
          add(button, 'span', 'muted', '周' + '日一二三四五六'[new Date(key).getUTCDay()]);
          body = add(row, 'div', 'day-body');
          if (restoreFocus) button.focus({preventScroll:true});
        } else {
          const main = matches.reduce((a, b) => !a || b.dailyMs[key] > a.dailyMs[key] ? b : a, null);
          const note = add(button, 'span', 'play-note muted', main?.appName || '');
          if (matches.length > 1) add(note, 'span', '', ' 等 ' + matches.length + ' 款');
          button.onclick = () => select(key);
        }
        if (!selected || matches.length > 1) add(button, 'b', '', duration(days.get(key)));
      }
      body.setAttribute('aria-live', 'polite');
      return body;
    };
  }

  function legendFor(parent) {
    const legend = add(parent, 'div', 'legend', '少');
    const labels = ['未游玩', '不足 30 分钟', '30 分钟至 1 小时', '1 至 2 小时', '2 小时以上'];
    palette.forEach((color, i) => {
      const mark = add(legend, 'i');
      mark.style.backgroundColor = color;
      mark.title = labels[i];
    });
    legend.append('多');
  }

  function activity(parent, data, days, getDay, onRevoked, section, gameId) {
    const annual = !!data.year;
    const isGuest = !!onRevoked;
    const scroll = add(parent, 'div', 'scroll');
    const grid = add(scroll, 'div', 'calendar');
    const start = Date.parse(data.startDate), today = Date.parse(data.today);
    const end = annual ? Date.UTC(data.year, 11, 31) : today;
    const first = start - ((new Date(start).getUTCDay() + 6) % 7) * DAY;
    const weeks = Math.floor((end - first) / (7 * DAY)) + 1;
    grid.style.setProperty('--weeks', weeks);
    const active = [...days.keys()].sort();
    const cells = new Map();
    const hint = annual ? add(parent, 'div', 'date-hint') : null;
    if (hint) hint.hidden = true;
    function showHint(cell) {
      if (!hint) return;
      hint.textContent = cell.getAttribute('aria-label');
      hint.hidden = false;
      const box = parent.getBoundingClientRect(), rect = cell.getBoundingClientRect();
      const center = rect.left - box.left + rect.width / 2;
      hint.style.left = Math.max(0, Math.min(box.width - hint.offsetWidth, center - hint.offsetWidth/2)) + 'px';
      hint.style.top = (rect.top - box.top - hint.offsetHeight - 5) + 'px';
    }
    if (hint) scroll.onscroll = () => { hint.hidden = true; };
    add(grid, 'span','weekday');
    for (const label of ['一','','三','','五','','日']) add(grid,'span','weekday',label);
    for (let week=first; week<=end; week+=7*DAY) {
      const month = new Date(Math.min(week + 6*DAY, end));
      add(grid,'span','month', month.getUTCDate() <= 7 && (annual || end-week >= 2*DAY) ? month.getUTCMonth()+1+'月' : '');
      for (let d=week; d<week+7*DAY; d+=DAY) {
        if (d<start || d>end) { add(grid,'span'); continue; }
        const date = iso(d), ms = days.get(date) || 0;
        const cell = add(grid,'button','cell');
        cell.style.backgroundColor = palette[level(ms)];
        cell.setAttribute('aria-label', date + ' · ' + (d > today ? '尚未到来' : duration(ms)));
        if (d > today) { cell.disabled = true; continue; }
        if (annual) {
          cell.tabIndex = -1;
          cell.onmouseenter = cell.onfocus = () => showHint(cell);
          cell.onmouseleave = cell.onblur = () => { hint.hidden = true; };
          cell.onkeydown = event => {
            const delta = {ArrowLeft:-7, ArrowRight:7, ArrowUp:-1, ArrowDown:1}[event.key];
            if (!delta) return;
            event.preventDefault();
            const target = cells.get(iso(d + delta * DAY));
            if (target) { reveal(target); target.focus({preventScroll:true}); }
          };
        } else cell.title = cell.getAttribute('aria-label');
        cell.onclick = () => select(date);
        cells.set(date,cell);
      }
    }
    const foot = add(parent, 'div', 'between calendar-foot');
    if (annual) {
      const note = add(foot, 'span', 'muted', active.length ? '选择日期查看游玩记录' : '这一年没有游玩记录');
      if (active.length && scroll.scrollWidth > scroll.clientWidth) note.textContent = '左右滑动查看全年';
    } else add(foot, 'span', 'muted', '近 26 周 · 点击日期查看记录');
    legendFor(foot);
    section.replaceChildren();
    const title = add(section,'div','between day-head');
    const label = add(title,isGuest ? 'h2' : 'h3','','游玩记录');
    const content = add(section,'div',isGuest ? 'play-days' : 'day-body');
    let showDate;
    if (isGuest) {
      showDate = playDays(title, content, active, days,
        (data.calendarGames || []).filter(g => !gameId || g.id === gameId), select);
    } else {
      const controls = add(title,'div','actions');
      const prev = add(controls,'button','','‹'), next = add(controls,'button','','›');
      prev.setAttribute('aria-label','上一个游玩日'); next.setAttribute('aria-label','下一个游玩日');
      content.setAttribute('aria-live','polite');
      showDate = date => {
        const before = active.filter(d=>d<date).pop(), after = active.find(d=>d>date);
        prev.disabled = !before; next.disabled = !after;
        prev.onclick = () => select(before); next.onclick = () => select(after);
        label.textContent = (date === data.today ? '今天' : dateLabel(date)) + ' · ' + duration(days.get(date) || 0);
        return content;
      };
    }
    let request = 0;
    function reveal(cell) {
      const rect = cell.getBoundingClientRect(), box = scroll.getBoundingClientRect();
      if (rect.left < box.left + 26 || rect.right > box.right) scroll.scrollLeft += rect.left - box.left - box.width*.65;
    }
    async function select(date) {
      const seq = ++request;
      section.dataset.date = date;
      for (const [key,cell] of cells) {
        cell.setAttribute('aria-pressed', String(date===key));
        if (annual) cell.tabIndex = date===key ? 0 : -1;
      }
      reveal(cells.get(date));
      const body = showDate(date);
      body.replaceChildren();
      if (!days.get(date)) return add(body,'p','blank',(isGuest ? dateLabel(date) + ' · ' : '') + '这天没有游玩记录');
      body.textContent = '正在读取记录…';
      try {
        const day = await getDay(date);
        if (request !== seq || !body.isConnected) return;
        body.replaceChildren();
        const apps = gameId ? day.apps.filter(app => app.gameId === gameId) : day.apps;
        if (!apps.length) return add(body, 'p', 'blank', '这天没有游玩记录');
        dayDetails(body, {...day, apps}, isGuest);
      } catch(e) {
        if (request !== seq || !body.isConnected) return;
        if (e.status===404 && onRevoked) return onRevoked();
        body.textContent = '无法加载当天记录。';
        add(body,'button','','重试').onclick = () => select(date);
      }
    }
    if (!annual) scroll.scrollLeft = scroll.scrollWidth;
    const previous = section.dataset.date;
    const fallback = cells.has(data.today) ? data.today : data.startDate;
    select(days.has(previous) ? previous : active.at(-1) || fallback);
  }

  function calendar(panel, details, data, getYear, getDay, onRevoked) {
    const header = add(panel, 'div', 'calendar-head');
    const heading = add(header, 'div', 'calendar-title');
    const title = add(heading, 'h2');
    const metrics = add(heading, 'div', 'calendar-metrics');
    metrics.setAttribute('aria-live', 'polite');
    const count = add(metrics, 'span', 'year-count');
    const total = add(metrics, 'span', 'calendar-total');
    const games = add(header, 'select', 'game-picker');
    games.setAttribute('aria-label', '选择游戏');
    const yearSlot = add(header, 'div', 'year-slot');
    yearSlot.setAttribute('aria-live', 'polite');
    const status = add(panel, 'div', 'year-status');
    status.setAttribute('role', 'status');
    const view = add(panel, 'div', 'year-view');
    if (!details) details = add(panel, 'section', 'day');
    let currentGame = '', request = 0;

    function renderYears(years) {
      yearSlot.inert = false;
      yearSlot.replaceChildren();
      title.replaceChildren();
      if (getYear && years.length < 2) add(title, 'span', 'year-label', data.year + ' 年 ');
      title.append('游玩日历');
      if (years.length < 2) return;
      const controls = add(yearSlot, 'div', 'year-switch');
      const prev = add(controls, 'button', 'year-prev');
      add(controls, 'span', 'year-value', data.year + ' 年');
      const next = add(controls, 'button', 'year-next');
      prev.setAttribute('aria-label', '上一年');
      next.setAttribute('aria-label', '下一年');
      const index = years.indexOf(data.year);
      prev.disabled = index < 0 || index === years.length - 1;
      next.disabled = index <= 0;
      prev.onclick = () => change(currentGame, years[index + 1]);
      next.onclick = () => change(currentGame, years[index - 1]);
    }

    function draw(id) {
      const options = data.calendarGames || [];
      const game = options.find(g => g.id === id);
      currentGame = game?.id || '';
      games.replaceChildren(new Option('全部游戏', ''));
      for (const g of options) games.add(new Option(g.appName, g.id));
      games.hidden = !options.length;
      games.value = currentGame;
      games.title = game?.appName || '全部游戏';
      renderYears(game?.years || data.years || []);
      const days = new Map(game ? Object.entries(game.dailyMs) : data.heatmap.map(b => [b.date, b.totalMs]));
      count.textContent = '活跃 ' + days.size + ' 天';
      total.textContent = duration([...days.values()].reduce((sum, ms) => sum + ms, 0));
      status.replaceChildren();
      view.replaceChildren();
      activity(view, data, days, getDay, onRevoked, details, currentGame);
    }

    async function change(id, year) {
      const seq = ++request;
      if (!year || year === data.year) return draw(id);
      yearSlot.inert = true;
      status.textContent = '正在读取 ' + year + ' 年的记录…';
      try {
        let result = await getYear(year);
        if (seq !== request || !panel.isConnected) return;
        // A sync may have removed the last session for the requested year.
        const game = result.calendarGames?.find(g => g.id === id);
        const years = game?.years || result.years;
        if (years.length && !years.includes(result.year)) {
          result = await getYear(years[0]);
          if (seq !== request || !panel.isConnected) return;
        }
        data = result;
        draw(id);
      } catch(e) {
        if (seq !== request || !panel.isConnected) return;
        if (e.status === 404 && onRevoked) return onRevoked();
        draw(currentGame);
        status.textContent = '无法读取 ' + year + ' 年的记录。';
        add(status, 'button', '', '重试').onclick = () => change(id, year);
      }
    }
    games.onchange = () => {
      const game = data.calendarGames.find(g => g.id === games.value);
      const year = game?.years && !game.years.includes(data.year) ? game.years[0] : data.year;
      change(games.value, year);
    };
    draw('');
  }

  function render(root, data, getDay, onRevoked, getYear) {
    root.replaceChildren();
    root.setAttribute('aria-busy','false');
    const hero = add(root,'section','hero');
    const canvas = add(hero,'canvas');
    canvas.width = 1240; canvas.height = 600; canvas.setAttribute('aria-hidden','true');
    const ctx = canvas.getContext('2d');
    ctx.scale(2,2); landscape(ctx);
    const player = onRevoked ? add(hero,'div','hero-player') : hero;
    if (onRevoked) avatar(add(player,'span','avatar'), data.displayName, data.hasAvatar && location.pathname.slice(3));
    add(player,'h1','',data.displayName);
    add(hero,'div','hero-label','累计 VR 时长');
    const total = add(hero,'div','total');
    for (const part of duration(data.summary.totalMs).split(' ')) {
      if (part === '<' || /^\d+$/.test(part)) total.append(part);
      else add(total,'small','',part);
    }
    const row = add(hero,'div','metric-row');
    const s = data.summary;
    const active = getYear ? ['累计活跃',s.lifetimeActiveDays+' 天'] : ['近 26 周活跃',s.activeDays+' 天'];
    for (const [key,value] of [['近 7 天',duration(s.last7DaysMs)],active,['最长连续',(s.lifetimeLongestStreak ?? s.longestStreak)+' 天']])
      add(add(row,'div','metric',key),'strong','',value);
    const annual = getYear && add(root,'section','panel annual');
    const columns = add(root,'div','columns');
    const panel = annual || add(columns,'section','panel recent');
    const details = annual && add(columns,'section','panel day');
    calendar(panel,details,data,getYear,getDay,onRevoked);
    ranking(add(columns,'section','panel'),data.apps,!!onRevoked);
    const tz = Math.abs(data.tzOffsetMinutes);
    const zone = 'UTC' + (data.tzOffsetMinutes >= 0 ? '+' : '−') + pad(Math.floor(tz/60)) + ':' + pad(tz%60);
    const footer = add(root,'footer','','统计日期 ' + data.today + ' · ' + zone);
    if (!onRevoked && s.legacyMs) add(footer,'div','','累计含 ' + duration(s.legacyMs) + ' 存量，日历只显示有日期的记录。');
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
      render(root, data, date => get('/day?date=' + date), expired, year => get('?year=' + year));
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
  return {render, message, duration, landscape, level, avatar};
})();
