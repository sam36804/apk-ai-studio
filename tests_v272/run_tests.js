#!/usr/bin/env node
/* APK AI 工坊 v2.7.2 第1+2+3步测试：Agent 不卡死 + 停止竞态闭环 + 接线最后一公里。
 * 用法: node run_tests.js [index.html 路径]   默认 ../app/assets/index.html
 * 对基线副本跑: node run_tests.js ../backup_v271_baseline/app/assets/index.html
 * 方法: 抽取 index.html 内唯一 <script>，在 vm 里配 DOM/localStorage/AndroidBridge 桩真跑
 *       sendAgent/stopAgent/runToolAsync/callMcpTool（不是复制一份逻辑来测）。
 * 模型/MCP/Java 桥全部由桩按脚本回话；卡死用超时判定（agentRun 不归 null / Promise 不 settle）。
 */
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

let unhandled = [];
process.on('unhandledRejection', e => { unhandled.push(String(e && e.message || e)); });

function makeEl(id) {
  const el = {
    id: id || '', children: [], style: {}, dataset: {}, value: '', textContent: '',
    innerHTML: '', checked: false, disabled: false, className: '', wrap: '',
    classList: { _s: new Set(),
      add(c) { this._s.add(c); }, remove(c) { this._s.delete(c); },
      toggle(c, f) { if (f === undefined) f = !this._s.has(c); f ? this._s.add(c) : this._s.delete(c); return f; },
      contains(c) { return this._s.has(c); } },
    appendChild(c) { this.children.push(c); return c; },
    querySelector() { return makeEl('q'); },
    querySelectorAll() { return []; },
    addEventListener() {}, removeEventListener() {}, setAttribute() {}, getAttribute() { return null; },
    scrollIntoView() {}, focus() {}, click() { if (this.onclick) this.onclick(); },
  };
  el.style.setProperty = function () {};
  return el;
}

/* env: {modelQueue:[message,...], mcpHandler(body,url)->resp|'never', bridgeHandler(method,args)->string|'never',
 *       storage:{k:v}, cancelResponds:true}  resp={status,body,headers} */
function load(env) {
  env = env || {};
  const els = {};
  const store = Object.assign({}, env.storage || {});
  const rec = { http: [], modelReqs: [], mcpReqs: [], bridge: [], httpCancels: [], bridgeCancels: [], cancelAgentCalls: 0, clearIf: [] };
  const pendingHttp = new Set(), pendingBridge = new Set(), pendingBridgeMethod = new Map();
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
    listProjects: () => '[]',
    clearActiveSnapshot: () => {},
    clearActiveSnapshotIf: (ws, id, owner) => { rec.clearIf.push({ ws, id, owner }); },
    cancelAgentCalls: () => { rec.cancelAgentCalls++; },
    httpPost(url, headersJson, body, id) {
      rec.http.push({ url, body, id });
      const isMcp = url.indexOf('mcp.test') >= 0;
      let resp;
      if (isMcp) {
        const parsed = JSON.parse(body);
        rec.mcpReqs.push(parsed);
        resp = env.mcpHandler ? env.mcpHandler(parsed, url)
          : { status: 200, body: JSON.stringify({ jsonrpc: '2.0', id: parsed.id, result: { content: [{ type: 'text', text: 'mcp-ok' }] } }), headers: '{}' };
      } else {
        const parsed = JSON.parse(body);
        rec.modelReqs.push(parsed);
        const msg = (env.modelQueue && env.modelQueue.length) ? env.modelQueue.shift() : { content: 'done' };
        resp = { status: 200, body: JSON.stringify({ choices: [{ message: msg }] }), headers: '{}' };
      }
      if (resp === 'never') { pendingHttp.add(id); return; }
      pendingHttp.add(id);
      setTimeout(() => {
        if (!pendingHttp.has(id)) return;
        pendingHttp.delete(id);
        sandbox.__aiCallback(id, resp.status >= 200 && resp.status < 300, resp.status, resp.body, resp.headers || '{}');
      }, resp.delay || 0);
    },
    httpCancel(id) {
      rec.httpCancels.push(id);
      if (env.cancelResponds === false) return;
      setTimeout(() => { // Java 确认终止后回调
        if (pendingHttp.delete(id)) sandbox.__aiCallback(id, false, 0, 'cancelled', '{}');
      }, 0);
    },
    callAsync(id, method, argsJson, kind) {
      const args = JSON.parse(argsJson || '[]');
      rec.bridge.push({ id, method, args, kind });
      let r = env.bridgeHandler ? env.bridgeHandler(method, args) : 'bridge-ok:' + method;
      let delay = 0;
      if (r && typeof r === 'object' && 'result' in r) { delay = r.delay || 0; r = r.result; }
      if (r === 'never') { pendingBridge.add(id); pendingBridgeMethod.set(id, method); return; }
      pendingBridge.add(id); pendingBridgeMethod.set(id, method);
      setTimeout(() => { if (pendingBridge.delete(id)) { pendingBridgeMethod.delete(id); sandbox.__bridgeCallback(id, r); } }, delay);
    },
    cancelCall(id) {
      rec.bridgeCancels.push(id);
      if (env.cancelResponds === false) return;
      const method = pendingBridgeMethod.get(id);
      const r = env.cancelResult ? env.cancelResult(id, method) : undefined;
      if (r === 'never') return;
      setTimeout(() => { if (pendingBridge.delete(id)) { pendingBridgeMethod.delete(id); sandbox.__bridgeCallback(id, r === undefined ? 'ERROR: 已取消' : r); } }, 0);
    },
  };
  sandbox.AndroidBridge = bridge;
  vm.createContext(sandbox);
  new vm.Script(src, { filename: 'index.html<script>' }).runInContext(sandbox);
  // 常用元素预设：skillSel/sysPrompt 值为空串即可；agent 步数默认 50
  return { sandbox, els, store, rec, bridge, pendingHttp, pendingBridge, pendingBridgeMethod };
}
const sleep = ms => new Promise(r => setTimeout(r, ms));
async function waitFor(cond, ms) {
  const t0 = Date.now();
  while (Date.now() - t0 < (ms || 2000)) { if (cond()) return true; await sleep(5); }
  return cond();
}
function settle(p, ms) { // Promise 是否在 ms 内 settle（防卡死判定）
  return Promise.race([Promise.resolve(p).then(v => ({ ok: true, v }), e => ({ ok: false, v: String(e && e.message || e) })),
    sleep(ms || 1500).then(() => ({ ok: false, v: '__TIMEOUT_HANG__' }))]);
}
function toolMsgs(req) { return (req.messages || []).filter(x => x.role === 'tool'); }
const S = { baseUrl: 'https://model.test/v1', model: 'm', key: 'k' };
function mcpStorage(tools) {
  return { apkstudio_mcp: JSON.stringify([{ name: 'srv', url: 'https://mcp.test/mcp', token: '', sessionId: 'sess1', tools: tools || [{ name: 'echo', description: 'echo', inputSchema: { type: 'object', properties: {} } }] }]) };
}

const tests = [];
function test(group, name, fn) { tests.push({ group, name, fn }); }
function assert(cond, msg) { if (!cond) throw new Error(msg || '断言失败'); }

