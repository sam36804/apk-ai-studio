#!/usr/bin/env node
/* v4.2.2 前端残留回归：引号同口径/停止宽限假确认 fallback/恢复串话模式/
 * Planner dependsOn 字符串拒绝与 readOnly 按工具规格/信封截断/
 * Scheduler 上限计 running/Reviewer 不覆盖主答/旧长路径键/
 * 版本门哈希含多 Agent 与 workMode。
 * 直接拼 app/web 源码（core->task->chat->agent->loop，同 assemble 顺序），
 * 不依赖 app/assets/index.html 是否已重新拼装。
 * 用法: node tests_v272/v422_frontend_test.js */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const WEB = path.join(__dirname, '..', 'app', 'web');
const src = ['core.js', 'task.js', 'policy.js', 'request.js', 'chat.js', 'agent.js', 'closedloop.js', 'delivery.js', 'longtask.js', 'loop.js']
  .map(f => fs.readFileSync(path.join(WEB, f), 'utf8')).join('\n');

function makeEl(id) {
  const qs = {};
  const el = {
    id: id || '', children: [], style: {}, dataset: {}, value: '', textContent: '',
    innerHTML: '', checked: false, disabled: false, className: '', wrap: 'off',
    readOnly: false, scrollTop: 0, scrollLeft: 0, title: '',
    classList: { _s: new Set(),
      add(c) { this._s.add(c); }, remove(c) { this._s.delete(c); },
      toggle(c, f) { if (f === undefined) f = !this._s.has(c); f ? this._s.add(c) : this._s.delete(c); return f; },
      contains(c) { return this._s.has(c); } },
    appendChild(c) { el.children.push(c); return c; },
    removeChild(c) { const i = el.children.indexOf(c); if (i >= 0) el.children.splice(i, 1); return c; },
    insertAdjacentHTML(pos, v) { el.innerHTML += v; },
    querySelector(sel) { return qs[sel] || (qs[sel] = makeEl(sel)); },
    querySelectorAll() { return []; },
    addEventListener(ev, fn) { (el._listeners = el._listeners || {})[ev] = fn; }, removeEventListener() {},
    setAttribute() {}, getAttribute() { return null; },
    scrollIntoView() {}, focus() {}, select() {}, click() { if (el.onclick) el.onclick(); },
    remove() { el.removed = true; },
  };
  el.style.setProperty = function () {};
  Object.defineProperty(el, 'lastChild', { get() { return el._lastChild || (el._lastChild = makeEl('last')); } });
  Object.defineProperty(el, 'lastElementChild', { get() { return el.children[el.children.length - 1] || null; } });
  return el;
}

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
      setItem: (k, v) => {
        if (env.failSet && env.failSet(k, String(v))) throw new Error('QuotaExceeded');
        store[k] = String(v);
      },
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
    confirm: env.confirm || (() => true), prompt: () => null, alert: () => {},
    navigator: {}, location: { href: 'file:///android_asset/index.html' },
  };
  sandbox.window = sandbox;
  sandbox.globalThis = sandbox;
  const bridge = {
    storageInfo: () => 'test-storage',
    deviceInfo: () => JSON.stringify({ model: 'test', android: '14', abi: 'arm64', storageFreeMB: 1024, storageTotalMB: 2048, ramFreeMB: 512, ramTotalMB: 1024 }),
    clearActiveSnapshot: () => {}, clearActiveSnapshotIf: () => {},
    cancelAgentCalls: () => {}, keepAlive: () => {},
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
      if (env.cancelResponds === false) return;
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
      if (env.bridgeCancelResponds === false) return; /* Java 永不回调 */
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
  new vm.Script(src, { filename: 'web-bundle.js' }).runInContext(sandbox);
  return { sandbox, els, store, rec, bridge };
}
const sleep = ms => new Promise(r => setTimeout(r, ms));
async function waitFor(cond, ms) {
  const t0 = Date.now();
  while (Date.now() - t0 < (ms || 3000)) { if (cond()) return true; await sleep(5); }
  return cond();
}
const AI = { apkstudio_ai: JSON.stringify({ baseUrl: 'https://model.test/v1', model: 'm', key: 'k' }) };
const tests = [];
function test(name, fn) { tests.push({ name, fn }); }
function assert(cond, msg) { if (!cond) throw new Error(msg || '断言失败'); }
function chatLogText(ctx) {
  const el = ctx.els.chatLog;
  return (el ? el.innerHTML : '') + '\n' +
    (el ? el.children.map(c => (c.textContent || '') + (c.innerHTML || '')).join('\n') : '');
}

