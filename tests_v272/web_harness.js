'use strict';
/* v7.7 起的前端测试夹具：真跑产物脚本，网络桥经真实 HTTP 打到 mock_gateway。
 * 桥的回调顺序与 AiHttpEngine/MainActivity.runHttp 一致；Java 传输层另由 V770HttpEngineTest 覆盖。 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const http = require('http');
const html = fs.readFileSync(path.join(__dirname, '..', 'app/assets/index.html'), 'utf8');
const src = html.match(/<script>([\s\S]*)<\/script>/)[1];
const sleep = ms => new Promise(r => setTimeout(r, ms));
async function until(f, ms) { const t = Date.now(); while (Date.now() - t < (ms || 5000)) { if (f()) return true; await sleep(5); } return false; }

function makeEl() {
  const cls = new Set(), kids = {};
  return { children: [], style: { setProperty() {} }, dataset: {}, value: '', textContent: '', innerHTML: '', checked: false, className: '',
    classList: { add: c => cls.add(c), remove: c => cls.delete(c), contains: c => cls.has(c), toggle(c, f) { if (f === undefined) f = !cls.has(c); f ? cls.add(c) : cls.delete(c); return f; } },
    appendChild(c) { this.children.push(c); return c; }, remove() {}, removeChild() {}, insertAdjacentHTML(p, v) { this.innerHTML += v; },
    querySelector(q) { return kids[q] || (kids[q] = makeEl()); }, querySelectorAll: () => [], setAttribute() {}, getAttribute() {},
    addEventListener() {}, removeEventListener() {}, scrollIntoView() {}, focus() {} };
}
const PHASE_TIMEOUT = { FIRST_BYTE: 'FIRST_BYTE_TIMEOUT', BODY: 'STREAM_IDLE' };

/* opt: {port, storage, bridge(method,args), sync:{桥方法}, scale:等待时间缩放, store:沿用上次存储（模拟重启）} */
function load(opt) {
  const els = {}, store = opt.store || Object.assign({}, opt.storage), calls = [], live = {}, optsById = {}, secrets = opt.secrets || {};
  const scale = opt.scale === undefined ? 0.01 : opt.scale;
  function request(url, headers, body, id, stream) {
    const t = JSON.parse(optsById[id] || '{}'), meta = { status: 0, category: '', complete: false, sse: false, bytes: 0, events: 0, firstByteMs: -1, phase: '' };
    let phase = 'FIRST_BYTE', timer, ended = false, buf = '', text = '';
    const deadline = t.deadlineMs ? setTimeout(() => stop('REQUEST_DEADLINE'), t.deadlineMs) : 0;
    const arm = () => { clearTimeout(timer); const ms = phase === 'BODY' ? t.idleMs : t.firstByteMs; if (ms) timer = setTimeout(() => stop(PHASE_TIMEOUT[phase]), ms); };
    const end = (category, complete) => {
      if (ended) return; ended = true; clearTimeout(timer); clearTimeout(deadline); delete live[id];
      const s = meta.status;
      meta.category = category || (s >= 200 && s < 300 ? '' : s >= 520 && s <= 530 ? 'CF_52X' : s >= 500 ? 'HTTP_5XX' : 'HTTP_' + s);
      meta.complete = complete; if (!complete) meta.phase = phase;
      sb.__aiMeta(id, 'end', meta);
      const data = complete ? (meta.sse ? '' : text) : 'mock transport: ' + category;
      if (stream) sb.__aiStream(id, category === 'USER_CANCELLED' ? 'cancelled' : complete ? 'done' : 'error', s, data);
      else if (sb.aiCallbacks[id]) sb.__aiCallback(id, complete && s >= 200 && s < 300, s, data, '{}');
    };
    const stop = c => { req.destroy(); end(c, false); };
    const req = http.request(url, { method: body === null ? 'GET' : 'POST', headers }, res => {
      phase = 'BODY'; arm(); meta.status = res.statusCode; meta.firstByteMs = 1;
      ['retry-after', 'cf-ray'].forEach(h => { if (res.headers[h]) meta[h] = res.headers[h]; });
      meta.sse = /event-stream/.test(res.headers['content-type'] || '') && res.statusCode === 200;
      res.setEncoding('utf8');
      res.on('data', d => { arm(); meta.bytes += Buffer.byteLength(d); if (!meta.sse || !stream) { text += d; return; }
        buf += d; const ls = buf.split('\n'); buf = ls.pop(); ls.forEach(l => sb.__aiStream(id, 'chunk', 200, l)); });
      res.on('end', () => end('', true)); res.on('error', () => end('NETWORK_READ', false));
    });
    req.on('error', e => end(e.code === 'ENOTFOUND' ? 'NETWORK_DNS' : e.code === 'ECONNREFUSED' ? 'NETWORK_CONNECT' : 'NETWORK_READ', false));
    live[id] = () => stop('USER_CANCELLED'); arm(); req.end(body === null ? undefined : body);
  }
  const bridge = Object.assign({
    storageInfo: () => '/ws', keepAlive() {}, flightLogJs() {},
    httpOptions: (id, o) => { optsById[id] = o; },
    httpPostStream: (u, h, b, id) => request(u, JSON.parse(h), b, id, true),
    httpPost: (u, h, b, id) => request(u, JSON.parse(h), b, id, false),
    httpGet: (u, h, id) => request(u, JSON.parse(h), null, id, false),
    httpCancel: id => { if (live[id]) live[id](); },
    secretPut: (n, v) => { secrets[n] = v; return 'OK'; }, secretGet: n => 'OK:' + (secrets[n] || ''),
    callAsyncMode(id, m, a) {
      const args = JSON.parse(a); calls.push([m, args]);
      let r = opt.bridge && opt.bridge(m, args);
      /* v9.0.15 Java 文件级备份模拟：真读文件算 SHA-256、正文存夹具内存，
       * 回滚真恢复；与 FileBackupStore 同口径（桌面 Java 测试另覆盖） */
      if (r === undefined && m.indexOf('backup') === 0) {
        const crypto = require('crypto');
        const sha = p => fs.existsSync(p) && fs.statSync(p).isFile()
          ? crypto.createHash('sha256').update(fs.readFileSync(p)).digest('hex') : '';
        const line = (task, tx, p, state) => {
          const ex = fs.existsSync(p) || p.indexOf('/ws/') === 0; /* 假工作区文件视为存在 */
          return ['0', task, tx, ex ? 'file' : 'absent', p, ex ? '1' : '0',
            ex ? String(fs.existsSync(p) ? fs.statSync(p).size : 2) : '0', ex ? (sha(p) || 'a'.repeat(64)) : '',
            String(Date.now()), state, state === 'backed_up' ? '0' : (ex ? '1' : '0'),
            state === 'backed_up' ? '' : sha(p), 'write_file', ''].join('\t');
        };
        sb.__backups = sb.__backups || {};
        if (m === 'backupCapture') {
          const [task, tx, p] = args;
          sb.__backups[tx + '|' + p] = fs.existsSync(p) ? fs.readFileSync(p) : null;
          r = 'OK\t' + line(task, tx, p, 'backed_up');
        } else if (m === 'backupMark') {
          const [task, tx, p, state] = args;
          r = 'OK\t' + line(task, tx, p, state);
        } else if (m === 'backupList') {
          r = '';
        } else if (m === 'backupRollback') {
          const [task, tx] = args; const out = [];
          Object.keys(sb.__backups).filter(k => k.indexOf(tx + '|') === 0)
            .forEach(k => { const p = k.slice(tx.length + 1);
              if (sb.__backups[k] === null) { try { fs.unlinkSync(p); } catch (e) {} }
              else fs.writeFileSync(p, sb.__backups[k]);
              out.push(p + ' \u2713'); });
          r = out.length ? '已回滚 ' + out.join('；') : '无备份可回滚';
        } else r = 'OK';
      }
      if (r === 'never') return;
      setTimeout(() => sb.__bridgeCallback(id, r !== undefined ? r : m === 'rootCheck' ? '可用' : m === 'snapshotBegin' ? 'snap1' : m.indexOf('list') === 0 ? '[]' : 'OK'), 0);
    } }, opt.sync);
  const sb = { console, clearTimeout, setInterval, clearInterval, URL, scrollTo() {}, addEventListener() {}, removeEventListener() {},
    setTimeout: (f, ms) => setTimeout(f, ms >= 400 ? ms * scale : ms),
    localStorage: { getItem: k => (k in store ? store[k] : null), setItem: (k, v) => { store[k] = String(v); }, removeItem: k => { delete store[k]; } },
    document: { getElementById: i => els[i] || (els[i] = makeEl()), createElement: makeEl, createTextNode: t => ({ textContent: t }), createDocumentFragment: makeEl,
      querySelectorAll: () => [], querySelector: makeEl, body: makeEl(), documentElement: makeEl(), addEventListener() {}, hidden: false },
    confirm: () => true, alert() {}, prompt: () => null, navigator: {}, location: { href: '' }, AndroidBridge: bridge };
  sb.window = sb; sb.globalThis = sb;
  vm.createContext(sb); vm.runInContext(src, sb);
  return { sb, els, store, secrets, calls, $: i => sb.document.getElementById(i),
    methods: () => calls.map(c => c[0]).filter(m => !/^(rootCheck|list)/.test(m)),
    last: () => { const h = sb.chatHistory[sb.chatHistory.length - 1]; return h ? h.content : ''; } };
}
const ai = (port, extra) => Object.assign({ apkstudio_ai: JSON.stringify({ baseUrl: 'http://127.0.0.1:' + port + '/v1', model: 'm1', key: 'sk-test-secret-1234' }) }, extra);

function suite(tag) {
  const list = [];
  return { test: (n, f) => list.push([n, f]), async run() {
    let bad = 0;
    for (const [n, f] of list) {
      try { await f(); console.log('PASS [' + tag + '] ' + n); }
      catch (e) { bad++; console.log('FAIL [' + tag + '] ' + n + ' :: ' + String(e && e.stack || e).slice(0, 900)); }
    }
    console.log(tag + ' ' + (list.length - bad) + '/' + list.length); process.exit(bad ? 1 : 0);
  } };
}
module.exports = { load, ai, until, sleep, suite };
