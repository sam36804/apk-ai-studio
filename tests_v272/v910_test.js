'use strict';
/* v9.1.0 全系统集成 + Eva v9.0.18 三处补修回归 */
const assert = require('assert');
const { load, suite } = require('./web_harness');
const { test, run } = suite('v910-js');

test('补修① cwd .. 穿越归一化拒绝，区内归一化放行', () => {
  const { sb } = load({ storage: {} });
  const p = sb.v9018ProjectProfile({ 'gradlew': 'x',
    'settings.gradle': "include ':app'" });
  const cmd = sb.v9018BuildCommand(p, 'assembleDebug');
  assert.strictEqual(sb.v9018CommandSpec(cmd, '/ws/proj',
    { cwd: '/ws/proj/../etc' }).error, 'CWD_OUTSIDE');
  assert.strictEqual(sb.v9018CommandSpec(cmd, '/ws/proj',
    { cwd: '/ws/proj/sub/../../etc' }).ok, false);
  const inside = sb.v9018CommandSpec(cmd, '/ws/proj',
    { cwd: '/ws/proj/sub/..' });
  assert.strictEqual(inside.ok, true); assert.strictEqual(inside.cwd, '/ws/proj');
  assert.strictEqual(sb.v910Inside('/ws/proj', '/ws/proj/../proj2'), false);
  assert.strictEqual(sb.v910NormPath('/a/b/../../c'), '/c');
});

test('补修② flavor release bundle 人工门不绕过', () => {
  const { sb } = load({ storage: {} });
  const p = sb.v9018ProjectProfile({ 'gradlew': 'x',
    'settings.gradle': "include ':app'" });
  assert.strictEqual(sb.v9018BuildCommand(p, 'bundleFreeRelease').needHuman, true);
  assert.strictEqual(sb.v9018BuildCommand(p, ':app:bundlePaidRelease').needHuman, true);
  assert.strictEqual(sb.v9018BuildCommand(p, 'bundleFreeDebug').ok, true);
  assert.strictEqual(sb.v9018BuildCommand(p, 'assembleFreeRelease').ok, true);
});

test('补修③ 多 flavor 括号配对全识别，嵌套不误报', () => {
  const { sb } = load({ storage: {} });
  const gradle = 'android { flavorDimensions "tier" productFlavors {\n' +
    ' free { dimension "tier" buildConfigField "String","X","{not}" }\n' +
    ' paid { dimension "tier" }\n trial { dimension "tier" } } ' +
    'buildTypes { debug {} release {} } }';
  const p = sb.v9018ProjectProfile({ 'gradlew': 'x',
    'settings.gradle': "include ':app'", 'app/build.gradle': gradle,
    'app/src/main/AndroidManifest.xml': '<manifest package="com.example.app"/>' });
  assert.strictEqual(p.flavors.join(','), 'free,paid,trial');
  assert(p.variants.includes('paidRelease') && p.variants.includes('trialDebug'));
});

test('跨模块一致性：id 贯穿、VERIFIED 须证据、未知操作待恢复', () => {
  const { sb } = load({ storage: {} });
  assert.strictEqual(sb.V910_VERSION, '10.0.0');
  const ok = sb.v910CrossCheck({ task: { id: 't1', state: 'VERIFIED' },
    evidenceVerdict: 'PASS',
    evidence: [{ taskId: 't1', stepId: 's1', type: 'file', transactionId: 'tx1' }],
    transactions: [{ id: 'tx1', state: 'COMMITTED' }],
    uiState: 'VERIFIED', persistedState: 'VERIFIED' });
  assert.strictEqual(ok.state, 'PASS', JSON.stringify(ok));
  const fake = sb.v910CrossCheck({ task: { id: 't1', state: 'VERIFIED' },
    evidenceVerdict: 'UNKNOWN', evidence: [] });
  assert.strictEqual(fake.state, 'FAIL');
  const unknown = sb.v910CrossCheck({ task: { id: 't1', state: 'RUNNING' },
    unknownOps: [{}], evidence: [] });
  assert.strictEqual(unknown.state, 'FAIL');
  const mismatch = sb.v910CrossCheck({ task: { id: 't1', state: 'PARTIAL' },
    evidence: [{ taskId: 't2', stepId: 's1', type: 'file' }] });
  assert(mismatch.issues.length >= 2);
  const mig = sb.v910CrossCheck({ task: { state: 'PARTIAL' }, evidence: [],
    migration: { ok: false, originalPreserved: false } });
  assert.strictEqual(mig.state, 'FAIL');
});

test('端到端 A-G：缺证据 NOT_RUN 不假 PASS', () => {
  const { sb } = load({ storage: {} });
  const none = sb.v910ScenarioVerdict({});
  assert.strictEqual(none.verdict, 'UNVERIFIED');
  assert.strictEqual(none.missing.length, 7);
  const noEv = sb.v910ScenarioVerdict({ A: { state: 'PASS' } });
  assert.strictEqual(noEv.rows[0].state, 'UNVERIFIED');
  const all = {}; 'ABCDEFG'.split('').forEach(k =>
    all[k] = { state: 'PASS', evidence: 'log ' + k });
  assert.strictEqual(sb.v910ScenarioVerdict(all).verdict, 'PASS');
});

test('压力有界：封顶丢弃计数、同区串行、队列拒绝', () => {
  const { sb } = load({ storage: {} });
  const list = [1, 2, 3];
  const r = sb.v910BoundedPush(list, 4, 3);
  assert.strictEqual(r.dropped, 1); assert.strictEqual(list.join(','), '2,3,4');
  assert.strictEqual(sb.v910ConcurrencyGate(['/ws/a'], '/ws/a').ok, false);
  assert.strictEqual(sb.v910ConcurrencyGate(['/ws/a'], '/ws/b').ok, true);
  assert.strictEqual(sb.v910ConcurrencyGate(['a','b'], 'c', 2).error, 'QUEUE_FULL');
  assert.strictEqual(sb.v910StressCheck({ logLines: 99999 }).state, 'FAIL');
  assert.strictEqual(sb.v910StressCheck({ logLines: 10 }).state, 'PASS');
});

test('发布门禁：真机/LIVE 缺失如实 BLOCKED，全齐才 PASS', () => {
  const { sb } = load({ storage: {} });
  const blocked = sb.v910ReleaseGate({ regression: 'PASS', special: 'PASS',
    buildable: 'PASS', credentialScan: 'PASS' });
  assert.strictEqual(blocked.state, 'BLOCKED');
  assert(blocked.blockers.some(b => /Magpie/.test(b)));
  assert(blocked.blockers.some(b => /真机/.test(b)));
  const pass = sb.v910ReleaseGate({ p0: 0, p1: 0, regression: 'PASS',
    special: 'PASS', liveMagpie: 'PASS', device: 'PASS', e2e: 'PASS',
    buildable: 'PASS', credentialScan: 'PASS' });
  assert.strictEqual(pass.state, 'PASS');
  const rep = sb.v910IntegrationReport({ gate: { regression: 'PASS' } });
  assert(/发布门禁：BLOCKED/.test(rep.markdown));
  const a = sb.v9SeqAudit910();
  assert.strictEqual(a.missing.length, 0, JSON.stringify(a));
  assert.strictEqual(a.modules.ok, true, JSON.stringify(a.modules));
});

run();