/* ---------- 基线/回归（基线 v2.7.1 应全过） ---------- */
test('baseline', 'JS 语法可编译（node vm.Script）', async () => {
  new vm.Script(src);
});
test('baseline', '正常 tool_calls：执行→结果回传→完成→agentRun 归 null', async () => {
  const { sandbox, rec } = load({ modelQueue: [
    { content: '', tool_calls: [{ id: 'c1', type: 'function', function: { name: 'todo_write', arguments: '{"items":["a"]}' } }] },
    { content: '做完了' }] });
  sandbox.sendAgent('任务', S);
  assert(await waitFor(() => sandbox.agentRun === null), 'agent 未结束（卡死）');
  assert(rec.modelReqs.length === 2, '模型请求数=' + rec.modelReqs.length);
  const tm = toolMsgs(rec.modelReqs[1]);
  assert(tm.length === 1 && tm[0].tool_call_id === 'c1' && /清单已更新/.test(tm[0].content), 'tool 结果回传不对: ' + JSON.stringify(tm));
  assert(sandbox.chatHistory.some(x => /做完了/.test(x.content)), '历史未记最终答复');
});
test('baseline', '正常 MCP 工具：runToolAsync 回文本', async () => {
  const { sandbox } = load({ storage: mcpStorage() });
  sandbox.refreshMcpTools();
  const r = await settle(sandbox.runToolAsync('mcp__0__echo', {}, null));
  assert(r.ok && r.v === 'mcp-ok', 'MCP 结果=' + JSON.stringify(r));
});
test('baseline', 'MCP HTTP 500：错误回传不卡死', async () => {
  const { sandbox } = load({ storage: mcpStorage(), mcpHandler: () => ({ status: 500, body: 'boom', headers: '{}' }) });
  sandbox.refreshMcpTools();
  const r = await settle(sandbox.runToolAsync('mcp__0__echo', {}, null));
  assert(r.ok && /ERROR: MCP/.test(r.v), '应回 ERROR，实际=' + JSON.stringify(r));
});
test('baseline', '未知工具：runToolAsync 回未知工具', async () => {
  const { sandbox } = load({});
  const r = await settle(sandbox.runToolAsync('no_such_tool', {}, null));
  assert(r.ok && /未知工具/.test(r.v), JSON.stringify(r));
});
test('baseline', '步数上限暂停后 stopAgent 收尾', async () => {
  const { sandbox } = load({ storage: { apkstudio_agent_steps: '1' }, modelQueue: [
    { content: '', tool_calls: [{ id: 'c1', type: 'function', function: { name: 'todo_write', arguments: '{"items":[]}' } }] },
    { content: '不应到达' }] });
  sandbox.sendAgent('任务', S);
  assert(await waitFor(() => sandbox.agentRun && sandbox.agentRun.paused), '未进入暂停');
  sandbox.stopAgent();
  assert(await waitFor(() => sandbox.agentRun === null), '暂停停止未收尾');
});
test('baseline', '模型请求在途 stopAgent：等 Java 取消确认后收尾', async () => {
  const { sandbox, rec, pendingHttp } = load({ modelQueue: [{ content: 'x' }] });
  // 让模型请求永不回话，只有 httpCancel 的确认回调能 settle
  sandbox.B.httpPost = (url, h, body, id) => { rec.http.push({ url, id }); pendingHttp.add(id); };
  sandbox.sendAgent('任务', S);
  await sleep(20);
  assert(sandbox.agentRun && sandbox.agentRun.httpPending, '应在模型在途');
  sandbox.stopAgent();
  assert(await waitFor(() => sandbox.agentRun === null), '取消确认后未收尾');
});