/* ---------- 引号同口径 ---------- */
test('引号/重定向与 Java 同口径：无空格重定向拦、引号内放行、cp -t 临时目录放行', async () => {
  const { sandbox } = load({ storage: AI });
  const ws = '/sdcard/APK工坊/com.a';
  for (const c of [
    'echo hi>' + ws + '/x.txt',
    'echo hi>>' + ws + '/x.txt',
    'echo hi >"' + ws + '/x.txt"',
    "echo hi >'" + ws + "/x.txt'",
    'exec 3<>' + ws + '/x.txt',
    'echo hi >| ' + ws + '/x.txt',
    'cp -t ' + ws + ' /data/local/tmp/x.txt',
    'cp --target-directory=' + ws + ' /data/local/tmp/x.txt',
  ]) assert(sandbox.injectShellBlockReason(c, ws), '应拦截: ' + c);
  for (const c of [
    'echo hi>/dev/null',
    'grep x file 2>/dev/null',
    'echo hi >&2',
    "echo 'a>b'",
    'grep -r "a>b" ' + ws,
    'cp -t /data/local/tmp ' + ws + '/classes.dex',
    'cp --target-directory=/data/local/tmp ' + ws + '/classes.dex',
    'cp -t/data/local/tmp ' + ws + '/classes.dex',
    'rsync -t ' + ws + '/classes.dex /data/local/tmp/',
  ]) assert(sandbox.injectShellBlockReason(c, ws) === '',
    '应放行: ' + c + ' 原因=' + sandbox.injectShellBlockReason(c, ws));
});

/* ---------- 停止宽限/假确认/fallback ---------- */
test('bridge 取消宽限收尾：修改类进未确认闸门、只读不进闸门', async () => {
  const ctx = load({ storage: AI, bridgeHandler: () => 'never', bridgeCancelResponds: false });
  const { sandbox } = ctx;
  const run = { stopped: false, pendingBridge: {} };
  const p = sandbox.bridgeCall('runShellTimeout', ['sleep 99', '', 60], run,
    { timeoutSec: 60, graceSec: 0.03 });
  sandbox.cancelBridgeByOwner(run);
  const r = await Promise.race([p, sleep(1500).then(() => null)]);
  assert(r && /未确认/.test(r), 'bridge 取消无宽限收尾: ' + r);
  assert(sandbox.stopGateBlocked, '修改类取消未确认未进闸门');

  const ctx2 = load({ storage: AI, bridgeHandler: () => 'never', bridgeCancelResponds: false });
  const p2 = ctx2.sandbox.bridgeCall('listApps', [], null,
    { timeoutSec: 60, graceSec: 0.03 });
  Object.values(ctx2.sandbox.bridgeCancels).forEach(e => e.cancel());
  const r2 = await Promise.race([p2, sleep(1500).then(() => null)]);
  assert(r2 && /未确认/.test(r2), '只读 bridge 取消无宽限收尾: ' + r2);
  assert(!ctx2.sandbox.stopGateBlocked, '只读取消误进未确认闸门');
});
test('流式看门狗宽限收尾不永久 busy、不 fallback 再发', async () => {
  const ctx = load({ storage: Object.assign({}, AI,
      { apkstudio_agent_mode: '0', apkstudio_http_timeout: '10' }),
    stream: true, cancelResponds: false });
  const { sandbox, rec } = ctx;
  sandbox.HTTP_GRACE_MS = 30;
  sandbox.sendChat('问题');
  const r = sandbox.activeReq;
  assert(r, '未启动');
  r.lastChunkAt = Date.now() - 200000; /* 看门狗下一拍触发 */
  assert(await waitFor(() => !sandbox.activeReq, 4000), '看门狗取消后永久 busy');
  assert(rec.http.length === 1, '看门狗后 fallback 再发请求 http=' + rec.http.length);
  assert(/未确认/.test(r.doneLabel + r.answer),
    '看门狗宽限假确认文案: ' + r.doneLabel + '/' + r.answer);
});
test('停止后 cancelled 回调不 fallback 再发请求', async () => {
  let streamId = '';
  const ctx = load({ storage: Object.assign({}, AI, { apkstudio_agent_mode: '0' }),
    stream: true, cancelResponds: false,
    streamHandler(url, body, id) { streamId = id; } });
  const { sandbox, rec } = ctx;
  sandbox.sendChat('问题');
  sandbox.activeReq.watchdogFired = true; /* 看门狗已触发、用户随后停止 */
  sandbox.stopChat();
  sandbox.__aiStream(streamId, 'cancelled', 0, '');
  await sleep(30);
  assert(rec.http.length === 1, '停止后 fallback 再发 http=' + rec.http.length);
  assert(!sandbox.activeReq, '停止后仍 busy');
});
test('宽限收尾文案不假确认：HTTP body 与 Agent 结论', async () => {
  const ctx = load({ storage: AI, cancelResponds: false,
    httpHandler: () => 'never' });
  ctx.sandbox.HTTP_GRACE_MS = 30;
  let cancelFn = null;
  const p = ctx.sandbox.httpPostTracked('https://x.test/v1', {}, '{}',
    { registerCancel: fn => { cancelFn = fn; } });
  cancelFn();
  const r = await p;
  assert(r.unconfirmed && /未确认/.test(r.body) && !/^已取消/.test(r.body),
    '宽限 body 假确认: ' + r.body);

  const ctx2 = load({ storage: Object.assign({}, AI, { apkstudio_agent_mode: '1' }),
    stream: true, cancelResponds: false,
    bridgeHandler: m => m === 'snapshotBegin' ? 'snap1' : 'bridge-ok:' + m });
  ctx2.sandbox.HTTP_GRACE_MS = 30;
  ctx2.sandbox.wsPath = '/ws';
  ctx2.sandbox.sendChat('任务');
  assert(await waitFor(() => ctx2.sandbox.agentRun &&
    ctx2.sandbox.agentRun.httpCancelFn), 'Agent 模型请求未启动');
  ctx2.sandbox.stopAgent();
  assert(await waitFor(() => !ctx2.sandbox.agentRun, 3000), 'Agent 停止宽限未收尾');
  const hist = ctx2.sandbox.chatHistory.map(m => m.content).join('\n');
  assert(/未确认/.test(hist) && !hist.includes('已确认终止'),
    'Agent 宽限结论假确认: ' + hist.slice(0, 300));
});

