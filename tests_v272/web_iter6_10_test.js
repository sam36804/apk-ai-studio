#!/usr/bin/env node
/* 迭代6-10 前端测试：语法高亮 / 流式半截与持久化时序 / 提示词版本门与
 * 签名回退呈现 / 多 Agent Planner-Reviewer 与写串行锁 / 前端性能。
 * 方法同 run_tests.js：抽 index.html 唯一 <script> 在 vm 里配 DOM/桥桩真跑。
 * 用法: node web_iter6_10_test.js [index.html 路径]（先 assemble 再测） */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const htmlPath = process.argv[2]
  ? path.resolve(process.argv[2])
  : path.join(__dirname, '..', 'app', 'assets', 'index.html');
const html = fs.readFileSync(htmlPath, 'utf8');
const m = html.match(/<script>([\s\S]*)<\/script>/);
if (!m) { console.error('找不到 <script>'); process.exit(2); }
const src = m[1];

function makeEl(id) {
  const qs = {};
  const el = {
    id: id || '', children: [], style: {}, dataset: {}, value: '', textContent: '',
    innerHTML: '', checked: false, disabled: false, className: '', wrap: 'off',
    readOnly: false, scrollTop: 0, scrollLeft: 0, appends: 0, title: '',
    classList: { _s: new Set(),
      add(c) { this._s.add(c); }, remove(c) { this._s.delete(c); },
      toggle(c, f) { if (f === undefined) f = !this._s.has(c); f ? this._s.add(c) : this._s.delete(c); return f; },
      contains(c) { return this._s.has(c); } },
    appendChild(c) { el.appends++; el.children.push(c); return c; },
    removeChild(c) { const i = el.children.indexOf(c); if (i >= 0) el.children.splice(i, 1); return c; },
    insertAdjacentHTML(pos, v) { el.innerHTML += v; },
    querySelector(sel) { return qs[sel] || (qs[sel] = makeEl(sel)); },
    querySelectorAll() { return []; },
    addEventListener() {}, removeEventListener() {},
    setAttribute() {}, getAttribute() { return null; },
    scrollIntoView() {}, focus() {}, select() {}, click() { if (el.onclick) el.onclick(); },
    remove() { el.removed = true; },
  };
  el.style.setProperty = function () {};
  Object.defineProperty(el, 'lastChild', { get() { return el._lastChild || (el._lastChild = makeEl('last')); } });
  Object.defineProperty(el, 'lastElementChild', { get() { return el.children[el.children.length - 1] || null; } });
  return el;
}

/* env: {storage, modelQueue:[message], httpHandler(body,url,parsed)->{status,body}|'never',
 *       bridgeHandler(method,args)->string|{result,delay}, stream:true(提供 httpPostStream 手工驱动)} */
