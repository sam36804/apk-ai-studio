'use strict';
/* v9.0.16 Magpie 多模型多 Key：故障归因、切 Key/模型/端点、熔断、
 * 诊断脱敏、健康检查。MOCK/INTEGRATION（本地 mock 网关），非 LIVE。 */
const assert = require('assert');
const { start } = require('./mock_gateway');
const { load, ai, until, suite } = require('./web_harness');
const { test, run } = suite('v9016-js');
const st = (code, headers, body) => ['status', { code, headers, body }];

function profilesStore(port, extra) {
  return Object.assign({
    apkstudio_profiles: JSON.stringify([
      { name: '备用Key', baseUrl: 'http://127.0.0.1:' + port + '/v1', model: 'm1', key: 'sk-backup-2222' },
      { name: '备用端点', baseUrl: 'http://127.0.0.1:' + port + '/v1', model: 'm2', key: 'sk-other-3333' }]),
    apkstudio_ai_models: JSON.stringify({ text: 'm2|||stream,tools', auto: true })
  }, extra || {});
}

test('故障归因矩阵：Key/模型/端点/请求/partial 分开', () => {
  const { sb } = load({ storage: {} });
  const c = sb.v9016ClassifyFault;
  assert.strictEqual(c('HTTP_401', 401).domain, 'key');
  assert.strictEqual(c('HTTP_401', 401).action, 'switch_key');
  assert.strictEqual(c('HTTP_403', 403).action, 'switch_key');
  assert.strictEqual(c('HTTP_429', 429).action, 'switch_key');
  assert.strictEqual(c('HTTP_404', 404).domain, 'model');
  assert.strictEqual(c('HTTP_400', 400).action, 'stop');
  assert.strictEqual(c('CF_52X', 524).domain, 'endpoint');
  assert.strictEqual(c('NETWORK_DNS', 0).domain, 'endpoint');
  assert.strictEqual(c('NETWORK_TLS', 0).domain, 'endpoint');
  assert.strictEqual(c('STREAM_INCOMPLETE', 200, true).action, 'partial');
  assert.strictEqual(sb.V9016_VERSION, '9.0.16');
});

test('Adapter 分离字段且只露掩码', () => {
  const g = 9; const { sb } = load({ storage: ai(9, profilesStore(9)) });
  const a = sb.v9016Adapter(sb.aiConfig());
  assert.strictEqual(a.provider, 'magpie-openai-compatible');
  assert.strictEqual(a.authRef, 'ai');
  assert.strictEqual(a.keyMask, '****1234');
  assert(!JSON.stringify(a).includes('secret-1234'));
  assert.strictEqual(sb.v9016EndpointId('https://user:pass@h.example/v1?token=x'), 'https://h.example/v1');
  const cands = sb.v9016Candidates(sb.aiConfig());
  assert(cands.length >= 3, '当前+备用Key+备用端点/模型候选');
  assert(cands.some(x => x._authRef === 'profile:备用Key'));
});

test('401 切备用 Key 后成功，日志只有掩码', async () => {
  const g = await start(0, [st(401), 'text']);
  const c = load({ port: g.port, storage: ai(g.port, profilesStore(g.port)) });
  c.sb.sendAgent('测试任务', c.sb.aiConfig());
  assert(await until(() => !c.sb.agentRun, 8000)); g.close();
  assert.strictEqual(g.log.length, 2);
  assert(/全部完成/.test(c.last()), c.last());
  const rec = c.sb.aiLogAll();
  assert.strictEqual(rec[0].faultDomain, 'key');
  assert.strictEqual(rec[0].switchedKind, 'key');
  assert.strictEqual(rec[1].keyMask, '****2222');
  assert.strictEqual(rec[0].logicalId, rec[1].logicalId, '幂等键跨切换不变');
  const dump = JSON.stringify(c.store) + c.sb.aiLogText(99) + c.sb.v9016DiagnosticsText();
  assert(!/secret-1234|backup-2222|other-3333/.test(dump), '凭据明文泄漏');
});

test('429 遵守 Retry-After 退避，不立即切 Key（10.0.0）', async () => {
  const g = await start(0, [st(429, { 'Retry-After': '30' }), 'text']);
  const c = load({ port: g.port, storage: ai(g.port, profilesStore(g.port)) });
  c.sb.sendAgent('测试任务', c.sb.aiConfig());
  assert(await until(() => !c.sb.agentRun, 8000)); g.close();
  assert.strictEqual(g.log.length, 2);
  assert.strictEqual(c.sb.aiLogAll()[0].switchedKind, undefined);
  assert.strictEqual(c.sb.aiLogAll()[1].keyMask, '****1234');
});

test('无备用 Key 时 401 停下不盲重试', async () => {
  const g = await start(0, [st(401), 'text']);
  const c = load({ port: g.port, storage: ai(g.port) });
  c.sb.sendAgent('测试任务', c.sb.aiConfig());
  assert(await until(() => !c.sb.agentRun, 8000)); g.close();
  assert.strictEqual(g.log.length, 1);
});

