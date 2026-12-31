#!/usr/bin/env node
/* v4.2.1 前端回归：停止死锁/HTTP 宽限/中断恢复/Planner 校验与保存/
 * 只读真并行/角色 partial 隔离/高亮性能/版本门/长路径键/队列 FIFO/
 * autosave 配额/任务步骤 done 校验/Reviewer issues/写锁取消/模式配置/
 * 清空 pending/流式拼装/角色模型保存失败。
 * 直接拼 app/web 源码（core->task->chat->agent->loop，同 assemble 顺序），
 * 不依赖 app/assets/index.html 是否已重新拼装。
 * 用法: node tests_v272/v421_frontend_test.js */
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

/* ---------- 严重15-16 停止死锁 ---------- */
test('重试等待期停止立即 finishReq 不死锁', async () => {
  const ctx = load({ storage: Object.assign({}, AI, { apkstudio_agent_mode: '0' }),
    httpHandler: () => ({ status: 500, body: 'err', headers: '{}' }) });
  const { sandbox } = ctx;
  sandbox.sendChat('问题');
  assert(await waitFor(() => sandbox.activeReq && sandbox.activeReq.retryTimer), '未进入重试等待');
  sandbox.stopChat();
  assert(!sandbox.activeReq && !sandbox.chatBusy(), '停止后仍 busy 死锁');
});
test('HTTP 取消宽限收尾不永久 busy', async () => {
  const { sandbox } = load({ storage: AI, cancelResponds: false,
    httpHandler: () => 'never' });
  sandbox.HTTP_GRACE_MS = 30;
  let cancelFn = null;
  const p = sandbox.httpPostTracked('https://x.test/v1', {}, '{}',
    { registerCancel: fn => { cancelFn = fn; } });
  cancelFn();
  const r = await Promise.race([p, sleep(1000).then(() => null)]);
  assert(r && r.cancelled && r.unconfirmed, '宽限未收尾 ' + JSON.stringify(r));
});
test('HTTP 流式超时宽限收尾', async () => {
  const { sandbox } = load({ storage: AI, stream: true, cancelResponds: false });
  const r = await Promise.race([
    sandbox.httpStreamTracked('https://x.test/v1', {}, '{}',
      { idleTimeoutSec: 0.05, graceMs: 30 }),
    sleep(1500).then(() => null)]);
  assert(r && r.timedOut && r.unconfirmed, '流式超时宽限未收尾 ' + JSON.stringify(r && r.body));
});
test('普通流式停止宽限收尾', async () => {
  const ctx = load({ storage: Object.assign({}, AI, { apkstudio_agent_mode: '0' }),
    stream: true, cancelResponds: false });
  const { sandbox } = ctx;
  sandbox.STOP_GRACE_MS = 30;
  sandbox.sendChat('问题');
  assert(sandbox.activeReq, '未启动');
  sandbox.stopChat();
  assert(await waitFor(() => !sandbox.activeReq, 1000), '停止宽限后仍 busy');
});

/* ---------- 严重17 中断恢复 ---------- */
test('中断恢复恢复 injects/workMode 不换模式', async () => {
  const pending = { kind: 'agent', text: '原任务', wsPath: '/ws', agent: true,
    injects: ['加日志'], workMode: 'inject', startedAt: Date.now() };
  const ctx = load({ storage: Object.assign({}, AI, {
      apkstudio_pending_task: JSON.stringify(pending),
      apkstudio_work_mode: 'pack', apkstudio_agent_mode: '0' }),
    modelQueue: [{ content: '完成' }],
    bridgeHandler: m => m === 'snapshotBegin' ? 'snap1' : 'bridge-ok:' + m });
  const { sandbox, rec } = ctx;
  sandbox.wsPath = '/ws';
  sandbox.resumePendingTask();
  assert(sandbox.workMode() === 'inject', '模式被换成 ' + sandbox.workMode());
  assert(await waitFor(() => !sandbox.agentRun), 'Agent 未结束');
  const allMsgs = rec.modelReqs.flatMap(r => r.messages.map(m => m.content)).join('\n');
  assert(allMsgs.includes('加日志'), 'injects 未带回: ' + allMsgs.slice(0, 400));
  assert(allMsgs.includes('插件注入模式'), '系统提示不是注入模式');
});

