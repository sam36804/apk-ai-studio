'use strict';
/* v9.1.3 阶段4 Magpie 本地 mock 故障注入（非 LIVE，真实 Magpie BLOCKED）：
 * 流式/非流式各10次、多模型多Key、401/403/404/429/5xx/超时/DNS/格式异常、
 * Retry-After退避/有限重试、熔断开/半开/关/探针失败重开、
 * 流式已输出不切模型、密钥不进日志/诊断/熔断台账。 */
const assert = require('assert');
const { start } = require('./mock_gateway');
const { load, ai, until, suite } = require('./web_harness');
const { test, run } = suite('v912-magpie');
const st = (code, headers, body) => ['status', { code, headers, body }];

function profilesStore(port) {
  return {
    apkstudio_profiles: JSON.stringify([
      { name: '备用Key', baseUrl: 'http://127.0.0.1:' + port + '/v1', model: 'm1', key: 'sk-backup-2222' },
      { name: '备用端点', baseUrl: 'http://127.0.0.1:' + port + '/v1', model: 'm2', key: 'sk-other-3333' }]),
    apkstudio_ai_models: JSON.stringify({ text: 'm2|||stream,tools', auto: true })
  };
}
function req(sb, cfg, opt) {
  const waits = [], statuses = [];
  const p = sb.aiRequest(Object.assign({
    cfg, messages: () => [{ role: 'user', content: 'hi' }], limit: 3,
    stopped: () => false,
    onStatus: t => statuses.push(t), onDelta: () => {},
    wait: (fn, ms) => { waits.push(ms); fn(); }
  }, opt || {}));
  return p.then(r => ({ r, waits, statuses }));
}

test('流式10次+非流式10次成功，分片与结束标记完整', async () => {
  const g = await start(0, ['text']);
  const c = load({ port: g.port, storage: ai(g.port) });
  for (let i = 0; i < 10; i++) {
    const { r } = await req(c.sb, c.sb.aiConfig());
    assert(r.ok && r.acc.content.includes('全部完成'), 'stream ' + i);
  }
  for (let i = 0; i < 10; i++) {
    const { r } = await req(c.sb, c.sb.aiConfig(), { plain: true });
    assert(r.ok, 'plain ' + i + ' ' + r.category);
  }
  g.close();
  assert.strictEqual(g.log.filter(x => x.stream).length, 10);
  assert.strictEqual(g.log.filter(x => !x.stream).length, 10);
  const modes = c.sb.aiLogAll().map(x => x.mode);
  assert.strictEqual(modes.filter(m => m === 'STREAM').length, 10);
  assert.strictEqual(modes.filter(m => m === 'NON_STREAM').length, 10);
});

test('403切Key、404切模型（故障归因不串）', async () => {
  let g = await start(0, [st(403), 'text']);
  let c = load({ port: g.port, storage: ai(g.port, profilesStore(g.port)) });
  let out = await req(c.sb, c.sb.aiConfig(), { tools: [] });
  g.close();
  assert(out.r.ok && g.log.length === 2);
  assert.strictEqual(c.sb.aiLogAll()[0].faultDomain, 'key');
  assert.strictEqual(c.sb.aiLogAll()[1].keyMask, '****2222');

  g = await start(0, [st(404), st(404), 'text']); /* 首个404先降非流式核对，仍404才切模型 */
  c = load({ port: g.port, storage: ai(g.port, profilesStore(g.port)) });
  out = await req(c.sb, c.sb.aiConfig(), { tools: [] });
  g.close();
  assert(out.r.ok, out.r.category);
  assert.strictEqual(c.sb.aiLogAll()[0].faultDomain, 'model');
  assert(g.log.some(x => x.model === 'm2'), '切到备用模型 m2: ' + JSON.stringify(g.log.map(x => x.model)));
});

test('429无备用Key时遵守Retry-After退避后成功', async () => {
  const g = await start(0, [st(429, { 'Retry-After': '2' }), 'text']);
  const c = load({ port: g.port, storage: ai(g.port) });
  const { r, waits } = await req(c.sb, c.sb.aiConfig());
  g.close();
  assert(r.ok && g.log.length === 2);
  assert(waits.some(ms => ms >= 2000), '退避须>=Retry-After 2000ms, waits=' + waits);
});

test('429 Retry-After超上限不无限等待，有限终止', async () => {
  const g = await start(0, [st(429, { 'Retry-After': '9999' }), 'text']);
  const c = load({ port: g.port, storage: ai(g.port) });
  const { r } = await req(c.sb, c.sb.aiConfig());
  g.close();
  assert(!r.ok && r.category === 'HTTP_429', r.category);
  assert.strictEqual(g.log.length, 1, '不盲等不盲重试');
});

test('5xx有限重试终止并打开熔断', async () => {
  const g = await start(0, [st(503)]);
  const c = load({ port: g.port, storage: ai(g.port) });
  const { r } = await req(c.sb, c.sb.aiConfig(), { limit: 2 });
  g.close();
  assert(!r.ok && r.category === 'HTTP_5XX', r.category);
  assert(g.log.length >= 2 && g.log.length <= 4, '有限重试次数=' + g.log.length);
  assert.strictEqual(c.sb.v9016BreakerState(c.sb.aiConfig()).state, 'open');
  /* 熔断开路且无备用：fail-fast 不再打端点 */
  const g2 = await start(0, ['text']);
  const before = g2.log.length;
  const out2 = await req(c.sb, c.sb.aiConfig(), { limit: 2 });
  g2.close();
  assert(!out2.r.ok && out2.r.category === 'CIRCUIT_OPEN', out2.r.category);
  assert.strictEqual(g2.log.length, before);
});