/* ---------- 恢复串话/模式 ---------- */
test('恢复模式持久化失败仍按原 inject 模式执行', async () => {
  const pending = { kind: 'agent', text: '原任务', wsPath: '/ws', agent: true,
    injects: ['加日志'], workMode: 'inject', startedAt: Date.now() };
  const ctx = load({ storage: Object.assign({}, AI, {
      apkstudio_pending_task: JSON.stringify(pending),
      apkstudio_work_mode: 'pack', apkstudio_agent_mode: '0' }),
    failSet: k => k === 'apkstudio_work_mode',
    modelQueue: [{ content: '完成' }],
    bridgeHandler: m => m === 'snapshotBegin' ? 'snap1' : 'bridge-ok:' + m });
  const { sandbox, rec } = ctx;
  sandbox.wsPath = '/ws';
  sandbox.resumePendingTask();
  assert(sandbox.workMode() === 'inject',
    '持久化失败后模式仍为 ' + sandbox.workMode());
  assert(await waitFor(() => !sandbox.agentRun), 'Agent 未结束');
  const allMsgs = rec.modelReqs.flatMap(r => r.messages.map(m => m.content)).join('\n');
  assert(allMsgs.includes('插件注入模式') && allMsgs.includes('加日志'),
    '未按原模式/未带回 injects');
});
test('pendingResume 不按同文本串话、丢弃时清除', async () => {
  const ctx = load({ storage: Object.assign({}, AI, { apkstudio_agent_mode: '1' }),
    modelQueue: [{ content: '完成' }],
    bridgeHandler: m => m === 'snapshotBegin' ? 'snap1' : 'bridge-ok:' + m });
  const { sandbox, rec } = ctx;
  sandbox.wsPath = '/ws';
  sandbox.pendingResume = { text: '同题', injects: ['串话注入'], workMode: 'inject' };
  sandbox.sendChat('同题'); /* 手工同文本新任务，无恢复令牌 */
  assert(await waitFor(() => !sandbox.agentRun), 'Agent 未结束');
  const allMsgs = rec.modelReqs.flatMap(r => r.messages.map(m => m.content)).join('\n');
  assert(!allMsgs.includes('串话注入'), 'pendingResume 按文本串话');
  sandbox.pendingResume = { text: 'x', injects: ['y'] };
  sandbox.discardPendingTask();
  assert(!sandbox.pendingResume, '丢弃待恢复任务未清 pendingResume');
});

/* ---------- Planner dependsOn/readOnly ---------- */
test('Planner dependsOn 字符串拒绝、readOnly 按工具规格', async () => {
  const { sandbox } = load({ storage: AI });
  sandbox.wsPath = '/ws';
  const bad = sandbox.parsePlanStepsDetailed(
    '```json\n[{"id":"s1","title":"A"},{"id":"s2","title":"B","dependsOn":"s1"}]\n```');
  assert(bad.error && /dependsOn/.test(bad.error),
    'dependsOn 字符串被静默丢: ' + JSON.stringify(bad));
  assert(/^ERROR/.test(sandbox.saveTaskPlan('g',
    [{ id: 's1', title: 'A' }, { id: 's2', title: 'B', dependsOn: 's1' }])),
    'saveTaskPlan dependsOn 字符串未拒绝');
  assert(!sandbox.taskPlanV35(), '拒绝后仍保存计划');
  assert(!sandbox.TaskEngine.validatePlan(
    [{ id: 's1', title: 'A' }, { id: 's2', title: 'B', dependsOn: 's1' }]).ok,
    'validatePlan dependsOn 字符串未拒绝');

  const parsed = sandbox.parsePlanStepsDetailed(
    '```json\n[{"id":"s1","title":"写","tool":"write_file","readOnly":true},' +
    '{"id":"s2","title":"读","tool":"analyze","readOnly":false,"dependsOn":["s1"]}]\n```');
  assert(!parsed.error, '合法计划被拒 ' + parsed.error);
  assert(parsed.steps[0].readOnly === false, 'write_file 信模型 readOnly=true');
  assert(parsed.steps[1].readOnly === true, 'analyze 信模型 readOnly=false');
  const saved = sandbox.saveTaskPlan('g', [
    { id: 's1', title: '写', tool: 'write_file', readOnly: true },
    { id: 's2', title: '读', tool: 'read_file', readOnly: false, dependsOn: ['s1'] }]);
  assert(!/^ERROR/.test(saved), '保存失败 ' + saved);
  const steps = sandbox.taskPlanV35().steps;
  assert(steps[0].readOnly === false && steps[1].readOnly === true,
    'saveTaskPlan readOnly 未按规格: ' + JSON.stringify(steps.map(s => s.readOnly)));
  assert(!sandbox.TaskEngine.canRunParallelDetail(
    { id: 'a', tool: 'write_file', readOnly: true },
    { id: 'b', tool: 'read_file', readOnly: true }).ok,
    'Scheduler 并行判定信模型 readOnly');
});