/* ---------- 严重18 Planner 保存/校验 ---------- */
test('Planner 重复 id/依赖环拒绝', async () => {
  const { sandbox } = load({ storage: AI });
  const dup = sandbox.parsePlanStepsDetailed(
    '```json\n[{"id":"a","title":"A"},{"id":"a","title":"B"}]\n```');
  assert(dup.error && /重复/.test(dup.error), '重复 id 未拒绝 ' + dup.error);
  const cyc = sandbox.parsePlanStepsDetailed(
    '```json\n[{"id":"a","title":"A","dependsOn":["b"]},{"id":"b","title":"B","dependsOn":["a"]}]\n```');
  assert(cyc.error && /环/.test(cyc.error), '依赖环未拒绝 ' + cyc.error);
  assert(/^ERROR/.test(sandbox.saveTaskPlan('g',
    [{ id: 'a', title: 'A', dependsOn: ['b'] }, { id: 'b', title: 'B', dependsOn: ['a'] }])),
    'saveTaskPlan 环未拒绝');
  assert(!sandbox.taskPlanV35(), '拒绝后仍保存了计划');
  assert(/^ERROR/.test(sandbox.saveTaskPlan('g', [{ id: 'a', title: 'A', tool: 'no_such_tool' }])),
    '未知工具未拒绝');
});
test('Planner 保存失败不宣称已写入', async () => {
  let failPlan = true;
  const ctx = load({ storage: Object.assign({}, AI, {
      apkstudio_agent_mode: '1', apkstudio_multi_agent: '1' }),
    failSet: k => failPlan && k.includes('task_plan_v35'),
    httpHandler(body, url, parsed) {
      const sys = parsed.messages[0].content, user = parsed.messages.map(m => m.content).join('\n');
      let content = '完成';
      if (sys.includes('Planner（规划角色）'))
        content = '计划\n```json\n[{"id":"s1","title":"定位","tool":"analyze","readOnly":true}]\n```';
      else if (sys.includes('Reviewer（审查角色）')) content = 'verdict: pass\n依据充分';
      else ctx.rec.modelReqs.push(parsed);
      return { status: 200, headers: '{}',
        body: JSON.stringify({ choices: [{ message: { content }, finish_reason: 'stop' }] }) };
    },
    bridgeHandler: m => m === 'snapshotBegin' ? 'snap1' : 'bridge-ok:' + m });
  const { sandbox } = ctx;
  sandbox.wsPath = '/ws';
  sandbox.sendChat('任务');
  assert(await waitFor(() => !sandbox.agentRun, 4000), 'Agent 未结束');
  const log = chatLogText(ctx);
  assert(log.includes('未写入共享任务计划'), '保存失败未明示: ' + log.slice(0, 600));
  const mainReq = ctx.rec.modelReqs.map(r => r.messages.map(m => m.content).join('\n')).join('\n');
  assert(mainReq.includes('共享计划未写入') && !mainReq.includes('共享计划已写入 task_plan'),
    '给主 Agent 宣称已写入');
});

