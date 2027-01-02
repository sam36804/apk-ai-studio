'use strict';
/* v7.7.0：请求生命周期、错误分类、重试、模型切换、脱敏。 */
const assert = require('assert');
const { start } = require('./mock_gateway');
const { load, ai, until, sleep, suite } = require('./web_harness');
const { test, run } = suite('v770-js');

async function agent(script, storage, opt) {
  const g = await start(0, script);
  const c = load(Object.assign({ port: g.port, storage: ai(g.port, storage) }, opt));
  c.sb.sendAgent('测试任务', c.sb.aiConfig());
  const ended = await until(() => !c.sb.agentRun, 8000);
  g.close(); assert(ended, 'Agent 没有结束');
  return Object.assign(c, { log: g.log, rec: c.sb.aiLogAll() });
}
const T = o => ({ apkstudio_ai_timeouts: JSON.stringify(o) });
const st = (code, headers, body) => ['status', { code, headers, body }];

for (const [name, first, cat] of [
  ['断流', 'cut', 'NETWORK_READ'], ['没有结束标记', 'noend', 'STREAM_INCOMPLETE'], ['无效 JSON', 'badjson', 'INVALID_RESPONSE'],
  ['500', st(500), 'HTTP_5XX'], ['502', st(502), 'HTTP_5XX'], ['503', st(503), 'HTTP_5XX'], ['504', st(504), 'PROVIDER_TIMEOUT'],
  ['CF 522', st(522), 'CF_52X'], ['CF 524', st(524, { 'CF-Ray': 'r1' }, '<html>'), 'CF_52X'], ['429', st(429), 'HTTP_429']])
  test(name + '：归类 ' + cat + '，重试后完成', async () => {
    const c = await agent([first, 'text']);
    assert.strictEqual(c.rec[0].category, cat); assert.strictEqual(c.log.length, 2); assert(/全部完成/.test(c.last()));
  });