test('熔断：连续端点故障开路，冷却后半开，成功关闭', () => {
  const { sb } = load({ storage: ai(9) });
  const cfg = sb.aiConfig(); const t0 = Date.now();
  for (let i = 0; i < 3; i++) sb.v9016BreakerNote(cfg, false, 'HTTP_5XX', 0, t0 + i);
  assert.strictEqual(sb.v9016BreakerState(cfg, t0 + 10).state, 'open');
  assert.strictEqual(sb.v9016Usable(cfg, t0 + 10, false), false);
  const half = t0 + 70000;
  assert.strictEqual(sb.v9016BreakerState(cfg, half).state, 'half_open');
  assert.strictEqual(sb.v9016Usable(cfg, half, true), true, '半开放一个探针');
  assert.strictEqual(sb.v9016Usable(cfg, half, true), false, '第二个并发探针被挡');
  sb.v9016BreakerNote(cfg, true, '', 123, half + 1);
  assert.strictEqual(sb.v9016BreakerState(cfg, half + 2).state, 'closed');
  /* 参数错不熔断 */
  for (let i = 0; i < 5; i++) sb.v9016BreakerNote(cfg, false, 'HTTP_400', 0, half + 10 + i);
  assert.strictEqual(sb.v9016BreakerState(cfg, half + 20).state, 'closed');
});

test('熔断开路时 aiRequest 切备用通道，不打故障端点', async () => {
  const g = await start(0, ['text']);
  const c = load({ port: g.port, storage: ai(g.port, profilesStore(g.port)) });
  const cfg = c.sb.aiConfig();
  for (let i = 0; i < 3; i++) c.sb.v9016BreakerNote(cfg, false, 'CF_52X', 0);
  assert.strictEqual(c.sb.v9016BreakerState(cfg).state, 'open');
  c.sb.sendAgent('测试任务', cfg);
  assert(await until(() => !c.sb.agentRun, 8000)); g.close();
  assert.strictEqual(g.log.length, 1, '只打备用通道一次');
  assert(/全部完成/.test(c.last()));
  assert.strictEqual(c.sb.aiLogAll()[0].keyMask, '****2222');
});

test('健康检查查模型列表，缺模型不假报健康', async () => {
  const g = await start(0, ['text']);
  const c = load({ port: g.port, storage: ai(g.port) });
  const ok = await c.sb.v9016HealthCheck(c.sb.aiConfig());
  assert.strictEqual(ok.state, 'HEALTHY');
  const miss = await c.sb.v9016HealthCheck(Object.assign(c.sb.aiConfig(), { model: 'nope' }));
  g.close();
  assert.strictEqual(miss.ok, false);
  assert.strictEqual(miss.state, 'MODEL_MISSING');
});

test('诊断含端点/模型/掩码/健康/最近错误', async () => {
  const g = await start(0, [st(503), 'text']);
  const c = load({ port: g.port, storage: ai(g.port, profilesStore(g.port)) });
  c.sb.sendAgent('测试任务', c.sb.aiConfig());
  assert(await until(() => !c.sb.agentRun, 8000)); g.close();
  const text = c.sb.v9016DiagnosticsText();
  assert(/127\.0\.0\.1/.test(text) && /m1/.test(text) && /\*\*\*\*1234/.test(text));
  assert(/健康 (closed|open|half_open)/.test(text));
});

test('流式已输出后断开不切模型续写', async () => {
  const g = await start(0, [['cut', '已输出一半'], 'text']);
  const c = load({ port: g.port, storage: ai(g.port, profilesStore(g.port)) });
  c.sb.sendAgent('测试任务', c.sb.aiConfig());
  assert(await until(() => !c.sb.agentRun, 8000)); g.close();
  /* 同模型重试带 resume note 是允许的；不许切到 m2 从头续写 */
  assert(g.log.every(x => x.model === 'm1'), JSON.stringify(g.log.map(x => x.model)));
});

test('连续切换：401 换 Key 后 429 守 Retry-After 同 Key 重试（10.0.0）', async () => {
  const g = await start(0, [st(401), st(429, { 'Retry-After': '30' }), 'text']);
  const c = load({ port: g.port, storage: ai(g.port, profilesStore(g.port)) });
  c.sb.sendAgent('测试任务', c.sb.aiConfig());
  assert(await until(() => !c.sb.agentRun, 8000)); g.close();
  assert.strictEqual(g.log.length, 3);
  const masks = c.sb.aiLogAll().map(r => r.keyMask);
  assert.strictEqual(masks.join(','), '****1234,****2222,****2222');
});

test('端点故障同网关备用耗尽后切异端点配置', async () => {
  const g2 = await start(0, ['text']);
  const g = await start(0, [st(503), st(503), st(503), st(503), st(503), st(503)]);
  const store = ai(g.port, {
    apkstudio_profiles: JSON.stringify([
      { name: '异端点', baseUrl: 'http://127.0.0.1:' + g2.port + '/v1', model: 'm2', key: 'sk-other-3333' }]),
    apkstudio_ai_models: JSON.stringify({ text: 'm2|||stream,tools', auto: true }) });
  const c = load({ port: g.port, storage: store });
  c.sb.sendAgent('测试任务', c.sb.aiConfig());
  assert(await until(() => !c.sb.agentRun, 12000)); g.close(); g2.close();
  assert.strictEqual(g2.log.length, 1, '异端点收到请求');
  assert(/全部完成/.test(c.last()), c.last());
  assert(c.sb.aiLogAll().some(r => r.switchedKind === 'endpoint'));
});

run();
