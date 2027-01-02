'use strict';
/* v9.0.17 长任务断点/幂等 + Eva 熔断 half-open 补修回归 */
const assert = require('assert');
const { load, suite } = require('./web_harness');
const { test, run } = suite('v9017-js');

test('工具幂等分类：只读可重试，写/删/安装/提交查台账', () => {
  const { sb } = load({ storage: {} });
  assert.strictEqual(sb.V9017_VERSION, '9.0.17');
  assert.strictEqual(sb.v9017ClassifyTool('read_file').idempotent, true);
  assert.strictEqual(sb.v9017ClassifyTool('write_file').category, 'write');
  assert.strictEqual(sb.v9017ClassifyTool('delete_file').category, 'delete');
  assert.strictEqual(sb.v9017ClassifyTool('install_apk').category, 'install');
  assert.strictEqual(sb.v9017ClassifyTool('install_apk').needsLedger, true);
  assert.strictEqual(sb.v9017ClassifyTool('mcp__unknown').idempotent, false);
});

test('operationId 确定性：同任务同歩同参同 id，换步/换参新 id', () => {
  const { sb } = load({ storage: {} });
  const a = sb.v9017OperationId('t1', 3, 'write_file', { path: '/w/a', content: 'x' });
  const b = sb.v9017OperationId('t1', 3, 'write_file', { content: 'x', path: '/w/a' });
  assert.strictEqual(a, b, '键序不影响');
  assert.notStrictEqual(a, sb.v9017OperationId('t1', 4, 'write_file', { path: '/w/a', content: 'x' }));
  assert.notStrictEqual(a, sb.v9017OperationId('t1', 3, 'write_file', { path: '/w/a', content: 'y' }));
  assert.notStrictEqual(a, sb.v9017OperationId('t2', 3, 'write_file', { path: '/w/a', content: 'x' }));
});

test('台账判定：已完成复用、未知核查、只读重试', () => {
  const { sb } = load({ storage: {} });
  const w = sb.v9017ClassifyTool('write_file'), r = sb.v9017ClassifyTool('read_file');
  assert.strictEqual(sb.v9017LedgerDecision(null, w).action, 'EXECUTE');
  assert.strictEqual(sb.v9017LedgerDecision({ status: 'VERIFIED', result: 'OK' }, w).action, 'REUSE');
  assert.strictEqual(sb.v9017LedgerDecision({ status: 'RUNNING' }, w).action, 'VERIFY');
  assert.strictEqual(sb.v9017LedgerDecision({ status: 'RUNNING' }, w).needsRecovery, true);
  assert.strictEqual(sb.v9017LedgerDecision({ status: 'PARTIAL' }, w).action, 'VERIFY');
  assert.strictEqual(sb.v9017LedgerDecision({ status: 'FAILED' }, w).action, 'VERIFY');
  assert.strictEqual(sb.v9017LedgerDecision({ status: 'RUNNING' }, r).action, 'EXECUTE');
});

test('检查点 schema v3 信封（10.0.0）与 v1 迁移、未来版拒绝', () => {
  const { sb } = load({ storage: {} });
  const runObj = { taskId: 't1', text: '改包', step: 5, toolLog: ['- write_file /w/a.java OK'],
    cfg: { model: 'm1' }, modelSwitches: 1, partialOutput: '半截回答' };
  const env = sb.v9017CheckpointEnvelope(runObj, [], 'tool', { step: 5, plan: { createdAt: 123, steps: [] } });
  assert.strictEqual(env.schemaVersion, 3);
  assert.strictEqual(env.planVersion, 123);
  assert.strictEqual(env.modelSummary.partialOutput, '半截回答');
  assert(env.summary.paths.includes('/w/a.java'));
  const mig = sb.v9017MigrateCheckpoint({ step: 2, msgs: [] });
  assert.strictEqual(mig.ok, true); assert.strictEqual(mig.data.migratedFrom, 1);
  assert.strictEqual(sb.v9017MigrateCheckpoint({ schemaVersion: 99 }).ok, false);
});

test('恢复计划：取消不可续、未知先核查、工作区不一致拦下', () => {
  const { sb } = load({ storage: {} });
  const ck = { schemaVersion: 2, step: 3, workspace: '/w/a' };
  assert.strictEqual(sb.v9017RecoveryPlan({ status: 'CANCELLED' }, ck, [], '/w/a').action, 'none');
  assert.strictEqual(sb.v9017RecoveryPlan({ status: 'VERIFIED' }, ck, [], '/w/a').action, 'none');
  assert.strictEqual(sb.v9017RecoveryPlan({ status: 'PAUSED' }, ck,
    [{ name: 'install_apk' }], '/w/a').action, 'verify_first');
  assert.strictEqual(sb.v9017RecoveryPlan({ status: 'PAUSED' }, ck, [], '/w/b').action, 'needs_recovery');
  assert.strictEqual(sb.v9017RecoveryPlan({ status: 'PAUSED' }, ck, [], '/w/a').action, 'resume');
  assert.strictEqual(sb.v9017RecoveryPlan({ status: 'PAUSED' }, null, [], '/w/a').action, 'restart_plan');
});

test('Eva 补修：熔断 half-open 探针失败立即重开+指数退避', () => {
  const { sb } = load({ storage: {} });
  const cfg = { baseUrl: 'http://127.0.0.1:9/v1', model: 'm1', key: 'sk-x-1234' };
  const t0 = 1000000;
  for (let i = 0; i < 3; i++) sb.v9016BreakerNote(cfg, false, 'HTTP_5XX', 0, t0 + i);
  assert.strictEqual(sb.v9016BreakerState(cfg, t0 + 10).state, 'open');
  const half = t0 + 70000;
  assert.strictEqual(sb.v9016BreakerState(cfg, half).state, 'half_open');
  assert.strictEqual(sb.v9016Usable(cfg, half, true), true, '放一个探针');
  sb.v9016BreakerNote(cfg, false, 'HTTP_5XX', 0, half + 1); /* 探针失败 */
  const st = sb.v9016BreakerState(cfg, half + 2);
  assert.strictEqual(st.state, 'open', '探针失败立即重开，不等攒满 3 次');
  assert(st.openedUntil >= half + 1 + 120000, '指数退避翻倍: ' + st.openedUntil);
  assert.strictEqual(sb.v9016Usable(cfg, half + 3, true), false);
});

test('审计口径齐全', () => {
  const { sb } = load({ storage: {} });
  const a = sb.v9SeqAudit9017();
  assert.strictEqual(a.missing.length, 0, JSON.stringify(a));
  assert.strictEqual(a.schema, 3);
});

run();