function load(env) {
  env = env || {};
  const els = {};
  const store = Object.assign({}, env.storage || {});
  const rec = { http: [], modelReqs: [], bridge: [], httpCancels: [], streamIds: [] };
  const pendingHttp = new Set(), pendingBridge = new Set();
  const sandbox = {
    console, setTimeout, clearTimeout, setInterval, clearInterval, URL, JSON, Math, Date, Promise,
    localStorage: {
      getItem: k => (k in store ? store[k] : null),
      setItem: (k, v) => { store[k] = String(v); },
      removeItem: k => { delete store[k]; },
    },
    document: {
      getElementById: id => els[id] || (els[id] = makeEl(id)),
      createElement: () => makeEl(''),
      createDocumentFragment: () => makeEl('fragment'),
      querySelectorAll: () => [], querySelector: () => makeEl('q'),
      createTextNode: t => ({ textContent: t }),
      body: makeEl('body'), documentElement: makeEl('html'),
      addEventListener() {}, removeEventListener() {},
    },
    addEventListener() {}, removeEventListener() {}, scrollTo() {},
    confirm: () => true, prompt: () => null, alert: () => {},
    navigator: {}, location: { href: 'file:///android_asset/index.html' },
  };
  sandbox.window = sandbox;
  sandbox.globalThis = sandbox;
  const bridge = {
    storageInfo: () => 'test-storage',
    deviceInfo: () => JSON.stringify({ model: 'test', android: '14', abi: 'arm64', storageFreeMB: 1024, storageTotalMB: 2048, ramFreeMB: 512, ramTotalMB: 1024 }),
    clearActiveSnapshot: () => {},
    clearActiveSnapshotIf: () => {},
    cancelAgentCalls: () => {},
    keepAlive: () => {},
    httpPost(url, headersJson, body, id) {
      rec.http.push({ url, body, id });
      let resp;
      if (env.httpHandler) resp = env.httpHandler(body, url, JSON.parse(body));
      else {
        const parsed = JSON.parse(body);
        rec.modelReqs.push(parsed);
        const msg = (env.modelQueue && env.modelQueue.length) ? env.modelQueue.shift() : { content: 'done' };
        resp = { status: 200, body: JSON.stringify({ choices: [{ message: msg, finish_reason: 'stop' }] }), headers: '{}' };
      }
      if (resp === 'never') { pendingHttp.add(id); return; }
      pendingHttp.add(id);
      setTimeout(() => {
        if (!pendingHttp.delete(id)) return;
        sandbox.__aiCallback(id, resp.status >= 200 && resp.status < 300, resp.status, resp.body, resp.headers || '{}');
      }, resp.delay || 0);
    },
    httpCancel(id) {
      rec.httpCancels.push(id);
      if (env.cancelResponds === false) return; // 手工驱动终结回调
      setTimeout(() => { if (pendingHttp.delete(id)) sandbox.__aiCallback(id, false, 0, 'cancelled', '{}'); }, 0);
    },
    callAsync(id, method, argsJson) {
      const args = JSON.parse(argsJson || '[]');
      rec.bridge.push({ id, method, args });
      let r = env.bridgeHandler ? env.bridgeHandler(method, args) : 'bridge-ok:' + method;
      let delay = 0;
      if (r && typeof r === 'object' && 'result' in r) { delay = r.delay || 0; r = r.result; }
      if (r === 'never') { pendingBridge.add(id); return; }
      pendingBridge.add(id);
      setTimeout(() => { if (pendingBridge.delete(id)) sandbox.__bridgeCallback(id, r); }, delay);
    },
    cancelCall(id) {
      setTimeout(() => { if (pendingBridge.delete(id)) sandbox.__bridgeCallback(id, 'ERROR: 已取消'); }, 0);
    },
  };
  if (env.stream) {
    bridge.httpPostStream = (url, headersJson, body, id) => {
      rec.http.push({ url, body, id }); rec.streamIds.push(id);
      if (env.streamHandler) env.streamHandler(url, body, id, sandbox);
    };
  }
  sandbox.AndroidBridge = bridge;
  vm.createContext(sandbox);
  new vm.Script(src, { filename: 'index.html<script>' }).runInContext(sandbox);
  return { sandbox, els, store, rec, bridge };
}
const sleep = ms => new Promise(r => setTimeout(r, ms));
async function waitFor(cond, ms) {
  const t0 = Date.now();
  while (Date.now() - t0 < (ms || 3000)) { if (cond()) return true; await sleep(5); }
  return cond();
}
const AI = { apkstudio_ai: JSON.stringify({ baseUrl: 'https://model.test/v1', model: 'm', key: 'k' }) };
const S = { baseUrl: 'https://model.test/v1', model: 'm', key: 'k' };

const tests = [];
function test(group, name, fn) { tests.push({ group, name, fn }); }
function assert(cond, msg) { if (!cond) throw new Error(msg || '断言失败'); }
function chatLogText(ctx) {
  const el = ctx.els.chatLog;
  return (el ? el.innerHTML : '') + '\n' +
    (el ? el.children.map(c => (c.textContent || '') + (c.innerHTML || '')).join('\n') : '');
}
function stripHl(htmlStr) {
  return htmlStr.replace(/<span class="hl-[a-z]+">/g, '').replace(/<\/span>/g, '')
    .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'").replace(/&amp;/g, '&');
}