/* ---------- 第1步新验收 ---------- */
async function malformedCase(calls, opts) {
  opts = opts || {};
  const env = Object.assign({ modelQueue: [
    { content: '', tool_calls: calls },
    { content: '已纠正，完成' }] }, opts.env || {});
  const ctx = load(env);
  ctx.sandbox.sendAgent('任务', S);
  const finished = await waitFor(() => ctx.sandbox.agentRun === null);
  assert(finished, '畸形 tool_calls 后 agent 卡死（agentRun 未归 null）');
  assert(ctx.rec.modelReqs.length === 2, '应把错误回传模型再请求一次，实际请求数=' + ctx.rec.modelReqs.length);
  return ctx;
}
test('step1', '畸形①无 function：跳过不执行、ERROR 回模型、能完成', async () => {
  const ctx = await malformedCase([{ id: 'c1', type: 'function' }]);
  const tm = toolMsgs(ctx.rec.modelReqs[1]);
  assert(tm.length === 1 && tm[0].tool_call_id === 'c1' && /ERROR/.test(tm[0].content), 'tool 错误回传不对: ' + JSON.stringify(tm));
  const asst = ctx.rec.modelReqs[1].messages.find(x => x.tool_calls);
  assert(asst && asst.tool_calls[0].function && typeof asst.tool_calls[0].function.name === 'string',
    '回传的 assistant tool_calls 未净化: ' + JSON.stringify(asst));
});
test('step1', '畸形②arguments 非合法 JSON：不执行工具、ERROR 回模型', async () => {
  const ctx = await malformedCase([{ id: 'c1', type: 'function', function: { name: 'run_command', arguments: '{bad json' } }]);
  assert(ctx.rec.bridge.length === 0, '畸形参数仍执行了工具: ' + JSON.stringify(ctx.rec.bridge));
  const tm = toolMsgs(ctx.rec.modelReqs[1]);
  assert(tm.length === 1 && /ERROR/.test(tm[0].content) && /JSON/.test(tm[0].content), '应回 JSON 错误: ' + JSON.stringify(tm));
});
test('step1', '畸形③a tool_call 为 null：不卡死、ERROR 回模型', async () => {
  const ctx = await malformedCase([null]);
  const tm = toolMsgs(ctx.rec.modelReqs[1]);
  assert(tm.length === 1 && /ERROR/.test(tm[0].content) && tm[0].tool_call_id, JSON.stringify(tm));
});
test('step1', '畸形③b 缺 function.name：不卡死、ERROR 回模型', async () => {
  const ctx = await malformedCase([{ id: 'c9', type: 'function', function: { arguments: '{}' } }]);
  const tm = toolMsgs(ctx.rec.modelReqs[1]);
  assert(tm.length === 1 && tm[0].tool_call_id === 'c9' && /ERROR/.test(tm[0].content), JSON.stringify(tm));
});
test('step1', '畸形③c arguments 解析后非对象（"123"/"[1]"）：不执行、ERROR 回模型', async () => {
  for (const a of ['123', '[1]', '"x"', 'null']) {
    const ctx = await malformedCase([{ id: 'c1', type: 'function', function: { name: 'run_command', arguments: a } }]);
    assert(ctx.rec.bridge.length === 0, 'arguments=' + a + ' 仍执行');
    assert(/ERROR/.test(toolMsgs(ctx.rec.modelReqs[1])[0].content), 'arguments=' + a + ' 未回 ERROR');
  }
});
test('step1', '畸形③d tool_calls 非数组：不卡死、错误回模型后完成', async () => {
  const ctx = await malformedCase({ id: 'c1' });
  const msgs2 = JSON.stringify(ctx.rec.modelReqs[1].messages);
  assert(/tool_calls/.test(msgs2) && /ERROR|不合法/.test(msgs2), '未把结构错误回模型: ' + msgs2.slice(-400));
});
test('step1', '混合：畸形跳过 + 正常工具照常执行，两条结果都回传', async () => {
  const ctx = await malformedCase([
    { id: 'bad', type: 'function' },
    { id: 'good', type: 'function', function: { name: 'todo_write', arguments: '{"items":["x"]}' } }]);
  const tm = toolMsgs(ctx.rec.modelReqs[1]);
  assert(tm.length === 2, 'tool 结果应 2 条: ' + JSON.stringify(tm));
  assert(/ERROR/.test(tm[0].content) && /清单已更新/.test(tm[1].content), JSON.stringify(tm));
});
test('step1', '畸形后能继续下一条任务', async () => {
  const { sandbox, rec } = load({ modelQueue: [
    { content: '', tool_calls: [{ id: 'c1', type: 'function' }] },
    { content: '第一条完' }, { content: '第二条完' }] });
  sandbox.sendAgent('第一条', S);
  assert(await waitFor(() => sandbox.agentRun === null), '第一条卡死');
  sandbox.sendAgent('第二条', S);
  assert(await waitFor(() => sandbox.agentRun === null && rec.modelReqs.length === 3), '第二条未完成');
  assert(sandbox.chatHistory.some(x => /第二条完/.test(x.content)), '第二条未记历史');
});
test('step1', 'chain 抛错（runToolAsync 拒绝）：错误回模型或收尾，不卡死且能下一条', async () => {
  const { sandbox, rec } = load({ modelQueue: [
    { content: '', tool_calls: [{ id: 'c1', type: 'function', function: { name: 'todo_write', arguments: '{}' } }] },
    { content: '收到错误，完成' }, { content: '下一条完' }] });
  vm.runInContext("runToolAsync=function(){return Promise.reject(new Error('boom-tool'))}", sandbox);
  sandbox.sendAgent('任务', S);
  assert(await waitFor(() => sandbox.agentRun === null), '工具拒绝后卡死');
  const tm = rec.modelReqs[1] ? toolMsgs(rec.modelReqs[1]) : [];
  assert(tm.length === 1 && /ERROR|boom-tool/.test(tm[0].content), '工具错误未回模型: ' + JSON.stringify(tm));
  vm.runInContext("runToolAsync=undefined", sandbox); // 下一条不用工具
  sandbox.sendAgent('下一条', S);
  assert(await waitFor(() => sandbox.agentRun === null && sandbox.chatHistory.some(x => /下一条完/.test(x.content))), '下一条未完成');
});
test('step1', 'loop 同步抛错（agentToolsAll 抛）：finish 收尾不卡死', async () => {
  const { sandbox } = load({ modelQueue: [{ content: 'x' }] });
  vm.runInContext("agentToolsAll=function(){throw new Error('boom-loop')}", sandbox);
  sandbox.sendAgent('任务', S);
  assert(await waitFor(() => sandbox.agentRun === null), 'loop 抛错后卡死');
  assert(sandbox.chatHistory.some(x => /boom-loop|内部错误/.test(x.content)), '错误未记入历史: ' + JSON.stringify(sandbox.chatHistory));
});
test('step1', 'MCP runToolAsync：callMcpTool 拒绝 → ERROR 回传不卡死', async () => {
  const { sandbox } = load({ storage: mcpStorage() });
  sandbox.refreshMcpTools();
  vm.runInContext("callMcpTool=function(){return Promise.reject(new Error('mcp-boom'))}", sandbox);
  const r = await settle(sandbox.runToolAsync('mcp__0__echo', {}, null));
  assert(r.ok && /ERROR/.test(r.v) && /mcp-boom/.test(r.v), JSON.stringify(r));
});
test('step1', 'MCP 真实链路异常（工具表含 null + session 轮换）：不卡死、结果回传', async () => {
  const ctx = load({ storage: mcpStorage([{ name: 'echo', description: 'e', inputSchema: { type: 'object', properties: {} } }, null]),
    modelQueue: [
      { content: '', tool_calls: [{ id: 'c1', type: 'function', function: { name: 'mcp__0__echo', arguments: '{}' } }] },
      { content: '完成' }],
    mcpHandler: parsed => ({ status: 200, headers: JSON.stringify({ 'mcp-session-id': 'sess2' }),
      body: JSON.stringify({ jsonrpc: '2.0', id: parsed.id, result: { content: [{ type: 'text', text: 'mcp-ok' }] } }) }) });
  ctx.sandbox.refreshMcpTools();
  ctx.sandbox.sendAgent('任务', S);
  assert(await waitFor(() => ctx.sandbox.agentRun === null), 'MCP 异常链路卡死');
  const tm = toolMsgs(ctx.rec.modelReqs[1]);
  assert(tm.length === 1 && tm[0].content.length > 0, 'MCP 结果未回传: ' + JSON.stringify(tm));
});
test('step1', 'MCP 超时：看门狗取消+Java 确认后 ERROR 回传不卡死', async () => {
  const { sandbox } = load({ storage: mcpStorage(), mcpHandler: () => 'never' });
  sandbox.refreshMcpTools();
  vm.runInContext('httpTimeoutSec=function(){return 0.05}', sandbox);
  const r = await settle(sandbox.runToolAsync('mcp__0__echo', {}, null), 3000);
  assert(r.ok && /ERROR/.test(r.v) && /超时/.test(r.v), JSON.stringify(r));
});
test('step1', 'stopAgent 无在途（非暂停阶段）：直接 finish', async () => {
  const { sandbox } = load({});
  let finished = '';
  sandbox.agentRun = { stopped: false, stopping: false, httpPending: false, toolPending: 0, phase: 'tool',
    paused: false, finished: false, pendingBridge: {}, statusEl: makeEl('s'),
    finish: t => { finished = t; sandbox.agentRun = null; } };
  sandbox.stopAgent();
  assert(finished !== '', '无在途时 stopAgent 未直接 finish');
});
test('step1', 'stopAgent 有在途不假停止：httpPending 时不直接 finish', async () => {
  const { sandbox } = load({});
  let finished = false;
  sandbox.agentRun = { stopped: false, stopping: false, httpPending: true, toolPending: 0, phase: 'model',
    paused: false, finished: false, pendingBridge: {}, statusEl: makeEl('s'), httpCancelFn: () => {},
    finish: () => { finished = true; } };
  sandbox.stopAgent();
  await sleep(30);
  assert(!finished, '有在途却直接 finish（假停止）');
  if (sandbox.agentRun && sandbox.agentRun.stopTimer) clearInterval(sandbox.agentRun.stopTimer);
});
test('step1', '工具在途 stopAgent：Java 取消确认后收尾且能下一条', async () => {
  const { sandbox, rec } = load({ bridgeHandler: () => 'never', modelQueue: [
    { content: '', tool_calls: [{ id: 'c1', type: 'function', function: { name: 'list_dir', arguments: '{"path":"/x"}' } }] },
    { content: '下一条完' }] });
  sandbox.sendAgent('任务', S);
  assert(await waitFor(() => rec.bridge.length === 1), '工具未启动');
  sandbox.stopAgent();
  assert(await waitFor(() => sandbox.agentRun === null), '工具取消确认后未收尾');
  sandbox.sendAgent('下一条', S);
  assert(await waitFor(() => sandbox.agentRun === null && sandbox.chatHistory.some(x => /下一条完/.test(x.content))), '下一条未完成');
});

test('step1', 'MCP 在途 stopAgent：取消确认后收尾', async () => {
  const { sandbox, rec } = load({ storage: mcpStorage(), mcpHandler: () => 'never', modelQueue: [
    { content: '', tool_calls: [{ id: 'c1', type: 'function', function: { name: 'mcp__0__echo', arguments: '{}' } }] }] });
  sandbox.refreshMcpTools();
  sandbox.sendAgent('任务', S);
  assert(await waitFor(() => rec.mcpReqs.length === 1), 'MCP 未启动');
  sandbox.stopAgent();
  assert(await waitFor(() => sandbox.agentRun === null), 'MCP 取消确认后未收尾');
});
test('step1', '快照在途 stopAgent：取消确认后收尾', async () => {
  const { sandbox, rec } = load({ bridgeHandler: () => 'never', modelQueue: [{ content: 'x' }] });
  sandbox.wsPath = '/ws/test';
  sandbox.sendAgent('任务', S);
  assert(await waitFor(() => rec.bridge.length === 1 && rec.bridge[0].method === 'snapshotBegin'), '快照未启动');
  sandbox.stopAgent();
  assert(await waitFor(() => sandbox.agentRun === null), '快照取消确认后未收尾');
});
test('step1', '缺 id / arguments 为对象（接口变体）：修复配对后照常执行', async () => {
  const { sandbox, rec } = load({ modelQueue: [
    { content: '', tool_calls: [{ type: 'function', function: { name: 'todo_write', arguments: { items: ['y'] } } }] },
    { content: '完成' }] });
  sandbox.sendAgent('任务', S);
  assert(await waitFor(() => sandbox.agentRun === null), '卡死');
  const tm = toolMsgs(rec.modelReqs[1]);
  const asst = rec.modelReqs[1].messages.find(x => x.tool_calls);
  assert(tm.length === 1 && /清单已更新/.test(tm[0].content), JSON.stringify(tm));
  assert(tm[0].tool_call_id && tm[0].tool_call_id === asst.tool_calls[0].id, 'id 配对不一致');
  assert(asst.tool_calls[0].function.arguments === '{"items":["y"]}', 'arguments 未净化为 JSON 串');
});
test('step1', '模型反复畸形：步数上限暂停（不死循环），停止可收尾', async () => {
  const bad = { content: '', tool_calls: [{ id: 'c1', type: 'function' }] };
  const { sandbox } = load({ storage: { apkstudio_agent_steps: '2' }, modelQueue: [bad, bad, bad, bad] });
  sandbox.sendAgent('任务', S);
  assert(await waitFor(() => sandbox.agentRun && sandbox.agentRun.paused), '未在步数上限暂停');
  sandbox.stopAgent();
  assert(await waitFor(() => sandbox.agentRun === null), '暂停停止未收尾');
});
test('step1', '桥结果变换抛错（read_file 回非字符串）：工具错误回传不卡死', async () => {
  const { sandbox } = load({ bridgeHandler: () => 12345 });
  const r = await settle(sandbox.runToolAsync('read_file', { path: '/x' }, null));
  assert(r.ok && /工具错误/.test(r.v), JSON.stringify(r));
});