/* ---------- 严重19 多 Agent/并行/Scheduler/Envelope ---------- */
test('同批只读真并行、结果按序、Envelope 接线', async () => {
  let cur = 0, maxCur = 0;
  const ctx = load({ storage: Object.assign({}, AI, { apkstudio_agent_mode: '1' }),
    modelQueue: [
      { content: '', tool_calls: [
        { id: 'c1', type: 'function', function: { name: 'list_dir', arguments: '{}' } },
        { id: 'c2', type: 'function', function: { name: 'analyze', arguments: '{}' } },
        { id: 'c3', type: 'function', function: { name: 'manifest_info', arguments: '{}' } }] },
      { content: '完成' }],
    bridgeHandler(method) {
      if (method === 'snapshotBegin') return 'snap1';
      cur++; maxCur = Math.max(maxCur, cur);
      const r = method === 'listDir' ? '[]' : 'ok-' + method;
      return { result: r, delay: 60 };
    } });
  const { sandbox, rec } = ctx;
  // bridgeHandler delay 后 cur 递减靠包装：用定时器粗略模拟完成
  const origBridge = ctx.bridge.callAsync;
  ctx.bridge.callAsync = function (id, method, argsJson) {
    origBridge(id, method, argsJson);
    if (method !== 'snapshotBegin') setTimeout(() => { cur--; }, 65);
  };
  sandbox.wsPath = '/ws'; sandbox.report = { pkg: 'com.x' }; sandbox.reportForWs = '/ws';
  sandbox.sendChat('并行读');
  assert(await waitFor(() => !sandbox.agentRun, 4000), 'Agent 未结束');
  assert(maxCur >= 2, '只读未真并行 maxCur=' + maxCur);
  const second = rec.modelReqs[1];
  const toolMsgs = second.messages.filter(m => m.role === 'tool');
  assert(toolMsgs.map(m => m.tool_call_id).join(',') === 'c1,c2,c3',
    '工具结果顺序乱 ' + JSON.stringify(toolMsgs.map(m => m.tool_call_id)));
  assert(toolMsgs[0].content.includes('[工具信封]'), 'Envelope 未接线');
  const env = sandbox.toolResultForModel('pack_apk', '[状态: partial] 部分');
  assert(env.includes('"success":false') || env.includes('"success": false'),
    'partial 信封 success 应为 false: ' + env);
});
test('写工具 FIFO 串行', async () => {
  let cur = 0, maxCur = 0;
  const ctx = load({ storage: Object.assign({}, AI, { apkstudio_agent_mode: '1' }),
    modelQueue: [
      { content: '', tool_calls: [
        { id: 'w1', type: 'function', function: { name: 'write_file', arguments: '{"path":"/ws/a.txt","content":"1"}' } },
        { id: 'w2', type: 'function', function: { name: 'write_file', arguments: '{"path":"/ws/b.txt","content":"2"}' } }] },
      { content: '完成' }],
    bridgeHandler(method) {
      if (method === 'snapshotBegin') return 'snap1';
      if (method === 'readFile') return 'old';
      if (method === 'writeFile') { cur++; maxCur = Math.max(maxCur, cur); return { result: 'OK', delay: 50 }; }
      return 'bridge-ok:' + method;
    } });
  const writeIds = new Set();
  const origBridge = ctx.bridge.callAsync;
  ctx.bridge.callAsync = function (id, method, argsJson) {
    if (method === 'writeFile') writeIds.add(id);
    origBridge(id, method, argsJson);
  };
  const origCb = ctx.sandbox.__bridgeCallback;
  ctx.sandbox.__bridgeCallback = function (id, result) {
    if (writeIds.delete(id)) cur--;
    origCb(id, result);
  };
  ctx.sandbox.wsPath = '/ws';
  ctx.sandbox.sendChat('写两个文件');
  assert(await waitFor(() => !ctx.sandbox.agentRun, 4000), 'Agent 未结束');
  assert(maxCur === 1, '写未串行 maxCur=' + maxCur);
});