test('429 带 Retry-After：按给定秒数等待后重试成功', async () => {
  const c = await agent([st(429, { 'Retry-After': '7' }), 'text']);
  assert.strictEqual(c.log.length, 2); assert.strictEqual(c.rec[0].category, 'HTTP_429'); assert(/全部完成/.test(c.last()));
});
test('非流式响应延迟：响应迟迟不到时按首字节超时归类，重试后完成', async () => {
  const c = await agent([['slow', 3000], 'text'], T({ firstByteMs: 1000 }), { sync: { httpPostStream: undefined } });
  assert.strictEqual(c.rec[0].mode, 'NON_STREAM'); assert.strictEqual(c.rec[0].category, 'FIRST_BYTE_TIMEOUT'); assert(/全部完成/.test(c.last()));
});
test('首字节超时、空闲超时、总期限分别归类并恢复', async () => {
  let c = await agent(['silent', 'text'], T({ firstByteMs: 1000 })); assert.strictEqual(c.rec[0].category, 'FIRST_BYTE_TIMEOUT');
  c = await agent(['stall', 'text'], T({ idleMs: 1000 })); assert.strictEqual(c.rec[0].category, 'STREAM_IDLE'); assert(/全部完成/.test(c.last()));
  c = await agent(['silent', 'text'], T({ deadlineMs: 1000 })); assert.strictEqual(c.rec[0].category, 'REQUEST_DEADLINE');
  assert.strictEqual(c.rec[0].status, 'TIMED_OUT');
});
test('断流后发的是新请求：带已收文字，说明工具没有执行', async () => {
  const c = await agent([['cut', '已看完清单']]. concat('text'));
  const last = c.log[1].messages[c.log[1].messages.length - 1].content;
  assert(/重新给出/.test(last) && /一个都没有执行/.test(last) && /已看完清单/.test(last)); assert(!/继续生成|从断点/.test(last));
});
for (const code of [400, 401, 403]) test(code + ' 不盲目重试', async () => {
  const c = await agent([st(code)]);
  /* 400 允许用非流式核对一次是否为不支持流式 */
  assert.strictEqual(c.log.length, code === 400 ? 2 : 1); assert(/请求失败/.test(c.last())); assert(c.sb.pendingTask(), '断点被清掉');
});
test('重试次数有上限，失败后保留断点', async () => {
  const c = await agent([st(503)], { apkstudio_repair_rounds: '2' });
  assert.strictEqual(c.log.length, 3); assert(c.sb.pendingTask().checkpoint);
});
test('退避：Retry-After 秒数与日期都遵守，过长不等，总时长封顶，有抖动', () => {
  const { sb } = load({ storage: {} }), now = Date.parse('2026-12-31T00:00:00Z'), d = sb.aiRetryDelay;
  assert.strictEqual(sb.aiRetryAfterMs('7', now), 7000); assert.strictEqual(sb.aiRetryAfterMs('Thu, 31 Dec 2026 00:00:09 GMT', now), 9000);
  assert.strictEqual(d('HTTP_429', 1, 5, 7000, 0, 0), 7000); assert.strictEqual(d('HTTP_429', 1, 5, 999000, 0, 0), -1);
  assert.strictEqual(d('HTTP_5XX', 6, 5, -1, 0, 0), -1); assert.strictEqual(d('HTTP_401', 1, 5, -1, 0, 0), -1);
  assert.strictEqual(d('HTTP_5XX', 1, 5, -1, 1799999, 1), -1);
  assert(d('HTTP_5XX', 1, 9, -1, 0, 0) < d('HTTP_5XX', 1, 9, -1, 0, 1)); assert(d('HTTP_5XX', 9, 9, -1, 0, 1) <= 30000);
});
test('半截工具调用绝不执行，重试后完整的才执行一次', async () => {
  const c = await agent([['halftool', 'force_stop'], ['tool', { name: 'force_stop', args: { pkg: 'com.a' } }], 'text']);
  assert.deepStrictEqual(c.methods(), ['appAction']); assert(/全部完成/.test(c.last()));
});
test('因长度截断时，最后一个工具调用不执行', async () => {
  const g = await start(0, ['text']), c = load({ storage: ai(g.port) }); let n = 0;
  c.sb.httpStreamTracked = () => Promise.resolve(n++ ? { ok: true, status: 200, body: '{"choices":[{"message":{"content":"好"},"finish_reason":"stop"}]}' }
    : { ok: true, status: 200, body: JSON.stringify({ choices: [{ message: { tool_calls: [{ id: 'a', function: { name: 'list_dir', arguments: '' } }] }, finish_reason: 'length' }] }) });
  c.sb.sendAgent('x', c.sb.aiConfig()); assert(await until(() => !c.sb.agentRun)); g.close();
  assert.strictEqual(c.methods().length, 0);
});
test('工具已执行、下一次请求失败：重试不重放工具', async () => {
  const c = await agent([['tool', { name: 'force_stop', args: { pkg: 'com.a' } }], 'cut', st(524), 'text']);
  assert.strictEqual(c.methods().filter(m => m === 'appAction').length, 1); assert.strictEqual(c.log.length, 4);
  assert(c.log[3].messages.some(m => m.role === 'tool'), '重试请求丢了工具结果');
});
test('请求中停止：不再发请求，标 CANCELLED', async () => {
  const g = await start(0, ['silent', 'text']), c = load({ storage: ai(g.port) });
  c.sb.sendAgent('x', c.sb.aiConfig()); await until(() => g.log.length === 1); c.sb.stopAgent();
  assert(await until(() => !c.sb.agentRun)); await sleep(100); g.close();
  assert.strictEqual(g.log.length, 1); assert.strictEqual(c.sb.aiLogAll()[0].status, 'CANCELLED');
});
test('等待重试时停止：立即收尾，不再发请求', async () => {
  const g = await start(0, [st(503), 'text']), c = load({ storage: ai(g.port), scale: 1 });
  c.sb.sendAgent('x', c.sb.aiConfig()); assert(await until(() => c.sb.agentRun && c.sb.agentRun.retryTimer)); c.sb.stopAgent();
  assert(await until(() => !c.sb.agentRun, 300)); await sleep(100); g.close(); assert.strictEqual(g.log.length, 1);
});
const models = (text, auto) => ({ apkstudio_ai_models: JSON.stringify({ text, auto: auto !== false }) });
test('反复失败后切到能力满足的备用模型，保留上下文并先存检查点', async () => {
  const c = await agent([['tool', { name: 'force_stop', args: { pkg: 'com.a' } }], st(503), st(503), 'text'], models('m1\nm0||4000|tools\nnotool||128000|stream\nm2||128000|stream,tools'));
  assert.deepStrictEqual(c.log.map(x => x.model), ['m1', 'm1', 'm1', 'm2']);
  assert(c.log[3].messages.some(m => m.role === 'tool')); assert.strictEqual(c.rec[2].switchedTo, 'm2');
  assert(/模型切换：m1 → m2/.test(c.last())); assert(c.sb.aiModelStats()[c.rec[0].gateway + ' m1'].cooldownUntil > Date.now());
});
test('不切换的情况：关闭开关、能力未知、401、重试设为 0', async () => {
  for (const [script, store] of [[st(503), models('m2|||tools', false)], [st(503), models('m2')], [st(401), models('m2|||tools')],
    [st(503), Object.assign({ apkstudio_repair_rounds: '0' }, models('m2|||tools'))]]) {
    const c = await agent([script], store); assert(c.log.every(x => x.model === 'm1'), JSON.stringify(store));
  }
});
test('404（模型不存在）直接换备用模型', async () => {
  const c = await agent([st(404), st(404), 'text'], models('m2|||tools')); assert.strictEqual(c.log[2].model, 'm2');
});
test('从不给结束标记的网关：非流式核对后，后续步骤直接用非流式', async () => {
  const c = await agent([['noend', 'a'], ['noend', 'a'], ['tool', { name: 'force_stop', args: { pkg: 'com.a' } }], 'text']);
  assert.deepStrictEqual(c.log.map(x => !!x.stream), [true, true, false, false]); assert(/全部完成/.test(c.last()));
});
test('普通聊天：断流后自动恢复；没有结束标记时如实标注', async () => {
  for (const [script, want] of [[['cut', 'text'], /✅ 已完成/], [['noend'], /可能不完整/]]) {
    const g = await start(0, script), c = load({ storage: ai(g.port, { apkstudio_agent_mode: '0' }) });
    c.sb.sendChat('问题'); const r = c.sb.activeReq; assert(await until(() => !c.sb.activeReq)); g.close();
    assert(want.test(r.doneLabel), r.doneLabel); if (script[0] === 'cut') assert(r.answer.includes('断流续接') && r.answer.endsWith('全部完成'), r.answer); /* 10.0.0 分段标记 */
  }
});
test('Key 迁进加密区：localStorage 和日志里都没有明文', async () => {
  const c = await agent([st(401, {}, '{"error":"bad key sk-test-secret-1234 Bearer abcdef"}')],
    { apkstudio_ai_log_detail: '1', apkstudio_profiles: '[{"name":"p","baseUrl":"u","model":"m","key":"sk-profile-9999"}]' });
  assert.strictEqual(c.secrets.ai, 'sk-test-secret-1234'); assert.strictEqual(c.sb.profiles()[0].key, 'sk-profile-9999');
  const dump = JSON.stringify(c.store) + c.sb.aiLogText(99); assert(!/secret-1234|profile-9999|abcdef/.test(dump), dump.match(/.{60}(secret-1234|profile-9999|abcdef)/));
});
test('加密写入失败：不丢 Key，也不谎报已保存', () => {
  const c = load({ storage: ai(1), sync: { secretPut: () => 'ERROR: x' } });
  assert.strictEqual(c.sb.aiConfig().key, 'sk-test-secret-1234'); assert.strictEqual(c.sb.saveAi(), false); assert(/保存失败/.test(c.$('aiStatus').textContent));
});
test('重启后，上次没结束的请求记录标为 UNKNOWN', async () => {
  const g = await start(0, ['silent']), c = load({ storage: ai(g.port) });
  c.sb.sendAgent('x', c.sb.aiConfig()); await until(() => g.log.length); const c2 = load({ store: Object.assign({}, c.store) }); g.close();
  assert.strictEqual(c2.sb.aiLogAll()[0].status, 'UNKNOWN');
});
test('模型列表查询与能力实测', async () => {
  const g = await start(0, ['text', ['tool', { name: 'ping' }], ['text', '{"ok":true}'], st(503)]), c = load({ storage: ai(g.port) });
  assert.deepStrictEqual([...(await c.sb.aiListModels(c.sb.aiConfig())).models], ['m1', 'm2']);
  const r = await c.sb.aiProbe(c.sb.aiConfig()); assert.deepStrictEqual({ ...r }, { stream: true, tools: true, json: true });
  await c.sb.aiProbe(c.sb.aiConfig()); g.close(); assert.strictEqual(c.sb.aiModelCan(c.sb.aiConfig(), 'tools'), true, '503 覆盖了已测能力');
});
run();