/* ---------- 信封截断 ---------- */
test('信封截断后首行仍是合法 JSON 且总长受限', async () => {
  const { sandbox } = load({ storage: AI });
  const out = sandbox.toolResultForModel('read_file',
    '[状态: verified] ' + 'x'.repeat(30000));
  assert(out.length <= 6000, '回模型结果超长 ' + out.length);
  const first = out.split('\n')[0].replace(/^\[工具信封\] /, '');
  const env = JSON.parse(first); /* 非法 JSON 在此抛错 */
  assert(env.status === 'verified' && env.success === true,
    '信封档位错 ' + first.slice(0, 200));
  const longEnv = sandbox.TaskEngine.envelopeToJson(
    sandbox.TaskEngine.makeEnvelope({ operation: 'op'.repeat(500),
      status: 'failed', error: '错'.repeat(5000), data: 'y'.repeat(5000) }), 256);
  assert(longEnv.length <= 256, 'envelopeToJson 超上限 ' + longEnv.length);
  JSON.parse(longEnv);
});

/* ---------- Scheduler 上限计 running ---------- */
test('Scheduler nextRunnable 上限扣除 running', async () => {
  const { sandbox } = load({ storage: AI });
  const steps = ['a', 'b', 'c', 'd'].map(id =>
    ({ id, title: id, tool: 'read_file', verification: 'v' }));
  const sched = sandbox.TaskEngine.createScheduler({ steps }, { maxParallel: 2 });
  sched.start('a');
  assert(sched.nextRunnable(2).length === 1,
    'running 未计入上限: ' + sched.nextRunnable(2).map(s => s.id));
  assert(sched.nextRunnable(10).length === 1, 'limit 超 maxParallel 未封顶');
  assert(sched.nextRunnable(0).length === 0, 'limit=0 被当默认上限');
  sched.complete('a', { status: 'verified' });
  assert(sched.nextRunnable(2).length === 2, '完成后未释放并行名额');
});

/* ---------- Reviewer 不覆盖主答 ---------- */
test('Reviewer 半截不覆盖主答 partial', async () => {
  const sse = content => 'data: ' + JSON.stringify(
    { choices: [{ delta: { content }, finish_reason: null }] }) + '\n';
  const ctx = load({ storage: Object.assign({}, AI,
      { apkstudio_agent_mode: '1', apkstudio_multi_agent: '1' }),
    stream: true,
    streamHandler(url, body, id, sb) {
      const sys = JSON.parse(body).messages[0].content;
      setTimeout(() => {
        if (sys.includes('Planner（规划角色）')) {
          sb.__aiStream(id, 'chunk', 200,
            sse('```json\n[{"id":"s1","title":"定位","tool":"analyze"}]\n```') + 'data: [DONE]\n');
          sb.__aiStream(id, 'done', 200, '');
        } else if (sys.includes('Reviewer（审查角色）')) {
          sb.__aiStream(id, 'chunk', 200, sse('verdict: pass 审查半截'));
          /* 不 done：模拟审查中被杀 */
        } else {
          sb.__aiStream(id, 'chunk', 200, sse('主答完成XYZ') + 'data: [DONE]\n');
          sb.__aiStream(id, 'done', 200, '');
        }
      }, 0);
    },
    bridgeHandler: m => m === 'snapshotBegin' ? 'snap1' : 'bridge-ok:' + m });
  const { sandbox, store } = ctx;
  sandbox.wsPath = '/ws';
  sandbox.sendChat('任务');
  assert(await waitFor(() => {
    const s = JSON.parse(store.apkstudio_autosave || '{}');
    return s.partial && /审查半截|主答完成XYZ/.test(s.partial.answer || '');
  }, 4000), 'partial 未落盘 autosave=' + (store.apkstudio_autosave || '') +
    ' phase=' + (sandbox.agentRun && sandbox.agentRun.phase));
  await sleep(200);
  const saved = JSON.parse(store.apkstudio_autosave || '{}');
  assert(saved.partial && saved.partial.kind === 'agent' &&
    saved.partial.answer.includes('主答完成XYZ'),
    'Reviewer 半截覆盖主答: ' + JSON.stringify(saved.partial));
  sandbox.stopAgent();
  await waitFor(() => !sandbox.agentRun, 3000);
});

/* ---------- 旧长路径键 ---------- */
test('旧截断长路径键不迁移不删除（无法分辨归属不串区）', async () => {
  const { sandbox, store } = load({ storage: AI });
  const base = '/ws/' + 'a'.repeat(600);
  const pathA = base + '/A', pathB = base + '/B';
  const enc = encodeURIComponent(pathA);
  const truncatedKey = 'apkstudio_project_memory_' + enc.slice(0, 500);
  store[truncatedKey] = '归属不明的旧记忆';
  assert(sandbox.projectStoreGet('project_memory', pathA) === null,
    '截断键被迁移给 A（可能串区）');
  assert(store[truncatedKey] === '归属不明的旧记忆', '截断键被删除');
  sandbox.projectStoreSet('project_memory', 'B记忆', pathB);
  assert(store[truncatedKey] === '归属不明的旧记忆',
    '写 B 删除了共享截断键');
  assert(sandbox.projectStoreGet('project_memory', pathB) === 'B记忆');
  /* 带哈希的旧键可分辨，仍迁移 */
  const hashLegacy = sandbox.projectStoreLegacyKeys('task_plan', pathA)[0];
  assert(hashLegacy && hashLegacy !== truncatedKey, '哈希旧键缺失');
  store[hashLegacy] = '[{"text":"旧计划","done":false}]';
  sandbox.wsPath = pathA;
  assert(sandbox.projectPlan()[0].text === '旧计划', '哈希旧键未迁移');
  assert(!(hashLegacy in store), '哈希旧键迁移后未删');
});

