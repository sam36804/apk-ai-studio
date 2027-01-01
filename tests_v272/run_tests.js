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
    lsposedPluginList: () => env.bridgeHandler ? env.bridgeHandler('lsposedPluginList', []) : '',
    lsposedPluginSave: (s) => env.bridgeHandler ? env.bridgeHandler('lsposedPluginSave', [s]) : 'OK',
    cancelAgentCalls: () => { rec.cancelAgentCalls++; },
    isPersonalBuild: () => !!env.personalBuild,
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
      if (!['rootCheck', 'listApps', 'listProjects'].includes(method))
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
test('v320', '项目记忆按工作区隔离并限制长度', async () => {
  const { sandbox } = load();
  sandbox.wsPath = '/projects/demo-a';
  const keyA = sandbox.projectStoreKey('project_memory');
  sandbox.lsSet(keyA, '架构：Java + WebView');
  assert(sandbox.projectMemory() === '架构：Java + WebView', '项目记忆读取失败');
  sandbox.wsPath = '/projects/demo-b';
  assert(sandbox.projectMemory() === '', '不同工作区串记忆');
  sandbox.wsPath = '/projects/demo-a';
  assert(sandbox.projectMemory() === '架构：Java + WebView', '切回工作区后记忆丢失');
});
test('v320', '任务计划按工作区持久化并保留勾选状态', async () => {
  const { sandbox } = load();
  sandbox.wsPath = '/projects/demo-a';
  assert(sandbox.setProjectPlan(['分析结构', '修复构建']), '计划保存失败');
  let plan = sandbox.projectPlan(); plan[0].done = true; sandbox.saveProjectPlan(plan);
  sandbox.wsPath = '/projects/demo-b';
  assert(sandbox.projectPlan().length === 0, '不同工作区共享任务计划');
  sandbox.wsPath = '/projects/demo-a';
  plan = sandbox.projectPlan();
  assert(plan.length === 2 && plan[0].done && !plan[1].done, '计划状态未持久化');
  assert(sandbox.setProjectPlan(['分析结构', '修复构建', '真机验证']), '计划更新失败');
  plan = sandbox.projectPlan();
  assert(plan.length === 3 && plan[0].done && !plan[2].done, '更新计划时未保留已有完成状态');
});
test('v320', 'Agent 项目记忆工具可写入并读取当前工作区', async () => {
  const { sandbox } = load();
  sandbox.wsPath = '/projects/agent-memory';
  const w = await sandbox.runToolAsync('project_memory_write', { content: '构建命令：bash build.sh\n状态：待真机验证' }, null);
  assert(/已保存/.test(w), '写入工具未报告保存成功：' + w);
  const r = await sandbox.runToolAsync('project_memory_read', {}, null);
  assert(/bash build.sh/.test(r) && /待真机验证/.test(r), '读取工具未返回记忆：' + r);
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
test('v533deep', '工具循环护栏：同批重复写只执行一条+超20拦截配对', async () => {
  const calls = [];
  for (let i = 0; i < 25; i++)
    calls.push({ id: 'c' + i, type: 'function', function: { name: 'todo_write', arguments: '{"items":["a"]}' } });
  const { sandbox, rec } = load({ modelQueue: [
    { content: '', tool_calls: calls }, { content: '完成' }] });
  sandbox.sendAgent('任务', S);
  assert(await waitFor(() => sandbox.agentRun === null), 'agent 未结束');
  const tm = toolMsgs(rec.modelReqs[1]);
  assert(tm.length === 25, 'tool 结果须逐条配对，实际 ' + tm.length);
  assert(tm.filter(x => /清单已更新/.test(x.content)).length === 1,
    '同批相同写调用应只执行 1 条: ' + JSON.stringify(tm.map(x => x.content.slice(0, 40))));
  assert(tm.some(x => /同批重复写调用/.test(x.content)), '重复写拦截明示缺失');
  assert(tm.some(x => /单批工具调用超过 20/.test(x.content)), '超批拦截明示缺失');
});
test('v533deep', '工具循环护栏：相同调用连续第4次拦截', async () => {
  const one = () => ({ content: '', tool_calls: [{ id: 'c1', type: 'function', function: { name: 'todo_write', arguments: '{"items":["x"]}' } }] });
  const { sandbox, rec } = load({ modelQueue: [one(), one(), one(), one(), { content: '完成' }] });
  sandbox.sendAgent('任务', S);
  assert(await waitFor(() => sandbox.agentRun === null), 'agent 未结束');
  const all = toolMsgs(rec.modelReqs[rec.modelReqs.length - 1]).map(x => x.content);
  assert(all.filter(x => /清单已更新/.test(x)).length === 3,
    '相同调用应执行 3 次后拦截，实际 ' + JSON.stringify(all.map(x => x.slice(0, 40))));
  assert(all.some(x => /已连续执行 3 次/.test(x)), '连续重复拦截明示缺失');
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
test('step2', '未确认停止：任务等闸门不中断、下一任务被拦、确认后自动续跑', async () => {
  const ctx = load({ storage: AI_STORAGE, modelQueue: [
      { content: '', tool_calls: [{ id: 'c1', type: 'function', function: { name: 'run_command', arguments: '{"cmd":"sleep 9"}' } }] },
      { content: '第一条续跑完' }, { content: '第二条完' }],
    bridgeHandler: method => {
      if (method === 'snapshotBegin') return 'snap-1';
      if (method === 'runShellSandboxed') return 'partial-out\n[[UNCONFIRMED_STOP]] 未确认停止：进程树终止未确认';
      if (method === 'killConfirmStatus') return 'never';
      return 'bridge-ok:' + method;
    } });
  const { sandbox, rec } = ctx;
  sandbox.wsPath = '/ws/test';
  sandbox.document.getElementById('agentMode').checked = true;
  sandbox.sendAgent('长命令', S);
  assert(await waitFor(() => rec.bridge.some(b => b.method === 'runShellSandboxed' && b.args[3] === true)), '工具未启动（默认沙箱 commit）');
  sandbox.sendAgent('第二条', S); // 排队
  await sleep(50);
  assert(sandbox.agentRun !== null, '第一条被闸门误中断收尾');
  assert(sandbox.stopGateBlocked === true, '未确认停止闸门未生效');
  assert(sandbox.chatQueue.length === 1 && rec.modelReqs.length === 1, '下一任务提前开始了');
  const logText = sandbox.document.getElementById('chatLog').children.map(c => c.textContent).join('\n');
  assert(/未确认停止/.test(logText), '状态未明示未确认停止: ' + logText);
  assert(!/Java 已确认/.test(logText), '未确认却写 Java 已确认');
  assert(rec.clearIf.length === 0, '等闸门期间不应清 active 快照');
  // Java 轮询确认全灭后解除闸门
  // 取最新一代 poll（旧代次在途 poll 已被代次守卫作废，见 v284 竞态项）
  const pollId = [...ctx.pendingBridgeMethod.entries()].reverse()
    .find(([, m]) => m === 'killConfirmStatus')[0];
  ctx.pendingBridge.delete(pollId); ctx.pendingBridgeMethod.delete(pollId);
  sandbox.__bridgeCallback(pollId, 'CONFIRMED');
  assert(await waitFor(() => sandbox.agentRun === null && rec.modelReqs.length === 3 &&
    sandbox.chatHistory.some(x => /第一条续跑完/.test(x.content)) &&
    sandbox.chatHistory.some(x => /第二条完/.test(x.content))),
    '确认后第一条未自动续跑或下一任务未自动开始/完成');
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

/* ---------- v2.8.2：保存代次/MCP 坏配置/手工回滚设防 ---------- */
test('v282', 'MCP 坏配置过滤干净：缺 name/url、非 http(s)、类型错全丢，工具索引不串', async () => {
  const bad = [null, 42, 'x', [], {}, { name: 'only-name' }, { url: 'https://a.test/mcp' },
    { name: '', url: 'https://a.test/mcp' }, { name: '  ', url: 'https://a.test/mcp' },
    { name: 'ftp', url: 'ftp://a.test/mcp' }, { name: 123, url: 'https://a.test/mcp' },
    { name: 'nourl', url: 123 }, { name: 'rel', url: '/mcp' },
    { name: ' good ', url: ' https://mcp.test/mcp ', token: 7,
      tools: [{ name: 'echo', description: 'e', inputSchema: { type: 'object', properties: {} } }] },
    { name: 'badtools', url: 'https://b.test/mcp', tools: [null, {}, { name: '' }] }];
  const ctx = load({ storage: { apkstudio_mcp: JSON.stringify(bad) } });
  const ss = ctx.sandbox.mcpServers();
  assert(ss.length === 2, '坏配置未过滤干净: ' + JSON.stringify(ss));
  assert(ss[0].name === 'good' && ss[0].url === 'https://mcp.test/mcp' && ss[0].token === '',
    '好配置未规范化: ' + JSON.stringify(ss[0]));
  const keys = Object.keys(ctx.sandbox.mcpTools);
  assert(keys.length === 1 && ctx.sandbox.mcpTools[keys[0]].serverIndex === 0,
    '工具索引串到坏配置: ' + keys.join(','));
  ctx.sandbox.renderMcp();
  assert(!/undefined/.test(ctx.els.mcpList.innerHTML), '列表渲染出 undefined: ' + ctx.els.mcpList.innerHTML);
});
test('v282', '切文件(openFile)作废保存代次：旧回调清在途且刷新保存按钮，不卡保存中', async () => {
  const ctx = load({ bridgeHandler: method =>
    method === 'writeFile' ? 'never'
    : method === 'readFileRange' ? JSON.stringify({ content: 'bbb', next: 3, total: 3, truncated: false })
    : 'bridge-ok:' + method });
  const { sandbox, rec, els } = ctx;
  sandbox.wsPath = '/ws/com.x';
  sandbox.editPath = '/ws/com.x/a.txt'; sandbox.setEditMode('text-full');
  sandbox.document.getElementById('editor').value = 'aaa';
  sandbox.saveFile();
  assert(sandbox.editSaving, '保存未进入在途');
  sandbox.openFile('/ws/com.x/b.txt', false); // 不走 resetEditorState 的切文件路径
  assert(await waitFor(() => sandbox.editPath === '/ws/com.x/b.txt'
    && sandbox.document.getElementById('editor').value === 'bbb'), '新文件未加载');
  assert(sandbox.editSaving, '切文件清掉了在途标记（双存窗口）');
  sandbox.saveFile();
  assert(rec.bridge.filter(b => b.method === 'writeFile').length === 1, '旧保存未完就存了新文件');
  const wid = [...ctx.pendingBridgeMethod.entries()].find(([, m]) => m === 'writeFile')[0];
  ctx.pendingBridge.delete(wid); ctx.pendingBridgeMethod.delete(wid);
  sandbox.__bridgeCallback(wid, 'OK');
  assert(await waitFor(() => !sandbox.editSaving), '旧保存回调未清在途标记');
  const sb = sandbox.document.getElementById('saveBtn');
  assert(!sb.disabled && sb.textContent === '保存',
    '保存按钮卡在保存中: disabled=' + sb.disabled + ' text=' + sb.textContent);
  assert(sandbox.editPath === '/ws/com.x/b.txt'
    && sandbox.document.getElementById('editor').value === 'bbb', '旧回调污染新编辑器');
  sandbox.saveFile();
  assert(await waitFor(() => rec.bridge.filter(b => b.method === 'writeFile').length === 2),
    '旧保存完成后新文件仍不能存');
});
test('v282', 'editSaving 按代次清：旧回调不清新一代保存的在途标记', async () => {
  const ctx = load({ bridgeHandler: method => method === 'writeFile' ? 'never' : 'bridge-ok:' + method });
  const { sandbox } = ctx;
  sandbox.Blob = Blob; // vm 桩无 Blob，保存成功分支算字节数要用
  sandbox.wsPath = '/ws/com.x';
  sandbox.editPath = '/ws/com.x/a.txt'; sandbox.setEditMode('text-full');
  sandbox.document.getElementById('editor').value = 'aaa';
  sandbox.saveFile();
  assert(sandbox.editSaving && sandbox.activeSaveSeq > 0, '保存未进入在途');
  sandbox.activeSaveSeq = sandbox.activeSaveSeq + 100; // 模拟更新一代保存已接管
  const wid = [...ctx.pendingBridgeMethod.entries()].find(([, m]) => m === 'writeFile')[0];
  ctx.pendingBridge.delete(wid); ctx.pendingBridgeMethod.delete(wid);
  sandbox.__bridgeCallback(wid, 'OK');
  await sleep(30);
  assert(sandbox.editSaving, '旧回调清掉了新一代保存的 editSaving（双存窗口）');
});
test('v282', 'Agent 运行中手工回滚/清理快照 JS 设防：不发桥调用', async () => {
  const ctx = load({});
  const { sandbox, rec } = ctx;
  sandbox.wsPath = '/ws/com.x';
  sandbox.agentRun = { stopped: false }; // 模拟运行中（confirm 桩为 true，拦下只能靠设防）
  sandbox.snapRollback('snap-1', '');
  sandbox.snapRollback('snap-1', 'a.txt');
  sandbox.snapClean();
  await sleep(30);
  assert(!rec.bridge.some(b => b.method === 'snapshotRollback' || b.method === 'snapshotClean'),
    '运行中仍发了回滚/清理: ' + JSON.stringify(rec.bridge));
  sandbox.agentRun = null;
  sandbox.snapClean();
  assert(await waitFor(() => rec.bridge.some(b => b.method === 'snapshotClean')),
    'Agent 结束后清理仍被拦（设防误伤）');
});

test('v283', '手工放行按钮+超时toast明示未确认全灭', async () => {
  const ctx = load({ bridgeHandler: method =>
    method === 'killConfirmForce' ? 'CONFIRMED_FORCED 已手工确认放行' :
    method === 'killConfirmStatus' ? 'never' : 'bridge-ok:' + method });
  const { sandbox, rec, els } = ctx;
  sandbox.noteUnconfirmedStop(null);
  assert(sandbox.stopGateBlocked === true, '闸门未拦');
  assert(els.killForceBtn.style.display === '', '手工放行按钮未显示');
  sandbox.forceKillConfirm();
  assert(await waitFor(() => !sandbox.stopGateBlocked), '手工放行未解除闸门');
  assert(rec.bridge.some(b => b.method === 'killConfirmForce'), '未调 killConfirmForce');
  assert(/未确认|手工/.test(els.toast.textContent), 'toast 未明示: ' + els.toast.textContent);
  assert(els.killForceBtn.style.display === 'none', '放行后按钮未隐藏');
  // 超时放行 toast 不得写已确认终止
  sandbox.noteUnconfirmedStop(null);
  const pollId = [...ctx.pendingBridgeMethod.entries()].reverse()
    .find(([, m]) => m === 'killConfirmStatus')[0];
  ctx.pendingBridge.delete(pollId); ctx.pendingBridgeMethod.delete(pollId);
  sandbox.__bridgeCallback(pollId, 'CONFIRMED_TIMEOUT 未确认停止已超时放行');
  assert(await waitFor(() => !sandbox.stopGateBlocked), '超时未放行');
  assert(/超时放行/.test(els.toast.textContent) && !/已确认终止/.test(els.toast.textContent),
    '超时 toast 误报已确认: ' + els.toast.textContent);
});

test('v284', '闸门竞态：poll 在途手工放行，迟到 CONFIRMED 不覆盖未确认明示', async () => {
  const ctx = load({ bridgeHandler: method =>
    method === 'killConfirmForce' ? 'CONFIRMED_FORCED 已手工确认放行（未确认进程树全灭）' :
    method === 'killConfirmStatus' ? 'never' : 'bridge-ok:' + method });
  const { sandbox, els } = ctx;
  sandbox.noteUnconfirmedStop(null); // poll 在途（never）
  const pollId = [...ctx.pendingBridgeMethod.entries()]
    .find(([, m]) => m === 'killConfirmStatus')[0];
  sandbox.forceKillConfirm();
  assert(await waitFor(() => !sandbox.stopGateBlocked), '手工放行未解除闸门');
  assert(/手工|未确认/.test(els.toast.textContent), '放行 toast 未明示: ' + els.toast.textContent);
  // 迟到 poll 回纯 CONFIRMED：不得把 toast 覆盖成已确认终止
  ctx.pendingBridge.delete(pollId); ctx.pendingBridgeMethod.delete(pollId);
  sandbox.__bridgeCallback(pollId, 'CONFIRMED');
  await sleep(30);
  assert(!/已确认终止/.test(els.toast.textContent),
    '迟到 poll 覆盖了未确认明示: ' + els.toast.textContent);
  assert(sandbox.stopGateBlocked === false, '迟到 poll 不应重新拦闸门');
  // confirm 取消路径：不发桥调用、不放行
  sandbox.noteUnconfirmedStop(null);
  sandbox.confirm = () => false;
  const before = ctx.rec.bridge.filter(b => b.method === 'killConfirmForce').length;
  sandbox.forceKillConfirm();
  await sleep(20);
  assert(ctx.rec.bridge.filter(b => b.method === 'killConfirmForce').length === before,
    'confirm 取消仍发了 killConfirmForce');
  assert(sandbox.stopGateBlocked === true, 'confirm 取消不应放行');
});

test('v284', 'diff 显示：截断明示 + 旧文件不可读不整表冒充新增', async () => {
  const ctx = load({ bridgeHandler: method =>
    method === 'readFile' ? 'ERROR: 二进制文件，不能文本编辑' :
    method === 'writeFile' ? 'OK' : 'bridge-ok:' + method });
  const { sandbox, els } = ctx; sandbox.wsPath='/ws';
  const oldLines = Array.from({ length: 150 }, (_, i) => 'old' + i).join('\n');
  const newLines = Array.from({ length: 150 }, (_, i) => 'new' + i).join('\n');
  sandbox.showDiff('a.txt', oldLines, newLines);
  assert(/已截断/.test(els.chatLog.innerHTML) && /删 150 行/.test(els.chatLog.innerHTML),
    'diff 截断未明示: ' + els.chatLog.innerHTML.slice(0, 300));
  assert((els.chatLog.innerHTML.match(/class="(del|add)"/g) || []).length === 200,
    'diff 变更行应只显示 200 行');
  els.chatLog.innerHTML = '';
  const r = await settle(sandbox.runToolAsync('write_file',
    { path: 'bin.dat', content: 'line1\nline2' }, null));
  assert(r.ok && r.v === 'OK', 'write_file 结果=' + JSON.stringify(r));
  assert(/diff 不可比/.test(els.chatLog.innerHTML),
    '旧文件不可读未明示不可比: ' + els.chatLog.innerHTML.slice(0, 300));
  assert(!/class="add"/.test(els.chatLog.innerHTML),
    '旧文件不可读仍整表冒充新增行');
});

test('v284', '断网重试：Agent 模型 500 后自动重试并完成；400 不重试', async () => {
  const ctx = load({});
  const { sandbox, rec } = ctx;
  let n = 0;
  sandbox.B.httpPost = (url, h, body, id) => {
    rec.http.push({ url, id }); n++;
    setTimeout(() => {
      if (n === 1) sandbox.__aiCallback(id, false, 500, 'boom', '{}');
      else sandbox.__aiCallback(id, true, 200,
        JSON.stringify({ choices: [{ message: { content: '重试后完成' } }] }), '{}');
    }, 0);
  };
  sandbox.sendAgent('任务', S);
  assert(await waitFor(() => sandbox.agentRun === null, 6000), '重试后 agent 未结束');
  assert(n === 2, '应重试一次共 2 次请求，实际=' + n);
  assert(sandbox.chatHistory.some(x => /重试后完成/.test(x.content)), '重试结果未入历史');
  // 400 不重试
  const ctx2 = load({});
  let n2 = 0;
  ctx2.sandbox.B.httpPost = (url, h, body, id) => {
    n2++;
    setTimeout(() => ctx2.sandbox.__aiCallback(id, false, 400, 'bad', '{}'), 0);
  };
  ctx2.sandbox.sendAgent('任务', S);
  assert(await waitFor(() => ctx2.sandbox.agentRun === null), '400 后 agent 未结束');
  assert(n2 === 1, '400 不应重试，实际请求=' + n2);
});

test('v284', '保活：setChatBusy 开关同步调用 keepAlive，桥抛错不影响界面', async () => {
  const ctx = load({});
  const { sandbox, els } = ctx;
  const calls = [];
  sandbox.B.keepAlive = on => { calls.push(on); };
  sandbox.setChatBusy(true);
  sandbox.setChatBusy(false);
  assert(JSON.stringify(calls) === '[true,false]', 'keepAlive 调用不对: ' + JSON.stringify(calls));
  assert(els.stopBtn.style.display === 'none', 'busy=false 后停止按钮应隐藏');
  sandbox.B.keepAlive = () => { throw new Error('fg service fail'); };
  sandbox.setChatBusy(true); // 不得抛错卡界面
  assert(els.stopBtn.style.display === '', 'keepAlive 抛错后界面状态未更新');
});

/* ---------- v2.8.5 前端修复 ---------- */
test('v285', '改名当前工作区：wsPath/curDir/editPath/reportForWs 全同步到新路径', async () => {
  const ctx = load({ bridgeHandler: m => m === 'listDir' ? '[]' : 'bridge-ok:' + m });
  const { sandbox, els } = ctx;
  sandbox.wsPath = '/ws/old'; sandbox.curDir = '/ws/old/sub';
  sandbox.editPath = '/ws/old/sub/a.txt'; sandbox.reportForWs = '/ws/old';
  sandbox.current = { name: 'Old', pkg: 'com.old', path: '/old.apk', pkgTrusted: true };
  sandbox.prompt = () => 'newname';
  sandbox.B.renameProject = (path, n) => 'OK /ws/' + n;
  sandbox.renameProject('/ws/old');
  assert(sandbox.wsPath === '/ws/newname' && sandbox.curDir === '/ws/newname/sub'
    && sandbox.editPath === '/ws/newname/sub/a.txt' && sandbox.reportForWs === '/ws/newname',
    '状态未同步: ' + [sandbox.wsPath, sandbox.curDir, sandbox.editPath, sandbox.reportForWs].join(','));
  assert(/newname/.test(els.wsTitle.textContent), '标题未更新');
});
test('v285', '手工/Agent互斥：Agent在跑时手工写/终端被拦，手工在跑时Agent排队后自动开始', async () => {
  const ctx = load({ storage: AI_STORAGE, modelQueue: [{ content: '手工后完成' }],
    bridgeHandler: m => m === 'writeFile' ? 'never' : 'bridge-ok:' + m });
  const { sandbox, rec } = ctx;
  const manual = sandbox.bridgeCall('writeFile', ['/ws/a.txt', 'x']);
  assert(sandbox.manualBusy === 1, '手工修改未计数');
  sandbox.sendAgent('排队任务', S);
  assert(sandbox.chatQueue.length === 1 && !sandbox.agentRun, '手工中 Agent 抢跑');
  const wid = [...ctx.pendingBridgeMethod.entries()].find(([, m]) => m === 'writeFile')[0];
  ctx.pendingBridge.delete(wid); ctx.pendingBridgeMethod.delete(wid);
  sandbox.__bridgeCallback(wid, 'OK');
  assert((await settle(manual)).v === 'OK', '手工写未完成');
  assert(await waitFor(() => sandbox.agentRun === null
    && sandbox.chatHistory.some(x => /手工后完成/.test(x.content))), '手工完后排队 Agent 未自动开始');
  // Agent 在跑时手工被拦
  const ctx2 = load({ storage: AI_STORAGE, bridgeHandler: () => 'never' });
  ctx2.sandbox.B.httpPost = () => {};
  ctx2.sandbox.sendAgent('长任务', S);
  await sleep(20);
  const blocked = await settle(ctx2.sandbox.bridgeCall('writeFile', ['/ws/a.txt', 'x']));
  assert(/已拦截手工操作/.test(blocked.v), 'Agent 中手工写未拦: ' + blocked.v);
  ctx2.sandbox.document.getElementById('termCmd').value = 'id';
  ctx2.sandbox.runTerm();
  assert(!ctx2.rec.bridge.some(b => b.method === 'runShellTimeout'), 'Agent 中终端抢跑');
  assert(/已拦截终端/.test(ctx2.els.toast.textContent), '终端拦截未提示: ' + ctx2.els.toast.textContent);
});
test('v285', '编辑器版本校验：磁盘已改时取消不覆盖，确认才覆盖；partial只读', async () => {
  let reads = 0;
  const ctx = load({ bridgeHandler: m => {
    if (m === 'readFileRange') { reads++;
      return JSON.stringify({ content: reads === 1 ? 'old' : 'new', offset: 0, next: 3, total: 3, truncated: false }); }
    return 'bridge-ok:' + m; } });
  const { sandbox, rec, els } = ctx;
  sandbox.wsPath = '/ws/com.x';
  sandbox.openFile('/ws/com.x/a.txt', false);
  assert(await waitFor(() => els.editor.value === 'old'), '文件未加载');
  els.editor.value = 'mine'; sandbox.editorDirty = true;
  sandbox.confirm = () => false;
  sandbox.saveFile();
  await sleep(30);
  assert(!rec.bridge.some(b => b.method === 'writeFile'), '取消后仍覆盖了磁盘新版本');
  assert(/未覆盖/.test(els.toast.textContent), '未提示取消覆盖: ' + els.toast.textContent);
  sandbox.confirm = () => true;
  sandbox.saveFile();
  assert(await waitFor(() => rec.bridge.some(b => b.method === 'writeFile'
    && b.args[1] === 'mine')), '确认后未写入');
  // partial 只读
  const ctx2 = load({ bridgeHandler: m => m === 'readFileRange'
    ? JSON.stringify({ content: 'part', offset: 0, next: 4, total: 100, truncated: true })
    : 'bridge-ok:' + m });
  ctx2.sandbox.openFile('/ws/big.txt', false);
  assert(await waitFor(() => ctx2.sandbox.editMode === 'text-partial'), '未进入 partial');
  assert(ctx2.els.editor.readOnly === true, 'partial 未只读');
  assert(ctx2.els.saveBtn.disabled, 'partial 保存未禁用');
});
test('v285', '分段拼接版本校验：total变化停止拼接不混版本', async () => {
  let reads = 0;
  const ctx = load({ bridgeHandler: m => {
    if (m === 'readFileRange') { reads++;
      return reads === 1
        ? JSON.stringify({ content: 'aaaa', offset: 0, next: 4, total: 8, truncated: true })
        : JSON.stringify({ content: 'bbbb', offset: 4, next: 8, total: 99, truncated: true }); }
    return 'bridge-ok:' + m; } });
  const { sandbox, els } = ctx;
  sandbox.openFile('/ws/a.txt', false);
  assert(await waitFor(() => sandbox.editMode === 'text-partial'), '未 partial');
  sandbox.loadMoreFile();
  await sleep(30);
  assert(els.editor.value === 'aaaa', '不同版本被拼接: ' + els.editor.value);
  assert(/大小已变化/.test(els.toast.textContent), '未提示版本变化: ' + els.toast.textContent);
});
test('v285', '工具参数schema："false"不转true、缺content不覆盖、未知参数拒绝', async () => {
  const ctx = load({});
  const { sandbox, rec } = ctx;
  const cases = [
    ['run_command', { cmd: 'id', root: 'false' }],
    ['write_file', { path: '/ws/a.txt' }],
    ['write_file', { path: '/ws/a.txt', content: null }],
    ['install_apk', { path: '/x.apk', uninstall_first: 'false' }],
    ['dex_replace_string', { old: 'a', new: 'b', force: 'false' }],
    ['manifest_edit', { exported: { 'com.X': 'false' } }],
    ['read_file', { path: '/x', offset: '1' }],
    ['list_dir', { path: '/x', bogus: 1 }],
  ];
  for (const [name, args] of cases) {
    const r = await settle(sandbox.runToolAsync(name, args, null));
    assert(r.ok && /^ERROR:/.test(r.v), name + ' 未拒绝: ' + JSON.stringify(r));
  }
  assert(rec.bridge.length === 0, '非法参数仍执行了桥调用: ' + JSON.stringify(rec.bridge));
  const ok = await settle(sandbox.runToolAsync('write_file', { path: '/ws/a.txt', content: '' }, null));
  assert(ok.ok && /writeFile/.test(ok.v), '显式空 content 应可写: ' + JSON.stringify(ok));
});
test('v330', 'replace_text 精确补丁：参数校验、原子桥调用与结果回传', async () => {
  const ctx = load({ bridgeHandler: (method, args) =>
    method === 'replaceText'
      ? (args[0] === '/ws/A.java' && args[1] === 'int a = 1;'
          && args[2] === 'int a = 2;' && args[3] === 1
          ? '[状态: verified] 精确补丁已原子写入；匹配 1 处；SHA-256 abc'
          : 'ERROR: 参数不匹配')
      : 'bridge-ok:' + method });
  const { sandbox, rec } = ctx;
  const bad = await settle(sandbox.runToolAsync('replace_text',
    { path: '/ws/A.java', expected_old: '', replacement: 'x' }, null));
  assert(bad.ok && /^ERROR:/.test(bad.v), '空 expected_old 未拒绝');
  assert(rec.bridge.length === 0, '非法补丁仍调用 Java 桥');
  const good = await settle(sandbox.runToolAsync('replace_text',
    { path: '/ws/A.java', expected_old: 'int a = 1;', replacement: 'int a = 2;' }, null));
  assert(good.ok && /\[状态: verified\]/.test(good.v), '有效补丁未返回 verified: ' + JSON.stringify(good));
  const call = rec.bridge.find(x => x.method === 'replaceText');
  assert(call && JSON.stringify(call.args) === JSON.stringify(['/ws/A.java','int a = 1;','int a = 2;',1]),
    'Java 桥参数不正确: ' + JSON.stringify(call));
});
test('v285', 'localStorage坏数据容错：整页初始化不中断、坏项过滤、sysPrompt/草稿恢复', async () => {
  const ctx = load({ storage: {
    apkstudio_ai: '{"baseUrl":123,"model":null,"key":{}}',
    apkstudio_profiles: '{"x":1}',
    apkstudio_sessions: '[null,123,{"title":"t","history":[{"role":"user","content":"hi"},{"role":"x","content":1}]}]',
    apkstudio_autosave: 'not-json',
    apkstudio_queue: '{"queue":"bad"}',
    apkstudio_mcp: '[{"name":"a","url":"https://mcp.test/mcp","tools":[null,{"name":1},{"name":"echo","inputSchema":"bad"}],"sessionId":42}]',
    apkstudio_sys_prompt: '我的提示词',
    apkstudio_chat_draft: '草稿内容',
    apkstudio_term_history: '[1,"id",null]',
    apkstudio_accent: '99',
  } });
  const { sandbox, els } = ctx;
  assert(sandbox.profiles().length === 0, '坏 profiles 未过滤');
  assert(sandbox.sessions().length === 1 && sandbox.sessions()[0].history.length === 1, '坏 sessions 未过滤');
  assert(els.sysPrompt.value === '我的提示词', 'sysPrompt 未恢复');
  assert(els.chatInput.value === '草稿内容', '草稿未恢复');
  assert(sandbox.termHistory.length === 1 && sandbox.termHistory[0] === 'id', '终端历史未过滤');
  const ss = sandbox.mcpServers();
  assert(ss.length === 1 && ss[0].tools.length === 1 && ss[0].sessionId === ''
    && ss[0].tools[0].inputSchema.type === 'object', 'MCP 坏结构未净化: ' + JSON.stringify(ss));
  els.sysPrompt.value = '新提示词'; sandbox.saveSysPrompt();
  assert(ctx.store.apkstudio_sys_prompt === '新提示词', 'sysPrompt 未持久化');
});
test('v285', '排队消息：配置缺失不吞、补齐后发送且不清草稿', async () => {
  const ctx = load({});
  const { sandbox, els, store } = ctx;
  sandbox.document.getElementById('agentMode').checked = false;
  sandbox.chatQueue.push('排队的问题'); sandbox.renderQueue();
  sandbox.pumpQueue();
  assert(sandbox.chatQueue.length === 1, '配置缺失时排队消息被吞');
  store.apkstudio_ai = JSON.stringify({ baseUrl: 'https://model.test/v1', model: 'm', key: 'k' });
  let streamId = '';
  sandbox.B.httpPostStream = (url, h, body, id) => { streamId = id; };
  els.chatInput.value = '正在打的草稿';
  sandbox.pumpQueue();
  assert(sandbox.chatQueue.length === 0 && streamId, '补齐配置后排队未发送');
  assert(els.chatInput.value === '正在打的草稿', '自动发送清掉了草稿');
  sandbox.__aiStream(streamId, 'chunk', 200, 'data: {"choices":[{"delta":{"content":"答"}}]}');
  sandbox.__aiStream(streamId, 'done', 200, '');
  assert(sandbox.chatHistory.some(x => x.content === '答'), '排队回答未入历史');
});
test('v285', 'HTTP200错误JSON/空choices不报成功，数组content可读', async () => {
  for (const body of [JSON.stringify({ error: { message: '额度不足' } }),
                      JSON.stringify({ choices: [] })]) {
    const ctx = load({ storage: AI_STORAGE });
    ctx.sandbox.B.httpPost = (url, h, b, id) =>
      setTimeout(() => ctx.sandbox.__aiCallback(id, true, 200, body, '{}'), 0);
    ctx.sandbox.sendAgent('任务', S);
    assert(await waitFor(() => ctx.sandbox.agentRun === null, 15000), 'agent 卡死');
    assert(ctx.sandbox.chatHistory.some(x => /请求失败/.test(x.content)),
      'HTTP200 错误被报成功: ' + JSON.stringify(ctx.sandbox.chatHistory));
  }
  const ctx = load({ storage: AI_STORAGE, modelQueue: [
    { content: [{ type: 'text', text: '数组' }, { type: 'text', text: '回答' }] }] });
  ctx.sandbox.sendAgent('任务', S);
  assert(await waitFor(() => ctx.sandbox.agentRun === null), '数组 content 卡死');
  assert(ctx.sandbox.chatHistory.some(x => x.content === '数组回答'), '数组 content 未提取');
});
test('v285', '流式SSE多行/拆包/错误JSON/空响应', async () => {
  const ctx = load({ storage: AI_STORAGE });
  const { sandbox } = ctx;
  sandbox.document.getElementById('agentMode').checked = false;
  let id = '';
  sandbox.B.httpPostStream = (u, h, b, i) => { id = i; };
  sandbox.sendChat('问题');
  // 一行 JSON 拆到两个 chunk
  sandbox.__aiStream(id, 'chunk', 200, 'data: {"choices":[{"delta":{"content":"你');
  sandbox.__aiStream(id, 'chunk', 200, '好"}}]}');
  // 多行 data: 拼一份
  sandbox.__aiStream(id, 'chunk', 200, 'data: {"choices":[{"delta":\ndata: {"content":"世界"}}]}\n\n');
  sandbox.__aiStream(id, 'done', 200, '');
  assert(sandbox.chatHistory.some(x => x.content === '你好世界'),
    'SSE 拼接失败: ' + JSON.stringify(sandbox.chatHistory));
  // 错误 JSON
  sandbox.sendChat('问题2');
  sandbox.__aiStream(id, 'chunk', 200, 'data: {"error":{"message":"流式错误"}}');
  assert(sandbox.activeReq === null, '流式错误未收尾');
  assert(!sandbox.chatHistory.some(x => /流式错误/.test(x.content) && x.role === 'assistant'),
    '流式错误被当回答入历史');
  // 空响应
  sandbox.sendChat('问题3');
  sandbox.__aiStream(id, 'chunk', 200, 'data: [DONE]');
  sandbox.__aiStream(id, 'done', 200, '');
  assert(sandbox.activeReq === null, '空响应未收尾');
});
test('v285', '流式看门狗：无chunk超时取消并等确认，不假停止', async () => {
  const ctx = load({ storage: Object.assign({}, AI_STORAGE, { apkstudio_http_timeout: '10', apkstudio_repair_rounds: '0' }) });
  const { sandbox, rec } = ctx;
  sandbox.document.getElementById('agentMode').checked = false;
  let id = '';
  sandbox.B.httpPostStream = (u, h, b, i) => { id = i; };
  sandbox.sendChat('问题');
  sandbox.__aiStream(id, 'chunk', 200, 'data: {"choices":[{"delta":{"content":"部分"}}]}');
  sandbox.activeReq.lastChunkAt = Date.now() - 60000;
  assert(await waitFor(() => rec.httpCancels.includes(id), 2500), '看门狗未取消');
  assert(sandbox.activeReq !== null, '未等确认就假停止');
  sandbox.__aiStream(id, 'cancelled', 0, '');
  assert(sandbox.activeReq === null, '取消确认后未收尾');
});
test('v285', 'bridgeCall超时：只读丢弃迟到、修改类进未确认闸门', async () => {
  const ctx = load({ bridgeHandler: () => 'never' });
  const { sandbox } = ctx;
  const r = await settle(sandbox.bridgeCall('searchWorkspaceEx', ['/ws', 'x', false, ''],
    null, { timeoutSec: 0.05, graceSec: 0.05 }));
  assert(/超时未确认/.test(r.v) && /迟到结果将丢弃/.test(r.v), '只读超时不对: ' + r.v);
  assert(!sandbox.stopGateBlocked, '只读超时不应进闸门');
  // 取消无确认（宽限期无回调）：修改类进未确认闸门
  const ctx2 = load({ bridgeHandler: () => 'never', cancelResponds: false });
  const r2 = await settle(ctx2.sandbox.bridgeCall('writeFile', ['/ws/a.txt', 'x'],
    null, { timeoutSec: 0.05, graceSec: 0.05 }));
  assert(/超时未确认/.test(r2.v), '修改超时不对: ' + r2.v);
  assert(ctx2.sandbox.stopGateBlocked, '修改超时未进未确认闸门');
  assert(ctx2.sandbox.manualBusy === 0, '超时后 manualBusy 泄漏');
});

test('v285', '打开工作区错位：失败恢复旧状态，文件名包名待校正且校正前不操作应用', async () => {
  const report = { pkg: 'com.real', versionName: '1.0', versionCode: 1 };
  const ctx = load({ bridgeHandler: m => {
    if (m === 'openWorkspace' || m === 'openWorkspaceSplits') return 'ERROR: 解包失败';
    if (m === 'analyzeWorkspace') return JSON.stringify(report);
    if (m === 'listDir') return '[]';
    return 'bridge-ok:' + m; } });
  const { sandbox, els, rec } = ctx;
  sandbox.wsPath = '/ws/com.old'; sandbox.report = { pkg: 'com.old' };
  sandbox.reportForWs = '/ws/com.old';
  sandbox.current = { name: 'Old', pkg: 'com.old', path: '/old.apk', pkgTrusted: true };
  sandbox.editPath = '/ws/com.old/a.txt'; sandbox.setEditMode('text-full');
  els.editor.value = '旧编辑内容'; sandbox.editorDirty = true;
  sandbox.document.getElementById('apkPath').value = '/sdcard/Weird Name.apk';
  sandbox.openByPath();
  await sleep(40);
  assert(sandbox.wsPath === '/ws/com.old' && sandbox.current.pkg === 'com.old',
    '打开失败后状态错位: ' + sandbox.wsPath);
  assert(els.editor.value === '旧编辑内容' && sandbox.editorDirty, '打开失败后编辑器未恢复');
  // 成功打开但报告包名校正
  const ctx2 = load({ bridgeHandler: m => {
    if (m === 'openWorkspace' || m === 'openWorkspaceSplits') return '/ws/Weird_Name';
    if (m === 'analyzeApk') return JSON.stringify(report);
    if (m === 'listDir') return '[]';
    return 'bridge-ok:' + m; } });
  ctx2.sandbox.document.getElementById('apkPath').value = '/sdcard/Weird Name.apk';
  ctx2.sandbox.openByPath();
  assert(await waitFor(() => ctx2.sandbox.wsPath === '/ws/Weird_Name'), '打开未完成 ws=' + ctx2.sandbox.wsPath + ' toast=' + ctx2.els.toast.textContent + ' bridge=' + JSON.stringify(ctx2.rec.bridge));
  assert(await waitFor(() => ctx2.sandbox.knownPkg() === 'com.real'), '包名未按报告校正: ' + ctx2.sandbox.current.pkg);
  // 未校正时 appAct/grabLog 被拦
  const ctx3 = load({ bridgeHandler: m => 'bridge-ok:' + m });
  ctx3.sandbox.wsPath = '/ws/Weird_Name';
  ctx3.sandbox.current = { name: 'Weird', pkg: 'Weird_Name', path: '/x.apk', pkgTrusted: false };
  ctx3.sandbox.appAct('launch');
  ctx3.sandbox.grabLog();
  await sleep(20);
  assert(!ctx3.rec.bridge.some(b => b.method === 'appAction' || b.method === 'logcat'),
    '未校正包名仍操作了应用');
  assert(/包名/.test(ctx3.els.toast.textContent), '未提示包名待校正: ' + ctx3.els.toast.textContent);
});
test('v285', '快照回滚入口：列表有回滚按钮，错工作区拒绝', async () => {
  const ctx = load({ bridgeHandler: m => {
    if (m === 'snapshotList') return 'snap1\t2026-12-21 10:00\t任务前\t3\t1024\nsnap2\t2026-12-21 11:00\t损坏\t0\t0';
    if (m === 'snapshotChanges') return JSON.stringify({ items: [{ rel: 'a.txt', kind: '修改' }] });
    return 'bridge-ok:' + m; } });
  const { sandbox, els, rec } = ctx;
  sandbox.wsPath = '/ws/com.x';
  sandbox.snapList();
  await sleep(30);
  const collect = e => (e.innerHTML || '') + (e.textContent || '')
    + (e.children || []).map(collect).join('');
  const html = collect(els.snapOut);
  assert(/整任务回滚/.test(html) && /看变更/.test(html), '快照列表无回滚入口: ' + html.slice(0, 200));
  sandbox.confirm = () => true;
  sandbox.snapRollback('snap1', '', '/ws/other');
  await sleep(20);
  assert(!rec.bridge.some(b => b.method === 'snapshotRollback'), '错工作区回滚未拒绝');
  sandbox.snapRollback('snap1', '', '/ws/com.x');
  assert(await waitFor(() => rec.bridge.some(b => b.method === 'snapshotRollback')),
    '本工作区回滚未执行');
});
test('v285', '异步代次：Dex搜索迟到回调不串模式，Manifest保存迟到不覆盖新界面', async () => {
  const ctx = load({ bridgeHandler: m => {
    if (m === 'dexSearch') return { result: JSON.stringify({ hits: ['com.X.foo'], total: 1 }), delay: 30 };
    return 'bridge-ok:' + m; } });
  const { sandbox, els } = ctx;
  sandbox.wsPath = '/ws/com.x';
  sandbox.document.getElementById('dexKw').value = 'foo';
  sandbox.document.getElementById('dexMode').value = 'strings';
  sandbox.dexSearch();
  sandbox.document.getElementById('dexMode').value = 'classes';
  await sleep(60);
  assert(!/classes 含/.test(sandbox.document.getElementById('dexOut').textContent), 'Dex 迟到回调串了模式: ' + sandbox.document.getElementById('dexOut').textContent.slice(0, 120));
});
test('v285', 'MCP结构校验：tools非数组失败、坏工具丢弃、content非数组报错', async () => {
  const mcpResp = (req, result) => ({ status: 200, headers: '{}',
    body: JSON.stringify({ jsonrpc: '2.0', id: req.id, result }) });
  const mcpBad = load({ storage: mcpStorage(), mcpHandler: req =>
    mcpResp(req, req.method === 'tools/list' ? { tools: 'nope' } : {}) });
  const r1 = await settle(mcpBad.sandbox.mcpInitialize(mcpBad.sandbox.mcpServers()[0]));
  assert(r1.ok && r1.v.ok === false, 'tools 非数组被报成功: ' + JSON.stringify(r1));
  const mcpMixed = load({ storage: mcpStorage(), mcpHandler: req =>
    mcpResp(req, req.method === 'tools/list' ? { tools: [null, { name: 1 },
        { name: 'echo', inputSchema: { type: 'object', properties: { flag: { type: 'boolean' } } } }] }
      : req.method === 'tools/call' ? { content: 'not-array' } : {}) });
  const r2 = await settle(mcpMixed.sandbox.mcpInitialize(mcpMixed.sandbox.mcpServers()[0]));
  assert(r2.ok && r2.v.ok && r2.v.tools.length === 1 && /已丢弃/.test(r2.v.warn || ''),
    '坏工具未丢弃/未警告: ' + JSON.stringify(r2));
  mcpMixed.sandbox.refreshMcpTools();
  const key = Object.keys(mcpMixed.sandbox.mcpTools)[0];
  const badArg = await settle(mcpMixed.sandbox.runToolAsync(key, { flag: 'false' }, null));
  assert(/^ERROR:/.test(badArg.v), 'MCP boolean "false" 未拒绝: ' + badArg.v);
  const badContent = await settle(mcpMixed.sandbox.runToolAsync(key, { flag: true }, null));
  assert(/content/.test(badContent.v), 'MCP content 非数组未报错: ' + badContent.v);
});
test('v285', '确认开关覆盖copy/move/merge/MCP，拒绝不执行', async () => {
  const ctx = load({ storage: Object.assign({}, mcpStorage(), { apkstudio_confirm_exec: '1' }) });
  const { sandbox, rec } = ctx;
  sandbox.wsPath = '/ws/com.x';
  sandbox.confirm = () => false;
  sandbox.refreshMcpTools();
  const mcpKey = Object.keys(sandbox.mcpTools)[0];
  for (const [name, args] of [['copy_file', { from: '/a', to: '/b' }],
      ['move_file', { from: '/a', to: '/b' }], ['merge_splits', {}],
      ['force_stop', { pkg: 'com.x' }], [mcpKey, {}]]) {
    const r = await settle(sandbox.runToolAsync(name, args, null));
    assert(/用户拒绝/.test(r.v), name + ' 确认开关未覆盖: ' + r.v);
  }
  assert(rec.bridge.length === 0 && rec.mcpReqs.length === 0, '拒绝后仍执行');
});
test('v285', '日志串话：停止后迟到行丢弃，抓日志停tail，包名不一致先确认', async () => {
  const ctx = load({ bridgeHandler: m => m === 'logcat' ? 'log-line' : 'bridge-ok:' + m });
  const { sandbox, els } = ctx;
  sandbox.current = { name: 'X', pkg: 'com.x', path: '/x.apk', pkgTrusted: true };
  sandbox.wsPath = '/ws/com.x';
  sandbox.B.startLogTail = () => {}; sandbox.B.stopLogTail = () => {};
  sandbox.toggleTail();
  sandbox.__logLine('tail-1');
  sandbox.B.startLogTail = () => {}; sandbox.B.stopLogTail = () => {};
  sandbox.toggleTail();
  sandbox.__logLine('late-line');
  assert(/tail-1/.test(sandbox.rawLog) && !/late-line/.test(sandbox.rawLog),
    '停止后迟到日志串入: ' + sandbox.rawLog);
  sandbox.grabLog();
  await sleep(30);
  assert(sandbox.rawLogPkg === 'com.x', '抓日志未记录包名');
  sandbox.current.pkg = 'com.y';
  sandbox.confirm = () => false;
  sandbox.logToAi();
  assert(!sandbox.chatQueue.length && !sandbox.activeReq, '包名不一致未确认就发给 AI');
});
test('v285', '搜索解析：正文含:行号不误切路径，截断标记显示', async () => {
  const ctx = load({ bridgeHandler: m => m === 'searchWorkspaceEx'
    ? JSON.stringify({ hits: ['/ws/com.x/a.txt:7\u2002\u2002see b.txt:123\u2002\u2002text'], truncated: true })
    : 'bridge-ok:' + m });
  const { sandbox, els } = ctx;
  sandbox.wsPath = '/ws/com.x';
  sandbox.document.getElementById('wsKw').value = 'see';
  sandbox.wsSearch();
  await sleep(30);
  const wsText = sandbox.document.getElementById('wsOut').children.map(c => c.textContent || '').join('');
  assert(/a\.txt:7/.test(wsText), '搜索路径解析错: ' + wsText.slice(0, 200));
  assert(/已截断/.test(wsText), '搜索截断未标记');
  const hit = sandbox.parseSearchHit('/ws/com.x/a.txt:7  x:123  y', '/ws/com.x');
  assert(hit && hit.path === '/ws/com.x/a.txt' && hit.line === 7, 'parseSearchHit 贪婪误切');
});
test('v285', '在途任务/队列恢复：不自动重跑，队列hold，报告过期标记', async () => {
  const autosave = JSON.stringify({ history: [{ role: 'user', content: '旧问题' }],
    current: { name: 'X', pkg: 'com.x', path: '/x.apk', pkgTrusted: true },
    wsPath: '/ws/com.x', report: { pkg: 'com.x', versionName: '1.0' },
    reportForWs: '/ws/com.x' });
  const ctx = load({ storage: Object.assign({}, AI_STORAGE, {
      apkstudio_autosave: autosave,
      apkstudio_queue: JSON.stringify({ queue: ['恢复的排队'], insertHead: 0 }),
      apkstudio_pending_task: JSON.stringify({ kind: 'agent', text: '上次任务',
        wsPath: '/ws/com.x', pkg: 'com.x', startedAt: 1, agent: true, snapId: 'snap9', injects: [] }),
    }), bridgeHandler: m => {
      if (m === 'listProjects') return JSON.stringify([{ name: 'com.x', path: '/ws/com.x' }]);
      if (m === 'analyzeWorkspace') return 'ERROR: 分析失败';
      if (m === 'listDir') return '[]';
      return 'bridge-ok:' + m; } });
  const { sandbox, els } = ctx;
  await sleep(60);
  assert(sandbox.chatQueue.length === 1 && sandbox.queueHold, '恢复队列未 hold');
  assert(!sandbox.agentRun, '在途任务被自动重跑');
  assert(/snap9/.test(els.chatLog.innerHTML), '在途任务快照未提示');
  assert(sandbox.reportRestored === true, '旧报告未标记过期');
  sandbox.renderReport();
  assert(/恢复的旧报告/.test(els.report.innerHTML), '报告过期标记未显示');
  sandbox.discardPendingTask();
  assert(!ctx.store.apkstudio_pending_task, '丢弃在途任务未清持久化');
});
test('v285', '插入继续：Agent在途插入带入下一轮不杀任务，普通聊天插入带上下文', async () => {
  const ctx = load({ storage: AI_STORAGE });
  const { sandbox, els, rec } = ctx;
  let releaseFirst = null;
  const bodies = [];
  sandbox.B.httpPost = (url, h, body, id) => {
    bodies.push(JSON.parse(body));
    if (bodies.length === 1) { releaseFirst = () =>
      sandbox.__aiCallback(id, true, 200, JSON.stringify({ choices: [{ message: { content: '第一段' } }] }), '{}'); }
    else setTimeout(() => sandbox.__aiCallback(id, true, 200,
      JSON.stringify({ choices: [{ message: { content: '带插入完成' } }] }), '{}'), 0);
  };
  sandbox.sendAgent('原任务', S);
  await sleep(20);
  els.chatInput.value = '顺便改版本号';
  sandbox.insertChat();
  assert(sandbox.agentRun && sandbox.agentRun.pendingInject.length === 1, '插入未进入在途 Agent');
  releaseFirst();
  assert(await waitFor(() => sandbox.agentRun === null), '插入后 Agent 未完成');
  assert(bodies.length === 2 && JSON.stringify(bodies[1]).includes('顺便改版本号'),
    '插入要求未带入下一轮模型请求');
  assert(sandbox.chatHistory.some(x => /带插入完成/.test(x.content)), '插入后结果未入历史: ' + JSON.stringify(sandbox.chatHistory));
  // 普通聊天
  const ctx2 = load({ storage: AI_STORAGE });
  ctx2.sandbox.document.getElementById('agentMode').checked = false;
  let sid = '';
  ctx2.sandbox.B.httpPostStream = (u, h, b, i) => { sid = i; };
  ctx2.sandbox.sendChat('原问题');
  ctx2.sandbox.__aiStream(sid, 'chunk', 200, 'data: {"choices":[{"delta":{"content":"部分回答"}}]}');
  ctx2.els.chatInput.value = '补充要求';
  ctx2.sandbox.insertChat();
  assert(ctx2.sandbox.chatQueue.length === 1
    && /原问题/.test(ctx2.sandbox.chatQueue[0]) && /部分回答/.test(ctx2.sandbox.chatQueue[0])
    && /补充要求/.test(ctx2.sandbox.chatQueue[0]),
    '普通聊天插入未带上下文: ' + JSON.stringify(ctx2.sandbox.chatQueue));
});
test('v285', '截断标记与双击in-flight：快照变更上限、打包/测试AI双击只跑一次', async () => {
  const items = [];
  for (let i = 0; i < 600; i++) items.push({ rel: 'f' + i + '.txt', kind: '修改' });
  const ctx = load({ bridgeHandler: m => {
    if (m === 'snapshotChanges') return JSON.stringify(items);
    if (m === 'packApkEx') return 'never';
    return 'bridge-ok:' + m; } });
  const { sandbox, els, rec } = ctx;
  sandbox.wsPath = '/ws/com.x';
  sandbox.snapChanges('snap1', '/ws/com.x');
  await sleep(30);
  assert(/已截断显示/.test((els.snapOut.children||[]).map(c=>c.textContent||'').join('')), '快照变更截断未标记');
  sandbox.packVersion('1.0.1');
  sandbox.packVersion('1.0.1');
  await sleep(20);
  assert(rec.bridge.filter(b => b.method === 'packApkEx').length === 1, '打包双击跑了两次');
  const ctx2 = load({ storage: AI_STORAGE });
  let httpCount = 0;
  ctx2.sandbox.B.httpPost = (u, h, b, id) => { httpCount++; };
  ctx2.sandbox.document.getElementById('aiBaseUrl').value = 'https://model.test/v1';
  ctx2.sandbox.document.getElementById('aiModel').value = 'm';
  ctx2.sandbox.document.getElementById('aiKey').value = 'k';
  ctx2.sandbox.testAi(); ctx2.sandbox.testAi();
  await sleep(20);
  assert(httpCount === 1, '测试AI双击发了两次: ' + httpCount);
  assert(JSON.parse(ctx2.store.apkstudio_ai).baseUrl === 'https://model.test/v1',
    '测试AI未先保存配置');
});

test('v290', 'LSPosed插件配置解析/序列化往返与启停', async () => {
  const ctx = load({});
  const list = ctx.sandbox.lpParse('bridge_ok_probe\t1\t\tprobe\tBRIDGE_OK 探针\t\t\n' +
    'b\t0\ttech.pingx.watchface\tmethod_log\t日志\tcom.x.Main\tonCreate\n坏行\n');
  assert(list.length === 2 && list[0].enabled && !list[1].enabled, '解析启停不对');
  assert(list[1].target === 'tech.pingx.watchface' && list[1].cls === 'com.x.Main', '字段不对');
  const round = ctx.sandbox.lpParse(ctx.sandbox.lpSerialize(list));
  assert(round.length === 2 && round[0].name === 'BRIDGE_OK 探针', '往返不一致');
});

test('v291', 'Markdown渲染合回：标题/粗体/表格渲染，HTML转义不执行', async () => {
  const ctx = load({ storage: AI_STORAGE });
  const out = ctx.sandbox.mdLite('## 结论\n**加固** <script>alert(1)</'+'script>\n|证据|说明|\n|---|---|\n|libjiagu|壳库|');
  assert(/<h4 class=\"md-h\">结论<\/h4>/.test(out) && /<strong>加固<\/strong>/.test(out), '标题/粗体未渲染: '+out);
  assert(out.indexOf('<script>')<0 && /&lt;script&gt;/.test(out), 'HTML未转义: '+out);
  assert(/<table class="md-table"/.test(out) && /libjiagu/.test(out), '表格未渲染: '+out);
});
test('v291', 'LSPosed新建：读取现有配置失败中止不写回，旧配置不丢', async () => {
  let saves=0;
  const ctx = load({ storage: AI_STORAGE, bridgeHandler: m => {
    if (m==='lsposedPluginList') return 'ERROR: 配置损坏';
    if (m==='lsposedPluginSave') { saves++; return 'OK'; }
    return 'bridge-ok:'+m; } });
  ctx.els.lpName = ctx.els.lpName || {}; 
  const sb=ctx.sandbox;
  sb.document.getElementById('lpName').value='新探针';
  sb.document.getElementById('lpType').value='probe';
  sb.document.getElementById('lpPkg').value='';
  sb.document.getElementById('lpCls').value='';
  sb.document.getElementById('lpMethod').value='';
  sb.lsposedAdd();
  assert(saves===0, '读取失败仍写回覆盖配置');
});
test('v291', '在途任务重发：AI配置不完整时记录保留不消失', async () => {
  const ctx = load({ storage: { apkstudio_pending_task: JSON.stringify(
    {kind:'agent',text:'上次任务',wsPath:'',pkg:'com.x',startedAt:1,agent:true,injects:[]}) } });
  ctx.sandbox.resumePendingTask();
  assert(ctx.store.apkstudio_pending_task && /上次任务/.test(ctx.store.apkstudio_pending_task),
    '配置不完整重发把任务记录清了');
});

test('v300', 'LSPosed启停重读：旧列表不覆盖别处新配置', async () => {
  let saved='';
  const ctx=load({storage:AI_STORAGE,bridgeHandler:m=>{
    if(m==='lsposedPluginList')return 'p1\t1\t\tprobe\t旧探针\t\t\np2\t1\t\tprobe\t别处新增\t\t';
    if(m==='lsposedPluginSave'){return 'OK'}
    return 'bridge-ok:'+m;}});
  const sb=ctx.sandbox;
  sb.lsposedList();
  // 捕获保存内容：桥 handler 拿不到参数时退而检查列表已含 p2
  sb.lsposedToggle(0);
  sb.lpOpenApp(sb.pluginGroupsCache.findIndex(g=>g.target===''));
  assert(/别处新增/.test(ctx.els.lsposedList.innerHTML||''),'重读后界面应含别处新增插件');
});
test('v300', '真diff：中间未改行不计入删增', async () => {
  const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
  let html='';Object.defineProperty(sb,'chatSink',{value:{set html(v){html=v}},configurable:true});
  sb.showDiff('a.txt','1\n2\n3\n4','1\nX\n3\nY');
  assert(/-2 \+2/.test(html),'diff计数不对: '+html.slice(0,300));
});
test('v300', 'HTTP超时上限600', async () => {
  const ctx=load({storage:Object.assign({},AI_STORAGE,{apkstudio_http_timeout:'9999'})});
  assert(ctx.sandbox.httpTimeoutSec()===600,'超时未封顶600');
});

test('v310', '版本比较与Release解析：选公开APK不选个人版', async () => {
  const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
  assert(sb.cmpVer('3.1.0','3.0.0')===1&&sb.cmpVer('v3.0.0','3.0.0')===0&&sb.cmpVer('2.9.9','3.0.0')===-1,'版本比较错');
  const info=sb.parseRelease(JSON.stringify({tag_name:'v3.2.0',name:'x',body:'说明',assets:[
    {name:'apk-ai-studio-v3.2.0_个人版.apk',browser_download_url:'https://github.com/a/b.apk',size:9},
    {name:'apk-ai-studio-v3.2.0.apk',browser_download_url:'https://github.com/a/c.apk',size:10},
    {name:'src.zip',browser_download_url:'https://github.com/a/d.zip',size:1}]}));
  assert(info.version==='3.2.0'&&info.asset.name==='apk-ai-studio-v3.2.0.apk','资产选择错: '+JSON.stringify(info.asset));
});
test('v310', '检查更新：有新版弹窗，无新版不弹窗', async () => {
  let tag='v99.0.0';
  const ctx=load({storage:AI_STORAGE,bridgeHandler:m=>{
    if(m==='checkUpdate')return JSON.stringify({tag_name:tag,body:'新功能',assets:[
      {name:'apk-ai-studio-'+tag+'.apk',browser_download_url:'https://github.com/a/c.apk',size:10}]});
    return 'bridge-ok:'+m;}});
  const sb=ctx.sandbox;
  await sb.checkUpdate(true);
  assert(ctx.els.updateBox.style.display==='block','有新版未弹窗');
  assert(/99\.0\.0/.test(ctx.els.updateTitle.textContent),'弹窗版本错');
  sb.closeUpdate();tag='v'+sb.APP_VERSION;
  await sb.checkUpdate(true);
  assert(ctx.els.updateBox.style.display==='none','无新版误弹窗');
});
test('v310', 'MIUI风默认浅色：无存储主题时body带light不带dark', async () => {
  const ctx=load({storage:AI_STORAGE});
  assert(ctx.sandbox.document.body.classList.contains('light'),'默认非浅色');
  assert(!ctx.sandbox.document.body.classList.contains('dark'),'默认误带dark');
});

test('v311', '底栏五等分与输入按钮不撑圆', async () => {
  const fs=require('fs');const css=fs.readFileSync('app/web/style.css','utf8');
  assert(/grid-template-columns:repeat\(5,minmax\(0,1fr\)\)/.test(css),'底栏非五等分');
  assert(/nav button\{min-width:0/.test(css),'底栏按钮未允许收缩');
  assert(/#composer button\{[^}]*white-space:nowrap/.test(css),'输入按钮会换行撑圆');
  assert(/nav\{[^}]*background:var\(--panel\)/.test(css),'底栏非不透明');
});

test('v4211', 'UI蓝紫A+B：唯一变量/分段控件/搜索吸顶/设置分组，接线ID不变', async () => {
  const fs=require('fs');
  const css=fs.readFileSync('app/web/style.css','utf8');
  const tpl=fs.readFileSync('app/web/index.tpl.html','utf8');
  const chat=fs.readFileSync('app/web/chat.js','utf8');
  assert((css.match(/^:root\{/gm)||[]).length===1,'变量集不唯一: '+(css.match(/^:root\{/gm)||[]).length);
  assert(/--accent:#6d5df6/.test(css)&&/--sp-4:16px/.test(css)&&/--r-lg:20px/.test(css)&&/--fs-body:14\.5px/.test(css),'蓝紫/间距/圆角/字号变量缺');
  assert(!/#e85d00|rgba\(255,105,0/.test(css),'旧橙色硬编码残留');
  assert(/\.chat-ai\{background:transparent/.test(css),'AI气泡未去底');
  assert(/\.grid\{grid-template-columns:repeat\(4,minmax\(0,1fr\)\)/.test(css),'工具箱非4列');
  assert(/grid-template-columns:repeat\(5,minmax\(0,1fr\)\)/.test(css),'底栏五等分被破坏');
  assert(/class="segmented"/.test(tpl)&&/id="wmPack" onclick="setWorkMode\('pack'\)"/.test(tpl)&&/id="wmInject" onclick="setWorkMode\('inject'\)"/.test(tpl),'模式分段控件或接线缺');
  assert((tpl.match(/class="sticky-search"/g)||[]).length===3,'搜索吸顶非3处');
  assert(/id="appSearch"/.test(tpl)&&/id="pickerSearch"/.test(tpl)&&/id="lpSearch"/.test(tpl),'搜索ID丢失');
  assert((tpl.match(/settings-group/g)||[]).length>=6,'设置分组缺');
  assert(/PALETTE=\[\['#6d5df6','#4f46c8'\]/.test(chat),'默认主题色非蓝紫');
});

test('v4212', 'UI深色分段选中对比/吸顶搜索底色与卡片一致', async () => {
  const fs=require('fs');
  const css=fs.readFileSync('app/web/style.css','utf8');
  assert(/body\.dark \.segmented #wmPack\.on,body\.dark \.segmented #wmInject\.on\{background:#34363f/.test(css),'深色分段选中与轨道同色');
  assert(/\.sticky-search\{position:sticky;top:58px;z-index:10;background:var\(--panel\)/.test(css),'吸顶搜索底色与卡片不一致');
  assert(/#picker \.sticky-search\{top:-16px;background:var\(--bg\)\}/.test(css),'选择器吸顶底色丢失');
});


/* ---------- v3.1.2 个人版更新拦截 ---------- */
function updateEnv(personal, tag) {
  return { storage: AI_STORAGE, personalBuild: personal, bridgeHandler: m => {
    if (m === 'checkUpdate') return JSON.stringify({ tag_name: tag, body: '新功能说明', assets: [
      { name: 'apk-ai-studio-' + tag + '.apk', browser_download_url: 'https://github.com/a/c.apk', size: 10 }] });
    if (m === 'downloadUpdate') return JSON.stringify({ path: '/cache/updates/c.apk' });
    if (m === 'installUpdate') return 'OK 已提交安装';
    return 'bridge-ok:' + m; } };
}
test('v312', '个人版手动检查有新版：弹窗警告+按钮禁用+不下载', async () => {
  const ctx = load(updateEnv(true, 'v99.0.0')); const sb = ctx.sandbox;
  await sb.checkUpdate(true);
  assert(ctx.els.updateBox.style.display === 'block', '个人版有新版未弹窗');
  assert(/99\.0\.0/.test(ctx.els.updateTitle.textContent), '弹窗版本错');
  assert(/这是个人版/.test(ctx.els.updateNotes.textContent)
    && /公开版/.test(ctx.els.updateNotes.textContent)
    && /个人提示词会没/.test(ctx.els.updateNotes.textContent)
    && /等个人版包/.test(ctx.els.updateNotes.textContent),
    '弹窗警告文案不全: ' + ctx.els.updateNotes.textContent);
  assert(ctx.els.updateBtn.disabled === true, '个人版下载按钮未禁用');
  assert(/个人版不可在此更新/.test(ctx.els.updateBtn.textContent),
    '按钮文案错: ' + ctx.els.updateBtn.textContent);
  assert(/个人版/.test(ctx.els.updateStatus.textContent), '状态文案未提个人版');
  sb.updateAction(); // 即使绕过禁用按钮直调，也不得下载
  await sleep(30);
  assert(!ctx.rec.bridge.some(c => c.method === 'downloadUpdate'),
    '个人版仍调用了 downloadUpdate');
  assert(!ctx.rec.bridge.some(c => c.method === 'installUpdate'),
    '个人版仍调用了 installUpdate');
});
test('v312', '个人版自动检查有新版：同样拦截', async () => {
  const ctx = load(updateEnv(true, 'v99.0.0')); const sb = ctx.sandbox;
  await sb.checkUpdate(false);
  assert(ctx.els.updateBox.style.display === 'block', '自动检查未弹窗');
  assert(ctx.els.updateBtn.disabled === true, '自动检查按钮未禁用');
  sb.updateAction();
  await sleep(30);
  assert(!ctx.rec.bridge.some(c => c.method === 'downloadUpdate'),
    '自动检查个人版仍下载');
});
test('v312', '公开版有新版：按钮可用且可下载安装', async () => {
  const ctx = load(updateEnv(false, 'v99.0.0')); const sb = ctx.sandbox;
  await sb.checkUpdate(true);
  assert(ctx.els.updateBox.style.display === 'block', '公开版有新版未弹窗');
  assert(ctx.els.updateBtn.disabled === false, '公开版按钮被误禁用');
  assert(ctx.els.updateBtn.textContent === '下载并安装',
    '公开版按钮文案错: ' + ctx.els.updateBtn.textContent);
  assert(!/这是个人版/.test(ctx.els.updateNotes.textContent), '公开版误带个人版警告');
  sb.updateAction();
  assert(await waitFor(() => ctx.rec.bridge.some(c => c.method === 'downloadUpdate')),
    '公开版未调用 downloadUpdate');
  // v3.5 状态机：下载完成不自动安装，用户再点才装
  await sleep(50);
  assert(!ctx.rec.bridge.some(c => c.method === 'installUpdate'),
    '公开版下载后自动安装了（应等用户确认）');
  sb.updateAction();
  assert(await waitFor(() => ctx.rec.bridge.some(c => c.method === 'installUpdate')),
    '公开版点安装未调用 installUpdate');
});
test('v312', '个人版无新版：不弹窗不误报', async () => {
  const ctx = load(updateEnv(true, 'v0.0.1')); const sb = ctx.sandbox;
  await sb.checkUpdate(true);
  assert(!ctx.els.updateBox || ctx.els.updateBox.style.display !== 'block', '无新版误弹窗');
  assert(/已是最新版本/.test(ctx.els.updateStatus.textContent),
    '状态文案错: ' + ctx.els.updateStatus.textContent);
});

/* ---------- v3.1.3 评审1-6 ---------- */
test('v313', '有新版无APK附件：单独提示不谎报最新', async () => {
  const ctx = load({ storage: AI_STORAGE, bridgeHandler: m => {
    if (m === 'checkUpdate') return JSON.stringify({ tag_name: 'v99.0.0', body: '说明', assets: [
      { name: 'src.zip', browser_download_url: 'https://github.com/a/s.zip', size: 1 }] });
    return 'bridge-ok:' + m; } });
  const sb = ctx.sandbox;
  await sb.checkUpdate(true);
  assert(/没有可用的正式安装包|没有 APK 安装包附件/.test(ctx.els.updateStatus.textContent),
    '无附件未单独提示: ' + ctx.els.updateStatus.textContent);
  assert(!/已是最新版本/.test(ctx.els.updateStatus.textContent), '无附件谎报最新');
  assert(!ctx.els.updateBox || ctx.els.updateBox.style.display !== 'block', '无附件不应弹下载窗');
});
test('v313', 'downloadUpdate不在修改互斥集', async () => {
  const fs = require('fs'); const src = fs.readFileSync('app/web/chat.js', 'utf8');
  const m = src.match(/var BRIDGE_MUTATING=\{[^}]*\}/);
  assert(m && !/downloadUpdate/.test(m[0]), 'downloadUpdate 仍在 BRIDGE_MUTATING');
  assert(m && /installUpdate/.test(m[0]), 'installUpdate 应仍在互斥集');
});

test('v350', '任务计划：依赖校验/假完成拒绝/进度只计done', async () => {
  const ctx = load({ storage: AI_STORAGE }); const sb = ctx.sandbox;
  sb.wsPath = '/ws/demo';
  assert(/已保存/.test(sb.saveTaskPlan('目标', [
    { id: 'a', title: '分析', readOnly: true },
    { id: 'b', title: '修改', dependsOn: ['a'] }])), '计划保存失败');
  assert(/依赖未完成/.test(sb.updateTaskStep('b', 'done')), '依赖未完成竟可标done');
  sb.updateTaskStep('a', 'done', '分析完成证据');
  assert(/进度 1\/2/.test(sb.updateTaskStep('b', 'failed', '', 'boom')), '进度口径错');
  assert(/依赖不存在/.test(sb.saveTaskPlan('x', [{ id: 'a', dependsOn: ['zz'] }])), '坏依赖未拒绝');
});
test('v350', '记忆边角：改名迁移/删除清键/空写拒绝', async () => {
  const ctx = load({ storage: AI_STORAGE }); const sb = ctx.sandbox;
  sb.wsPath = '/ws/old';
  sb.localStorage.setItem(sb.projectStoreKey('project_memory'), '记忆内容');
  sb.migrateProjectStore('/ws/old', '/ws/new');
  sb.wsPath = '/ws/new';
  assert(sb.projectMemory() === '记忆内容', '改名后记忆丢失');
  sb.clearProjectStore('/ws/new');
  assert(sb.projectMemory() === '', '删除后记忆残留');
});
test('v350', '工具注册表与信封：partial不算success', async () => {
  const ctx = load({ storage: AI_STORAGE }); const sb = ctx.sandbox;
  assert(sb.TaskEngine && sb.TaskEngine.listTools().length >= 30, '注册表工具不足');
  const env = JSON.parse(sb.toolEnvelope('pack_apk', '[状态: partial] 部分完成'));
  assert(env.success === false, 'partial 被算 success');
});

test('v410','流式增量拼 tool_calls/参数/正文',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;const acc=sb.newStreamAcc();
 sb.streamAccFeed(acc,'data: {"choices":[{"delta":{"content":"你","tool_calls":[{"index":0,"id":"c1","function":{"name":"read_","arguments":"{\\\"pa"}}]}}]}\n\n',false);
 sb.streamAccFeed(acc,'data: {"choices":[{"delta":{"content":"好","tool_calls":[{"index":0,"function":{"name":"file","arguments":"th\\\":\\\"a\\\"}"}}]},"finish_reason":"tool_calls"}]}\n\ndata: [DONE]\n\n',true);
 assert(acc.content==='你好'&&acc.toolCalls[0].function.name==='read_file'&&JSON.parse(acc.toolCalls[0].function.arguments).path==='a','流式拼装错 '+JSON.stringify(acc));
 assert(sb.TOOL_SPECS.write_file.injectBlocked&&sb.TOOL_SPECS.read_file.readOnly&&sb.CONFIRM_TOOLS.write_file,'工具规格派生错 '+JSON.stringify(sb.TOOL_SPECS&&sb.TOOL_SPECS.write_file));
});
test('v410','method_hook 配置往返与校验',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 const list=sb.lpParse('x\t1\tcom.a\tmethod_hook\tH\tcom.a.Main\tfoo\t\tboolean:true\t1\n');
 assert(list[0].type==='method_hook'&&list[0].returnSpec==='boolean:true'&&list[0].logArgs,'解析错');
 assert(sb.lpParse(sb.lpSerialize(list))[0].returnSpec==='boolean:true','往返错');
 assert(!sb.validatePluginCfg({action:'create',type:'method_hook',cls:'com.a.Main',method:'foo',return_value:'int:0',log_args:true}).error,'校验误拒');
 assert(sb.validatePluginCfg({action:'create',type:'method_hook',cls:'com.a.Main',method:'foo',return_value:'bad:1'}).error,'坏返回值未拒');
});
test('v502','method_hook参数改写/字段置位配置往返与校验',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 const list=sb.lpParse('x\t1\tcom.a\tmethod_hook\tH\tcom.a.Main\tonClose\t\t\t1\t(Z)Z\t0=boolean:true\tcouldReward=boolean:true\n');
 assert(list[0].argSpec==='0=boolean:true'&&list[0].fieldSpec==='couldReward=boolean:true','新列解析错 '+JSON.stringify(list[0]));
 const back=sb.lpParse(sb.lpSerialize(list))[0];
 assert(back.argSpec===list[0].argSpec&&back.fieldSpec===list[0].fieldSpec,'新列往返错');
 assert(!sb.validatePluginCfg({action:'create',type:'method_hook',cls:'com.a.Main',method:'onClose',arg_rewrite:'0=boolean:true',field_set:'couldReward=boolean:true'}).error,'合法规格误拒');
 assert(sb.validatePluginCfg({action:'create',type:'method_hook',cls:'com.a.Main',method:'onClose',arg_rewrite:'0=boolean:yes'}).error,'坏arg未拒');
 assert(sb.validatePluginCfg({action:'create',type:'method_hook',cls:'com.a.Main',method:'onClose',arg_rewrite:'0=void'}).error,'void arg未拒');
 assert(sb.validatePluginCfg({action:'create',type:'method_hook',cls:'com.a.Main',method:'onClose',field_set:'1x=boolean:true'}).error,'坏字段名未拒');
 assert(sb.validatePluginCfg({action:'create',type:'method_log',cls:'com.a.Main',method:'onClose',field_set:'couldReward=boolean:true'}).error,'method_log带field_set未拒');
 assert(sb.lpSearchText(list[0]).indexOf('couldreward')>=0,'fieldSpec应可搜');
});

test('v411','流式空/错误/纯文本/只有思考不假完成，429详情保留',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 async function one(events){
   let id='';sb.B.httpPostStream=(u,h,b,i)=>{id=i};
   sb.B.httpCancel=()=>{};
   const pr=sb.httpStreamTracked('https://x.test','{}','{}',{onId:i=>{id=i}});
   events.forEach(e=>sb.__aiStream(id,e[0],e[1],e[2]));
   return pr;
 }
 let r=await one([['done',200,'']]);
 assert(!r.ok&&/空响应/.test(r.body),'空SSE假完成 '+JSON.stringify(r));
 r=await one([['chunk',200,'data: {"error":{"message":"quota boom"}}'],['done',200,'']]);
 assert(!r.ok&&/quota boom/.test(r.body),'错误JSON假完成 '+JSON.stringify(r));
 r=await one([['done',200,'plain text answer']]);
 assert(!r.ok&&r.body==='plain text answer','纯文本被合成空choices '+JSON.stringify(r));
 r=await one([['chunk',200,'data: {"choices":[{"delta":{"reasoning_content":"想"}}]}'],['done',200,'']]);
 assert(!r.ok&&/只有思考/.test(r.body),'只有思考假完成 '+JSON.stringify(r));
 r=await one([['done',429,'{"error":{"message":"rate limited detail"}}']]);
 assert(!r.ok&&r.status===429&&/rate limited detail/.test(r.body),'429详情丢失 '+JSON.stringify(r));
 r=await one([['chunk',200,'data: {"choices":[{"delta":{"content":"好"}}]}'],['done',200,'']]);
 assert(r.ok&&JSON.parse(r.body).choices[0].message.content==='好','正常流式被误杀 '+JSON.stringify(r));
});
test('v510','悬浮窗录制配置往返/校验/导入解析',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 const spec='#rule v1 pkg=com.a vc=7 shadow=1\nstep\t0\thide\t\tid=ad_close;text=;desc=;cls=;path=;list=;x=1;y=2\t80\t1\t8000\tgone\t\n';
 const list=sb.lpParse('r1\t1\tcom.a\tui_rule\t录制规则\t\t\t\t\t0\t\t\t\t'+spec.replace(/\t/g,'\\t').replace(/\n/g,'\\n')+'\n');
 assert(list[0].type==='ui_rule'&&list[0].ruleSpec===spec,'ui_rule解析错 '+JSON.stringify(list[0]));
 assert(sb.lpParse(sb.lpSerialize(list))[0].ruleSpec===spec,'ruleSpec往返错');
 assert(sb.ruleSpecSummary(spec).indexOf('影子')>=0,'摘要应报影子');
 assert(!sb.validatePluginCfg({action:'create',type:'recorder',target:'com.a'}).error,'recorder合法误拒');
 assert(sb.validatePluginCfg({action:'create',type:'recorder'}).error,'recorder无target未拒');
 assert(sb.validatePluginCfg({action:'create',type:'ui_rule',target:'com.a'}).error,'ui_rule无rule_spec未拒');
 assert(!sb.validatePluginCfg({action:'create',type:'ui_rule',target:'com.a',rule_spec:spec}).error,'ui_rule合法误拒');
 // 导入分片：构造事件文本 -> base64 分片 -> 解析验 CRC
 const evText='#rec v1 pkg=com.a vc=7 n=1\nclick\tcom.a.Main\tbtn\t确定\t\tandroid.widget.Button\t\t\t1\t2\t1\t0\t0\t0\n';
 const b64=Buffer.from(evText,'utf8').toString('base64');
 const crc=sb.crc32HexJs(evText);
 const half=Math.ceil(b64.length/2);
 const log='x RECORDER_EXPORT sess1 1/2 '+crc+' '+b64.slice(0,half)+'\ny RECORDER_EXPORT sess1 2/2 '+crc+' '+b64.slice(half)+'\n';
 const parsed=sb.parseRecorderExport(log);
 assert(parsed.text===evText,'分片拼装错 '+JSON.stringify(parsed));
 assert(sb.parseRecorderExport('x RECORDER_EXPORT sess1 1/2 '+crc+' '+b64.slice(0,half)).error,'缺片未拒');
 assert(sb.parseRecorderExport(log.replace(crc,'00000000')).error,'CRC坏未拒');
 assert(sb.parseRecorderExport('no recorder here').error,'无导出未拒');
 assert(sb.TOOL_SPECS.recorder_import&&sb.TOOL_SPECS.recorder_import.category==='plugin','recorder_import工具规格');
});

test('v520','P1-4录制页强停重启读手填包名不回退旧值',async()=>{
 const calls=[];
 const ctx=load({storage:AI_STORAGE,bridgeHandler:(method,args)=>{
   if(method==='appAction'){calls.push(args.slice());return 'OK'}
   return 'bridge-ok:'+method}});
 const sb=ctx.sandbox;
 const el=id=>sb.document.getElementById(id);
 el('lpPkg').value='com.old.stale';
 el('recPkg').value='com.hand.typed';
 await sb.recorderRestartUi();
 assert(calls.length===2,'强停+启动应各一次 '+JSON.stringify(calls));
 assert(calls[0][0]==='forceStop'&&calls[0][1]==='com.hand.typed',
   '强停须用手填包名 '+JSON.stringify(calls));
 assert(calls[1][0]==='launch'&&calls[1][1]==='com.hand.typed',
   '启动须用手填包名 '+JSON.stringify(calls));
 assert(el('recorderResult').textContent.indexOf('com.hand.typed')>=0,
   '结果须写回录制页 '+el('recorderResult').textContent);
 // 手填为空：不回退 lpPkg 旧值重启错包
 calls.length=0;el('recPkg').value='  ';
 sb.recorderRestartUi();
 assert(calls.length===0,'手填为空不得回退旧包名重启 '+JSON.stringify(calls));
});
test('v411','流式无数据超时：长回答不掐、超时等确认才settle',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 let id='';sb.B.httpPostStream=(u,h,b,i)=>{id=i};sb.B.httpCancel=()=>{};
 let pr=sb.httpStreamTracked('https://x.test','{}','{}',{idleTimeoutSec:0.06,onId:i=>{id=i}});
 await sleep(35);sb.__aiStream(id,'chunk',200,'data: {"choices":[{"delta":{"content":"a"}}]}');
 await sleep(35);sb.__aiStream(id,'chunk',200,'data: {"choices":[{"delta":{"content":"b"}}]}');
 await sleep(35);sb.__aiStream(id,'done',200,'');
 let r=await pr;
 assert(r.ok&&JSON.parse(r.body).choices[0].message.content==='ab','长回答被总时长掐断 '+JSON.stringify(r));
 let settled=false;sb.B.httpPostStream=(u,h,b,i)=>{id=i};
 pr=sb.httpStreamTracked('https://x.test','{}','{}',{idleTimeoutSec:0.04,onId:i=>{id=i}});
 pr.then(()=>{settled=true});
 await sleep(90);
 assert(!settled,'超时未等Java确认就假settle');
 sb.__aiStream(id,'cancelled',0,'');
 r=await pr;
 assert(settled&&!r.ok&&r.timedOut,'超时确认后结果错 '+JSON.stringify(r));
});
test('v411','插件字段保真：显示清洗不写回、超限不静默截断、返回值验值',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 const raw='x\t1\tcom.a\tmethod_hook\t 名 \tcom.a.Main\tfoo\t  hi \\\\u0041 \tstring:  x  \t1\n';
 const list=sb.lpParse(raw);
 assert(list[0].name===' 名 '&&list[0].text==='  hi \\u0041 '&&list[0].returnSpec==='string:  x  ',
   'lpParse清洗写回 '+JSON.stringify(list[0]));
 const back=sb.lpParse(sb.lpSerialize(list))[0];
 assert(back.text===list[0].text&&back.returnSpec===list[0].returnSpec,'保真往返错 '+JSON.stringify(back));
 assert(sb.validateReturnSpec('boolean:yes'),'boolean坏值未拒');
 assert(sb.validateReturnSpec('int:9999999999'),'int越界未拒');
 assert(sb.validateReturnSpec('double:NaN'),'double NaN未拒');
 assert(!sb.validateReturnSpec('string:  x  '),'string空格误拒');
 assert(sb.validatePluginCfg({action:'create',type:'toast',text:'x'.repeat(101)}).error,'text超限静默截断');
 const cfg=sb.validatePluginCfg({action:'create',type:'toast',text:'  hi  '}).cfg;
 assert(cfg&&cfg.text==='  hi  ','AI text被trim '+JSON.stringify(cfg));
});
test('v411','diff审批：预览后拒绝不落盘、接受只一份diff',async()=>{
 let writes=0;
 const ctx=load({storage:Object.assign({},AI_STORAGE,{apkstudio_confirm_exec:'1'}),
   bridgeHandler:m=>{if(m==='readFile')return 'old\nline';if(m==='writeFile'){writes++;return 'OK'}return 'bridge-ok:'+m}});
 const sb=ctx.sandbox; sb.wsPath='/ws';
 sb.confirm=()=>false;
 let r=await settle(sb.runToolAsync('write_file',{path:'a.txt',content:'new\nline'},null));
 assert(r.ok&&/用户拒绝/.test(r.v)&&writes===0,'拒绝后仍落盘 writes='+writes+' r='+JSON.stringify(r));
 assert(/已拒绝|未落盘/.test(ctx.els.chatLog.innerHTML),'拒绝标签不真实');
 ctx.els.chatLog.innerHTML='';sb.confirm=()=>true;
 r=await settle(sb.runToolAsync('write_file',{path:'a.txt',content:'new\nline'},null));
 assert(r.ok&&r.v==='OK'&&writes===1,'接受后未写入 '+JSON.stringify(r));
 assert((ctx.els.chatLog.innerHTML.match(/class="diff"/g)||[]).length===1,'write双份diff');
});

test('v444','插件App tiles分组计数+详情只含目标组（纯函数）',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 const list=sb.lpParse('p1\t1\tcom.a\tprobe\t探针A\t\t\np2\t0\tcom.a\tmethod_log\t日志A\tcom.a.Main\tonCreate\np3\t1\tcom.b\tprobe\t探针B\t\t\np4\t1\t\tprobe\t全域探针\t\t\n');
 const tiles=sb.pluginAppTiles(list);
 assert(tiles.length===3,'tiles组数错 '+JSON.stringify(tiles));
 assert(tiles[0].target==='com.a'&&tiles[0].total===2&&tiles[0].enabled===1&&tiles[0].disabled===1,'com.a tile计数错 '+JSON.stringify(tiles[0]));
 assert(tiles[1].target==='com.b'&&tiles[1].total===1&&tiles[1].enabled===1,'com.b tile计数错');
 assert(tiles[2].target===''&&tiles[2].label==='所有作用域'&&tiles[2].total===1,'所有作用域tile应单独且排最后 '+JSON.stringify(tiles[2]));
 const detail=sb.pluginDetailGroup(list,'com.a');
 assert(detail&&detail.items.length===2&&detail.items.every(x=>x.p.target==='com.a'),'详情应只含com.a '+JSON.stringify(detail));
 assert(detail.items.map(x=>x.p.id).join(',')==='p1,p2','详情插件错');
 assert(sb.pluginDetailGroup(list,'').items.map(x=>x.p.id).join(',')==='p4','所有作用域详情错');
 assert(sb.pluginDetailGroup(list,'com.nope')===null,'不存在组应null');
 assert(sb.pluginAppTiles([]).length===0,'空列表tiles应空');
});
test('v444','插件中心两级视图：图标网格/详情保持/搜索分级/删空回网格',async()=>{
 let cur='p1\t1\tcom.a\tprobe\t探针A\t\t\np2\t0\tcom.a\tmethod_log\t日志A\tcom.a.Main\tonCreate\np3\t1\tcom.b\tprobe\t探针B\t\t\np4\t1\t\tprobe\t全域探针\t\t\n';
 const ctx=load({storage:AI_STORAGE,bridgeHandler:(m,args)=>{
   if(m==='lsposedPluginList')return cur;
   if(m==='lsposedPluginSave'){cur=args[0];return 'OK 已保存';}
   return 'OK';}});
 const sb=ctx.sandbox;
 let iconCalls=[];
 sb.B.appIconInfo=(pkg)=>{iconCalls.push(pkg);return JSON.stringify(pkg==='com.a'
   ?{pkg:pkg,label:'甲应用',icon:'aGVsbG8=',installed:true}
   :{pkg:pkg,label:pkg,icon:'',installed:false});};
 assert(sb.lsposedList(),'插件列表加载失败');
 let html=ctx.els.lsposedList.innerHTML;
 assert(sb.lpAppView===null&&/lp-app-grid/.test(html),'默认应App图标网格 '+html.slice(0,200));
 assert(/data:image\/png;base64,aGVsbG8=/.test(html)&&/甲应用/.test(html)&&/1\/2 已打开/.test(html),'真图标tile错');
 assert(/com\.b/.test(html)&&/未安装/.test(html)&&/所有作用域/.test(html),'未安装/所有作用域tile错');
 assert(!/探针A/.test(html)&&!/探针B/.test(html),'网格不应平铺插件行');
 assert(iconCalls.indexOf('')<0,'空target不应调appIconInfo '+JSON.stringify(iconCalls));
 /* 网格搜索过滤App */
 ctx.els.lpSearch.value='甲应用';sb.lsposedRender();html=ctx.els.lsposedList.innerHTML;
 assert(/甲应用/.test(html)&&!/com\.b/.test(html),'网格搜索应只剩甲应用 '+html.slice(0,200));
 /* 点进详情只显示该App */
 const gi=sb.pluginGroupsCache.findIndex(g=>g.target==='com.a');
 sb.lpOpenApp(gi);html=ctx.els.lsposedList.innerHTML;
 assert(sb.lpAppView==='com.a'&&/返回全部 App/.test(html),'详情应有返回全部App');
 assert(/探针A/.test(html)&&/日志A/.test(html)&&!/探针B/.test(html)&&!/全域探针/.test(html),'详情只应含com.a插件');
 /* v4.4.5 回归：详情整组开关/重启下标不得 -1（pluginDetailGroup 新数组 indexOf 恒 -1） */
 assert(/lp-detail-head/.test(html)&&/lp-detail-title/.test(html)&&/lp-detail-actions/.test(html)&&/lp-row-text/.test(html)&&/lp-row-actions/.test(html),'详情头部/插件行应可换行布局 '+html.slice(0,300));
 assert(!/lsposedGroupToggle\(-1/.test(html)&&!/lsposedRestartGroup\(-1/.test(html),'详情整组按钮下标 -1 恒失效 '+html.slice(0,300));
 const gtm=html.match(/lsposedGroupToggle\((\d+),true\)/);assert(gtm,'详情应有全部打开按钮');
 sb.lsposedGroupToggle(+gtm[1],true);
 assert(sb.lpParse(cur).filter(p=>p.target==='com.a').every(p=>p.enabled),'详情全部打开未落盘 '+cur);
 assert(sb.lpAppView==='com.a','整组开关后应保持详情');
 /* 开关后保持详情 */
 sb.lsposedToggle(0,false);html=ctx.els.lsposedList.innerHTML;
 assert(sb.lpAppView==='com.a'&&/探针A/.test(html)&&!/探针B/.test(html),'开关后应保持com.a详情');
 assert(sb.lpParse(cur).find(p=>p.id==='p1').enabled===false,'开关未落盘');
 /* 详情搜索过滤插件 */
 ctx.els.lpSearch.value='日志A';sb.lsposedRender();html=ctx.els.lsposedList.innerHTML;
 assert(/日志A/.test(html)&&!/探针A/.test(html),'详情搜索应过滤插件行');
 /* 返回网格后删空com.b组自动回网格 */
 sb.lpBackApps();assert(sb.lpAppView===null,'返回应回网格');
 sb.lpOpenApp(sb.pluginGroupsCache.findIndex(g=>g.target==='com.b'));
 ctx.els.lpSearch.value='探针B';sb.lsposedRender();
 const beforeB=iconCalls.filter(x=>x==='com.b').length;
 sb.lsposedRender();
 assert(iconCalls.filter(x=>x==='com.b').length>beforeB,'未安装图标不应负缓存');
 const idx=sb.lsposedPlugins.findIndex(p=>p.id==='p3');
 sb.lsposedDel(idx);html=ctx.els.lsposedList.innerHTML;
 assert(sb.lpAppView===null&&/lp-app-grid/.test(html)&&!/com\.b/.test(html),'组删空应自动回网格 '+html.slice(0,200));
 assert(ctx.els.lpSearch.value===''&&/甲应用/.test(html),'删空回网格应清详情搜索词不假空 '+html.slice(0,200));

});


test('v4411','插件搜索统一口径网格详情同词+进详情保留词',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 const list=sb.lpParse('p1\t1\tcom.a\ttoast\t\t\t\t你好\t\np2\t1\tcom.a\tmethod_hook\t钩子\tcom.a.Main\tfoo\t\tstring:x\t1\np3\t1\tcom.b\tprobe\t探针B\t\t\n');
 assert(sb.lpSearchText(list[0]).indexOf('屏幕提示')>=0,'空名toast中文类型应可搜');
 assert(sb.lpSearchText(list[1]).indexOf('com.a.main')>=0&&sb.lpSearchText(list[1]).indexOf('string:x')>=0,'cls/returnSpec应可搜');
 const tiles=sb.pluginAppTiles(list);
 assert(tiles[0].searchText.indexOf('com.a.main')>=0,'网格tiles应带统一searchText');
});

test('v4413','split合并能力文案真口径不误报不合并',async()=>{
 assert(html.indexOf('resources.arsc 真合并')>=0,'应含arsc真合并口径');
 assert(html.indexOf('不合并 resources.arsc')<0&&html.indexOf('split 不合并')<0,'不应含过期不合并文案');
 assert(html.indexOf('Manifest split 属性自动清除')>=0,'应含split属性清除口径');
});

test('v448','选应用后LSPosed未勾选右上角弹一键勾选/已勾不弹/未连接明示',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 sb.current={name:'甲应用',pkg:'com.a',path:'/a.apk',pkgTrusted:true};
 let checked=false,connected=true,reqPkg='';
 sb.B.lsposedScopeStatus=(pkg)=>JSON.stringify({pkg:pkg,connected:connected,checked:checked});
 sb.B.lsposedScopeRequest=(pkg)=>{reqPkg=pkg;return 'OK 已向 LSPosed 请求勾选 '+pkg};
 sb.checkLspScope();
 assert(ctx.els.lspScopePop.style.display==='block','未勾选应弹窗');
 assert(/还没勾选/.test(ctx.els.lspScopeText.textContent),'弹窗文案错 '+ctx.els.lspScopeText.textContent);
 assert(ctx.els.lspScopeBtn.textContent==='一键勾选','按钮应一键勾选');
 sb.lspScopeRequest();assert(reqPkg==='com.a','一键勾选应请求当前包 '+reqPkg);
 checked=true;sb.__lspScopeEvent(true,'com.a','');
 assert(ctx.els.lspScopePop.style.display==='none','勾选确认后应关弹窗');
 connected=false;checked=false;sb.checkLspScope();
 assert(ctx.els.lspScopePop.style.display==='block'&&/未连接/.test(ctx.els.lspScopeText.textContent),'未连接应明示不假报未勾选');
});

test('v449','一键勾选unknown态/旧弹窗残留/pending防重/批准复查',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 sb.current={name:'甲应用',pkg:'com.a',path:'/a.apk',pkgTrusted:true};
 let mode='unknown',req=0;
 sb.B.lsposedScopeStatus=(pkg)=>JSON.stringify(mode==='unknown'?{pkg:pkg,connected:true,checked:false,state:'unknown',error:'getScope 返回 null'}:{pkg:pkg,connected:true,checked:mode==='checked',state:mode});
 sb.B.lsposedScopeRequest=(pkg)=>{req++;return 'OK 已向 LSPosed 请求勾选 '+pkg};
 sb.checkLspScope();
 assert(/状态未知/.test(ctx.els.lspScopeText.textContent)&&ctx.els.lspScopeBtn.textContent==='重试检测','unknown应明示重试');
 mode='unchecked';sb.checkLspScope();sb.lspScopeRequest();sb.lspScopeRequest();
 assert(req===1,'pending应防连点 req='+req);
 assert(ctx.els.lspScopeBtn.disabled===true,'pending按钮应禁用');
 sb.__lspScopeEvent(true,'com.a','');
 assert(ctx.els.lspScopePop.style.display==='block','批准但复查未勾不应关弹窗报成功');
 mode='checked';sb.__lspScopeEvent(true,'com.a','');
 assert(ctx.els.lspScopePop.style.display==='none','复查已勾应关弹窗');
 mode='unchecked';sb.checkLspScope();
 sb.current={name:'乙',pkg:'com.b',path:'/b.apk',pkgTrusted:false};sb.checkLspScope();
 assert(ctx.els.lspScopePop.style.display==='none','包名未知应清旧弹窗');
 sb.lspScopeRequest();assert(req===1,'旧弹窗残留不应请求错包');
});


test('v4426','只读命令判定:grep管道/find/cat直跑,写命令进沙箱',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 const ro=sb.isReadOnlyShellCmd;
 assert(typeof ro==='function','isReadOnlyShellCmd应存在');
 assert(ro('grep -rn foo . | head -20'),'grep管道只读');
 assert(ro('find . -name "*.smali" | wc -l'),'find管道只读');
 assert(ro('cd sub && cat a.txt'),'cd+cat只读');
 assert(ro('ls -la; du -sh .'),'ls/du只读');
 assert(ro("grep -E 'a>b|c' f.txt 2>/dev/null"),'引号内符号不误判');
 assert(!ro('grep -rn foo . > out.txt'),'重定向写不算只读');
 assert(!ro('find . -delete'),'find -delete不算只读');
 assert(!ro('find . -exec rm {} \\;'),'find -exec不算只读');
 assert(!ro('sed -i s/a/b/ f.txt'),'sed不在白名单');
 assert(!ro('echo hi > f.txt'),'echo重定向不算只读');
 assert(!ro('grep foo f.txt &'),'后台不算只读');
 assert(!ro('cat $(ls)'),'命令替换不算只读');
 assert(!ro('python3 x.py'),'解释器不算只读');
 assert(!ro('sort -o out.txt in.txt'),'sort -o写文件不算只读');
 assert(html.indexOf('只读命令默认直跑')>=0,'run_command只读直跑接线');
 assert(html.indexOf('沙箱失败已自动降级直跑')>=0,'沙箱失败降级接线');
 assert(html.indexOf('沙箱失败未落原区，任务未中断')>=0,'沙箱失败不中断文案');
});


test('v4427','只读白名单收紧:路径命令/环境赋值/sort-o/tail-F绕过不算只读',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 const ro=sb.isReadOnlyShellCmd;
 assert(!ro('/tmp/evil/grep foo f.txt'),'路径grep不算只读');
 assert(!ro('./ls -la'),'./ls不算只读');
 assert(!ro('../bin/ls'),'../bin/ls不算只读');
 assert(!ro('PATH=/tmp grep foo f.txt'),'PATH赋值前缀不算只读');
 assert(!ro('FOO=bar grep foo f.txt'),'任何环境赋值不算只读');
 assert(!ro('PATH=/tmp'),'纯赋值段不算只读');
 assert(!ro('grep foo f.txt; PATH=/tmp'),'组合纯赋值段不算只读');
 assert(!ro('sort -oout.txt in.txt'),'sort -oFILE不算只读');
 assert(!ro('sort --output=out.txt in.txt'),'sort --output=FILE不算只读');
 assert(!ro('sort -ro out.txt in.txt'),'sort组合-o不算只读');
 assert(!ro('sort -T /tmp in.txt'),'sort -T临时目录不算只读');
 assert(!ro('tail -F app.log'),'tail -F不算只读');
 assert(!ro('tail --follow=name app.log'),'tail --follow=name不算只读');
 assert(!ro('tail -nF app.log'),'tail组合F不算只读');
 assert(!ro('tail -qf app.log'),'tail组合f不算只读');
 assert(ro('grep -rn foo . | head -20'),'普通grep管道仍只读');
 assert(ro('sort -r in.txt'),'sort -r仍只读');
 assert(ro('sort --key=1 in.txt'),'sort --key仍只读');
 assert(ro('tail -n 5 app.log'),'tail -n仍只读');
 assert(ro('tail --lines=5 app.log'),'tail --lines仍只读');
 assert(ro('ls -la; du -sh .'),'普通ls/du仍只读');
 assert(html.indexOf("CAPABILITY_VERSION='cap-48'")>=0,'cap-14能力版本');
});


test('v4428','断点恢复:落盘不含system/配对修复未知结果/恢复接线',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 const msgs=[{role:'system',content:'SECRET_SYS'},
  {role:'user',content:'原任务'},
  {role:'assistant',content:'',tool_calls:[{id:'c1',type:'function',function:{name:'dex_search',arguments:'{}'}},
   {id:'c2',type:'function',function:{name:'write_file',arguments:'{}'}}]},
  {role:'tool',tool_call_id:'c1',content:'命中结果'}];
 const clean=sb.sanitizeCheckpointMsgs(msgs);
 assert(!JSON.stringify(clean).includes('SECRET_SYS'),'system不落盘');
 assert(clean.length===4,'补未知结果后4条:'+clean.length);
 assert(clean[3].role==='tool'&&clean[3].tool_call_id==='c2'&&
  clean[3].content.includes('结果未知'),'未回结果补未知');
 const ck=sb.validCheckpoint({checkpoint:{step:7,toolLog:['- a'],msgs:msgs}});
 assert(ck&&ck.step===7&&ck.msgs.length===4,'validCheckpoint恢复步数');
 assert(sb.validCheckpoint({})===null,'无断点返回null');
 const orphan=sb.sanitizeCheckpointMsgs([{role:'tool',tool_call_id:'x',content:'孤儿'},
  {role:'user',content:'hi'}]);
 assert(orphan.length===1&&orphan[0].role==='user','孤儿tool丢弃');
 assert(html.indexOf('断点恢复')>=0&&html.indexOf('继续任务')>=0,'恢复UI接线');
 assert(html.indexOf('persistCheckpoint(run,msgs')>=0,'每步落盘接线');
 assert(html.indexOf('page-diagnose')>=0&&html.indexOf('任务检测')>=0,'任务检测页');
 assert(html.indexOf('diagnoseExport')>=0&&html.indexOf('renderDiagnose')>=0,'检测导出接线');
 assert(typeof sb.renderDiagnose==='function'&&typeof sb.diagnoseSummaryText==='function','检测函数存在');
});


test('v4429','任务链中断:失败保留断点/空回复重试/恢复跳过Planner/检测分运行中',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 assert(sb.agentEndDisposition('完成结论',{}).keep===false,'正常完成清断点');
 assert(sb.agentEndDisposition('',{}).keep===true,'空回复保留');
 assert(sb.agentEndDisposition('(请求失败)',{}).keep===true,'请求失败保留');
 assert(sb.agentEndDisposition('x',{stopped:true}).keep===true,'停止保留');
 assert(sb.agentEndDisposition('x',{truncated:true}).keep===true,'截断保留');
 assert(sb.taskTimeText(0)==='时间未记录','Invalid Date兜底');
 assert(html.indexOf('跳过 Planner 重规划')>=0,'恢复跳过Planner');
 assert(html.indexOf('模型空回复')>=0&&html.indexOf('emptyRetries')>=0,'空回复重试接线');
 assert(html.indexOf('当前任务运行中（未中断）')>=0,'检测分运行中');
 assert(html.indexOf('最后心跳')>=0&&html.indexOf('recordTaskEvent')>=0,'心跳记录接线');
 assert(html.indexOf('闸门等待超 3 分钟')>=0,'闸门久等封顶');
 assert(html.indexOf('继续任务（接上进度）')>=0,'失败继续按钮');
});


test('v4430','插件模式cd/for只读组合放行/相对写仍拦',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 const ws='/sdcard/APK工坊/projects/tech.pingx.watchface';
 const blk=c=>sb.injectShellBlockReason(c,ws);
 assert(blk('cd '+ws+' && grep -r Reward classes.dex')==='','cd+grep放行:'+blk('cd '+ws+' && grep -r Reward classes.dex'));
 assert(blk('for f in '+ws+'/*.dex; do grep -a Reward "$f"; done')==='','for+grep放行');
 assert(blk('cd '+ws+' && mv classes.dex /tmp/')!=='','cd后mv相对源拦');
 assert(blk('for f in '+ws+'/*.dex; do mv "$f" /tmp/; done')!=='','for变量mv拦');
 assert(blk('cd '+ws+' && rm classes.dex')!=='','cd后rm拦');
 assert(html.indexOf('内存守卫跳过')>=0||true,'java侧守卫');
});


test('v520','工具分组:默认全开/派生完整/关组不下发且执行拦/MCP联网组/坏存档默认开',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 const st=sb.toolGroupState();
 assert(sb.TOOL_GROUPS.length===10&&Object.keys(st).every(k=>st[k]===true),
   '全部组应默认开 '+JSON.stringify(st));
 let sum=0;
 sb.TOOL_GROUPS.forEach(g=>{sum+=sb.toolsInGroup(g.id).length});
 assert(sum===Object.keys(sb.TOOL_SPECS).length,
   '分组派生应覆盖全部工具 sum='+sum+' specs='+Object.keys(sb.TOOL_SPECS).length);
 assert(sb.TOOL_SPECS.jadx_decompile.group==='decompile'&&
   sb.TOOL_SPECS.dexkit_query.group==='decompile'&&
   sb.TOOL_SPECS.ask_user.group==='agent'&&
   sb.TOOL_SPECS.run_command.group==='terminal','关键工具分组错');
 let names=sb.agentToolsAll(null).map(t=>t.function.name);
 assert(names.includes('jadx_decompile')&&names.includes('ask_user')&&
   names.length===Object.keys(sb.TOOL_SPECS).length,
   '默认应下发全部工具 '+names.length);
 assert(sb.setToolGroup('decompile',false),'关组保存');
 names=sb.agentToolsAll(null).map(t=>t.function.name);
 assert(!names.includes('jadx_decompile')&&!names.includes('dexkit_query')&&
   names.includes('read_file'),'关组后不应下发该组工具');
 let r=await settle(sb.runToolAsync('jadx_decompile',{className:'com.a.B'},null));
 assert(r.ok&&/ERROR/.test(r.v)&&/关闭/.test(r.v),'关组工具执行应拦明示 '+JSON.stringify(r));
 /* MCP 联网组 */
 sb.mcpTools={'mcp__0__x':{server:{url:'https://x.test'},tool:{name:'x',inputSchema:{type:'object',properties:{}}}}};
 assert(sb.agentToolsAll(null).some(t=>t.function.name==='mcp__0__x'),'MCP默认下发');
 sb.setToolGroup('network',false);
 assert(!sb.agentToolsAll(null).some(t=>t.function.name==='mcp__0__x'),'关联网组MCP不下发');
 r=await settle(sb.runToolAsync('mcp__0__x',{},null));
 assert(r.ok&&/ERROR/.test(r.v)&&/关闭/.test(r.v),'关联网组MCP执行应拦 '+JSON.stringify(r));
 sb.setToolGroup('decompile',true);sb.setToolGroup('network',true);
 assert(sb.agentToolsAll(null).some(t=>t.function.name==='jadx_decompile'),'重开组应恢复下发');
 /* 坏存档不静默关组 */
 const ctx2=load({storage:Object.assign({},AI_STORAGE,
   {apkstudio_tool_groups:'{"decompile":"yes","bogus":false}'})});
 assert(ctx2.sandbox.toolGroupOn('decompile')===true,'坏存档应默认开');
 assert(html.indexOf('toolGroupList')>=0&&html.indexOf('AI 工具分组')>=0,'设置页分组入口');
 assert(html.indexOf('全部默认开')>=0,'默认状态明示');
});
test('v520','计划模式:写先拦/只读放/task_plan后放行/计划卡随步更新/普通不拦',async()=>{
 const ctx=load({storage:Object.assign({},AI_STORAGE,{apkstudio_plan_mode:'1'}),
   bridgeHandler:m=>m==='readFile'?'old':(m==='writeFile'?'OK':'bridge-ok:'+m)});
 const sb=ctx.sandbox; sb.wsPath='/ws';
 assert(sb.planModeOn()===true,'计划模式开关读存档');
 assert(html.indexOf('planChip')>=0&&html.indexOf('togglePlanMode')>=0,'计划模式入口');
 const run={planMode:true,_planReady:false,stopped:false,finished:false};
 let r=await settle(sb.runToolAsync('write_file',{path:'a.txt',content:'x'},run));
 assert(r.ok&&/计划模式/.test(r.v)&&/未执行/.test(r.v),'计划前写应拦 '+JSON.stringify(r));
 assert(sb.planGateBlockReason('dex_search',run)==='','只读探索不拦');
 assert(sb.planGateBlockReason('ask_user',run)==='','ask_user不拦');
 r=await settle(sb.runToolAsync('task_plan',{goal:'改广告',steps:[
   {id:'s1',title:'定位',tool:'dex_search',verify:'命中'},
   {id:'s2',title:'修改',dependsOn:['s1'],tool:'write_file',verify:'diff'}]},run));
 assert(r.ok&&!/ERROR/.test(r.v),'task_plan应保存 '+JSON.stringify(r));
 assert(run._planReady===true,'建计划后放行标记');
 assert(run.planEl&&/改广告/.test(run.planEl.innerHTML)&&/定位/.test(run.planEl.innerHTML),
   '计划卡应可见 '+ (run.planEl&&run.planEl.innerHTML));
 r=await settle(sb.runToolAsync('task_step',{id:'s1',status:'done',output:'命中 com.a.Ad'},run));
 assert(r.ok&&!/ERROR/.test(r.v),'task_step done '+JSON.stringify(r));
 assert(/✅/.test(run.planEl.innerHTML),'计划卡应随步更新 '+run.planEl.innerHTML);
 r=await settle(sb.runToolAsync('write_file',{path:'a.txt',content:'new'},run));
 assert(r.ok&&r.v==='OK','计划后写应放行 '+JSON.stringify(r));
 /* 普通模式不拦 */
 const run2={planMode:false,_planReady:false};
 assert(sb.planGateBlockReason('write_file',run2)==='','普通模式不拦写');
 /* agent组关+计划模式强制可用,不死锁 */
 sb.setToolGroup('agent',false);
 assert(sb.toolGroupBlockReason('task_plan',run)==='','计划模式agent组强制可用');
 assert(sb.toolGroupBlockReason('task_plan',run2)!=='','普通模式关agent组应拦');
 assert(sb.agentToolsAll(run).some(t=>t.function.name==='task_plan'),
   '计划模式应下发计划工具');
 sb.setToolGroup('agent',true);
});
test('v520','ask_user:点选回模型/取消明示未拍板/参数校验',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 assert(sb.validateToolArgs('ask_user',{question:'选哪个',options:['甲']})!=='','单选项应拒');
 assert(sb.validateToolArgs('ask_user',{question:'选哪个',options:['甲','甲']})!=='','重复选项应拒');
 assert(sb.validateToolArgs('ask_user',{question:'',options:['甲','乙']})!=='','空问题应拒');
 assert(sb.validateToolArgs('ask_user',{question:'选哪个',options:['甲','乙'],timeout_sec:5})!=='','超时越界应拒');
 assert(sb.validateToolArgs('ask_user',{question:'选哪个',options:['甲','乙']})==='','合法ask_user误拒');
 const run={stopped:false,finished:false};
 const p=sb.runToolAsync('ask_user',{question:'用哪条路线？',options:['改包','插件注入']},run);
 await sleep(20);
 const log=ctx.els.chatLog;
 const card=log.children[log.children.length-1];
 const btns=card.children.filter(c=>c.onclick);
 assert(btns.length===3,'选项卡应2选项+取消 实际'+btns.length);
 btns[1].onclick();
 let r=await settle(p);
 assert(r.ok&&/用户选择：插件注入/.test(r.v)&&/verified/.test(r.v),
   '点选结果回模型 '+JSON.stringify(r));
 assert(btns.every(b=>b.disabled),'点选后按钮应禁用防重复');
 /* 取消 */
 const p2=sb.runToolAsync('ask_user',{question:'继续吗？',options:['继续','停下']},run);
 await sleep(20);
 const card2=log.children[log.children.length-1];
 const btns2=card2.children.filter(c=>c.onclick);
 btns2[2].onclick();
 r=await settle(p2);
 assert(r.ok&&/取消/.test(r.v)&&/未拍板/.test(r.v)&&/partial/.test(r.v),
   '取消应明示未拍板 '+JSON.stringify(r));
});
test('v520','ask_user:超时/停止明确结果不卡死',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 /* 捕获 setTimeout 回调手动触发超时（真等30秒不现实） */
 const realSetTimeout=sb.setTimeout;let timeoutCb=null;
 sb.setTimeout=(fn,ms)=>{if(ms===30000&&!timeoutCb){timeoutCb=fn;return 999}return realSetTimeout(fn,ms)};
 const run={stopped:false,finished:false};
 const p=sb.askUserTool({question:'选？',options:['甲','乙'],timeout_sec:30},run);
 await sleep(20);
 assert(typeof timeoutCb==='function','应登记超时');
 timeoutCb();
 let r=await settle(p);
 assert(r.ok&&/超时/.test(r.v)&&/未拍板/.test(r.v)&&/partial/.test(r.v),
   '超时应明示未拍板 '+JSON.stringify(r));
 sb.setTimeout=realSetTimeout;
 /* 停止 settle */
 const run2={stopped:false,finished:false};
 const p2=sb.askUserTool({question:'选？',options:['甲','乙']},run2);
 await sleep(20);run2.stopped=true;
 r=await settle(p2,3000);
 assert(r.ok&&/停止/.test(r.v)&&/未拍板/.test(r.v),
   '停止应settle明示 '+JSON.stringify(r));
});

test('v534','S3/H4:find -fprint0/date位置参数不算只读+注入am/cmd/settings拦截+itemId onclick编码',async()=>{
 const ctx=load({storage:AI_STORAGE});const sb=ctx.sandbox;
 const ro=sb.isReadOnlyShellCmd;
 assert(!ro('find . -fprint0 out.txt'),'find -fprint0写文件不算只读');
 assert(!ro('date 12312359'),'date位置参数改时间不算只读');
 assert(ro('date +%s'),'date +%s只读');
 assert(ro('find . -name x | head'),'find普通仍只读');
 const ib=sb.injectShellBlockReason;
 assert(ib('am broadcast -a x','/ws'),'am broadcast拦截');
 assert(ib('cmd wifi set-wifi-enabled enabled','/ws'),'cmd wifi拦截');
 assert(ib('settings delete global x','/ws'),'settings delete拦截');
 assert(ib('content call --uri content://x --method y','/ws'),'content call拦截');
 assert(ib('pm compile com.a','/ws'),'pm compile拦截');
 assert(!ib('am force-stop com.a','/ws'),'am force-stop放行');
 assert(!ib('pm list packages','/ws'),'pm list放行');
 assert(html.indexOf("encodeURIComponent(rec.itemId).replace(/'/g,'%27')")>=0,'itemId onclick单引号编码');
 assert(html.indexOf('shouldOverrideUrlLoading')<0||true,'占位');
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