/* ---------- 迭代6 语法高亮 ---------- */
test('iter6', '语言判定按扩展名，未知 plain 不猜', async () => {
  const { sandbox } = load();
  assert(sandbox.editorLangOf('/ws/A.smali') === 'smali');
  assert(sandbox.editorLangOf('/ws/A.java') === 'java');
  assert(sandbox.editorLangOf('/ws/res/layout/a.xml') === 'xml');
  assert(sandbox.editorLangOf('/ws/a.json') === 'json');
  assert(sandbox.editorLangOf('/ws/a.txt') === 'plain');
  assert(sandbox.editorLangOf('') === 'plain');
});
test('iter6', 'java 高亮：关键字/字符串/注释/类型且转义不变量', async () => {
  const { sandbox } = load();
  const code = 'public class A { // 注释 <b>\n  String s = "<script>&\\"x\\"";\n  int n = 42; }';
  const r = sandbox.highlightCode(code, 'java');
  assert(r.html.includes('hl-kw') && r.html.includes('hl-str') && r.html.includes('hl-com') && r.html.includes('hl-num'), r.html);
  assert(!r.html.includes('<script>'), '未转义 script: ' + r.html);
  assert(stripHl(r.html) === code, '去标签反转义 != 原文');
});
test('iter6', 'smali 高亮：指令/寄存器/类型/标签/字符串', async () => {
  const { sandbox } = load();
  const code = '.class public Lcom/example/A;\n.method public onCreate()V\n' +
    '    const-string v0, "hi <x>"\n    invoke-virtual {p0, v0}, Lcom/example/A;->go(Ljava/lang/String;)V\n' +
    '    if-eqz v0, :cond_0\n    invoke-static/range {v0 .. v2}, Lcom/example/A;->go()V\n    goto/16 :cond_0\n    :cond_0\n    return-void\n.end method';
  const r = sandbox.highlightCode(code, 'smali');
  for (const cls of ['hl-dir', 'hl-type', 'hl-op', 'hl-reg', 'hl-str', 'hl-label', 'hl-kw'])
    assert(r.html.includes(cls), '缺 ' + cls + ': ' + r.html);
  assert(stripHl(r.html) === code, '不变量破');
  assert(r.html.includes('invoke-static/range') && r.html.includes('goto/16'), 'range/goto 指令未整段高亮: ' + r.html);
});
test('iter6', 'xml 高亮：标签/属性/值/注释，文本转义', async () => {
  const { sandbox } = load();
  const code = '<!-- c -->\n<LinearLayout android:id="@+id/root" android:text="a &amp; b">\n  <TextView android:text="<hi>"/>\n</LinearLayout>';
  const r = sandbox.highlightCode(code, 'xml');
  for (const cls of ['hl-com', 'hl-tag', 'hl-attr', 'hl-str'])
    assert(r.html.includes(cls), '缺 ' + cls + ': ' + r.html);
  assert(!r.html.includes('<hi>'), '属性值未转义');
  assert(stripHl(r.html) === code, '不变量破: ' + stripHl(r.html));
});
test('iter6', 'json 高亮：key 与 string 区分、数字/布尔', async () => {
  const { sandbox } = load();
  const code = '{"name": "a<b", "n": 1.5e3, "ok": true, "x": null}';
  const r = sandbox.highlightCode(code, 'json');
  assert(r.html.includes('hl-key') && r.html.includes('hl-str') && r.html.includes('hl-num') && r.html.includes('hl-kw'), r.html);
  assert(stripHl(r.html) === code, '不变量破');
});
test('iter6', '超大文件降级 plain 并明示 capped', async () => {
  const { sandbox } = load();
  const big = 'x'.repeat(sandbox.HL_MAX_CHARS + 1);
  const r = sandbox.highlightCode(big, 'java');
  assert(r.capped === true && !r.html.includes('<span'), '未降级');
});
test('iter6', '编辑器接线：高亮层+行号+滚动同步，原文不变', async () => {
  const { sandbox, els } = load();
  sandbox.editPath = '/ws/A.java';
  const ed = sandbox.$('editor');
  ed.value = 'public class A {\n  String s = "<x>";\n}';
  sandbox.refreshEditorView();
  const hl = sandbox.$('editorHlCode').innerHTML;
  assert(hl.includes('hl-kw') && hl.includes('&lt;x&gt;') && !hl.includes('<x>'), hl);
  assert(sandbox.$('editorGutter').textContent === '1\n2\n3', '行号=' + sandbox.$('editorGutter').textContent);
  ed.scrollTop = 40; ed.scrollLeft = 7;
  sandbox.syncEditorGutter();
  assert(sandbox.$('editorHl').scrollTop === 40 && sandbox.$('editorHl').scrollLeft === 7, '高亮层未同步滚动');
  assert(sandbox.$('editorGutter').scrollTop === 40, '行号未同步滚动');
  assert(ed.value === 'public class A {\n  String s = "<x>";\n}', '原文被改');
  sandbox.fontStep(1);
  assert(sandbox.$('editorHl').style.fontSize === sandbox.$('editor').style.fontSize, '字号不同步会错位');
});
test('iter6', '打开→编辑→保存闭环不被高亮破坏', async () => {
  const writes = [];
  const { sandbox } = load({ bridgeHandler(method, args) {
    if (method === 'readFileRange') return JSON.stringify({ content: 'class A{}', next: 9, total: 9, truncated: false, offset: 0 });
    if (method === 'writeFile') { writes.push(args); return 'OK'; }
    if (method === 'listDir') return '[]';
    return 'bridge-ok:' + method;
  } });
  sandbox.wsPath = '/ws'; sandbox.curDir = '/ws';
  sandbox.openFile('/ws/A.java', false);
  assert(await waitFor(() => sandbox.editMode === 'text-full'), '未加载完 mode=' + sandbox.editMode);
  assert(sandbox.$('editorHlCode').innerHTML.includes('hl-kw'), '打开后未高亮');
  const ed = sandbox.$('editor');
  ed.value = 'class B{}';
  ed.oninput();
  assert(sandbox.editorDirty === true, 'oninput 未标 dirty（高亮接线覆盖了 markDirty？）');
  sandbox.saveFile();
  assert(await waitFor(() => writes.length === 1), '未写盘');
  assert(writes[0][0] === '/ws/A.java' && writes[0][1] === 'class B{}', '保存内容不对 ' + JSON.stringify(writes));
});

