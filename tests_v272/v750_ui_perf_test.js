#!/usr/bin/env node
/* v7.5.0 UI/性能改版回归：入口清单不丢、桥契约不变、缺陷回归、增量渲染、MCP 状态。
 * 清单基线 v750_ui_inventory.json 取自改版前 main（4c265f9）。真跑产物脚本，不复制逻辑。 */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');
const ROOT = path.join(__dirname, '..');
const read = f => fs.readFileSync(path.join(ROOT, f), 'utf8');
const html = read('app/assets/index.html');
const tpl = read('app/web/index.tpl.html');
const src = html.match(/<script>([\s\S]*)<\/script>/)[1];
const inv = JSON.parse(read('tests_v272/v750_ui_inventory.json'));
const sleep = ms => new Promise(r => setTimeout(r, ms));
async function until(f) { for (let i = 0; i < 300; i++) { if (f()) return true; await sleep(5); } return false; }

function makeEl(id) {
  const cls = new Set(), kids = {};
  return {
    id, children: [], style: { setProperty() {} }, dataset: {}, attrs: {}, value: '', textContent: '', innerHTML: '', checked: false, className: '',
    classList: { add: c => cls.add(c), remove: c => cls.delete(c), contains: c => cls.has(c), toggle(c, f) { if (f === undefined) f = !cls.has(c); f ? cls.add(c) : cls.delete(c); return f; } },
    appendChild(c) { this.children.push(...(c.frag ? c.children : [c])); return c; },
    removeChild(c) { this.children = this.children.filter(x => x !== c); },
    insertAdjacentHTML(p, v) { this.innerHTML += v; },
    querySelector(q) { return kids[q] || (kids[q] = makeEl('')); }, querySelectorAll: () => [makeEl(''), makeEl('')],
    closest: () => null, setAttribute(k, v) { this.attrs[k] = v; }, getAttribute(k) { return this.attrs[k]; },
    addEventListener() {}, removeEventListener() {}, scrollIntoView() {}, focus() {}, setSelectionRange() {},
  };
}
function load(opt = {}) {
  const els = {}, store = { ...(opt.storage || {}) }, calls = [], observers = [];
  const bridge = {
    storageInfo: () => '/ws', isPersonalBuild: () => opt.personal !== false,
    callAsyncMode(id, m, a) {
      calls.push(m);
      const r = opt.bridge && opt.bridge(m, JSON.parse(a));
      setTimeout(() => sb.__bridgeCallback(id, r === undefined ? (m === 'rootCheck' ? (opt.root || '可用') : '[]') : r), 0);
    },
    ...(opt.sync || {}),
  };
  const sb = {
    console, setTimeout, clearTimeout, setInterval, clearInterval, URL, scrollTo() {}, addEventListener() {}, removeEventListener() {},
    localStorage: { getItem: k => (k in store ? store[k] : null), setItem: (k, v) => { store[k] = String(v); }, removeItem: k => { delete store[k]; } },
    document: {
      getElementById: id => els[id] || (els[id] = makeEl(id)), createElement: () => makeEl(''), createTextNode: t => ({ textContent: t }),
      createDocumentFragment: () => Object.assign(makeEl(''), { frag: true }), querySelectorAll: () => [], querySelector: () => makeEl(''),
      body: makeEl('body'), documentElement: makeEl('html'), addEventListener() {}, hidden: false,
    },
    confirm: () => true, alert() {}, prompt: () => null, navigator: {}, location: { href: '' },
    AndroidBridge: opt.noBridge ? undefined : bridge,
  };
  if (opt.dark !== undefined) sb.matchMedia = () => ({ matches: opt.dark, addEventListener() {} });
  if (opt.io) sb.IntersectionObserver = class { constructor(cb) { this.cb = cb; observers.push(this); } observe() {} unobserve() {} disconnect() { this.off = true; } fire() { this.cb([{ isIntersecting: true }]); } };
  sb.window = sb; sb.globalThis = sb;
  vm.createContext(sb);
  vm.runInContext(src, sb);
  return { sb, els, store, calls, observers, $: id => sb.document.getElementById(id) };
}
const ranges = files => (m, a) => {
  if (m === 'writeFile') { files[a[0]] = a[1]; return 'OK'; }
  if (m !== 'readFileRange') return undefined;
  const t = files[a[0]], c = t.slice(a[1], a[1] + a[2]), next = a[1] + c.length;
  return JSON.stringify({ content: c, offset: a[1], total: t.length, next, truncated: next < t.length });
};
async function openAll(c, p) {
  c.sb.openFile(p, false);
  assert(await until(() => /^text/.test(c.sb.editMode) && !c.sb.editLoading), '未打开');
  if (c.sb.editMode === 'text-partial') { c.sb.loadAllFile(); assert(await until(() => c.sb.editMode === 'text-full'), '未加载完'); }
}
/* textarea 会归一换行，桩里手工模拟 */
const edit = (c, f) => { const e = c.$('editor'); e.value = f(e.value.replace(/\r\n?/g, '\n')); e.oninput(); };