/* ---------- 严重20 角色 partial 隔离 ---------- */
test('Planner/Reviewer partial 不覆盖主 Agent/不并入历史', async () => {
  const autosave = { history: [{ role: 'user', content: '旧问' }, { role: 'assistant', content: '旧答' }],
    seq: 5, partial: { kind: 'planner', text: '任务', answer: '规划半截' },
    promptVersion: null, wsPath: '', current: null, report: null };
  const ctx = load({ storage: Object.assign({}, AI,
    { apkstudio_autosave: JSON.stringify(autosave) }) });
  assert(!ctx.sandbox.chatHistory.some(m => m.content.includes('规划半截')),
    '角色半截并入主历史');
  assert(chatLogText(ctx).includes('Planner 规划被中断'), '未明示角色中断');
  const run = { text: '任务' };
  ctx.sandbox.setPartial(run, { kind: 'agent', text: '任务', answer: '主半截' });
  const roleOwner = { run, role: 'reviewer' };
  ctx.sandbox.setPartial(roleOwner, { kind: 'reviewer', text: '任务', answer: '审查半截' });
  assert(ctx.sandbox.currentPartial.kind === 'reviewer', '角色 partial 未隔离 kind');
  ctx.sandbox.clearPartialForRun(run);
  assert(!ctx.sandbox.currentPartial, 'clearPartialForRun 未清角色半截');
});

/* ---------- 严重21 高亮 ---------- */
test('高亮超限降级 + 不变量 + 长文本性能', async () => {
  const { sandbox } = load({ storage: AI });
  const strip = h => h.replace(/<span class="hl-[a-z]+">/g, '').replace(/<\/span>/g, '')
    .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'").replace(/&amp;/g, '&');
  for (const [code, lang] of [
    ['public class A { String s = "<x>&"; int n = 42; }', 'java'],
    ['.class public Lcom/example/A;\n const-string v0, "hi"\n invoke-virtual {p0}, Lcom/example/A;->go()V', 'smali'],
    ['<LinearLayout android:id="@+id/root"><TextView android:text="a &amp; b"/></LinearLayout>', 'xml'],
    ['{"name":"a<b","n":1.5,"ok":true}', 'json']]) {
    const r = sandbox.highlightCode(code, lang);
    assert(strip(r.html) === code, lang + ' 不变量破: ' + strip(r.html));
  }
  const manyLines = 'int x;\n'.repeat(9000);
  assert(sandbox.highlightCode(manyLines, 'java').capped, '行数超限未降级');
  const big = ('public class A { String s = "hello world"; }\n').repeat(2500); // ~115k
  const t0 = Date.now();
  const r = sandbox.highlightCode(big, 'java');
  assert(Date.now() - t0 < 3000, '高亮太慢 ' + (Date.now() - t0) + 'ms');
  assert(r.html.includes('hl-kw'), '大文件未高亮');
});