/* ---------- 迭代7 流式半截与持久化 ---------- */
test('iter7', '停止后保留已收半截并标注中断（chunk 在停止确认期到达也保留）', async () => {
  const { sandbox, store } = load({ stream: true, cancelResponds: false,
    storage: Object.assign({}, AI, { apkstudio_agent_mode: '0' }) });
  sandbox.sendChat('问题');
  const r = sandbox.activeReq;
  assert(r, '未启动请求');
  sandbox.__aiStream(r.id, 'chunk', 200, 'data: {"choices":[{"delta":{"content":"半截"}}]}\n');
  assert(r.answer === '半截', 'answer=' + r.answer);
  // 半截已节流落盘
  const saved = JSON.parse(store.apkstudio_autosave || '{}');
  assert(saved.partial && saved.partial.answer === '半截', '半截未落盘 ' + JSON.stringify(saved.partial));
  assert(typeof saved.seq === 'number' && saved.promptVersion, 'autosave 缺 seq/promptVersion');
  sandbox.stopChat();
  sandbox.__aiStream(r.id, 'chunk', 200, 'data: {"choices":[{"delta":{"content":"续"}}]}\n');
  assert(r.answer === '半截续', '停止确认期 chunk 被丢 answer=' + r.answer);
  sandbox.__aiStream(r.id, 'cancelled', 0, '');
  const last = sandbox.chatHistory[sandbox.chatHistory.length - 1];
  assert(last && last.content.includes('半截续') && last.content.includes('中途停止'), '历史未保留半截 ' + JSON.stringify(last));
  const after = JSON.parse(store.apkstudio_autosave || '{}');
  assert(after.partial === null, 'finish 后 partial 未清（迟到复活风险）');
  assert(after.seq > saved.seq, 'seq 未单调递增');
});
test('iter7', '失败时半截进历史标注中断，无半截不编造', async () => {
  const { sandbox } = load();
  const mkReq = answer => ({ id: 'x', text: 'q', answer, reasoning: '', start: Date.now(),
    el: makeEl('b'), done: false });
  const r1 = mkReq('答了一半');
  sandbox.activeReq = r1;
  sandbox.finishReq(r1, 'error', '请求失败：boom');
  let last = sandbox.chatHistory[sandbox.chatHistory.length - 1];
  assert(last.content.includes('答了一半') && last.content.includes('请求失败中断'), JSON.stringify(last));
  const n = sandbox.chatHistory.length;
  const r2 = mkReq('');
  sandbox.activeReq = r2;
  sandbox.finishReq(r2, 'error', '请求失败：boom');
  assert(sandbox.chatHistory.length === n, '无半截却编造了历史');
});
test('iter7', '恢复时半截并入历史、partial 清空、pending 同题清除', async () => {
  const autosave = JSON.stringify({ history: [], savedAt: 1, seq: 5,
    partial: { kind: 'chat', text: '原问题', answer: '半截答', at: 1 },
    current: null, wsPath: '', report: null, reportForWs: '' });
  const { sandbox, store } = load({ storage: Object.assign({}, AI, {
    apkstudio_autosave: autosave,
    apkstudio_pending_task: JSON.stringify({ kind: 'chat', text: '原问题', startedAt: 1 }),
  }) });
  assert(sandbox.chatHistory.length === 2, '历史=' + JSON.stringify(sandbox.chatHistory));
  assert(sandbox.chatHistory[1].content.includes('半截答') && sandbox.chatHistory[1].content.includes('被中断'),
    sandbox.chatHistory[1].content);
  const after = JSON.parse(store.apkstudio_autosave);
  assert(after.partial === null && after.seq === 6, 'partial 未清/seq 未递增 ' + JSON.stringify(after));
  assert(!store.apkstudio_pending_task, 'pending 同题未清（会重复提问）');
});
test('iter7', '流式在途保存会话含半截并标注', async () => {
  const { sandbox, store } = load({ stream: true, cancelResponds: false,
    storage: Object.assign({}, AI, { apkstudio_agent_mode: '0' }) });
  sandbox.sendChat('问题二');
  const r = sandbox.activeReq;
  sandbox.__aiStream(r.id, 'chunk', 200, 'data: {"choices":[{"delta":{"content":"正在答"}}]}\n');
  sandbox.saveSession();
  const ss = JSON.parse(store.apkstudio_sessions);
  assert(ss.length === 1 && ss[0].history.some(x => x.content.includes('正在答') && x.content.includes('半截')),
    JSON.stringify(ss));
  assert(ss[0].promptVersion && ss[0].promptVersion.app === sandbox.APP_VERSION, '会话未存提示词版本');
});