/* ---------- 版本门哈希 ---------- */
test('版本门哈希含多Agent/workMode/角色模型/Agent模式/提示词技能', async () => {
  const ctx = load({ storage: AI });
  const { sandbox, store } = ctx;
  const h0 = sandbox.promptCapHash();
  const mutations = [
    ['多Agent开关', () => { store.apkstudio_multi_agent = '1'; },
     () => { delete store.apkstudio_multi_agent; }],
    ['角色模型', () => { store.apkstudio_role_planner_profile = '某配置'; },
     () => { delete store.apkstudio_role_planner_profile; }],
    ['workMode', () => { store.apkstudio_work_mode = 'inject'; },
     () => { delete store.apkstudio_work_mode; }],
    ['Agent模式', () => { store.apkstudio_agent_mode_sel = 'expert'; },
     () => { delete store.apkstudio_agent_mode_sel; }],
    ['修复轮数', () => { store.apkstudio_repair_rounds = '9'; },
     () => { delete store.apkstudio_repair_rounds; }],
    ['自定义提示词', () => { store.apkstudio_sys_prompt = '自定义'; },
     () => { delete store.apkstudio_sys_prompt; }],
    ['技能选择', () => { store.apkstudio_skill = 'ad'; },
     () => { delete store.apkstudio_skill; }],
  ];
  for (const [name, on, off] of mutations) {
    on();
    assert(sandbox.promptCapHash() !== h0, name + ' 变化哈希不变');
    off();
    assert(sandbox.promptCapHash() === h0, name + ' 还原后哈希不回原值');
  }
  const parts = sandbox.promptVersionParts();
  assert(parts.multiAgent && parts.workMode, 'parts 缺 multiAgent/workMode 分项');
});
test('自定义提示词输入不自动盖新版本戳（不假确认）', async () => {
  const oldVer = JSON.stringify({ app: '4.1.0', cap: 'cap-old', tag: 'v4.1.0/cap-old' });
  const ctx = load({ storage: Object.assign({}, AI, {
    apkstudio_sys_prompt: '旧提示词', apkstudio_sys_prompt_ver: oldVer }) });
  const el = ctx.els.sysPrompt;
  assert(el._listeners && el._listeners.input, 'sysPrompt input 监听未注册');
  el.value = '旧提示词改一字';
  el._listeners.input();
  assert(ctx.store.apkstudio_sys_prompt === '旧提示词改一字', '输入未自动保存文本');
  assert(ctx.store.apkstudio_sys_prompt_ver === oldVer,
    '输入自动盖新戳假确认: ' + ctx.store.apkstudio_sys_prompt_ver);
});

/* ---------- v4.2.3 C1/C5 ---------- */
test('v4.2.3 C1 看门狗宽限不误杀 fallback 非流式长回答', async () => {
  let streamId = '';
  const ctx = load({ storage: Object.assign({}, AI,
      { apkstudio_agent_mode: '0', apkstudio_http_timeout: '10' }),
    stream: true, cancelResponds: false,
    streamHandler(url, body, id) { streamId = id; },
    httpHandler: () => ({ status: 200, delay: 400,
      body: JSON.stringify({ choices: [{ message: { content: 'fallback 长回答' },
        finish_reason: 'stop' }] }), headers: '{}' }) });
  const { sandbox } = ctx;
  sandbox.HTTP_GRACE_MS = 150;
  sandbox.sendChat('问题');
  const r = sandbox.activeReq;
  r.lastChunkAt = Date.now() - 200000; /* 看门狗下一拍触发并起宽限计时器 */
  assert(await waitFor(() => r.watchdogGraceTimer, 3000), '看门狗宽限计时器未启动');
  sandbox.__aiStream(streamId, 'cancelled', 0, ''); /* Java 确认取消 -> fallback */
  assert(r.fellBack, '未进入 fallback');
  assert(!r.watchdogGraceTimer, 'fallback 未清看门狗宽限计时器');
  assert(await waitFor(() => !sandbox.activeReq, 3000), 'fallback 未收尾');
  assert(r.answer.includes('fallback 长回答') && /已完成/.test(r.doneLabel),
    'fallback 长回答被宽限计时器误杀: ' + r.doneLabel + '/' + r.answer);
});
test('v4.2.3 C5 Planner deps/dependencies 别名三处统一认', async () => {
  const { sandbox } = load({ storage: AI });
  sandbox.wsPath = '/ws';
  const parsed = sandbox.parsePlanStepsDetailed(
    '```json\n[{"id":"s1","title":"A"},{"id":"s2","title":"B","deps":["s1"]},' +
    '{"id":"s3","title":"C","dependencies":["s2"]}]\n```');
  assert(!parsed.error, '别名计划被拒 ' + parsed.error);
  assert(JSON.stringify(parsed.steps[1].dependsOn) === '["s1"]' &&
    JSON.stringify(parsed.steps[2].dependsOn) === '["s2"]',
    '别名依赖被静默丢: ' + JSON.stringify(parsed.steps));
  const bad = sandbox.parsePlanStepsDetailed(
    '```json\n[{"id":"s1","title":"A"},{"id":"s2","title":"B","deps":"s1"}]\n```');
  assert(bad.error, 'deps 字符串未拒绝');
  assert(/^ERROR/.test(sandbox.saveTaskPlan('g',
    [{ id: 's1', title: 'A' }, { id: 's2', title: 'B', dependencies: 's1' }])),
    'saveTaskPlan dependencies 字符串未拒绝');
  const saved = sandbox.saveTaskPlan('g',
    [{ id: 's1', title: 'A' }, { id: 's2', title: 'B', deps: ['s1'] }]);
  assert(!/^ERROR/.test(saved), 'saveTaskPlan deps 保存失败 ' + saved);
  assert(JSON.stringify(sandbox.taskPlanV35().steps[1].dependsOn) === '["s1"]',
    'saveTaskPlan deps 被静默丢');
});

