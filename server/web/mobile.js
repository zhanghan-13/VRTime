(() => {
  const $ = selector => document.querySelector(selector);
  const form = $('#login'), profile = $('#profile'), error = $('.error');
  const submit = $('button[type=submit]'), logout = $('#logout');
  const key = 'vrtime_token';
  let token = localStorage.getItem(key) || '', generation = 0, register = false;
  if ('serviceWorker' in navigator && window.isSecureContext)
    navigator.serviceWorker.register('/assets/sw.js',{scope:'/mobile/'}).catch(()=>{});

  function showLogin(message='') {
    ++generation;
    token = '';
    VRShare.close();
    profile.replaceChildren();
    logout.hidden = $('#controls').hidden = true;
    form.hidden = false;
    $('#password').value = '';
    error.textContent = message;
    submit.disabled = $('#toggle').disabled = false;
  }
  async function request(path, body, owner=token) {
    const response = await fetch('/api/v1/' + path, {
      method:body ? 'POST' : 'GET',
      headers:{'Content-Type':'application/json', ...(owner ? {Authorization:'Bearer '+owner} : {})},
      body:body && JSON.stringify(body),cache:'no-store',redirect:'error'
    });
    if (response.status===401 && owner && owner===token) expire();
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || '暂时无法连接，请稍后重试');
    return data;
  }
  function expire() {
    if (localStorage.getItem(key)===token) localStorage.removeItem(key);
    showLogin('登录已过期，请重新登录。');
  }
  async function refresh() {
    if (!token) return showLogin();
    const id = ++generation;
    form.hidden = true;
    logout.hidden = $('#controls').hidden = false;
    profile.textContent = '正在读取游玩记录…';
    try {
      const calendar = 'me/profile?calendar=annual';
      const data = await request(calendar);
      if (id === generation) VRView.render(profile, data,
        date => request('me/profile/day?calendar=annual&date=' + date),
        null, data.year ? year => request(calendar + '&year=' + year) : null);
    } catch(e) {
      if (id === generation) VRView.message(profile,'无法读取记录','请检查网络及服务端版本。',refresh);
    }
  }
  $('#toggle').onclick = () => {
    register = !register;
    error.textContent = $('#password').value = '';
    $('h1').textContent = register ? '创建 VRTime 账号' : '登录 VRTime';
    $('label[for=account]').textContent = register ? '用户名（字母、数字或 . _ - @）' : '用户名或邮箱';
    $('#password').autocomplete = register ? 'new-password' : 'current-password';
    submit.textContent = register ? '注册并登录' : '登录';
    $('#toggle').textContent = register ? '已有账号，去登录' : '创建账号';
  };
  form.onsubmit = async event => {
    event.preventDefault();
    const id = ++generation;
    submit.disabled = $('#toggle').disabled = true;
    error.textContent = '';
    try {
      const body = { [register ? 'username' : 'account']:$('#account').value.trim(),
        password:$('#password').value,clientType:'mobile' };
      const result = await request(register ? 'auth/register' : 'auth/login',body,'');
      if (id !== generation) return;
      form.reset();
      localStorage.setItem(key,result.token);
      token = result.token;
      refresh();
    } catch(e) {
      if (id === generation) {
        error.textContent = e.message;
        submit.disabled = $('#toggle').disabled = false;
      }
    }
  };
  $('#share').onclick = () => VRShare.open(token, expire);
  $('#refresh').onclick = refresh;
  logout.onclick = () => {
    const owner = token;
    if (localStorage.getItem(key)===owner) localStorage.removeItem(key);
    showLogin();
    request('auth/logout',{},owner).catch(()=>{
      if (!token) error.textContent = '已退出本机，服务器暂时无法确认注销。';
    });
  };
  function reread() {
    const saved = localStorage.getItem(key) || '';
    if (saved === token) return;
    VRShare.close();
    token = saved;
    refresh();
  }
  window.addEventListener('storage', reread);
  window.addEventListener('pageshow', event => { if (event.persisted) reread(); });
  refresh();
})();