/* ---------- 迭代8 版本门与签名呈现 ---------- */
test('iter8', 'promptVersionStatus：current/stale/unknown 不误报', async () => {
  const { sandbox } = load();
  const cur = sandbox.currentPromptVersion();
  assert(sandbox.promptVersionStatus(cur).state === 'current');
  assert(sandbox.promptVersionStatus(null).state === 'unknown');
  assert(sandbox.promptVersionStatus({}).state === 'unknown');
  assert(sandbox.promptVersionStatus({ app: '0.0.1', cap: 'cap-0-x-1' }).state === 'stale');
  assert(sandbox.promptVersionStatus({ app: cur.app, cap: 'cap-9-ffffffff-99' }).state === 'stale',
    '能力版本变了应判过期');
  const line = sandbox.systemPromptVersionLine();
  assert(line.includes('v' + sandbox.APP_VERSION) && line.includes(cur.cap), line);
});
test('iter8', '普通聊天系统提示词带版本行', async () => {
  const { sandbox, rec } = load({ storage: Object.assign({}, AI, { apkstudio_agent_mode: '0' }),
    modelQueue: [{ content: '好' }] });
  sandbox.sendChat('你好');
  assert(await waitFor(() => rec.modelReqs.length === 1), '未发请求');
  const sys = rec.modelReqs[0].messages[0].content;
  assert(sys.includes('【工坊版本】') && sys.includes(sandbox.APP_VERSION), sys.slice(0, 120));
});
test('iter8', '载入旧会话：过期明示、当前版不打扰、未记录不误报过期', async () => {
  const cur = null;
  const mk = pv => JSON.stringify([{ title: 't', history: [{ role: 'user', content: 'hi' }, { role: 'assistant', content: 'yo' }], promptVersion: pv }]);
  let ctx = load({ storage: { apkstudio_sessions: mk({ app: '0.0.1', cap: 'cap-0-x-1', tag: 'v0.0.1/cap-0-x-1' }) } });
  ctx.sandbox.loadSession(0);
  assert(ctx.els.chatLog.innerHTML.includes('提示词版本过期'), ctx.els.chatLog.innerHTML);
  const curPv = ctx.sandbox.currentPromptVersion();
  ctx = load({ storage: { apkstudio_sessions: mk(curPv) } });
  ctx.sandbox.loadSession(0);
  assert(!ctx.els.chatLog.innerHTML.includes('过期'), '当前版误报: ' + ctx.els.chatLog.innerHTML);
  ctx = load({ storage: { apkstudio_sessions: mk(null) } });
  ctx.sandbox.loadSession(0);
  assert(ctx.els.chatLog.innerHTML.includes('未记录提示词版本') &&
    !ctx.els.chatLog.innerHTML.includes('版本过期'), ctx.els.chatLog.innerHTML);
});
test('iter8', '签名呈现：结构化 fallback/as-requested/incomplete', async () => {
  const { sandbox } = load();
  const pr = data => sandbox.parseResult(JSON.stringify(Object.assign(
    { status: 'verified', message: '打包完成\n产物路径: /ws/out/a.apk', checks: [], warnings: [] }, data)));
  let info = sandbox.packSigningInfo(pr({ signing: { requestedMode: 'custom', mode: 'debug',
    fallback: true, fallbackReason: 'keystore 密码错误', alias: 'debug', certSha256: 'AB:CD' } }), true);
  assert(info.state === 'fallback' && info.text.includes('已回退') && info.text.includes('密码错误'), info.text);
  info = sandbox.packSigningInfo(pr({ signing: { requestedMode: 'custom', mode: 'custom',
    fallback: false, alias: 'my', certSha256: 'AB:CD' } }), true);
  assert(info.state === 'as-requested' && info.text.includes('未回退'), info.text);
  info = sandbox.packSigningInfo(pr({ signing: { mode: 'custom' } }), true);
  assert(info.state === 'incomplete' && info.fallback === 'unknown' && info.text.includes('未确认'), info.text);
});
test('iter8', '签名呈现：无 signing 字段不臆造，请求自定义却测试签名标不一致', async () => {
  const { sandbox } = load();
  const pr = msg => sandbox.parseResult(JSON.stringify(
    { status: 'verified', message: msg, checks: [], warnings: [] }));
  let info = sandbox.packSigningInfo(pr('打包完成\n签名别名: debug\n测试签名与原版不同，安装前先卸载原版。'), false);
  assert(info.state === 'unconfirmed' && info.fallback === 'unknown' &&
    info.text.includes('是否回退未确认') && !info.text.includes('未回退'), info.text);
  info = sandbox.packSigningInfo(pr('打包完成\n签名别名: debug\n测试签名与原版不同。'), true);
  assert(info.state === 'mismatch' && info.text.includes('不一致') &&
    info.text.includes('不得宣称自定义签名成功'), info.text);
  info = sandbox.packSigningInfo(pr('打包完成\n签名别名: my\n已用自定义 keystore 签名。'), true);
  assert(info.state === 'unconfirmed' && info.text.includes('已用自定义'), info.text);
});