/* ---------- 严重22 版本门 + 长路径 ---------- */
test('版本门哈希含 timeout/schema/MCP/技能', async () => {
  const { sandbox } = load({ storage: AI });
  const h0 = sandbox.promptCapHash();
  sandbox.TOOL_SPECS.read_file.timeoutSec += 1;
  assert(sandbox.promptCapHash() !== h0, 'timeout 变化哈希不变');
  sandbox.TOOL_SPECS.read_file.timeoutSec -= 1;
  sandbox.SKILLS.ad += 'x';
  assert(sandbox.promptCapHash() !== h0, '技能变化哈希不变');
  sandbox.SKILLS.ad = sandbox.SKILLS.ad.slice(0, -1);
  const tool = sandbox.AGENT_TOOLS_V26[0];
  tool.function.description += 'x';
  sandbox._promptPartsCache.key = '';
  assert(sandbox.promptCapHash() !== h0, 'schema/描述变化哈希不变');
  tool.function.description = tool.function.description.slice(0, -1);
  sandbox.mcpTools = { mcp__0__t: { server: { url: 'https://mcp.test' },
    tool: { name: 't', description: 'd', inputSchema: { type: 'object' } } } };
  assert(sandbox.promptCapHash() !== h0, 'MCP 工具变化哈希不变');
  // MCP 未加载不误报
  const stored = sandbox.currentPromptVersion();
  sandbox.mcpTools = {};
  assert(sandbox.promptVersionStatus(stored).state === 'unknown',
    'MCP 未加载误报过期');
});
test('旧会话恢复先判定不盖新戳', async () => {
  const oldVer = { app: '4.1.0', cap: 'cap-old', tag: 'v4.1.0/cap-old' };
  const autosave = { history: [{ role: 'user', content: '旧问' }, { role: 'assistant', content: '旧答' }],
    seq: 7, partial: null, promptVersion: oldVer, wsPath: '', current: null, report: null };
  const ctx = load({ storage: Object.assign({}, AI,
    { apkstudio_autosave: JSON.stringify(autosave) }) });
  assert(chatLogText(ctx).includes('版本过期'), '恢复未判定过期');
  ctx.sandbox.autosave();
  const saved = JSON.parse(ctx.store.apkstudio_autosave);
  assert(saved.promptVersion.cap === 'cap-old', '旧会话被盖新戳 ' + JSON.stringify(saved.promptVersion));
  assert(saved.seq > 7, 'persistSeq 回退 seq=' + saved.seq);
  ctx.sandbox.notePromptVersionUsed();
  ctx.sandbox.autosave();
  assert(JSON.parse(ctx.store.apkstudio_autosave).promptVersion.cap !== 'cap-old',
    '发新消息后未换新戳');
});
test('长路径存储键一致不串区 + 旧键迁移', async () => {
  const { sandbox, store } = load({ storage: AI });
  const base = '/ws/' + 'a'.repeat(600);
  const pathA = base + '/A', pathB = base + '/B';
  assert(sandbox.projectStoreKeyFor('task_plan', pathA) !==
         sandbox.projectStoreKeyFor('task_plan', pathB), '长路径键碰撞串区');
  sandbox.wsPath = pathA;
  assert(sandbox.projectStoreKey('task_plan') ===
         sandbox.projectStoreKeyFor('task_plan', pathA), '读写键不一致');
  sandbox.projectStoreSet('project_memory', 'A记忆', pathA);
  sandbox.projectStoreSet('project_memory', 'B记忆', pathB);
  assert(sandbox.projectStoreGet('project_memory', pathA) === 'A记忆');
  assert(sandbox.projectStoreGet('project_memory', pathB) === 'B记忆');
  // 旧截断键迁移
  const legacy = sandbox.projectStoreLegacyKeys('task_plan', pathA)[0];
  store[legacy] = '[{"text":"旧计划","done":false}]';
  sandbox.wsPath = pathA;
  assert(sandbox.projectPlan()[0].text === '旧计划', '旧键未迁移读');
  assert(!(legacy in store), '迁移后旧键未删');
});

