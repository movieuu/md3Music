/// 车机内置的「手机遥控网页」。
///
/// 由 [McpHttpServer] 在 `GET /` 直接吐出（无鉴权：页面本身不含密钥，真正的
/// 控制仍要带令牌调 `/mcp`）。手机与车机在同一局域网时打开
/// `http://<车机IP>:<端口>/` 即可，无需安装任何东西。
///
/// 令牌获取走 `POST /pair`：请求会让车机弹一次确认框，点「允许」才下发令牌，
/// 手机侧存进 localStorage，之后不再询问。刻意不做「页面里内嵌令牌」——
/// 那等于谁连上局域网谁就能控制车机。
///
/// 轮询用 `resources/read`（`md3://player/state`）而不是 `md3_get_player_state`：
/// 后者会写进设置页的「最近调用（50 条）」，每秒一条会把审计记录冲干净。
const String mcpRemoteControlHtml = r'''<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#121212">
<title>汽水音乐 · 遥控</title>
<style>
  :root{
    --bg:#121212; --card:#1e1e1e; --card2:#262626; --line:#333;
    --fg:#f2f2f2; --dim:#9a9a9a; --accent:#ff3b5c; --ok:#3ddc84;
    --radius:16px;
  }
  *{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
  html,body{margin:0;height:100%}
  body{
    background:radial-gradient(120% 80% at 50% 0%,#241a1d 0%,var(--bg) 55%);
    color:var(--fg);font:15px/1.45 -apple-system,BlinkMacSystemFont,"PingFang SC",
    "Microsoft YaHei",system-ui,sans-serif;
    padding:max(14px,env(safe-area-inset-top)) 14px max(14px,env(safe-area-inset-bottom));
    display:flex;flex-direction:column;gap:12px;min-height:100%;
  }
  .row{display:flex;align-items:center;gap:10px}
  .grow{flex:1;min-width:0}
  .dot{width:8px;height:8px;border-radius:50%;background:#666;flex:none}
  .dot.on{background:var(--ok);box-shadow:0 0 8px var(--ok)}
  .status{font-size:12px;color:var(--dim)}
  .card{background:var(--card);border-radius:var(--radius);padding:14px}
  .title{font-size:22px;font-weight:600;line-height:1.25;word-break:break-word}
  .artist{font-size:13px;color:var(--dim);margin-top:2px;
    overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
  .times{display:flex;justify-content:space-between;font-size:11px;color:var(--dim);
    font-variant-numeric:tabular-nums;margin-top:6px}
  input[type=range]{-webkit-appearance:none;appearance:none;width:100%;height:26px;
    background:transparent;margin:0}
  input[type=range]::-webkit-slider-runnable-track{height:5px;border-radius:3px;
    background:#3a3a3a}
  input[type=range]::-webkit-slider-thumb{-webkit-appearance:none;width:16px;height:16px;
    border-radius:50%;background:#fff;margin-top:-6px;box-shadow:0 1px 4px #0008}
  #seek{--p:0%}
  #seek::-webkit-slider-runnable-track{
    background:linear-gradient(to right,#fff var(--p),#3a3a3a var(--p))}
  .ctrl{display:flex;align-items:center;justify-content:center;gap:18px;margin-top:6px}
  button{font:inherit;color:inherit;background:none;border:0;padding:0;cursor:pointer}
  .icon{width:52px;height:52px;border-radius:50%;display:grid;place-items:center;
    background:var(--card2);transition:transform .08s}
  .icon:active{transform:scale(.93)}
  .icon svg{width:24px;height:24px;fill:currentColor}
  .play{width:74px;height:74px;background:#fff;color:#111}
  .play svg{width:34px;height:34px}
  .tools{display:flex;gap:10px}
  .tool{flex:1;background:var(--card2);border-radius:12px;padding:10px 6px;
    display:flex;flex-direction:column;align-items:center;gap:4px;font-size:11px;
    color:var(--dim)}
  .tool.active{color:var(--accent)}
  .tool svg{width:20px;height:20px;fill:currentColor}
  .tabs{display:flex;gap:6px;background:var(--card);border-radius:12px;padding:4px}
  .tabs button{flex:1;padding:8px;border-radius:9px;font-size:13px;color:var(--dim)}
  .tabs button.on{background:var(--card2);color:var(--fg)}
  .list{display:flex;flex-direction:column;gap:2px;overflow:auto;max-height:46vh}
  .item{display:flex;gap:10px;align-items:center;padding:9px 10px;border-radius:10px;
    text-align:left;width:100%}
  .item:active{background:var(--card2)}
  .item.cur{background:#2a1c20}
  .idx{width:20px;flex:none;text-align:center;font-size:11px;color:var(--dim);
    font-variant-numeric:tabular-nums}
  .it-t{font-size:14px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
  .it-a{font-size:11px;color:var(--dim);overflow:hidden;text-overflow:ellipsis;
    white-space:nowrap}
  .search{display:flex;gap:8px}
  .search input[type=text]{flex:1;background:var(--card2);border:0;border-radius:10px;
    padding:10px 12px;color:var(--fg);font:inherit;outline:none;min-width:0}
  .search button{background:var(--card2);border-radius:10px;padding:0 16px;font-size:13px}
  #setup{display:none;flex-direction:column;gap:12px}
  #setup.show{display:flex}
  .hint{font-size:12px;color:var(--dim);line-height:1.6}
  .primary{background:var(--accent);color:#fff;border-radius:12px;padding:13px;
    font-size:15px;font-weight:600;text-align:center;width:100%}
  .ghost{background:var(--card2);border-radius:12px;padding:11px;font-size:13px;
    text-align:center;width:100%;color:var(--dim)}
  #toast{position:fixed;left:50%;bottom:24px;transform:translateX(-50%) translateY(20px);
    background:#000d;color:#fff;padding:10px 16px;border-radius:10px;font-size:13px;
    opacity:0;transition:.2s;pointer-events:none;max-width:86vw;text-align:center}
  #toast.show{opacity:1;transform:translateX(-50%) translateY(0)}
  #main{display:none;flex-direction:column;gap:12px}
  #main.show{display:flex}
</style>
</head>
<body>

<div class="row">
  <span class="dot" id="dot"></span>
  <span class="grow status" id="status">未连接</span>
  <button class="status" id="reset" style="display:none">重新连接</button>
</div>

<div id="setup" class="card">
  <div style="font-size:17px;font-weight:600">连接车机</div>
  <div class="hint" id="setupHint">
    需要先在车机上打开「设置 → 应用与管理 → AI 代理 → 启用 MCP 服务」和
    「允许局域网访问」。点下面的按钮后，车机会弹出一个确认框，点「允许」即可。
  </div>
  <div id="addrWrap" style="display:none;flex-direction:column;gap:8px">
    <div class="hint">当前是本地文件打开，请填写车机地址（设置页「连接地址」里那串，去掉 /mcp）：</div>
    <input id="addr" type="text" placeholder="http://192.168.1.23:17888"
           style="background:#262626;border:0;border-radius:10px;padding:11px 12px;
                  color:#f2f2f2;font:inherit;outline:none">
  </div>
  <button class="primary" id="pairBtn">在车机上确认配对</button>
  <div class="hint">配对不成功？也可以在下面直接粘贴访问令牌：</div>
  <div class="search">
    <input id="token" type="text" placeholder="访问令牌">
    <button id="useToken">使用</button>
  </div>
</div>

<div id="main">
  <div class="card">
    <div class="title" id="songTitle">未在播放</div>
    <div class="artist" id="songArtist">—</div>
    <input type="range" id="seek" min="0" max="1000" value="0">
    <div class="times"><span id="pos">0:00</span><span id="dur">0:00</span></div>
    <div class="ctrl">
      <button class="icon" id="prev" aria-label="上一首">
        <svg viewBox="0 0 24 24"><path d="M6 5h2v14H6zM20 5v14L9 12z"/></svg>
      </button>
      <button class="icon play" id="toggle" aria-label="播放/暂停">
        <svg viewBox="0 0 24 24" id="toggleIcon"><path d="M8 5v14l11-7z"/></svg>
      </button>
      <button class="icon" id="next" aria-label="下一首">
        <svg viewBox="0 0 24 24"><path d="M16 5h2v14h-2zM4 5v14l11-7z"/></svg>
      </button>
    </div>
  </div>

  <div class="tools">
    <button class="tool" id="volDown">
      <svg viewBox="0 0 24 24"><path d="M5 9v6h4l5 4V5L9 9H5zm12 3h4v0h-4z"/></svg>音量 −
    </button>
    <button class="tool" id="volUp">
      <svg viewBox="0 0 24 24"><path d="M5 9v6h4l5 4V5L9 9H5zm11 3h4v0h-4zm-2-4h0z"/></svg>音量 ＋
    </button>
    <button class="tool" id="loop">
      <svg viewBox="0 0 24 24"><path d="M7 7h10v3l4-4-4-4v3H5v6h2V7zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2v4z"/></svg>
      <span id="loopLabel">不循环</span>
    </button>
    <button class="tool" id="shuffle">
      <svg viewBox="0 0 24 24"><path d="M17 3l4 4-4 4V8h-2.6l-2.2 3-1.2-1.7L13.6 6H17V3zM3 6h4.4l2.9 4-1.2 1.7L6.6 8H3V6zm14 9v-3l4 4-4 4v-3h-3.4l-2.2-3 1.2-1.7L14.6 15H17zM3 16h3.6l2.5-3.4 1.2 1.7L7.4 18H3v-2z"/></svg>
      <span id="shuffleLabel">随机</span>
    </button>
  </div>

  <div class="tabs">
    <button class="on" data-tab="queue">队列</button>
    <button data-tab="search">搜索点歌</button>
  </div>

  <div id="paneQueue" class="card list"></div>

  <div id="paneSearch" style="display:none;flex-direction:column;gap:10px">
    <div class="search">
      <input id="kw" type="text" placeholder="歌名 / 歌手">
      <button id="doSearch">搜索</button>
    </div>
    <div class="card list" id="results"></div>
  </div>
</div>

<div id="toast"></div>

<script>
(function () {
  'use strict';
  var LS = 'md3mcp.v1';
  var cfg = { base: '', token: '' };
  try { cfg = JSON.parse(localStorage.getItem(LS) || '{}') || cfg; } catch (e) {}
  if (!cfg.base && location.protocol.indexOf('http') === 0) cfg.base = location.origin;
  cfg.base = (cfg.base || '').replace(/\/+$/, '');

  var seq = 0, playing = false, seeking = false, busy = false;
  var $ = function (id) { return document.getElementById(id); };
  var toastTimer = 0;

  function toast(msg) {
    var t = $('toast');
    t.textContent = msg;
    t.className = 'show';
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { t.className = ''; }, 2600);
  }

  function save() {
    try { localStorage.setItem(LS, JSON.stringify(cfg)); } catch (e) {}
  }

  function setStatus(text, ok) {
    $('status').textContent = text;
    $('dot').className = 'dot' + (ok ? ' on' : '');
  }

  function fmt(ms) {
    ms = Math.max(0, ms || 0);
    var s = Math.floor(ms / 1000), m = Math.floor(s / 60);
    s = s % 60;
    return m + ':' + (s < 10 ? '0' : '') + s;
  }

  function headers() {
    var h = { 'Content-Type': 'application/json', 'Accept': 'application/json, text/event-stream' };
    if (cfg.token) h['Authorization'] = 'Bearer ' + cfg.token;
    return h;
  }

  function rpc(method, params) {
    if (!cfg.base) return Promise.reject(new Error('NO_BASE'));
    return fetch(cfg.base + '/mcp', {
      method: 'POST',
      headers: headers(),
      body: JSON.stringify({ jsonrpc: '2.0', id: ++seq, method: method, params: params || {} })
    }).then(function (res) {
      if (res.status === 401) throw new Error('AUTH');
      return res.json();
    }).then(function (j) {
      if (j && j.error) throw new Error(j.error.message || 'RPC 错误');
      return j ? j.result : null;
    });
  }

  function tool(name, args) {
    return rpc('tools/call', { name: name, arguments: args || {} }).then(function (r) {
      var text = r && r.content && r.content[0] ? (r.content[0].text || '') : '';
      if (r && r.isError) throw new Error(text || '执行失败');
      try { return JSON.parse(text); } catch (e) { return text; }
    });
  }

  function fail(e) {
    var m = String(e && e.message || e);
    if (m === 'AUTH') { needSetup('访问令牌已失效，请重新配对'); return; }
    if (m === 'NO_BASE') { needSetup(); return; }
    toast(m);
  }

  function needSetup(msg) {
    $('setup').className = 'card show';
    $('main').className = '';
    $('reset').style.display = 'none';
    setStatus('未连接', false);
    $('addrWrap').style.display = location.protocol === 'file:' ? 'flex' : 'none';
    if (msg) $('setupHint').textContent = msg;
  }

  function connected() {
    $('setup').className = 'card';
    $('main').className = 'show';
    $('reset').style.display = 'block';
    setStatus('已连接', true);
  }

  // ---- 配对：车机弹窗确认后下发令牌 ----
  function pair() {
    var addr = ($('addr') && $('addr').value || '').trim().replace(/\/+$/, '');
    if (location.protocol === 'file:') {
      if (!addr) { toast('请先填写车机地址'); return; }
      cfg.base = addr; save();
    }
    if (!cfg.base) { needSetup(); return; }
    $('pairBtn').textContent = '等待车机确认…';
    fetch(cfg.base + '/pair', { method: 'POST' }).then(function (res) {
      if (res.status === 404) throw new Error('车机版本太旧，请手动粘贴令牌');
      if (res.status === 429) throw new Error('车机正在处理另一次配对，稍等一下');
      if (res.status === 403) throw new Error('车机上点了拒绝（或等太久超时了）');
      if (!res.ok) throw new Error('配对失败（' + res.status + '）');
      return res.json();
    }).then(function (j) {
      if (!j || !j.token) throw new Error('没有拿到令牌');
      cfg.token = j.token; save();
      $('pairBtn').textContent = '在车机上确认配对';
      connected(); start();
    }).catch(function (e) {
      $('pairBtn').textContent = '在车机上确认配对';
      toast(String(e.message || e));
    });
  }

  // ---- 轮询：用资源读取，不污染「最近调用」审计 ----
  function tick() {
    if (busy || !cfg.token) return;
    busy = true;
    rpc('resources/read', { uri: 'md3://player/state' }).then(function (r) {
      var text = r && r.contents && r.contents[0] ? r.contents[0].text : '';
      var s = JSON.parse(text);
      render(s);
      if ($('setup').className.indexOf('show') >= 0) connected();
    }).catch(fail).then(function () { busy = false; });
  }

  function render(s) {
    var has = !!s && !!s.title;
    $('songTitle').textContent = has ? s.title : '未在播放';
    $('songArtist').textContent = has ? [s.artist, s.album].filter(Boolean).join(' · ') : '—';
    playing = !!(s && s.playing);
    $('toggleIcon').innerHTML = playing
      ? '<path d="M7 5h4v14H7zM13 5h4v14h-4z"/>'
      : '<path d="M8 5v14l11-7z"/>';
    var dur = (s && s.duration_ms) || 0, pos = (s && s.position_ms) || 0;
    $('dur').textContent = fmt(dur);
    if (!seeking) {
      $('pos').textContent = fmt(pos);
      var p = dur > 0 ? Math.min(1000, Math.round(pos / dur * 1000)) : 0;
      $('seek').value = p;
      $('seek').style.setProperty('--p', (p / 10) + '%');
    }
    var loop = (s && s.loop_mode) || 'off';
    $('loopLabel').textContent = loop === 'one' ? '单曲' : (loop === 'all' ? '列表' : '不循环');
    $('loop').className = 'tool' + (loop === 'off' ? '' : ' active');
    $('shuffle').className = 'tool' + (s && s.shuffle ? ' active' : '');
    $('shuffleLabel').textContent = (s && s.shuffle) ? '随机开' : '随机';
  }

  function loadQueue() {
    rpc('resources/read', { uri: 'md3://player/queue' }).then(function (r) {
      var text = r && r.contents && r.contents[0] ? r.contents[0].text : '';
      var q = JSON.parse(text);
      var box = $('paneQueue');
      var keep = box.scrollTop;
      box.innerHTML = '';
      (q.items || []).forEach(function (it) {
        var b = document.createElement('button');
        b.className = 'item' + (it.index === q.current_index ? ' cur' : '');
        b.innerHTML = '<span class="idx">' + (it.index === q.current_index ? '▶' : (it.index + 1)) +
          '</span><span class="grow"><div class="it-t"></div><div class="it-a"></div></span>';
        b.querySelector('.it-t').textContent = it.title || '';
        b.querySelector('.it-a').textContent = it.artist || '';
        b.onclick = function () {
          tool('md3_play_queue_index', { index: it.index }).catch(fail);
        };
        box.appendChild(b);
      });
      if (!(q.items || []).length) box.innerHTML = '<div class="hint">队列是空的</div>';
      box.scrollTop = keep;
    }).catch(function () {});
  }

  function doSearch() {
    var kw = ($('kw').value || '').trim();
    if (!kw) return;
    $('doSearch').textContent = '…';
    tool('md3_search_songs', { keyword: kw, limit: 10 }).then(function (r) {
      var box = $('results');
      box.innerHTML = '';
      var items = (r && r.items) || [];
      if (!items.length) box.innerHTML = '<div class="hint">没搜到</div>';
      items.forEach(function (it) {
        var b = document.createElement('button');
        b.className = 'item';
        b.innerHTML = '<span class="grow"><div class="it-t"></div><div class="it-a"></div></span>';
        b.querySelector('.it-t').textContent = it.name || '';
        b.querySelector('.it-a').textContent = (it.artist || '') +
          (it.duration_ms ? ' · ' + fmt(it.duration_ms) : '');
        b.onclick = function () {
          tool('md3_play_song', { hash: it.hash }).then(function () {
            toast('已发送播放');
            setTimeout(loadQueue, 800);
          }).catch(fail);
        };
        box.appendChild(b);
      });
    }).catch(fail).then(function () { $('doSearch').textContent = '搜索'; });
  }

  // ---- 事件 ----
  $('pairBtn').onclick = pair;
  $('useToken').onclick = function () {
    var v = ($('token').value || '').trim();
    if (!v) { toast('请粘贴令牌'); return; }
    var addr = ($('addr') && $('addr').value || '').trim().replace(/\/+$/, '');
    if (location.protocol === 'file:' && addr) cfg.base = addr;
    if (!cfg.base) { needSetup('请先填写车机地址'); return; }
    cfg.token = v; save(); connected(); start();
  };
  $('reset').onclick = function () {
    cfg.token = ''; save(); stop(); needSetup('已断开，可重新配对或换令牌');
  };
  $('prev').onclick = function () { tool('md3_previous').catch(fail); };
  $('next').onclick = function () { tool('md3_next').catch(fail); };
  $('toggle').onclick = function () { tool('md3_toggle').catch(fail); };
  $('volUp').onclick = function () {
    tool('md3_adjust_volume', { delta: 0.1 }).then(function (t) {
      if (t) toast(String(t));
    }).catch(fail);
  };
  $('volDown').onclick = function () {
    tool('md3_adjust_volume', { delta: -0.1 }).then(function (t) {
      if (t) toast(String(t));
    }).catch(fail);
  };
  $('loop').onclick = function () {
    var cur = $('loopLabel').textContent;
    var next = cur === '不循环' ? 'all' : (cur === '列表' ? 'one' : 'off');
    tool('md3_set_loop_mode', { mode: next }).catch(fail);
  };
  $('shuffle').onclick = function () {
    tool('md3_set_shuffle', { enabled: $('shuffleLabel').textContent !== '随机开' }).catch(fail);
  };
  $('doSearch').onclick = doSearch;
  $('kw').addEventListener('keydown', function (e) { if (e.key === 'Enter') doSearch(); });

  $('seek').addEventListener('input', function () {
    seeking = true;
    var v = +$('seek').value;
    $('seek').style.setProperty('--p', (v / 10) + '%');
    var dur = 0;
    var t = $('dur').textContent.split(':');
    if (t.length === 2) dur = (+t[0] * 60 + +t[1]) * 1000;
    $('pos').textContent = fmt(dur * v / 1000);
  });
  $('seek').addEventListener('change', function () {
    var v = +$('seek').value, dur = 0;
    var t = $('dur').textContent.split(':');
    if (t.length === 2) dur = (+t[0] * 60 + +t[1]) * 1000;
    seeking = false;
    tool('md3_seek', { position_ms: Math.round(dur * v / 1000) }).catch(fail);
  });

  Array.prototype.forEach.call(document.querySelectorAll('.tabs button'), function (b) {
    b.onclick = function () {
      Array.prototype.forEach.call(document.querySelectorAll('.tabs button'), function (x) {
        x.className = '';
      });
      b.className = 'on';
      var search = b.dataset.tab === 'search';
      $('paneQueue').style.display = search ? 'none' : 'flex';
      $('paneSearch').style.display = search ? 'flex' : 'none';
      if (!search) loadQueue();
    };
  });

  var timer = 0, queueTimer = 0;
  function start() {
    stop();
    tick(); loadQueue();
    timer = setInterval(tick, 1000);
    queueTimer = setInterval(loadQueue, 5000);
  }
  function stop() {
    clearInterval(timer); clearInterval(queueTimer);
    timer = queueTimer = 0;
  }

  if (cfg.token && cfg.base) { connected(); start(); } else { needSetup(); }
})();
</script>
</body>
</html>
''';