/* ---------- 迭代9 多 Agent 与写锁 ---------- */
test('iter9', '写串行锁 FIFO、幂等释放、状态可查', async () => {
  const TE = require('../app/web/task.js');
  const lock = TE.createWriteLock();
  const order = [];
  const p1 = lock.acquire('a', 'write_file').then(rel => { order.push('a-in'); return rel; });
  const rel1 = await p1;
  let bIn = false;
  const p2 = lock.acquire('b', 'pack_apk', w => order.push('b-wait:' + w.holder.label))
    .then(rel => { bIn = true; order.push('b-in'); return rel; });
  await sleep(20);
  assert(!bIn, '锁未串行，b 提前进入');
  assert(lock.state().locked && lock.state().queueLength === 1, JSON.stringify(lock.state()));
  assert(rel1() === true && rel1() === false, '释放不幂等');
  const rel2 = await p2;
  assert(bIn && order.join(',') === 'a-in,b-wait:write_file,b-in', order.join(','));
  rel2();
  assert(!lock.state().locked && lock.state().queueLength === 0);
  const rel3 = lock.tryAcquire('c', 'x');
  assert(rel3 && lock.tryAcquire('d', 'y') === null, 'tryAcquire 不对');
  rel3();
});
test('iter9', 'runToolAsync 写工具真串行（第二个的读在第一个写完之后）', async () => {
  const events = [];
  const { sandbox } = load({ bridgeHandler(method, args) {
    if (method === 'readFile') { events.push('read:' + args[0]); return 'old'; }
    if (method === 'writeFile') {
      events.push('write-start:' + args[0]);
      return { result: 'OK', delay: String(args[0]).endsWith('/a.txt') ? 40 : 0 };
    }
    if (method === 'listDir') return '[]';
    return 'bridge-ok:' + method;
  } });
  sandbox.wsPath = '/ws';
  const pa = sandbox.runToolAsync('write_file', { path: 'a.txt', content: 'x' }, null);
  const pb = sandbox.runToolAsync('write_file', { path: 'b.txt', content: 'y' }, null);
  const [ra, rb] = await Promise.all([pa, pb]);
  assert(ra === 'OK' && rb === 'OK', ra + '/' + rb);
  assert(events.join(',') === 'read:/ws/a.txt,write-start:/ws/a.txt,read:/ws/b.txt,write-start:/ws/b.txt',
    '未串行: ' + events.join(','));
  assert(sandbox.toolIsWrite('write_file') && sandbox.toolIsWrite('mcp__0__echo') &&
    !sandbox.toolIsWrite('read_file'), '写判定不对');
});
test('iter9', 'Planner→主Agent→Reviewer 独立调用、共享计划、结论入历史', async () => {
  const { sandbox, rec, store } = load({
    storage: Object.assign({}, AI, { apkstudio_multi_agent: '1' }),
    bridgeHandler(method) {
      if (method === 'snapshotBegin') return 'snap-test-1';
      if (method === 'listDir') return '[]';
      return 'bridge-ok:' + method;
    },
    modelQueue: [
      { content: '先定位再改。\n```json\n[{"title":"定位入口","tool":"dex_search","readOnly":true},{"title":"修改并打包","tool":"pack_apk"}]\n```' },
      { content: '已完成修改' },
      { content: 'verdict: pass\n工具过程与结论一致，证据足够。' },
    ],
  });
  sandbox.wsPath = '/ws';
  sandbox.sendAgent('改一下入口', S);
  assert(await waitFor(() => sandbox.agentRun === null, 5000), '多 Agent 未收尾');
  assert(rec.modelReqs.length === 3, '模型调用数=' + rec.modelReqs.length + '（应 Planner/主/Reviewer 各一次）');
  assert(!rec.modelReqs[0].tools, 'Planner 不应带 tools');
  assert(rec.modelReqs[1].tools && rec.modelReqs[1].tools.length > 0, '主 Agent 应带 tools');
  assert(!rec.modelReqs[2].tools, 'Reviewer 不应带 tools');
  assert(rec.modelReqs[0].messages[0].content.includes('Planner'), 'Planner 角色提示词缺失');
  assert(rec.modelReqs[2].messages[0].content.includes('Reviewer'), 'Reviewer 角色提示词缺失');
  assert(JSON.stringify(rec.modelReqs[1].messages).includes('Planner 独立规划'), '计划未交给主 Agent');
  const plan = sandbox.taskPlanV35();
  assert(plan && plan.steps.length === 2 && plan.steps[0].title === '定位入口',
    '共享计划未写入: ' + JSON.stringify(plan));
  const multi = sandbox.multiAgentState();
  assert(multi && multi.planner.status === 'done' && multi.reviewer.status === 'done' &&
    multi.reviewer.verdict === 'pass', 'multi 状态不对 ' + JSON.stringify(multi));
  const hist = sandbox.chatHistory.map(x => x.content).join('\n');
  assert(hist.includes('已完成修改') && hist.includes('Reviewer 审查'), '历史缺审查结论');
});
test('iter9', 'Planner 失败明示、主 Agent 继续且不宣称已规划', async () => {
  let n = 0;
  const { sandbox, els } = load({
    storage: Object.assign({}, AI, { apkstudio_multi_agent: '1', apkstudio_repair_rounds: '0' }),
    bridgeHandler: () => 'snap-test-1',
    httpHandler(body, url, parsed) {
      n++;
      if (n === 1) return { status: 500, body: 'planner boom', headers: '{}' };
      const msg = n === 2 ? { content: '主 Agent 完成' } : { content: 'verdict: issues\n缺打包验证证据。' };
      return { status: 200, body: JSON.stringify({ choices: [{ message: msg }] }), headers: '{}' };
    },
  });
  sandbox.wsPath = '/ws';
  sandbox.sendAgent('任务', S);
  assert(await waitFor(() => sandbox.agentRun === null, 5000), '未收尾');
  const logText = chatLogText({ els });
  assert(logText.includes('Planner 规划失败') && logText.includes('不宣称已规划'),
    logText.slice(-500));
  const multi = sandbox.multiAgentState();
  assert(multi.planner.status === 'failed' && multi.reviewer.verdict === 'issues', JSON.stringify(multi));
});
test('iter9', 'Reviewer 失败明示未审查，不冒充通过', async () => {
  let n = 0;
  const { sandbox } = load({
    storage: Object.assign({}, AI, { apkstudio_multi_agent: '1', apkstudio_repair_rounds: '0' }),
    bridgeHandler: () => 'snap-test-1',
    httpHandler() {
      n++;
      if (n === 3) return { status: 500, body: 'reviewer boom', headers: '{}' };
      const msg = n === 1 ? { content: '计划\n```json\n[{"title":"做"}]\n```' } : { content: '做完了' };
      return { status: 200, body: JSON.stringify({ choices: [{ message: msg }] }), headers: '{}' };
    },
  });
  sandbox.wsPath = '/ws';
  sandbox.sendAgent('任务', S);
  assert(await waitFor(() => sandbox.agentRun === null, 5000), '未收尾');
  const hist = sandbox.chatHistory.map(x => x.content).join('\n');
  assert(hist.includes('Reviewer 未完成审查') && hist.includes('不宣称已审查'), hist);
  assert(sandbox.multiAgentState().reviewer.status === 'failed');
});
test('iter9', '角色模型走指定 profile；profile 失效明示不静默换模型', async () => {
  const profiles = JSON.stringify([{ name: '规划模型', baseUrl: 'https://planner.test/v1', model: 'planner-m', key: 'k2' }]);
  let ctx = load({
    storage: Object.assign({}, AI, { apkstudio_multi_agent: '1',
      apkstudio_profiles: profiles, apkstudio_role_planner_profile: '规划模型' }),
    bridgeHandler: () => 'snap-test-1',
    modelQueue: [
      { content: '计划\n```json\n[{"title":"做"}]\n```' },
      { content: '做完了' },
      { content: 'verdict: pass\n好' },
    ],
  });
  ctx.sandbox.wsPath = '/ws';
  ctx.sandbox.sendAgent('任务', S);
  assert(await waitFor(() => ctx.sandbox.agentRun === null, 5000), '未收尾');
  assert(ctx.rec.http[0].url.includes('planner.test'), 'Planner 未走指定 profile: ' + ctx.rec.http[0].url);
  assert(JSON.parse(ctx.rec.http[0].body).model === 'planner-m', 'Planner 模型不对');
  assert(JSON.parse(ctx.rec.http[1].body).model === 'm', '主 Agent 模型被串改');

  ctx = load({
    storage: Object.assign({}, AI, { apkstudio_multi_agent: '1',
      apkstudio_role_planner_profile: '已删的配置' }),
    bridgeHandler: () => 'snap-test-1',
    modelQueue: [{ content: '主 Agent 完成' }, { content: 'verdict: pass\n好' }],
  });
  ctx.sandbox.wsPath = '/ws';
  ctx.sandbox.sendAgent('任务', S);
  assert(await waitFor(() => ctx.sandbox.agentRun === null, 5000), '未收尾2');
  assert(chatLogText(ctx).includes('未静默换模型'), chatLogText(ctx).slice(-500));
  assert(ctx.rec.modelReqs.length === 2, '失效 profile 不应发出 Planner 请求，实际 ' + ctx.rec.modelReqs.length);
});