/* ---------- 第2步：停止竞态闭环 ---------- */
const AI_STORAGE = { apkstudio_ai: JSON.stringify({ baseUrl: 'https://model.test/v1', model: 'm', key: 'k' }) };
test('step2', '压力50次：快照阶段停止→立刻新任务，无双并发无泄漏', async () => {
  let snapCount = 0;
  const modelQueue = [];
  for (let i = 0; i < 50; i++) modelQueue.push({ content: 'done-' + i });
  const ctx = load({ storage: AI_STORAGE, modelQueue,
    bridgeHandler: method => {
      if (method === 'snapshotBegin') { snapCount++; return snapCount % 2 === 1 ? 'never' : 'snap-' + snapCount; }
      return 'bridge-ok:' + method;
    } });
  const { sandbox, rec } = ctx;
  sandbox.wsPath = '/ws/test';
  sandbox.document.getElementById('agentMode').checked = true;
  for (let i = 0; i < 50; i++) {
    sandbox.sendAgent('任务' + i, S);
    assert(await waitFor(() => sandbox.agentRun && rec.bridge.filter(b => b.method === 'snapshotBegin').length === i * 2 + 1),
      '第' + i + '次快照未启动');
    sandbox.sendAgent('下一条' + i, S); // 停止前先排队，模拟立刻新任务
    sandbox.stopAgent();
    assert(await waitFor(() => sandbox.agentRun === null && sandbox.chatQueue.length === 0 &&
      rec.modelReqs.length === i + 1), '第' + i + '次新任务未完成或双并发');
    assert(Object.keys(sandbox.bridgeCancels).length === 0, '第' + i + '次 bridgeCancels 泄漏');
    assert(ctx.pendingBridge.size === 0, '第' + i + '次 pendingBridge 泄漏');
    assert(sandbox.unpackInFlight === 0 && !sandbox.stopGateBlocked, '第' + i + '次闸门泄漏');
  }
  assert(rec.clearIf.length === 50, '新任务收尾应按 owner 清 active 50 次，实际 ' + rec.clearIf.length);
  const owners = new Set(rec.clearIf.map(x => x.owner));
  assert(owners.size === 50, 'owner 应每次不同');
  rec.clearIf.forEach((x, i) => assert(x.id === 'snap-' + (i * 2 + 2) && x.ws === '/ws/test' && /^r\d+_/.test(x.owner),
    'clearIf 参数不对: ' + JSON.stringify(x)));
});
test('step2', '未确认停止：明示未确认、下一任务被闸门拦、确认后自动开始', async () => {
  const ctx = load({ storage: AI_STORAGE, modelQueue: [
      { content: '', tool_calls: [{ id: 'c1', type: 'function', function: { name: 'run_command', arguments: '{"cmd":"sleep 9"}' } }] },
      { content: '第二条完' }],
    bridgeHandler: method => {
      if (method === 'snapshotBegin') return 'snap-1';
      if (method === 'runShellTimeout') return 'partial-out\n[[UNCONFIRMED_STOP]] 未确认停止：进程树终止未确认';
      if (method === 'killConfirmStatus') return 'never';
      return 'bridge-ok:' + method;
    } });
  const { sandbox, rec } = ctx;
  sandbox.wsPath = '/ws/test';
  sandbox.document.getElementById('agentMode').checked = true;
  sandbox.sendAgent('长命令', S);
  assert(await waitFor(() => rec.bridge.some(b => b.method === 'runShellTimeout')), '工具未启动');
  sandbox.sendAgent('第二条', S); // 排队
  assert(await waitFor(() => sandbox.agentRun === null), '第一条未收尾');
  await sleep(30);
  assert(sandbox.stopGateBlocked === true, '未确认停止闸门未生效');
  assert(sandbox.chatQueue.length === 1 && rec.modelReqs.length === 1, '下一任务提前开始了');
  const logText = sandbox.document.getElementById('chatLog').children.map(c => c.textContent).join('\n');
  assert(/未确认停止/.test(logText), '状态未明示未确认停止: ' + logText);
  assert(!/Java 已确认/.test(logText), '未确认却写 Java 已确认');
  assert(rec.clearIf.length === 1 && rec.clearIf[0].id === 'snap-1', '收尾未按 id/owner 清 active');
  // Java 轮询确认全灭后解除闸门
  const pollId = [...ctx.pendingBridgeMethod.entries()].find(([, m]) => m === 'killConfirmStatus')[0];
  ctx.pendingBridge.delete(pollId); ctx.pendingBridgeMethod.delete(pollId);
  sandbox.__bridgeCallback(pollId, 'CONFIRMED');
  assert(await waitFor(() => sandbox.agentRun === null && rec.modelReqs.length === 2 &&
    sandbox.chatHistory.some(x => /第二条完/.test(x.content))), '确认后下一任务未自动开始/完成');
  assert(!sandbox.stopGateBlocked, '闸门未解除');
});
test('step2', 'Agent 运行中手工回滚/清理被拦截，状态一致', async () => {
  const ctx = load({ bridgeHandler: () => 'never' });
  const { sandbox, rec, els } = ctx;
  sandbox.wsPath = '/ws/test';
  sandbox.sendAgent('任务', S);
  assert(await waitFor(() => rec.bridge.length === 1 && rec.bridge[0].method === 'snapshotBegin'), '快照未启动');
  const before = rec.bridge.length;
  sandbox.snapRollback('snap-x', '');
  assert(/已拦截手工回滚/.test(els.toast.textContent), '回滚未拦截: ' + els.toast.textContent);
  sandbox.snapClean();
  assert(/已拦截清理快照/.test(els.toast.textContent), '清理未拦截: ' + els.toast.textContent);
  assert(rec.bridge.length === before, '拦截后仍发了桥调用: ' + JSON.stringify(rec.bridge.slice(before)));
  sandbox.stopAgent();
  assert(await waitFor(() => sandbox.agentRun === null), '停止未收尾');
  // 停止后可回滚（桥回 never 只验证发出）
  sandbox.snapRollback('snap-x', '');
  assert(rec.bridge.some(b => b.method === 'snapshotRollback'), '停止后回滚未发出');
});
test('step2', '快速切换两 APK：取消旧解包，最终与最后选择一致', async () => {
  const ctx = load({ bridgeHandler: (method, args) => {
    if (method === 'openWorkspace') return args[1] === 'com.a' ? 'never' : '/ws/com.b';
    if (method === 'analyzeApk') return JSON.stringify({ pkg: 'com.b', label: 'B' });
    return 'bridge-ok:' + method;
  } });
  const { sandbox, rec } = ctx;
  sandbox.openWorkspace('/a.apk', 'com.a', 'A', { name: 'A', pkg: 'com.a', path: '/a.apk' });
  assert(sandbox.unpackInFlight === 1, 'A 解包未计数');
  sandbox.sendAgent('解包中任务', S); // 应排队不抢跑快照
  assert(sandbox.chatQueue.length === 1 && !sandbox.agentRun, '解包中 Agent 抢跑');
  sandbox.chatQueue.length = 0;
  sandbox.openWorkspace('/b.apk', 'com.b', 'B', { name: 'B', pkg: 'com.b', path: '/b.apk' });
  const aCall = rec.bridge.find(b => b.method === 'openWorkspace' && b.args[1] === 'com.a');
  assert(rec.bridgeCancels.includes(aCall.id), '旧解包未被取消');
  assert(await waitFor(() => sandbox.wsPath === '/ws/com.b' && sandbox.unpackInFlight === 0),
    '最终工作区不是最后选择的 B: wsPath=' + sandbox.wsPath + ' unpack=' + sandbox.unpackInFlight);
  assert(sandbox.current.pkg === 'com.b', 'current 不是 B');
  await sleep(30);
  assert(sandbox.wsPath === '/ws/com.b', '旧解包迟到回调污染了最终选择');
});
test('step2', '终端未确认停止：明示未确认、下一条被拦、确认后可跑', async () => {
  let shellCount = 0;
  const ctx = load({ bridgeHandler: method => {
    if (method === 'runShellTimeout') { shellCount++; return shellCount === 1
      ? 'partial\n[[UNCONFIRMED_STOP]] 未确认停止' : 'ok2'; }
    if (method === 'killConfirmStatus') return 'never';
    return 'bridge-ok:' + method;
  } });
  const { sandbox, rec, els } = ctx;
  sandbox.document.getElementById('termCmd').value = 'sleep 9';
  sandbox.runTerm();
  assert(await waitFor(() => !sandbox.termRunning), '终端未收尾');
  assert(/未确认停止/.test(els.termOut.textContent) && !/Java 已确认/.test(els.termOut.textContent),
    '终端未明示未确认停止: ' + els.termOut.textContent);
  sandbox.runTerm();
  await sleep(20);
  assert(shellCount === 1, '未确认停止期间下一条终端命令提前跑了');
  const pollId = [...ctx.pendingBridgeMethod.entries()].find(([, m]) => m === 'killConfirmStatus')[0];
  ctx.pendingBridge.delete(pollId); ctx.pendingBridgeMethod.delete(pollId);
  sandbox.__bridgeCallback(pollId, 'CONFIRMED');
  assert(await waitFor(() => !sandbox.stopGateBlocked), '闸门未解除');
  sandbox.runTerm();
  assert(await waitFor(() => shellCount === 2 && !sandbox.termRunning), '确认后终端不能跑');
});
test('step2', '迟到快照 begin 按自己 owner 清，不碰新任务 owner', async () => {
  const ctx = load({ storage: AI_STORAGE, modelQueue: [{ content: '新任务完' }],
    bridgeHandler: method => method === 'snapshotBegin' ? 'never' : 'bridge-ok:' + method,
    cancelResult: (id, method) => method === 'snapshotBegin' ? 'snap-late' : undefined });
  const { sandbox, rec } = ctx;
  sandbox.wsPath = '/ws/test';
  sandbox.document.getElementById('agentMode').checked = true;
  sandbox.sendAgent('旧任务', S);
  assert(await waitFor(() => rec.bridge.length === 1), '旧快照未启动');
  const oldOwner = rec.bridge[0].args[2];
  assert(/^r\d+_/.test(oldOwner), 'snapshotBegin 未带 owner: ' + JSON.stringify(rec.bridge[0].args));
  sandbox.stopAgent();
  assert(await waitFor(() => sandbox.agentRun === null), '旧任务未收尾');
  assert(rec.clearIf.length === 1 && rec.clearIf[0].owner === oldOwner && rec.clearIf[0].id === 'snap-late',
    '迟到 begin 未按自己 owner 清: ' + JSON.stringify(rec.clearIf));
});