test('v4.2.4 Planner 别名字段冲突/非法别名不静默丢', async () => {
  const { sandbox } = load({ storage: AI });
  sandbox.wsPath = '/ws';
  const conflict = sandbox.parsePlanStepsDetailed(
    '```json\n[{"id":"s1","title":"A"},{"id":"s2","title":"B","dependsOn":["s1"],"deps":[]}]\n```');
  assert(conflict.error && /不一致/.test(conflict.error),
    'dependsOn 与 deps 不一致未拒绝: ' + JSON.stringify(conflict));
  const badAlias = sandbox.parsePlanStepsDetailed(
    '```json\n[{"id":"s1","title":"A"},{"id":"s2","title":"B","dependsOn":["s1"],"deps":"s1"}]\n```');
  assert(badAlias.error, 'dependsOn 合法但 deps 非法未拒绝');
  const same = sandbox.parsePlanStepsDetailed(
    '```json\n[{"id":"s1","title":"A"},{"id":"s2","title":"B","dependsOn":["s1"],"deps":["s1"]}]\n```');
  assert(!same.error && JSON.stringify(same.steps[1].dependsOn) === '["s1"]',
    '别名一致应放行: ' + JSON.stringify(same));
  assert(/不一致/.test(sandbox.saveTaskPlan('g',
    [{ id: 's1', title: 'A' }, { id: 's2', title: 'B', dependsOn: ['s1'], dependencies: [] }])),
    'saveTaskPlan 别名冲突未拒绝');
});
test('v4.2.4 MCP 取消未确认文案明示', async () => {
  const ctx = load({ storage: AI, cancelResponds: false,
    httpHandler: () => 'never' });
  const { sandbox } = ctx;
  sandbox.HTTP_GRACE_MS = 120;
  sandbox.mcpTools = { mcp__0__t: { server: { url: 'https://mcp.test' },
    serverIndex: 0, tool: { name: 't' } } };
  const run = { stopped: false, unconfirmedStop: false };
  const p = sandbox.callMcpTool('mcp__0__t', {}, run);
  assert(await waitFor(() => Object.keys(sandbox.mcpPending).length === 1, 3000),
    'MCP 请求未登记 pending');
  sandbox.cancelMcpRequests(run);
  const txt = await p;
  assert(/已取消/.test(txt) && /未确认终止/.test(txt),
    'MCP 取消未确认文案缺明示: ' + txt);
  assert(run.unconfirmedStop, 'MCP 未确认未传播 run.unconfirmedStop');
});

test('v4.2.5 MCP initialize 取消未确认传播 unconfirmed', async () => {
  const ctx = load({ storage: AI, cancelResponds: false,
    httpHandler: () => 'never' });
  const { sandbox } = ctx;
  sandbox.HTTP_GRACE_MS = 120;
  const run = { stopped: false, unconfirmedStop: false };
  const p = sandbox.mcpInitialize({ url: 'https://mcp.test' },
    { agent: true, run });
  assert(await waitFor(() => Object.keys(sandbox.mcpPending).length === 1, 3000),
    'MCP initialize 请求未登记 pending');
  sandbox.cancelMcpRequests(run);
  const r = await p;
  assert(r.cancelled && r.unconfirmed && /未确认终止/.test(r.error),
    'mcpInitialize 取消未确认被吞: ' + JSON.stringify(r));
  assert(run.unconfirmedStop, 'MCP initialize 未确认未传播 run.unconfirmedStop');
});