test('首字节超时与DNS失败分类明确', async () => {
  const g = await start(0, ['silent']);
  const c = load({ port: g.port, storage: ai(g.port, {
    apkstudio_ai_timeouts: JSON.stringify({ connectMs: 1000, writeMs: 1000, firstByteMs: 1000, idleMs: 1000, deadlineMs: 5000 }) }) });
  const { r } = await req(c.sb, c.sb.aiConfig(), { limit: 0 });
  g.close();
  assert(!r.ok && /TIMEOUT|DEADLINE/.test(r.category), r.category);
  assert.strictEqual(c.sb.v9016ClassifyFault(r.category, 0).domain, 'endpoint');

  /* DNS：沙箱 DNS 劫持下真解析不回 ENOTFOUND（V770 同类环境失败），
   * 这里验分类链；Java AiHttpEngine UnknownHost->NETWORK_DNS 另有 V770。 */
  assert.strictEqual(c.sb.aiCategorize({ meta: { category: 'NETWORK_DNS' }, status: 0 }), 'NETWORK_DNS');
  assert.strictEqual(c.sb.v9016ClassifyFault('NETWORK_DNS', 0).domain, 'endpoint');
  assert.strictEqual(c.sb.v9016ClassifyFault('NETWORK_CONNECT', 0).action, 'switch_endpoint');
  assert.strictEqual(c.sb.v9016ClassifyFault('CONNECT_TIMEOUT', 0).domain, 'endpoint');
});

test('响应格式异常分类INVALID_RESPONSE且有限重试', async () => {
  const g = await start(0, ['badjson']);
  const c = load({ port: g.port, storage: ai(g.port) });
  const { r } = await req(c.sb, c.sb.aiConfig(), { limit: 1, plain: true });
  g.close();
  assert(!r.ok && r.category === 'INVALID_RESPONSE', r.category);
  assert(g.log.length <= 3, '有限重试=' + g.log.length);
});

test('熔断半开探针失败立即重开且退避加倍，成功关闭', () => {
  const { sb } = load({ storage: ai(9) });
  const cfg = sb.aiConfig(); const t0 = Date.now();
  for (let i = 0; i < 3; i++) sb.v9016BreakerNote(cfg, false, 'HTTP_5XX', 0, t0 + i);
  let stt = sb.v9016BreakerState(cfg, t0 + 10);
  assert.strictEqual(stt.state, 'open');
  const firstOpenMs = stt.openedUntil - t0;
  const half = stt.openedUntil + 1;
  assert.strictEqual(sb.v9016BreakerState(cfg, half).state, 'half_open');
  sb.v9016BreakerNote(cfg, false, 'HTTP_5XX', 0, half);
  stt = sb.v9016BreakerState(cfg, half + 1);
  assert.strictEqual(stt.state, 'open', '探针失败立即重开');
  assert(stt.openedUntil - half > firstOpenMs, '重开退避加倍');
  const half2 = stt.openedUntil + 1;
  sb.v9016BreakerNote(cfg, true, '', 50, half2);
  assert.strictEqual(sb.v9016BreakerState(cfg, half2 + 1).state, 'closed');
  /* 401 Key熔断长冷却 */
  sb.v9016BreakerNote(cfg, false, 'HTTP_401', 0, half2 + 2);
  stt = sb.v9016BreakerState(cfg, half2 + 3);
  assert.strictEqual(stt.state, 'open');
  assert(stt.openedUntil - (half2 + 2) >= 600000 - 1000, '401长冷却');
});

test('流式已输出后断开不切模型且有提示', async () => {
  const g = await start(0, [['cut', '已输出一半'], 'text']);
  const c = load({ port: g.port, storage: ai(g.port, profilesStore(g.port)) });
  const { r, statuses } = await req(c.sb, c.sb.aiConfig(), { tools: [] });
  g.close();
  assert(g.log.every(x => x.model === 'm1'), '不切 m2: ' + JSON.stringify(g.log.map(x => x.model)));
  assert(statuses.length > 0, '中断/重试有状态提示: ' + statuses.join('|'));
  assert.strictEqual(c.sb.v9016ClassifyFault('STREAM_INCOMPLETE', 200, true).action, 'partial');
});

test('密钥不进日志/诊断/熔断台账/状态提示', async () => {
  const g = await start(0, [st(401), st(503), 'text']);
  const c = load({ port: g.port, storage: ai(g.port, profilesStore(g.port)) });
  const { statuses } = await req(c.sb, c.sb.aiConfig(), { tools: [] });
  g.close();
  const dump = c.sb.aiLogText(99) + c.sb.v9016DiagnosticsText()
    + JSON.stringify(c.store.apkstudio_ai_breakers || '')
    + JSON.stringify(c.store.apkstudio_ai_log || '')
    + statuses.join('\n');
  assert(!/secret-1234|backup-2222|other-3333/.test(dump), '凭据明文泄漏');
  assert(/keyMask|\*\*\*\*1234/.test(dump), '只露掩码');
});

run();