const tests = [];
const test = (n, f) => tests.push([n, f]);

test('入口清单：18 页、元素 ID、onclick/onchange 一个不少', () => {
  const debounced = { 'oninput=renderLog()': "debounced('log',renderLog)", 'oninput=lsposedRender()': "debounced('lp',lsposedRender)",
    'oninput=smaliEditorSync()': "debounced('smali',smaliEditorSync,200)", 'onscroll=syncEditorGutter()': 'syncEditorScroll()' };
  const miss = [];
  inv.pages.concat(inv.ids).forEach(i => { if (!tpl.includes(`id="${i}"`)) miss.push('#' + i); });
  inv.handlers.forEach(h => { const k = h.indexOf('='), v = debounced[h] || h.slice(k + 1); if (!tpl.includes(`${h.slice(0, k)}="${v}"`)) miss.push(h); });
  assert.deepStrictEqual(miss, []);
});
test('ID 不重复，图标引用都在同一套 sprite 内', () => {
  const ids = [...tpl.matchAll(/\bid="([^"]+)"/g)].map(m => m[1]);
  assert.strictEqual(new Set(ids).size, ids.length);
  const used = [...tpl.matchAll(/href="#(i-[a-z0-9]+)"/g)].map(m => m[1]).concat([...src.matchAll(/icon\('([a-z0-9]+)'\)/g)].map(m => 'i-' + m[1]));
  used.forEach(u => assert(ids.includes(u), '缺图标 ' + u));
});
test('所有内联事件指向真实存在的函数', () => {
  const { sb } = load();
  const names = new Set();
  [...tpl.matchAll(/\bon[a-z]+="([^"]*)"/g)].forEach(m => [...m[1].replace(/'[^']*'/g, '').matchAll(/(?<![.\w])([A-Za-z_]\w*)\(/g)].forEach(x => names.add(x[1])));
  inv.jsHandlers.forEach(n => names.add(n));
  names.forEach(n => assert.strictEqual(typeof sb[n], 'function', n + ' 不是函数'));
});
test('JS↔Java 桥方法与 69 个旧工具名未改，新增 1 个', () => {
  const dir = path.join(ROOT, 'app/src/com/lvmancang/apkaistudio');
  const java = fs.readdirSync(dir).map(f => fs.readFileSync(path.join(dir, f), 'utf8')).join('');
  inv.bridge.forEach(b => assert(new RegExp('public\\s+[\\w<>\\[\\]. ]+\\s' + b + '\\s*\\(').test(java), '桥缺 ' + b));
  const names = [...load().sb.AGENT_TOOLS_V26].map(t => t.function.name);
  inv.tools.forEach(t => assert(names.includes(t), '工具缺 ' + t));
  assert.strictEqual(names.length, 70);
});
test('主题：未手动选过跟随系统，手动选择优先', () => {
  const dark = c => c.sb.document.body.classList.contains('dark');
  assert(dark(load({ dark: true }))); assert(!dark(load({ dark: false })));
  assert(!dark(load({ dark: true, storage: { apkstudio_theme: 'light' } })));
});
test('编辑保存保留 CRLF/混合换行，只有改动段用主导换行', async () => {
  const files = { '/w/a.txt': 'a=1\r\nb=2\r\nc=3\nd=4\r\n' };
  const c = load({ bridge: ranges(files) });
  await openAll(c, '/w/a.txt'); edit(c, v => v.replace('b=2', 'b=2\nnew')); c.sb.saveFile();
  assert(await until(() => files['/w/a.txt'].includes('new')));
  assert.strictEqual(files['/w/a.txt'], 'a=1\r\nb=2\r\nnew\r\nc=3\nd=4\r\n');
});
test('CRLF 大文件分段加载后保存：不误报外部修改且逐字一致', async () => {
  const files = { '/w/b.txt': 'key=value\r\n'.repeat(20000) }, orig = files['/w/b.txt'];
  const c = load({ bridge: ranges(files) }); let asked = '';
  c.sb.confirm = m => { asked += m; return true; };
  await openAll(c, '/w/b.txt'); edit(c, v => v + 'end'); c.sb.saveFile();
  assert(await until(() => files['/w/b.txt'] !== orig));
  assert.strictEqual(files['/w/b.txt'], orig + 'end'); assert.strictEqual(asked, '');
});
test('restoreEol 随机编辑不损坏原文', () => {
  const { sb } = load(), pick = a => a[Math.floor(Math.random() * a.length)];
  for (let i = 0; i < 2000; i++) {
    const base = Array.from({ length: 12 }, () => pick(['a', 'b', '\r\n', '\n', '\r'])).join('');
    const lf = base.replace(/\r\n?/g, '\n'), at = Math.floor(Math.random() * (lf.length + 1)), del = pick([0, 0, 1, 3]);
    const edited = lf.slice(0, at) + pick(['', 'X', '\n', 'Y\nZ']) + lf.slice(at + del);
    assert.strictEqual(sb.restoreEol(base, edited).replace(/\r\n?/g, '\n'), edited, JSON.stringify([base, edited]));
    assert.strictEqual(sb.restoreEol(base, lf), base);
  }
});
test('加载全部只写一次编辑器（不逐段全文重排）', async () => {
  const c = load({ bridge: ranges({ '/w/c.txt': 'x\n'.repeat(400000) }) }); let renders = 0;
  c.sb.openFile('/w/c.txt', false); assert(await until(() => c.sb.editMode === 'text-partial' && !c.sb.editLoading));
  const o = c.sb.refreshEditorView; c.sb.refreshEditorView = () => { renders++; o(); };
  c.sb.loadAllFile(); assert(await until(() => c.sb.editMode === 'text-full'));
  assert.strictEqual(renders, 1); assert.strictEqual(c.$('editor').value.length, 800000);
});
test('增量渲染：首屏一页，触发后续页直到全部，刷新不回缩', () => {
  const c = load({ io: true }), host = c.$('t'), items = Array.from({ length: 95 }, (_, i) => i);
  const rows = () => host.children.filter(x => x.row).length, build = () => Object.assign(makeEl(''), { row: true });
  const draw = () => { host.children = []; c.sb.renderIncremental(host, items, build, '', 's'); };
  draw(); assert.strictEqual(rows(), 40);
  c.observers.at(-1).fire(); assert.strictEqual(rows(), 80);
  draw(); assert.strictEqual(rows(), 80, '重渲染回缩');
  c.observers.at(-1).fire(); assert.strictEqual(rows(), 95); assert(c.observers.at(-1).off, '观察者未释放');
});
test('抓包候选：增量渲染，序号指向正确条目，空态明示', () => {
  const c = load({ io: true }), el = c.$('capCandidates');
  c.sb.capState.imp = { candidates: Array.from({ length: 90 }, (_, i) => ({ host: 'h' + i, category: 'ad', categoryLabel: '疑似广告', count: 1, entryCount: 1 })) };
  c.sb.renderCapCandidates(); assert.strictEqual(el.children.filter(x => x.className === 'item').length, 40);
  c.observers.at(-1).fire(); const r = el.children.filter(x => x.className === 'item')[57];
  assert(/h57</.test(r.innerHTML) && /capSelect\(57\)/.test(r.innerHTML)); c.sb.capSelect(57); assert.strictEqual(c.sb.capState.host, 'h57');
  c.sb.capState.imp = null; c.sb.renderCapCandidates(); assert(/无候选/.test(el.innerHTML));
});
test('应用列表：桥截断改分页取全；失败显示错误态不冒充空', async () => {
  const all = Array.from({ length: 250 }, (_, i) => ({ name: 'n' + i, pkg: 'p' + i }));
  let fail = false;
  const c = load({ bridge: (m, a) => m === 'listApps' ? (fail ? 'ERROR: x' : JSON.stringify(all.slice(0, 90).concat({ _truncatedForWebView: true })))
    : m === 'listAppsPage' ? JSON.stringify({ apps: all.slice(a[1], a[1] + 100), ...(a[1] + 100 < 250 ? { nextOffset: a[1] + 100 } : {}) }) : undefined });
  assert(await until(() => c.sb.apps.length === 250), '取到 ' + c.sb.apps.length);
  fail = true; c.sb.apps = []; await new Promise(r => c.sb.refreshAppsAsync(r));
  assert(/读取失败/.test(c.sb.appsStateHtml()) && /重试/.test(c.sb.appsStateHtml()));
});
test('抓包按路径导入完整读取，不走会被删条目的 readFile', async () => {
  const doc = JSON.stringify({ entries: Array.from({ length: 5000 }, (_, i) => 'https://a/' + i + 'x'.repeat(40)) }); let sent = '';
  const f = ranges({ '/c.json': doc });
  const c = load({ bridge: (m, a) => m === 'captureImport' ? (sent = a[0], '{"candidates":[]}') : f(m, a) });
  c.$('capPath').value = '/c.json'; c.sb.captureImportFromPath();
  assert(await until(() => sent)); assert.strictEqual(sent, doc); assert(!c.calls.includes('readFile'));
});
test('远程切换工作区：Agent 运行/编辑未保存时拒绝，不动现场', async () => {
  const c = load({ bridge: m => m === 'listProjects' ? '[{"name":"b","path":"/ws/b"}]' : undefined });
  c.sb.wsPath = '/ws/a'; c.sb.agentRun = { text: 't' };
  assert(/^ERROR/.test(await c.sb.mcpRemoteExtraCall('workshop_select_workspace', { path: '/ws/b' }))); assert.strictEqual(c.sb.wsPath, '/ws/a');
  c.sb.agentRun = null; c.sb.editorDirty = true;
  assert(/未保存/.test(await c.sb.mcpRemoteExtraCall('workshop_select_workspace', { path: '/ws/b' }))); assert.strictEqual(c.sb.wsPath, '/ws/a');
});
test('MCP isError：正文字样不误判，命令退出码/未知工具/结构化失败算错', () => {
  const e = load().sb.mcpToolIsError;
  assert.strictEqual(e('[read_file]\n[exit=1]\n[状态: failed] x', 'read_file'), false);
  assert.strictEqual(e('ERROR: 不存在', 'read_file'), true);
  assert.strictEqual(e('log [exit=1]\n[exit=0]\n[cwd=/]', 'run_command'), false);
  assert.strictEqual(e('ok\n[exit=2]\n[cwd=/]', 'run_command'), true);
  assert.strictEqual(e('ERROR: 未知工具 x，未执行', 'x'), true);
});
test('MCP 总开关：关/开/异常/未运行四态，关闭时无状态定时器', () => {
  const st = { enabled: false, running: false, status: '已关闭' };
  const c = load({ sync: { mcpRemoteGet: () => JSON.stringify(st), mcpRemoteSetEnabled(w) { st.enabled = st.running = w; st.status = w ? '远程中继轮询中' : '已关闭'; return JSON.stringify(st); } } });
  const b = c.$('mcpRemoteToggleBtn'), s = () => b.attrs['data-state'];
  c.sb.switchPage('mcp'); assert.strictEqual(s(), 'off'); assert.strictEqual(c.sb._mcpWatchTimer, null);
  c.$('page-mcp').classList.add('on'); c.sb.mcpRemoteToggle(); assert.strictEqual(s(), 'on'); assert(c.sb._mcpWatchTimer);
  assert(/轮询中/.test(c.$('mcpToolEntryState').textContent));
  st.status = '轮询失败（连续 3 次）：timeout'; c.sb.mcpRemoteRefresh(); assert.strictEqual(s(), 'error'); assert(!/轮询中/.test(b.textContent));
  st.running = false; c.sb.mcpRemoteRefresh(); assert.strictEqual(s(), 'idle');
  c.sb.mcpRemoteToggle(); assert.strictEqual(s(), 'off'); assert.strictEqual(c.sb._mcpWatchTimer, null);
});
test('数据隔离：项目记忆草稿按工作区分开，刷新不丢、不串区', () => {
  const c = load(), box = c.$('projectMemoryInput'), go = w => { c.sb.wsPath = w; c.sb.loadProjectMemoryUi(); };
  go('/ws/a'); box.value = 'A 草稿'; go('/ws/a'); assert.strictEqual(box.value, 'A 草稿');
  go('/ws/b'); assert.strictEqual(box.value, ''); box.value = 'B'; c.sb.saveProjectMemory();
  go('/ws/a'); assert.strictEqual(box.value, 'A 草稿'); go('/ws/b'); assert.strictEqual(box.value, 'B');
});
test('结构化失败不当成功：smali 回贴 failed 不刷新/不标已修改', async () => {
  const c = load({ bridge: m => m === 'smaliPatch' ? '{"status":"failed","message":"寄存器不足"}' : undefined }); let stale = 0;
  c.sb.markEditorStale = () => stale++; c.sb.wsPath = '/ws/a';
  c.sb.smaliEditTarget = { ws: '/ws/a', owner: 'La;', name: 'm', signature: '()V', dexName: '', gen: c.sb.smaliGen };
  await c.sb.smaliPatchUi(); assert.strictEqual(stale, 0); assert(/failed/.test(c.$('smaliResult').textContent));
});
test('会话达上限/删除会话与模型配置前先确认', () => {
  const ss = Array.from({ length: 20 }, (_, i) => ({ title: 's' + i, history: [{ role: 'user', content: 'q' }] }));
  const c = load({ storage: { apkstudio_sessions: JSON.stringify(ss), apkstudio_profiles: '[{"name":"m","key":"k"}]' } });
  c.sb.confirm = () => false; c.sb.chatHistory = [{ role: 'user', content: 'n' }];
  c.sb.saveSession(); c.sb.delSession(0); c.sb.delProfile(0);
  assert.strictEqual(JSON.parse(c.store.apkstudio_sessions).length, 20); assert.strictEqual(JSON.parse(c.store.apkstudio_profiles).length, 1);
});
test('工具超时单一来源；设置显示值=生效值', () => { const { sb } = load(); assert.strictEqual(sb.agentModeCfg().toolTimeoutSec, sb.toolTimeoutSec()); });
test('双身份 UI：root 可用/不可用、个人版/公开版口径分别如实显示', async () => {
  for (const root of ['可用', '不可用（su 被拒绝）']) { const c = load({ root }); assert(await until(() => c.$('rootStatus').textContent === 'root: ' + root), c.$('rootStatus').textContent); }
  const note = p => { const c = load({ personal: p }); c.sb.capModeNote(); return [c.sb.capLockedMode(), c.$('capModeNote').textContent]; };
  const a = note(true), b = note(false);
  assert.strictEqual(a[0], 'personal'); assert.strictEqual(b[0], 'public'); assert.notStrictEqual(a[1], b[1]); assert(/脱敏/.test(b[1]));
});

(async () => {
  let fail = 0;
  for (const [n, f] of tests) {
    try { await f(); console.log('PASS [v750-ui] ' + n); } catch (e) { fail++; console.log('FAIL [v750-ui] ' + n + ' :: ' + String(e && e.message || e).slice(0, 400)); }
  }
  console.log(`v750_ui_perf ${tests.length - fail}/${tests.length}`);
  process.exit(fail ? 1 : 0);
})();