test('v4.2.6 Planner 别名集合一致（顺序不同）三处放行', async () => {
  const { sandbox } = load({ storage: AI });
  sandbox.wsPath = '/ws';
  const parsed = sandbox.parsePlanStepsDetailed(
    '```json\n[{"id":"s1","title":"A"},{"id":"s2","title":"B"},' +
    '{"id":"s3","title":"C","dependsOn":["s1","s2"],"deps":["s2","s1"]}]\n```');
  assert(!parsed.error, '别名顺序不同被误拒 ' + parsed.error);
  const saved = sandbox.saveTaskPlan('g', [
    { id: 's1', title: 'A' }, { id: 's2', title: 'B' },
    { id: 's3', title: 'C', dependsOn: ['s1', 's2'],
      dependencies: ['s2', 's1'] }]);
  assert(!/^ERROR/.test(saved), 'saveTaskPlan 别名顺序不同被误拒 ' + saved);
  const norm = sandbox.TaskEngine.TaskPlanner.normalizeStep(
    { id: 's3', title: 'C', dependsOn: ['s1', 's2'], deps: ['s2', 's1'] }, 2);
  assert(JSON.stringify(norm.dependsOn) === '["s1","s2"]',
    'normalizeStep 别名顺序不同被误拒/丢依赖');
  const conflict = sandbox.parsePlanStepsDetailed(
    '```json\n[{"id":"s1","title":"A"},{"id":"s2","title":"B"},' +
    '{"id":"s3","title":"C","dependsOn":["s1","s2"],"deps":["s1"]}]\n```');
  assert(conflict.error && /不一致/.test(conflict.error),
    '别名集合真不一致未拒绝');
});

test('v4.2.6 MCP initialize 超时未确认传播 timedOut/unconfirmed', async () => {
  const ctx = load({ storage: AI, cancelResponds: false,
    httpHandler: () => 'never' });
  const { sandbox } = ctx;
  sandbox.HTTP_GRACE_MS = 80;
  sandbox.httpTimeoutSec = () => 0.05;
  const run = { stopped: false, unconfirmedStop: false };
  const r = await sandbox.mcpInitialize({ url: 'https://mcp.test' },
    { agent: true, run });
  assert(!r.ok && r.timedOut && r.unconfirmed && /超时/.test(r.error)
    && /未确认终止/.test(r.error),
    'mcpInitialize 超时未确认被吞: ' + JSON.stringify(r));
  assert(run.unconfirmedStop, 'MCP initialize 超时未传播 run.unconfirmedStop');
});

test('v4.2.7 前端 tar 远程归档拦截与 Java 同口径', async () => {
  const { sandbox } = load({ storage: AI });
  const ws = '/sdcard/APK工坊/com.a';
  for (const c of [
    'tar tf host:/tmp/x.tar',
    'tar -tf host:/tmp/x.tar',
    'tar -tfhost:/tmp/x.tar',
    'tar --list --file=host:/tmp/x.tar',
    'tar --list --fil=user@host:/tmp/x.tar',
    'tar tbf 20 host:/tmp/x.tar',
  ]) assert(sandbox.injectShellBlockReason(c, ws), '应拦截: ' + c);
  for (const c of [
    'tar --force-local -tf host:/tmp/x.tar',
    'tar -tf ./a:b.tar',
    'tar -tf /tmp/a:b.tar',
    'tar --list -f /tmp/x.tar',
  ]) assert(sandbox.injectShellBlockReason(c, ws) === '',
    '应放行: ' + c + ' 原因=' + sandbox.injectShellBlockReason(c, ws));
});

