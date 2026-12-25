(() => {
  const $ = selector => document.querySelector(selector);
  const search = $('#game-search'), list = $('#ranking'), status = $('#status');
  const playersTab = $('#players-tab'), gamesTab = $('#games-tab');
  let totals, game, request;
  let games = false;

  // The guest profile uses no-referrer. Never put its private path in a return URL.
  $('#back').onclick = event => {
    if (event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
    if (window.navigation?.canGoBack ?? (history.length > 1)) {
      event.preventDefault();
      history.back();
    }
  };

  function add(parent, tag, cls, text) {
    const node = document.createElement(tag);
    node.className = cls;
    if (text != null) node.textContent = text;
    parent.append(node);
    return node;
  }

  function showStatus(message, retry = false) {
    status.textContent = message;
    status.hidden = !message;
    $('#retry').hidden = !retry;
    $('.labels').hidden = !!message;
  }

  const normalized = text => text.normalize('NFKC').toLowerCase().replace(/\s+/g, '');
  function render(rows, restoreId) {
    const byGame = games && !game;
    const query = byGame && normalized(search.value);
    const fragment = document.createDocumentFragment();
    let rank = 0, restoreButton;
    rows.forEach((item, i) => {
      // Retain the original rank when the player filters the game list.
      if (!i || item.totalMs !== rows[i - 1].totalMs) rank = i + 1;
      if (query && !normalized(item.name).includes(query)) return;
      const li = add(fragment, 'li', rank === 1 ? 'first' : '');
      const row = add(li, byGame ? 'button' : 'div', byGame ? 'row game-row' : 'row');
      add(row, 'span', 'place', String(rank).padStart(2, '0'));
      if (byGame) {
        const title = add(row, 'span', 'name', item.name);
        add(title, 'span', 'muted', item.players + ' 位玩家');
        row.onclick = () => select(true, item);
        if (item.id === restoreId) restoreButton = row;
      } else {
        const player = add(row, item.profileId ? 'a' : 'span', 'player');
        if (item.profileId) {
          player.href = '/p/' + encodeURIComponent(item.profileId);
          player.setAttribute('aria-label', '查看' + item.displayName + '的访客主页');
        }
        const initial = Array.from(item.displayName)[0].toUpperCase();
        add(player, 'span', 'avatar', initial).setAttribute('aria-hidden', 'true');
        add(player, 'span', 'name', item.displayName);
      }
      add(row, 'span', 'time', VRView.duration(item.totalMs));
    });
    list.replaceChildren(fragment);
    const count = list.childElementCount;
    $('#category').textContent = byGame ? '游戏（' + count + '）' : '玩家（' + count + '）';
    showStatus(count ? '' : query ? '没找到匹配的游戏，试试其他关键词。' :
      byGame ? '暂时没有游戏上榜。' : '暂时没有玩家上榜。');
    if (restoreId) (restoreButton || search).focus();
  }

  async function load() {
    request?.abort();
    const controller = new AbortController();
    request = controller;
    $('#results').setAttribute('aria-busy', 'true');
    list.replaceChildren();
    showStatus('正在加载排行榜…');
    try {
      const url = '/api/v1/leaderboard' + (game ? '?game=' + encodeURIComponent(game.id) : '');
      const response = await fetch(url, {
        signal: controller.signal, cache: 'no-store', credentials: 'omit', redirect: 'error'
      });
      if (controller.signal.aborted) return;
      if (game && response.status === 404) {
        totals = null;
        return showStatus('这款游戏暂时没有上榜记录。');
      }
      if (!response.ok) throw new Error();
      const data = await response.json();
      if (controller.signal.aborted) return;
      if (game) {
        $('#game-title').textContent = data.game.name;
        $('#game-info').textContent = data.game.players + ' 位玩家 · 合计 ' + VRView.duration(data.game.totalMs);
      } else {
        totals = data;
      }
      render(games && !game ? data.games : data.players);
    } catch {
      if (!controller.signal.aborted) showStatus('无法加载排行榜，请检查网络后重试。', true);
    } finally {
      if (!controller.signal.aborted) $('#results').setAttribute('aria-busy', 'false');
    }
  }

  function select(byGame, item = null) {
    const previous = game;
    game = item;
    games = byGame;
    playersTab.setAttribute('aria-pressed', String(!games));
    gamesTab.setAttribute('aria-pressed', String(games));
    $('#results').classList.toggle('games', games && !game);
    $('#search-box').hidden = !games || !!game;
    $('#detail').hidden = !game;
    $('#game-title').textContent = game ? game.name : '';
    $('#game-info').textContent = '';
    if (game) $('#back-games').focus();
    if (game || !totals) {
      if (!game && previous) gamesTab.focus();
      return load();
    }
    request?.abort();
    $('#results').setAttribute('aria-busy', 'false');
    render(games ? totals.games : totals.players, games ? previous?.id : null);
  }

  playersTab.onclick = () => select(false);
  gamesTab.onclick = $('#back-games').onclick = () => select(true);
  search.oninput = () => { if (games && !game && totals) render(totals.games); };
  $('#retry').onclick = load;
  window.addEventListener('pageshow', event => {
    if (event.persisted) {
      totals = null;
      select(games);
    }
  });
  load();
})();