/* ---------- 第3步：接线最后一公里 ---------- */
test('step3', 'Manifest warnings 到达用户：警告行解析+界面 mfResult 可见+Agent 回传', async () => {
  const ctx = load({ bridgeHandler: method => {
    if (method === 'manifestEdit') return 'OK Manifest 已修改\n警告: 权限已存在，未重复添加: android.permission.CAMERA\n警告: 原有 versionCodeMajor=2 已保留\n{"pkg":"com.x","warnings":["权限已存在，未重复添加: android.permission.CAMERA"]}';
    if (method === 'manifestInfo') return JSON.stringify({ pkg: 'com.x', versionName: '1.0', versionCode: 3, label: 'X', permissions: [], components: [] });
    return 'bridge-ok:' + method;
  } });
  const { sandbox, els } = ctx;
  sandbox.wsPath = '/ws/com.x';
  sandbox.mfOrig = { versionName: '1.0', versionCode: '3', label: 'X', permissions: [] };
  sandbox.document.getElementById('mfVersionName').value = '2.0';
  sandbox.document.getElementById('mfResult'); sandbox.document.getElementById('toast');
  sandbox.manifestSave();
  assert(await waitFor(() => /权限已存在/.test(els.mfResult.textContent)), 'mfResult 未显示 warning: ' + els.mfResult.textContent);
  assert(/versionCodeMajor=2/.test(els.mfResult.textContent), '第二条 warning 丢失: ' + els.mfResult.textContent);
  assert((els.mfResult.textContent.match(/权限已存在/g) || []).length === 1, 'warning 重复: ' + els.mfResult.textContent);
  assert(/有警告/.test(els.toast.textContent), 'toast 未提示警告: ' + els.toast.textContent);
  const r = await settle(sandbox.runToolAsync('manifest_edit', { versionName: '2.0' }, null));
  assert(r.ok && /⚠️ 权限已存在/.test(r.v) && /versionCodeMajor/.test(r.v), 'Agent 未收到 warnings: ' + JSON.stringify(r));
});
test('step3', 'dex_search 描述与实现一致：defined/referenced 标注透传 Agent', async () => {
  const ctx = load({ bridgeHandler: method => method === 'dexSearch'
    ? JSON.stringify({ total: 2, hits: ['classes.dex  [defined] Lcom/example/Foo;', 'classes.dex  [referenced] Lcom/example/Bar;'],
        truncated: false, dexCount: 1, searchedDex: 1, errors: [],
        classDefinedHits: 1, classReferencedHits: 1, scope: 'classes: defined+referenced' })
    : 'bridge-ok:' + method });
  const { sandbox } = ctx;
  sandbox.wsPath = '/ws/com.x';
  const desc = sandbox.agentToolsAll().find(t => t.function.name === 'dex_search').function.description;
  assert(/\[defined\]/.test(desc) && /\[referenced\]/.test(desc) && !/只列已定义/.test(desc), '描述与实现不一致: ' + desc);
  const r = await settle(sandbox.runToolAsync('dex_search', { keyword: 'example', mode: 'classes' }, null));
  assert(r.ok && /已定义 1 条、仅引用 1 条/.test(r.v) && /\[defined\] Lcom\/example\/Foo;/.test(r.v)
    && /\[referenced\] Lcom\/example\/Bar;/.test(r.v), '标注未透传: ' + JSON.stringify(r));
});
test('step3', 'arsc/dex 未命中子串提示接线到 UI alert', async () => {
  const alerts = [];
  const ctx = load({ bridgeHandler: method => {
    if (method === 'arscReplace') return 'ERROR: 没找到该字符串，未修改。整串精确匹配未命中；有 3 条 entry 仅子串包含该串。只有子串命中不能整串替换：先用 arsc_strings 搜出整条原文';
    if (method === 'dexReplace') return 'ERROR: 没替换到，未修改任何 dex。整串精确匹配未命中；有 2 条 string_ids 仅子串包含该串，只有子串命中不能整串替换：先用 dex_search（strings）搜出整条原文';
    return 'bridge-ok:' + method;
  } });
  const { sandbox } = ctx;
  sandbox.alert = t => alerts.push(String(t));
  sandbox.wsPath = '/ws/com.x';
  sandbox.document.getElementById('arscOld').value = 'sub';
  sandbox.document.getElementById('arscNew').value = 'xyz';
  sandbox.arscReplaceUi();
  assert(await waitFor(() => alerts.length === 1), 'arsc alert 未出现');
  assert(/仅子串包含/.test(alerts[0]) && /整条原文/.test(alerts[0]), 'arsc 子串提示未到达: ' + alerts[0]);
  sandbox.document.getElementById('dexOld').value = 'sub';
  sandbox.document.getElementById('dexNew').value = 'xyz';
  sandbox.dexReplaceUi();
  assert(await waitFor(() => alerts.length === 2), 'dex alert 未出现');
  assert(/仅子串包含/.test(alerts[1]) && /整条原文/.test(alerts[1]), 'dex 子串提示未到达: ' + alerts[1]);
});
test('step3', 'splits 文件打开走 openWorkspaceSplits，报告渲染来源/声明且合并按钮可点', async () => {
  const ctx = load({ bridgeHandler: (method, args) => {
    if (method === 'openWorkspaceSplits') return '/ws/com.file';
    if (method === 'analyzeApk') return JSON.stringify({ pkg: 'com.file', label: 'F', framework: '原生',
      versionName: '1.0', versionCode: 1, permissions: [], splits: ['/data/split_config.apk'],
      splitsSource: 'installed', manifestSplit: true });
    return 'bridge-ok:' + method;
  } });
  const { sandbox, rec, els } = ctx;
  sandbox.__pickCallback('/sdcard/base.apk\ncom.file\nFileApp');
  assert(await waitFor(() => sandbox.wsPath === '/ws/com.file' && sandbox.report), '文件打开未完成');
  const call = rec.bridge.find(b => b.method === 'openWorkspaceSplits');
  assert(call && call.args[2] === '[]', '文件路径未走 openWorkspaceSplits 兜底: ' + JSON.stringify(rec.bridge));
  const html = els.report.innerHTML;
  assert(/split 来源：同包名已安装应用（installed/.test(html), 'splitsSource 未渲染: ' + html.slice(0, 400));
  assert(/Manifest split 声明：是/.test(html), 'manifestSplit 未渲染');
  assert(/onclick="mergeSplitsUi\(\)"/.test(html) && !/mergeSplitsUi\(\)"[^>]*disabled/.test(html),
    '合并按钮不可点: ' + html.slice(html.indexOf('Split'), html.indexOf('Split') + 600));
});
test('step3', 'packVersion 不拼 code：只填 name 时 code=0，倒退给可操作提示不死路', async () => {
  let packArgs = null, packResult = 'OK 打包完成\n产物路径: /ws/out/mod.apk\n大小: 1 字节';
  const ctx = load({ bridgeHandler: (method, args) => {
    if (method === 'packApkEx') { packArgs = args; return packResult; }
    return 'bridge-ok:' + method;
  } });
  const { sandbox, els } = ctx;
  sandbox.wsPath = '/ws/com.x';
  sandbox.document.getElementById('newVersion').value = '9.9.9';
  sandbox.document.getElementById('newVersionCode').value = '';
  sandbox.packVersion();
  assert(await waitFor(() => packArgs !== null), 'packApkEx 未调用');
  assert(packArgs[2] === '9.9.9' && packArgs[3] === 0, 'code 被拼出来了: ' + JSON.stringify(packArgs));
  assert(await waitFor(() => /产物路径/.test(els.packResult.textContent)), '打包结果未显示');
  packResult = 'ERROR: 打包失败[版本号] versionCode 不能倒退：当前 100，传了 5，未做任何修改';
  sandbox.document.getElementById('newVersionCode').value = '5';
  sandbox.packVersion();
  assert(await waitFor(() => /可操作改法/.test(els.packResult.textContent)), '倒退无改法提示: ' + els.packResult.textContent);
  assert(/大于当前值 100/.test(els.packResult.textContent) && /清空 versionCode/.test(els.packResult.textContent),
    '倒退提示不可操作: ' + els.packResult.textContent);
  sandbox.document.getElementById('newVersionCode').value = '12a';
  packArgs = null;
  sandbox.packVersion();
  await sleep(20);
  assert(packArgs === null && /纯整数/.test(els.toast.textContent), '非法 code 未拦: ' + els.toast.textContent);
});
test('step3', 'crashExtract 同步 Java：时间下限+包名精确 token 过滤', async () => {
  const { sandbox } = load({});
  const now = Date.now() / 1000;
  const seg = (ts, pkg) => ts.toFixed(3) + ' 111 111 E AndroidRuntime: FATAL EXCEPTION: main\n'
    + ts.toFixed(3) + ' 111 111 E AndroidRuntime: Process: ' + pkg + ', PID: 111\n'
    + ts.toFixed(3) + ' 111 111 E AndroidRuntime: java.lang.RuntimeException: boom';
  const own = sandbox.crashExtract(seg(now - 60, 'com.example'), 'com.example');
  assert(/最近崩溃段/.test(own) && /Process: com\.example,/.test(own), '本包名近期崩溃未认: ' + own.slice(0, 200));
  const other = sandbox.crashExtract(seg(now - 60, 'com.example2'), 'com.example');
  assert(!/最近崩溃段/.test(other), '子串包名 com.example2 冒充: ' + other.slice(0, 200));
  const old = sandbox.crashExtract(seg(now - 3600, 'com.example'), 'com.example');
  assert(!/最近崩溃段/.test(old), '一小时前旧崩溃冒充本次: ' + old.slice(0, 200));
  const noTs = sandbox.crashExtract('FATAL EXCEPTION: main\nProcess: com.example, PID: 1', 'com.example');
  assert(!/最近崩溃段/.test(noTs), '无时间戳 FATAL 被当本次崩溃');
  const mixed = sandbox.crashExtract(seg(now - 3600, 'com.example') + '\n' + seg(now - 30, 'com.example2')
    + '\n' + seg(now - 20, 'com.example'), 'com.example');
  assert(/最近崩溃段/.test(mixed), '混合日志未找到合格段');
});
test('step3', 'openProject 降级报告明示未分析（degraded/split 未知/合并按钮）', async () => {
  const ctx = load({ bridgeHandler: method => {
    if (method === 'analyzeWorkspace') return 'ERROR: 未知异步方法 analyzeWorkspace';
    if (method === 'manifestInfo') return JSON.stringify({ pkg: 'com.proj', label: 'P', versionName: '1.0',
      versionCode: 2, permissions: [], components: [{ name: '.Main', type: 'activity', exported: true }] });
    return 'bridge-ok:' + method;
  } });
  const { sandbox, els } = ctx;
  sandbox.openProject('/ws/com.proj', 'com.proj');
  assert(await waitFor(() => sandbox.report && sandbox.report.degraded), '未降级: ' + JSON.stringify(sandbox.report));
  assert(/降级报告/.test(sandbox.report.warnings.join(' ')) && /未分析|未统计/.test(sandbox.report.warnings.join(' ')),
    '降级未明示: ' + JSON.stringify(sandbox.report.warnings));
  assert(sandbox.report.splitsSource === 'unknown' && sandbox.report.manifestSplit === null, 'split 状态未标未知');
  const html = els.report.innerHTML;
  assert(/降级报告（部分未分析）/.test(html) && /split 来源：未知/.test(html) && /onclick="mergeSplitsUi\(\)"/.test(html),
    '降级报告渲染不全: ' + html.slice(0, 500));
});
test('step3', 'insertChat 暂停态顺序：插入项先于旧排队消息', async () => {
  const ctx = load({ storage: Object.assign({}, AI_STORAGE, { apkstudio_agent_steps: '1' }),
    modelQueue: [
      { content: '', tool_calls: [{ id: 'c1', type: 'function', function: { name: 'todo_write', arguments: '{"items":[]}' } }] },
      { content: '插入完' }, { content: '旧排队完' }] });
  const { sandbox, rec } = ctx;
  sandbox.document.getElementById('agentMode').checked = true;
  sandbox.sendAgent('原任务', S);
  assert(await waitFor(() => sandbox.agentRun && sandbox.agentRun.paused), '未进入暂停');
  sandbox.chatQueue.push('旧排队消息'); sandbox.renderQueue();
  sandbox.document.getElementById('chatInput').value = '插入项要求';
  sandbox.insertChat();
  assert(await waitFor(() => rec.modelReqs.length >= 3
    && sandbox.chatHistory.some(x => /旧排队完/.test(x.content))), '插入/排队未跑完: reqs=' + rec.modelReqs.length);
  const u1 = JSON.stringify(rec.modelReqs[1].messages);
  const u2 = JSON.stringify(rec.modelReqs[2].messages);
  assert(/插入项要求/.test(u1) && !/旧排队消息/.test(u1.split('插入项要求')[0].slice(-200)),
    '插入项未先跑: ' + u1.slice(-300));
  assert(/旧排队消息/.test(u2), '旧排队未后跑: ' + u2.slice(-300));
});
test('step3', '保存代次防双存：切文件后旧保存未完不许再存，回调不碰新状态', async () => {
  const ctx = load({ bridgeHandler: method => method === 'writeFile' ? 'never' : 'bridge-ok:' + method });
  const { sandbox, rec, els } = ctx;
  sandbox.wsPath = '/ws/com.x';
  sandbox.editPath = '/ws/com.x/a.txt'; sandbox.setEditMode('text-full');
  sandbox.document.getElementById('editor').value = 'aaa';
  sandbox.saveFile();
  assert(sandbox.editSaving, '保存未进入在途');
  sandbox.saveFile();
  assert(rec.bridge.filter(b => b.method === 'writeFile').length === 1, '双存发出了两次 writeFile');
  sandbox.resetEditorState(); // 模拟切文件/工作区
  assert(sandbox.editSaving, 'reset 清掉了在途保存标记（双存窗口）');
  sandbox.editPath = '/ws/com.x/b.txt'; sandbox.setEditMode('text-full');
  sandbox.document.getElementById('editor').value = 'bbb';
  sandbox.saveFile();
  assert(rec.bridge.filter(b => b.method === 'writeFile').length === 1, '旧保存未完就存了新文件');
  const wid = [...ctx.pendingBridgeMethod.entries()].find(([, m]) => m === 'writeFile')[0];
  ctx.pendingBridge.delete(wid); ctx.pendingBridgeMethod.delete(wid);
  sandbox.__bridgeCallback(wid, 'OK');
  assert(await waitFor(() => !sandbox.editSaving), '旧保存回调未清在途标记');
  assert(sandbox.editPath === '/ws/com.x/b.txt', '旧保存回调污染了新编辑器状态');
  sandbox.saveFile();
  assert(rec.bridge.filter(b => b.method === 'writeFile').length === 2, '旧保存完成后新文件仍不能存');
});
test('step3', 'openWorkspace 解包失败状态一致：恢复原工作区不留错位', async () => {
  const ctx = load({ bridgeHandler: method => {
    if (method === 'openWorkspaceSplits') return 'ERROR: split 解包失败: 坏包';
    return 'bridge-ok:' + method;
  } });
  const { sandbox, els } = ctx;
  sandbox.wsPath = '/ws/com.old'; sandbox.curDir = '/ws/com.old';
  sandbox.current = { name: 'Old', pkg: 'com.old', path: '/old.apk' };
  sandbox.report = { pkg: 'com.old', label: 'Old', framework: '原生', versionName: '1.0', permissions: [] };
  sandbox.reportForWs = '/ws/com.old';
  sandbox.openWorkspace('/sdcard/new.apk', 'com.new', 'New', { name: 'New', pkg: 'com.new', path: '/sdcard/new.apk', fromFile: true });
  assert(await waitFor(() => sandbox.unpackInFlight === 0 && /已恢复原工作区/.test(els.toast.textContent)),
    '失败未恢复: toast=' + els.toast.textContent + ' wsPath=' + sandbox.wsPath);
  assert(sandbox.wsPath === '/ws/com.old' && sandbox.current.pkg === 'com.old'
    && sandbox.report && sandbox.report.pkg === 'com.old' && sandbox.reportForWs === '/ws/com.old',
    '状态错位: wsPath=' + sandbox.wsPath + ' current=' + JSON.stringify(sandbox.current));
});