/* ---------- 中等 ---------- */
test('persistSeq trailing flush 不丢最后一截', async () => {
  const ctx = load({ storage: AI });
  const { sandbox, store } = ctx;
  const owner = {};
  sandbox.setPartial(owner, { kind: 'chat', text: 'q', answer: '第一截' });
  sandbox.persistPartialThrottled(true);
  sandbox.setPartial(owner, { kind: 'chat', text: 'q', answer: '最后一截' });
  sandbox._partialPersistAt = Date.now() - 1400;
  sandbox.persistPartialThrottled(false);
  assert(await waitFor(() => {
    const s = JSON.parse(store.apkstudio_autosave || '{}');
    return s.partial && s.partial.answer === '最后一截';
  }, 1000), 'trailing flush 未落盘');
});
test('autosave 配额失败降级明示/全失败明示', async () => {
  let mode = 'slim-ok';
  const ctx = load({ storage: AI,
    failSet: (k, v) => k === 'apkstudio_autosave' &&
      (mode === 'all-fail' || v.includes('"report":{')) });
  const { sandbox, store, els } = ctx;
  sandbox.wsPath = '/ws'; sandbox.report = { pkg: 'com.x', big: 'x'.repeat(100) };
  sandbox.reportForWs = '/ws';
  sandbox.chatHistory = [{ role: 'user', content: 'q' }];
  assert(sandbox.autosave() === true, '降级保存应成功');
  assert(JSON.parse(store.apkstudio_autosave).degraded === true, '未标降级');
  assert(els.toast.textContent.includes('降级'), '降级未明示: ' + els.toast.textContent);
  mode = 'all-fail'; sandbox._autosaveFailAt = 0;
  // _autosaveFailAt 在 chat.js 作用域，沙箱全局可写
  assert(sandbox.autosave() === false, '全失败应返回 false');
});
test('队列 FIFO 与上限明示', async () => {
  const ctx = load({ storage: AI });
  const { sandbox, els } = ctx;
  for (let i = 0; i < 50; i++) assert(sandbox.enqueueChat('m' + i), '入队失败 ' + i);
  assert(sandbox.enqueueChat('溢出') === false, '超上限未拒绝');
  assert(sandbox.chatQueue[0] === 'm0' && sandbox.chatQueue.length === 50, 'FIFO 顺序/长度错');
  assert(els.queueList.innerHTML.includes('50/50') &&
         els.queueList.innerHTML.includes('FIFO'), '队列上限/FIFO 未明示');
  assert(els.toast.textContent.includes('未入队'), '满队列未明示未入队');
});
test('任务步骤标 done 校验 + 保存失败不报成功', async () => {
  let failPlan = false;
  const ctx = load({ storage: AI,
    failSet: k => failPlan && k.includes('task_plan_v35') });
  const { sandbox } = ctx;
  sandbox.wsPath = '/ws';
  const saved = sandbox.saveTaskPlan('目标', [
    { id: 's1', title: '定位', tool: 'analyze', readOnly: true },
    { id: 's2', title: '修改', tool: 'replace_text', dependsOn: ['s1'] }]);
  assert(!/^ERROR/.test(saved), '计划保存失败 ' + saved);
  assert(sandbox.taskPlanV35().order.join(',') === 's1,s2', 'Scheduler 拓扑序未存');
  assert(/^ERROR/.test(sandbox.updateTaskStep('s2', 'done', '证据')), '依赖未完成标 done 未拒');
  assert(/^ERROR/.test(sandbox.updateTaskStep('s1', 'done', '')), '无证据标 done 未拒');
  assert(!/^ERROR/.test(sandbox.updateTaskStep('s1', 'done', '报告已看')), '有证据 done 被拒');
  failPlan = true;
  const r = sandbox.updateTaskStep('s2', 'running');
  assert(/^ERROR/.test(r) && r.includes('未保存'), '保存失败仍报成功: ' + r);
  failPlan = false;
  assert(sandbox.taskPlanV35().steps[1].status === 'queued', '保存失败状态被改');
  sandbox.renderTaskCenter();
  assert(ctx.els.taskPlanOut.innerHTML.includes('下一批可运行'), 'Scheduler 未接线显示');
});
test('Reviewer issues 不显示完成', async () => {
  const ctx = load({ storage: Object.assign({}, AI, {
      apkstudio_agent_mode: '1', apkstudio_multi_agent: '1' }),
    httpHandler(body, url, parsed) {
      const sys = parsed.messages[0].content;
      let content = '主答完成';
      if (sys.includes('Planner（规划角色）'))
        content = '```json\n[{"id":"s1","title":"定位","tool":"analyze","readOnly":true}]\n```';
      else if (sys.includes('Reviewer（审查角色）')) content = 'verdict: issues\n未验证打包';
      return { status: 200, headers: '{}',
        body: JSON.stringify({ choices: [{ message: { content }, finish_reason: 'stop' }] }) };
    },
    bridgeHandler: m => m === 'snapshotBegin' ? 'snap1' : 'bridge-ok:' + m });
  ctx.sandbox.wsPath = '/ws';
  ctx.sandbox.sendChat('任务');
  assert(await waitFor(() => !ctx.sandbox.agentRun, 4000), 'Agent 未结束');
  const log = chatLogText(ctx);
  assert(log.includes('Reviewer 发现问题') && !log.includes('✅ Agent 完成'),
    'issues 仍显示完成: ' + log.slice(0, 500));
  assert(ctx.sandbox.multiAgentState().reviewer.status === 'issues', 'multi 状态非 issues');
});
test('写锁可取消 + FIFO', async () => {
  const { sandbox } = load({ storage: AI });
  const lock = sandbox.TaskEngine.createWriteLock();
  const release1 = await lock.acquire('a', 'w1');
  const order = [];
  const p2 = lock.acquire('b', 'w2').then(r => { order.push('w2'); return r; });
  const p3 = lock.acquire('c', 'w3');
  assert(p3.cancel() === true, '等待者取消失败');
  let cancelled = false;
  await p3.catch(e => { cancelled = e.code === 'LOCK_CANCELLED'; });
  assert(cancelled, '取消未 reject LOCK_CANCELLED');
  release1();
  const release2 = await p2;
  assert(order.join() === 'w2', 'FIFO 顺序错');
  release2();
  // runToolAsync 等待写锁可取消
  const hold = await sandbox.toolWriteLock.acquire('manual', 'hold');
  const run = { snapOwner: 'r1', stopped: false, lockCancelFns: [] };
  const toolP = sandbox.runToolAsync('write_file', { path: '/ws/a', content: 'x' }, run);
  await sleep(10);
  run.lockCancelFns.forEach(fn => fn());
  const res = await toolP;
  assert(/已取消/.test(res) && /未执行/.test(res), '写锁等待取消未收尾: ' + res);
  hold();
});
test('模式配置真实生效：并行上限/修复0/协作确认', async () => {
  const ctx = load({ storage: Object.assign({}, AI, { apkstudio_agent_mode: '1' }),
    confirm: () => false,
    httpHandler: () => ({ status: 500, body: 'err', headers: '{}' }),
    bridgeHandler: m => m === 'snapshotBegin' ? 'snap1' : 'bridge-ok:' + m });
  const { sandbox, store, rec } = ctx;
  store.apkstudio_agent_mode_sel = 'expert';
  assert(sandbox.agentModeCfg().maxParallel === 1, 'expert 并行上限非1');
  store.apkstudio_agent_mode_sel = 'collab';
  assert(sandbox.agentModeCfg().maxParallel === 2 &&
         sandbox.agentModeCfg().confirmBeforeWrite, 'collab 配置错');
  const run = { modeCfg: sandbox.agentModeCfg(), snapOwner: 'r', stopped: false };
  const res = await sandbox.runToolAsync('run_command', { cmd: 'ls' }, run);
  assert(res === '用户拒绝', '协作模式写前确认未生效: ' + res);
  store.apkstudio_agent_mode_sel = 'auto';
  store.apkstudio_repair_rounds = '0';
  sandbox.wsPath = '/ws';
  sandbox.sendChat('任务');
  assert(await waitFor(() => !sandbox.agentRun, 4000), 'Agent 未结束');
  assert(rec.http.length === 1, 'repairRounds=0 仍重试 http=' + rec.http.length);
});
test('Planner 上下文含历史/已有计划/工具/依赖格式', async () => {
  const ctx = load({ storage: AI,
    httpHandler(body, url, parsed) {
      ctx.rec.modelReqs.push(parsed);
      return { status: 200, headers: '{}', body: JSON.stringify({ choices: [{ message: {
        content: '```json\n[{"id":"s1","title":"定位"}]\n```' }, finish_reason: 'stop' }] }) };
    } });
  const { sandbox, rec } = ctx;
  sandbox.wsPath = '/ws';
  sandbox.chatHistory = [{ role: 'user', content: '上一轮问题' }];
  sandbox.saveTaskPlan('旧目标', [{ id: 's1', title: '旧步骤', tool: 'analyze' }]);
  const run = { text: '新任务', workMode: 'pack', pendingInject: ['插入要求'], discard: false };
  await sandbox.runPlanner(run, '新任务', '报告ctx', '记忆');
  const body = rec.modelReqs[0].messages.map(m => m.content).join('\n');
  for (const needle of ['上一轮问题', '旧目标', '插入要求', 'dependsOn', 'read_file', '报告ctx'])
    assert(body.includes(needle), 'Planner 上下文缺 ' + needle);
});
test('清空对话 pending 不复活', async () => {
  const pending = { kind: 'agent', text: '旧任务', wsPath: '/ws', agent: true, startedAt: 1 };
  const ctx = load({ storage: Object.assign({}, AI,
    { apkstudio_pending_task: JSON.stringify(pending) }) });
  ctx.sandbox.clearChat();
  assert(!ctx.sandbox.pendingTask(), '清空后 pending 仍在');
  assert(!('apkstudio_pending_task' in ctx.store), 'pending 存档未删');
});
test('流式拼装健壮 + splitThink 跨 chunk + 超长降级', async () => {
  const { sandbox } = load({ storage: AI });
  const acc = sandbox.newStreamAcc();
  const feed = obj => sandbox.streamAccDispatch(acc, JSON.stringify(obj));
  feed({ choices: [{ delta: { tool_calls: [
    { index: 99999, id: 'a', function: { name: 'read_', arguments: '{"pa' } }] } }] });
  feed({ choices: [{ delta: { tool_calls: [
    { index: 0, id: 'a', function: { name: 'read_file', arguments: 'th":"/ws"}' } }] } }] });
  feed({ choices: [{ delta: { tool_calls: [
    { index: 0, id: 'b', function: { name: 'list_dir', arguments: '{}' } }] } }] });
  const calls = acc.toolCalls.filter(Boolean);
  assert(calls.length === 2, 'tool_calls 槽数错 ' + calls.length);
  assert(calls[0].function.name === 'read_file', 'name 全量重发重复拼接: ' + calls[0].function.name);
  assert(calls[0].function.arguments === '{"path":"/ws"}', 'arguments 拼装错');
  assert(calls[1].id === 'b', '同 index 换 id 未另起槽');
  const r = { answer: '', baseReasoning: '', embeddedThink: '', reasoning: '', rawAnswer: '' };
  sandbox.splitThink(r, '前<thi');
  sandbox.splitThink(r, 'nk>思考</thi');
  sandbox.splitThink(r, 'nk>后');
  sandbox.flushThink(r);
  assert(r.answer === '前后' && r.embeddedThink === '思考',
    'splitThink 跨 chunk 错 answer=' + r.answer + ' think=' + r.embeddedThink);
  assert(sandbox.mdLite('x'.repeat(90000)).includes('降级纯文本'), '超长 md 未降级');
});
test('角色模型保存失败 toast + 回滚', async () => {
  const ctx = load({ storage: AI,
    failSet: k => k === 'apkstudio_role_planner_profile' });
  const { sandbox, els } = ctx;
  sandbox.$('plannerProfileSel').value = '某配置';
  sandbox.saveRoleProfile('planner');
  assert(els.toast.textContent.includes('保存失败'), '角色保存失败未 toast: ' + els.toast.textContent);
  assert(!sandbox.roleProfileName('planner'), '保存失败仍生效');
});

(async () => {
  let pass = 0, fail = 0;
  for (const t of tests) {
    try { await t.fn(); pass++; console.log('PASS ' + t.name); }
    catch (e) { fail++; console.log('FAIL ' + t.name + ': ' + (e && e.stack || e)); }
  }
  console.log('\nv421_frontend_test: ' + pass + ' passed, ' + fail + ' failed');
  process.exit(fail ? 1 : 0);
})();
