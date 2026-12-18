/* Owner-side controls only. The visitor page never imports this file. */
window.VRShare = (() => {
  function poster(data, nickname, qr) {
    const canvas = document.createElement('canvas');
    canvas.width = 1080; canvas.height = 1350;
    const c = canvas.getContext('2d');
    const green = '#82f1bb', muted = '#afcfc9', bg = '#102d31';
    function block(x,y,w,h,r,color) {
      c.fillStyle = color;
      c.beginPath(); c.roundRect(x,y,w,h,r); c.fill();
    }
    function label(text,x,y,size,color='white',weight=500,width=950,right=false) {
      c.fillStyle = color; c.textAlign = right ? 'right' : 'left';
      c.font = weight + ' ' + size + 'px system-ui, "Microsoft YaHei", sans-serif';
      const chars = Array.from(text);
      if (c.measureText(text).width > width) {
        while (chars.length && c.measureText(chars.join('') + '…').width > width) chars.pop();
        text = chars.join('') + '…';
      }
      c.fillText(text,x,y);
    }
    block(0,0,1080,1350,0,bg);
    c.save(); c.translate(182,0); c.scale(1.45,1.45); VRView.landscape(c); c.restore();
    block(66,69,79,46,15,green);
    block(81,86,11,11,5,bg); block(119,86,11,11,5,bg); block(95,104,21,22,10,bg);
    label('VRTime',164,110,46,'white',700);
    label(nickname,66,220,50,'white',600,525);
    label('累计 VR 时长',68,296,33,muted);
    const minutes = Math.round(data.summary.totalMs/60000);
    const big = minutes >= 60 ? Math.floor(minutes/60).toString() :
      (data.summary.totalMs > 0 && data.summary.totalMs < 60000 ? '<1' : String(minutes));
    const size = Math.min(138,730/big.length);
    label(big,58,433,size,green,700);
    let x = 67 + c.measureText(big).width;
    label(minutes >= 60 ? '小时' : '分钟',x,427,39);
    if (minutes >= 60 && minutes % 60) {
      x += 108;
      label(String(minutes%60),x,432,74,green,650);
      label('分钟',x + c.measureText(String(minutes%60)).width + 12,427,34);
    }
    label('近 26 周  ·  活跃 ' + data.summary.activeDays + ' 天',66,524,33,muted);
    label('近 7 天  ' + VRView.duration(data.summary.last7DaysMs),1014,524,33,muted,500,490,true);
    const days = new Map(data.heatmap.map(d=>[d.date,d.totalMs]));
    for (let i=0;i<182;i++) {
      const date = new Date(Date.parse(data.startDate)+86400000*i).toISOString().slice(0,10);
      const color = ['#214146','#285e59','#2a9276','#38c691',green][VRView.level(days.get(date))];
      block(66+Math.floor(i/7)*36.7,560+i%7*36.7,30,30,6,color);
    }
    block(66,866,948,2,0,'#36595b');
    label('最常玩',66,946,35,muted);
    if (!data.apps.length) label('还没有云端记录',66,1050,36);
    data.apps.slice(0,3).forEach((app,i)=>{
      const y = 1038+i*87;
      label('0'+(i+1),66,y,30,green,650);
      c.font = '600 36px system-ui, "Microsoft YaHei", sans-serif';
      const nameSize = Math.max(27, Math.min(36, 36*315/c.measureText(app.appName).width));
      label(app.appName,131,y,nameSize,'white',600,318);
      label(VRView.duration(app.totalMs),682,y,29,muted,500,219,true);
    });
    label('统计至 ' + data.today,66,1290,29,muted);
    if (qr) {
      c.imageSmoothingEnabled = false;
      c.drawImage(qr,735,914,280,280);
      label('扫码看玩家主页',770,1260,30,green);
    } else {
      block(735,914,280,280,24,'#214146');
      label('开启后显示',790,1048,31,muted);
      label('主页二维码',790,1092,31,muted);
    }
    return canvas.toDataURL('image/png');
  }

  function linkFor(settings) {
    if (!settings.enabled) return '';
    const origin = new URL(settings.publicUrl || location.origin);
    if (!['http:', 'https:'].includes(origin.protocol) || !/^[A-Za-z0-9_-]{32}$/.test(settings.token))
      throw new Error('访客地址无效');
    return origin.origin + '/p/' + settings.token;
  }

  let dialog;
  function close() {
    if (dialog) { dialog.close(); dialog.remove(); dialog = null; }
  }
  async function open(token, expired, onLink = () => {}) {
    close();
    const modal = dialog = document.createElement('dialog');
    modal.className = 'vr-share';
    modal.setAttribute('aria-labelledby','vr-share-title');
    modal.innerHTML = `
      <div class="vs-head"><h2 id="vr-share-title">分享我的 VR 时光</h2>
        <button type="button" aria-label="关闭" class="vs-close">×</button></div>
      <div class="vs-grid">
        <div class="vs-image"><img hidden alt="VRTime 分享海报预览"><span>正在生成预览…</span></div>
        <form>
          <fieldset disabled>
            <div class="vs-enabled" hidden>
              <div class="vs-caption">访客主页链接
                <a class="vs-open" target="_blank" rel="noopener noreferrer">打开访客主页 ↗</a>
              </div>
              <textarea readonly rows="2" spellcheck="false" class="vs-link" aria-label="访客主页链接"></textarea>
              <div class="vs-pair vs-actions">
                <a class="vs-download" download="VRTime.png" hidden>保存海报</a>
                <button type="button" class="vs-retry" disabled>生成海报中…</button>
                <button type="button" class="vs-copy">复制链接</button>
              </div>
              <p class="vs-status" role="status"></p>
            </div>
            <label>公开昵称<input type="text" name="nickname" maxlength="32" autocomplete="off" required placeholder="给自己取个名字"></label>
            <p>持有链接的人可查看昵称、游戏时长和历年日历。主页随同步更新，海报保留近 26 周。</p>
            <label class="vs-check"><input type="checkbox" name="times">同时公开每次游玩的起止时刻和平台</label>
            <label class="vs-check"><input type="checkbox" name="listed">参加公开排行榜，展示昵称、总时长和各游戏时长</label>
            <p class="vs-warning" hidden></p>
            <div class="vs-pair">
              <button class="vs-save" type="submit">开启并生成海报</button>
              <button class="vs-publish-link" type="submit" value="copy">开启并复制链接</button>
            </div>
            <div class="vs-manage vs-pair" hidden>
              <button type="button" class="vs-send" hidden>系统分享</button>
              <button type="button" class="vs-rotate">更换链接</button>
              <button type="button" class="vs-stop">关闭分享</button>
            </div>
          </fieldset>
          <p class="vs-notice" role="status"></p>
        </form>
      </div>`;
    const $ = sel => modal.querySelector(sel);
    const form = $('form'), fieldset = $('fieldset'), status = $('.vs-status'), notice = $('.vs-notice');
    const name = form.elements.nickname, times = form.elements.times, listed = form.elements.listed, image = $('img');
    const input = $('.vs-link'), retry = $('.vs-retry'), download = $('.vs-download');
    const alive = () => dialog === modal && modal.open;
    let profile, settings, url, file;
    $('.vs-close').onclick = close;
    modal.oncancel = close;
    document.body.append(modal); modal.showModal();
    function showNetworkHint(result) {
      const origin = new URL(result.publicUrl || location.origin);
      const local = /^(?:127\.|localhost$|\[::1\]|0\.0\.0\.0$|10\.0\.2\.2$)/.test(origin.hostname);
      const lan = /^(?:10\.|192\.168\.|172\.(?:1[6-9]|2\d|3[01])\.|.*\.local$)/.test(origin.hostname);
      $('.vs-warning').hidden = !local && !lan;
      $('.vs-warning').textContent = local ? '当前链接和二维码仅在本机可用。' : '链接和二维码仅限能访问此局域网的设备使用。';
    }
    async function request(path, method='GET', body) {
      const response = await fetch('/api/v1/'+path, {
        method, headers:{Authorization:'Bearer '+token, 'Content-Type':'application/json'},
        body:body && JSON.stringify(body), cache:'no-store', redirect:'error'
      });
      if (!response.ok) {
        if (response.status===401 && alive()) { close(); expired(); }
        const error = await response.json().catch(()=>({}));
        throw new Error(error.error || '请求失败，请稍后重试');
      }
      return path==='share/qr' ? response.blob() : response.json();
    }
    async function loadQr(current) {
      const origin = new URL(linkFor(current)).origin;
      const blob = await request('share/qr','POST',{origin,token:current.token});
      const src = URL.createObjectURL(blob);
      try {
        const bitmap = new Image(); bitmap.src = src;
        await bitmap.decode();
        return bitmap;
      } finally { URL.revokeObjectURL(src); }
    }
    // A slow or failed QR request must never block opening, copying or revoking the link.
    async function preview(current) {
      retry.disabled = true;
      retry.textContent = '生成海报中…';
      $('.vs-image span').textContent = '正在生成预览…';
      try {
        const [data, qr] = await Promise.all([profile || request('me/profile'), current.enabled && loadQr(current)]);
        if (!alive() || current !== settings) return;
        profile = data;
        const png = poster(data,current.enabled ? current.displayName : name.value.trim() || 'VR 玩家',qr);
        image.src = png; image.hidden = false;
        if (!qr) return;
        download.href = png; download.hidden = false;
        download.download = 'VRTime-' + data.today + '.png';
        retry.hidden = true;
        if (navigator.share) {
          const bytes = Uint8Array.from(atob(png.split(',')[1]), char=>char.charCodeAt(0));
          file = new File([bytes], download.download, {type:'image/png'});
          $('.vs-send').hidden = false;
        }
      } catch {
        if (!alive() || current !== settings) return;
        $('.vs-image span').textContent = '海报预览暂不可用';
        retry.disabled = false;
        retry.textContent = '重新生成海报';
      }
    }
    async function copyLink() {
      const target = url;
      if (!target) return;
      try {
        await navigator.clipboard.writeText(target);
      } catch {
        if (!alive() || target !== url) return;
        input.focus(); input.select();
        let copied = false;
        try { copied = document.execCommand?.('copy'); } catch { /* Clipboard access is unavailable. */ }
        if (!copied) {
          status.textContent = '已选中主页链接，请手动复制。';
          return;
        }
      }
      if (alive() && target === url) status.textContent = '访客主页链接已复制';
    }
    function edits() {
      const dirty = settings.enabled && (settings.displayName !== name.value.trim() ||
        settings.showTimes !== times.checked || !!settings.listed !== listed.checked);
      $('.vs-save').hidden = settings.enabled && !dirty;
      $('.vs-actions').hidden = dirty;
      $('.vs-rotate').disabled = $('.vs-send').disabled = $('.vs-copy').disabled = dirty;
      status.textContent = dirty ? '请先保存修改，当前链接仍显示原来的设置。' : '';
    }
    async function refresh(method, body, copy = false) {
      fieldset.disabled = true;
      notice.textContent = '正在读取…';
      try {
        const result = await request('share',method,body);
        if (!alive()) return;
        url = linkFor(result);
        onLink(url);
        settings = result;
        name.value = result.displayName || '';
        times.checked = !!result.showTimes;
        listed.checked = !!result.listed;
        $('.vs-enabled').hidden = $('.vs-manage').hidden = !result.enabled;
        $('.vs-publish-link').hidden = result.enabled;
        $('.vs-save').textContent = result.enabled ? '保存公开设置' : '开启并生成海报';
        image.hidden = $('.vs-send').hidden = download.hidden = true;
        download.removeAttribute('href');
        retry.hidden = false;
        file = null;
        if (method === 'POST') profile = null;
        showNetworkHint(result);
        $('.vs-open').href = input.value = url;
        edits();
        notice.textContent = !result.enabled ? (method==='DELETE' ? '已关闭分享，旧链接和二维码已失效。' : '仅自己可见。选择任一方式后，持有链接的人都可访问主页。') :
          (body?.rotate ? '已更换链接，原链接和旧海报上的二维码已失效。' : '');
        fieldset.disabled = false;
        if (copy) copyLink();
        preview(result);
      } catch(e) {
        if (alive()) notice.textContent = e.message + '。请重新打开分享面板核对状态。';
      } finally { if (alive() && settings) fieldset.disabled = false; }
    }
    form.onsubmit = e => {
      e.preventDefault();
      if (!name.value.trim()) { notice.textContent = '请填写公开昵称'; name.focus(); return; }
      if (!$('.vs-save').hidden) refresh('POST',{
        displayName:name.value.trim(), showTimes:times.checked, listed:listed.checked
      }, e.submitter?.value==='copy');
    };
    name.oninput = times.onchange = listed.onchange = edits;
    name.onchange = () => { if (!settings.enabled && profile) preview(settings); };
    retry.onclick = () => preview(settings);
    input.onclick = () => input.select();
    $('.vs-stop').onclick = () => {
      if (confirm('关闭后会退出排行榜，旧二维码和链接都会失效。已保存的图片仍会保留，确定关闭？')) refresh('DELETE');
    };
    $('.vs-rotate').onclick = () => {
      if (confirm('更换后旧二维码和链接会立即失效，确定更换？'))
        refresh('POST',{displayName:settings.displayName, showTimes:settings.showTimes, rotate:true});
    };
    $('.vs-copy').onclick = copyLink;
    $('.vs-send').onclick = async () => {
      try {
        const share = navigator.canShare?.({files:[file]}) ? {files:[file]} : {url};
        await navigator.share({title:'我的 VR 时光',...share});
      } catch(e) { if (e.name!=='AbortError') status.textContent = '系统分享不可用，请保存图片或复制链接。'; }
    };
    await refresh('GET');
  }
  return {open, close, linkFor};
})();