/* ---------- 第4步：验证层最小版 ---------- */
const structured = (status, message, checks, warnings) => JSON.stringify({
  status, statusLabel: { verified: '成功且已验证', unverified: '成功但未验证',
    partial: 'PARTIAL 部分完成', failed: '失败' }[status],
  message, checks: checks || [], warnings: warnings || [] });
test('step4', '结构化档位解析：四档只认 status，旧 OK 不报已验证', async () => {
  const { sandbox } = load({});
  for (const st of ['verified', 'unverified', 'partial', 'failed']) {
    const p = sandbox.parseResult(structured(st, 'msg-' + st, ['chk']));
    assert(p.status === st && p.structured, st + ' 解析不对: ' + JSON.stringify(p));
    assert(sandbox.formatResult(p).indexOf('[状态: ' + st + ' ') === 0,
      st + ' 档位未显示: ' + sandbox.formatResult(p));
  }
  assert(/验证: chk/.test(sandbox.formatResult(structured('verified', 'm', ['chk']))),
    '验证项日志不可见');
  const legacyOk = sandbox.parseResult('OK 打包完成\n产物路径: /ws/out/a.apk');
  assert(legacyOk.status === 'unverified', '旧 OK 冒充已验证: ' + legacyOk.status);
  assert(/未验证，不报已验证/.test(sandbox.formatResult(legacyOk)), '旧格式未明示未验证');
  assert(sandbox.parseResult('PARTIAL 已启动').status === 'partial', '旧 PARTIAL 档位不对');
  assert(sandbox.parseResult('ERROR: 坏了').status === 'failed', '旧 ERROR 档位不对');
  // message 里写 OK 也不能翻档：status=failed 就是 failed
  assert(sandbox.parseResult(structured('failed', 'OK 看似成功')).status === 'failed',
    '文本前缀翻了档位');
});
test('step4', 'Manifest 档位到 UI+Agent：verified 显示验证项，非法 exported failed 不报已验证', async () => {
  let mfResult = structured('verified', 'Manifest 已修改',
    ['编辑产物复读解析比对目标值一致（逻辑层）', '系统 getPackageArchiveInfo 解析比对目标值一致（版本名/应用名/权限/exported）',
     '落盘后复读磁盘 Manifest 与目标一致']);
  const ctx = load({ bridgeHandler: method => {
    if (method === 'manifestEdit') return mfResult;
    if (method === 'manifestInfo') return JSON.stringify({ pkg: 'com.x', versionName: '2.0',
      versionCode: 3, label: 'X', permissions: [], components: [] });
    return 'bridge-ok:' + method;
  } });
  const { sandbox, els } = ctx;
  sandbox.wsPath = '/ws/com.x';
  sandbox.mfOrig = { versionName: '1.0', versionCode: '3', label: 'X', permissions: [] };
  sandbox.document.getElementById('mfVersionName').value = '2.0';
  sandbox.document.getElementById('mfResult'); sandbox.document.getElementById('toast');
  sandbox.manifestSave();
  assert(await waitFor(() => /\[状态: verified 成功且已验证\]/.test(els.mfResult.textContent)),
    'UI 未显示 verified 档位: ' + els.mfResult.textContent);
  assert(/验证: 系统 getPackageArchiveInfo/.test(els.mfResult.textContent),
    'UI 验证项不可见: ' + els.mfResult.textContent);
  const r1 = await settle(sandbox.runToolAsync('manifest_edit', { versionName: '2.0' }, null));
  assert(r1.ok && /\[状态: verified/.test(r1.v) && /验证:/.test(r1.v),
    'Agent 未看到档位/验证项: ' + JSON.stringify(r1));
  mfResult = structured('failed',
    '系统解析 Manifest 与目标不一致，未落盘：[exported 组件不存在或同名多组件未消歧（非法 exported）：.Nope]',
    ['exported 组件不存在或同名多组件未消歧（非法 exported）：.Nope']);
  sandbox.mfOrig = { versionName: '1.0', versionCode: '3', label: 'X', permissions: [] };
  sandbox.document.getElementById('mfVersionName').value = '3.0';
  sandbox.manifestSave();
  assert(await waitFor(() => /\[状态: failed 失败\]/.test(els.mfResult.textContent)),
    '非法 exported UI 未报 failed: ' + els.mfResult.textContent);
  assert(!/verified/.test(els.mfResult.textContent), '非法 exported 冒充已验证');
  const r2 = await settle(sandbox.runToolAsync('manifest_edit',
    { exported: { '.Nope': true } }, null));
  assert(r2.ok && /\[状态: failed/.test(r2.v) && /非法 exported/.test(r2.v),
    'Agent 未收到 failed: ' + JSON.stringify(r2));
});
test('step4', '打包档位：verified 设产物路径+验证项可见，failed 不设安装路径', async () => {
  let packResult = structured('verified',
    '打包完成\n产物路径: /ws/out/mod.apk\n大小: 10 字节',
    ['系统 getPackageArchiveInfo 解析一致', '签名校验通过（ApkVerifier）',
     'zip 对齐复检通过（.so 1 个 4096 页对齐、resources.arsc 1 个 4 字节对齐）']);
  const ctx = load({ bridgeHandler: method =>
    method === 'packApkEx' ? packResult : 'bridge-ok:' + method });
  const { sandbox, els } = ctx;
  sandbox.wsPath = '/ws/com.x';
  sandbox.document.getElementById('newVersion').value = '2.0';
  sandbox.document.getElementById('newVersionCode').value = '';
  sandbox.packVersion();
  assert(await waitFor(() => /\[状态: verified/.test(els.packResult.textContent)),
    '打包 UI 未显示档位: ' + els.packResult.textContent);
  assert(/验证: 签名校验通过/.test(els.packResult.textContent)
    && /zip 对齐复检/.test(els.packResult.textContent), '验证项日志不可见');
  assert(sandbox.lastPackPath === '/ws/out/mod.apk', 'verified 未设产物路径');
  const r = await settle(sandbox.runToolAsync('pack_apk', {}, null));
  assert(r.ok && /\[状态: verified/.test(r.v), 'Agent 打包未见档位: ' + JSON.stringify(r));
  packResult = structured('failed',
    '打包产物验证失败，不要安装（产物保留供排查）\n打包完成\n产物路径: /ws/out/bad.apk',
    ['系统解析 exported 不一致：.Main 期望 true，系统 false']);
  sandbox.lastPackPath = '';
  sandbox.packVersion();
  assert(await waitFor(() => /\[状态: failed/.test(els.packResult.textContent)),
    '验证失败未报 failed: ' + els.packResult.textContent);
  assert(sandbox.lastPackPath === '', 'failed 产物被设为可安装路径: ' + sandbox.lastPackPath);
});
test('step4', '安装探活档位透传：partial 不二次 launch，Agent 看到 partial', async () => {
  const installResult = structured('partial',
    '安装成功 com.x\n启动探活：已发出启动 com.x，但进程未检出',
    ['安装成功已确认（pm Success/复查已装版本）', '启动探活未确认存活']);
  const ctx = load({ bridgeHandler: method =>
    method === 'installApk' ? installResult : 'bridge-ok:' + method });
  const { sandbox, rec, els } = ctx;
  sandbox.wsPath = '/ws/com.x';
  sandbox.current = { name: 'X', pkg: 'com.x', path: '/x.apk' };
  sandbox.lastPackPath = '/ws/out/mod.apk';
  sandbox.document.getElementById('packResult');
  sandbox.packInstall(true);
  assert(await waitFor(() => /\[状态: partial/.test(els.packResult.textContent)),
    '安装 UI 未显示 partial: ' + els.packResult.textContent);
  await sleep(30);
  assert(!rec.bridge.some(b => b.method === 'launchApp'),
    '结构化安装已探活却二次 launch: ' + JSON.stringify(rec.bridge));
  const r = await settle(sandbox.runToolAsync('install_apk',
    { path: '/ws/out/mod.apk', pkg: 'com.x' }, null));
  assert(r.ok && /\[状态: partial/.test(r.v) && /启动探活/.test(r.v),
    'Agent 未看到探活档位: ' + JSON.stringify(r));
  const r2 = await settle(sandbox.runToolAsync('launch_app', { pkg: 'com.x' }, null));
  assert(r2.ok && /\[状态: /.test(r2.v), 'launch_app 无档位: ' + JSON.stringify(r2));
});
test('step4', '快照 begin 失败中止任务：不调模型、不宣称可回滚', async () => {
  for (const beginResult of [
      structured('failed', '快照创建失败: 磁盘满'),
      'ERROR: 快照创建失败: 磁盘满']) {
    const ctx = load({ storage: AI_STORAGE, modelQueue: [{ content: '不应到达' }],
      bridgeHandler: method => method === 'snapshotBegin' ? beginResult
        : 'bridge-ok:' + method });
    const { sandbox, rec, els } = ctx;
    sandbox.wsPath = '/ws/com.x';
    sandbox.sendAgent('改个名字', S);
    assert(await waitFor(() => sandbox.agentRun === null), 'begin 失败后任务未收尾');
    assert(rec.modelReqs.length === 0, 'begin 失败仍调了模型: ' + rec.modelReqs.length);
    assert(sandbox.lastSnapId === '', 'begin 失败仍有 lastSnapId');
    const chatText = els.chatLog.children.map(c => c.textContent || '').join('\n');
    assert(/已中止本任务/.test(chatText) && /不可回滚/.test(chatText),
      '中止/不可回滚未明示: ' + chatText);
    assert(!sandbox.chatHistory.some(x => /可回滚。/.test(x.content)
      && !/不可回滚/.test(x.content)), '历史里宣称可回滚');
  }
});
test('step4', '快照成功/无工作区标注进系统消息，不预先宣称已快照', async () => {
  const ctx = load({ storage: AI_STORAGE, modelQueue: [{ content: '完' }],
    bridgeHandler: method => method === 'snapshotBegin' ? 'snap-42'
      : 'bridge-ok:' + method });
  ctx.sandbox.wsPath = '/ws/com.x';
  ctx.sandbox.sendAgent('任务', S);
  assert(await waitFor(() => ctx.sandbox.agentRun === null), '任务未结束');
  const sys1 = ctx.rec.modelReqs[0].messages[0].content;
  assert(/快照 snap-42 已创建，改坏可回滚/.test(sys1), '成功快照未标注: ' + sys1.slice(-200));
  assert(!/任务开始已自动快照/.test(sys1), '仍预先宣称已自动快照');
  const ctx2 = load({ storage: AI_STORAGE, modelQueue: [{ content: '完' }] });
  ctx2.sandbox.wsPath = '';
  ctx2.sandbox.sendAgent('任务', S);
  assert(await waitFor(() => ctx2.sandbox.agentRun === null), '无工作区任务未结束');
  const sys2 = ctx2.rec.modelReqs[0].messages[0].content;
  assert(/无工作区快照，修改不可回滚/.test(sys2), '无快照未明示: ' + sys2.slice(-200));
});

(async () => {
  console.log('目标: ' + htmlPath);
  let pass = 0, fail = 0; const byGroup = {};
  for (const t of tests) {
    unhandled = [];
    byGroup[t.group] = byGroup[t.group] || { pass: 0, fail: 0 };
    try {
      await Promise.race([t.fn(), sleep(8000).then(() => { throw new Error('测试本身超时 8s'); })]);
      pass++; byGroup[t.group].pass++;
      console.log('PASS [' + t.group + '] ' + t.name + (unhandled.length ? ' (unhandledRejection: ' + unhandled.join(';') + ')' : ''));
    } catch (e) {
      fail++; byGroup[t.group].fail++;
      console.log('FAIL [' + t.group + '] ' + t.name + ' :: ' + (e && e.message || e) +
        (unhandled.length ? ' (unhandledRejection: ' + unhandled.join(';') + ')' : ''));
    }
    await sleep(10);
  }
  console.log('----');
  for (const g of Object.keys(byGroup)) console.log(g + ': ' + byGroup[g].pass + ' pass / ' + byGroup[g].fail + ' fail');
  console.log('TOTAL: ' + pass + ' pass / ' + fail + ' fail / ' + tests.length + ' 项');
  process.exit(fail ? 1 : 0);
})();