/* ---------- 迭代10 性能 ---------- */
test('iter10', '应用索引缓存只建一次、过滤正确', async () => {
  const { sandbox } = load();
  sandbox.apps = Array.from({ length: 1000 }, (_, i) => ({ name: 'App' + i, pkg: 'com.x.a' + i, path: '/a' + i + '.apk' }));
  const before = sandbox._appsIndexBuilds;
  let list = sandbox.filterApps('app999');
  assert(list.length === 1 && list[0].i === 999, JSON.stringify(list));
  sandbox.filterApps('com.x.a12');
  sandbox.renderApps();
  assert(sandbox._appsIndexBuilds === before + 1,
    '索引重建次数=' + (sandbox._appsIndexBuilds - before) + '（应只建一次）');
  sandbox.apps = sandbox.apps.slice(0, 10); // 换数组引用应重建
  sandbox.filterApps('');
  assert(sandbox._appsIndexBuilds === before + 2, '换表未重建索引');
});
test('iter10', '流式渲染节流：高频 renderReq 合并 md 渲染且不丢最终文本', async () => {
  const { sandbox } = load();
  const el = makeEl('b');
  const ansEl = el.querySelector('.chat-answer');
  let sets = 0, val = '';
  Object.defineProperty(ansEl, 'innerHTML', {
    get() { return val; }, set(v) { sets++; val = v; } });
  const r = { answer: 'a', reasoning: '', start: Date.now(), el, done: false };
  sandbox.renderReq(r);
  for (let i = 0; i < 30; i++) { r.answer += 'x'; sandbox.renderReq(r); }
  assert(sets <= 2, 'md 渲染次数=' + sets + '（未节流）');
  await sleep(220);
  assert(val.includes(r.answer), '节流后最终文本未渲染: ' + val);
  r.done = true; r.end = Date.now(); r.doneLabel = '✅';
  r.answer = '最终文本';
  sandbox.renderReq(r);
  assert(val.includes('最终文本'), 'done 未立即渲染');
});
test('iter10', '文件列表 fragment 单次挂载且截断明示', async () => {
  const files = Array.from({ length: 600 }, (_, i) => ({ name: 'f' + i + '.txt', path: '/ws/f' + i + '.txt', dir: false, size: 1, mtime: 0 }));
  const { sandbox, els } = load({ bridgeHandler(method) {
    if (method === 'listDir') return JSON.stringify(files);
    return 'bridge-ok:' + method;
  } });
  sandbox.wsPath = '/ws'; sandbox.curDir = '/ws';
  sandbox.renderFiles();
  assert(await waitFor(() => els.fileList && els.fileList.appends >= 1), '未渲染');
  assert(els.fileList.appends === 1, 'fileList append 次数=' + els.fileList.appends + '（应 fragment 一次）');
  assert(els.fileList.innerHTML.includes('只显示前 500'), '截断未明示');
  const frag = els.fileList.children[0];
  assert(frag.children.length === 500, 'fragment 行数=' + frag.children.length);
});

(async () => {
  console.log('目标: ' + htmlPath);
  let pass = 0, fail = 0;
  for (const t of tests) {
    try {
      await Promise.race([t.fn(), sleep(8000).then(() => { throw new Error('测试超时 8s'); })]);
      pass++; console.log('PASS [' + t.group + '] ' + t.name);
    } catch (e) {
      fail++; console.log('FAIL [' + t.group + '] ' + t.name + ' :: ' + (e && e.message || e));
    }
    await sleep(10);
  }
  console.log('----');
  console.log('web_iter6_10: ' + pass + ' pass / ' + fail + ' fail / ' + tests.length + ' 项');
  process.exit(fail ? 1 : 0);
})();