test('v4.2.8 前端 TAPE 远程归档与前缀镜像拦截', async () => {
  const { sandbox } = load({ storage: AI });
  const ws = '/sdcard/APK工坊/com.a';
  for (const c of [
    'TAPE=host:/tmp/x.tar tar t',
    'env TAPE=host:/tmp/x.tar tar t',
    'export TAPE=host:/tmp/x.tar; tar t',
    'TAPE=host:/tmp/x.tar; export TAPE; tar t',
    // v4.2.9 J1: 前缀赋值进子进程，sh -c/eval 继承（旧前端漏放）
    "TAPE=host:/tmp/x.tar sh -c 'tar t'",
    "TAPE=host:/tmp/x.tar eval 'tar t'",
    "env TAPE=host:/tmp/x.tar sh -c 'tar t'",
    "export TAPE=host:/tmp/x.tar; sh -c 'tar t'",
    // I2: 前缀镜像 env/timeout/nice/stdbuf/sudo/xargs 后仍看真命令
    'env tar tf host:/tmp/x.tar',
    'timeout 5 tar tf host:/tmp/x.tar',
    'nice -n 5 tar tf host:/tmp/x.tar',
    'stdbuf -oL tar tf host:/tmp/x.tar',
    'sudo -u root tar tf host:/tmp/x.tar',
    "env -S 'tar tf host:/tmp/x.tar'",
    // v4.2.10 K1: env 单独 '-' 等同 -i，须跳过看真命令（旧漏放）
    'env - tar tf host:/tmp/x.tar',
    // v4.2.10 K2: 名单外套壳 -c 内层递归（旧漏放）
    "dash -c 'tar tf host:/tmp/x.tar'",
    "mksh -c 'tar tf host:/tmp/x.tar'",
    "zsh -c 'tar tf host:/tmp/x.tar'",
    "fish -c 'tar tf host:/tmp/x.tar'",
    "export TAPE=host:/tmp/x.tar; dash -c 'tar t'",
    "echo $(dash -c 'tar tf host:/tmp/x.tar')",
    // v4.2.11 L1: 名单外执行前缀后远程 tar（旧判定当命令名漏放）
    'chroot / tar tf host:/tmp/x.tar',
    'chroot --userspec=root / tar tf host:/tmp/x.tar',
    'nsenter -t 1 tar tf host:/tmp/x.tar',
    'ionice -c2 tar tf host:/tmp/x.tar',
    'taskset 1 tar tf host:/tmp/x.tar',
    'taskset -c 0 tar tf host:/tmp/x.tar',
    'taskset --cpu-list 0 tar tf host:/tmp/x.tar',
    'unshare -r tar tf host:/tmp/x.tar',
    'flock /tmp/l tar tf host:/tmp/x.tar',
    "flock /tmp/l -c 'tar tf host:/tmp/x.tar'",
    "flock /tmp/l --command 'tar tf host:/tmp/x.tar'",
    "watch 'tar tf host:/tmp/x.tar'",
    'watch -n 5 tar tf host:/tmp/x.tar',
    'doas -u root tar tf host:/tmp/x.tar',
    "runuser root -c 'tar tf host:/tmp/x.tar'",
    'runuser -u root tar tf host:/tmp/x.tar',
    "runuser --session-command 'tar tf host:/tmp/x.tar' root",
    'setpriv --reuid=0 tar tf host:/tmp/x.tar',
    'export TAPE=host:/tmp/x.tar; flock /tmp/l tar t',
    // v4.2.12 M3: 命令替换/反引号/进程替换包裹（lieo 实测旧漏放，Java 同批拦截）
    'echo $(tar tf host:/tmp/x.tar)',
    'echo $(flock /tmp/l tar tf host:/tmp/x.tar)',
    'echo $(chroot / tar tf host:/tmp/x.tar)',
    'echo `tar tf host:/tmp/x.tar`',
    'echo "$(tar tf host:/tmp/x.tar)"',
    'echo $(echo $(tar tf host:/tmp/x.tar))',
    'echo $(cat) $(tar tf host:/tmp/x.tar)',
    'cat <(tar tf host:/tmp/x.tar)',
    "export TAPE=host:/tmp/x.tar; echo $(tar t)",
    'chroot /',
    'unshare -r',
    'runuser root',
  ]) assert(sandbox.injectShellBlockReason(c, ws), '应拦截: ' + c);
  for (const c of [
    'TAPE=host:/tmp/x.tar tar -tf /tmp/a.tar',
    'TAPE=host:/tmp/x.tar tar --force-local -t',
    'TAPE=./a:b.tar tar t',
    'export TAPE=host:/tmp/x.tar; env -u TAPE tar t',
    'export TAPE=host:/tmp/x.tar; env -i tar t',
    'TAPE=host:/tmp/x.tar; tar t',
    'export TAPE=host:/tmp/x.tar; unset TAPE; tar t',
    // v4.2.9 J2: env 粘连/组合清除放行，sh -c 不被已导出值误拦
    'export TAPE=host:/tmp/x.tar; env -uTAPE tar t',
    'export TAPE=host:/tmp/x.tar; env -iu TAPE tar t',
    'export TAPE=host:/tmp/x.tar; env -i -uTAPE tar t',
    "export TAPE=host:/tmp/x.tar; env -uTAPE sh -c 'tar t'",
    "export TAPE=host:/tmp/x.tar; env -u TAPE sh -c 'tar t'",
    'timeout 5 tar -tf /tmp/a.tar',
    'env tar -tf /tmp/a.tar',
    // v4.2.10 K1/K2 放行：env '-' 清 TAPE、套壳内本地 tar
    'export TAPE=host:/tmp/x.tar; env - tar t',
    'env - tar -tf /tmp/a.tar',
    "dash -c 'tar -tf /tmp/a.tar'",
    "export TAPE=host:/tmp/x.tar; env - dash -c 'tar t'", 
    // v4.2.11 L1 放行：前缀后本地 tar、env '-' 清 TAPE 后前缀
    'flock /tmp/l tar -tf /tmp/a.tar',
    "flock /tmp/l -c 'tar -tf /tmp/a.tar'",
    'chroot / tar -tf /tmp/a.tar',
    'taskset 1 tar -tf /tmp/a.tar',
    'ionice -c2 tar -tf /tmp/a.tar',
    "watch 'tar -tf /tmp/a.tar'",
    "runuser root -c 'tar -tf /tmp/a.tar'",
    'export TAPE=host:/tmp/x.tar; env - flock /tmp/l tar t',
    // v4.2.12 M3 放行：替换内本地 tar、单引号/转义不执行、算术展开
    'echo $(tar -tf /tmp/a.tar)',
    "echo '$(tar tf host:/tmp/x.tar)'",
    'echo \\$(tar tf host:/tmp/x.tar)',
    'echo $((1+2))',
    'echo $(flock /tmp/l tar -tf /tmp/a.tar)',
  ]) assert(sandbox.injectShellBlockReason(c, ws) === '',
    '应放行: ' + c + ' 原因=' + sandbox.injectShellBlockReason(c, ws));
});

(async () => {
  let pass = 0, fail = 0;
  for (const t of tests) {
    try { await t.fn(); pass++; console.log('PASS ' + t.name); }
    catch (e) { fail++; console.log('FAIL ' + t.name + ': ' + (e && e.stack || e)); }
  }
  console.log('\nv422_frontend_test: ' + pass + ' passed, ' + fail + ' failed');
  process.exit(fail ? 1 : 0);
})();
