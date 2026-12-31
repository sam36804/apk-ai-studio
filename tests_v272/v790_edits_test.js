'use strict';
/* v7.9.0：多文件修改工具、签名密码迁移、连续打包失败上限、台账证据。 */
const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const crypto = require('crypto');
const { start } = require('./mock_gateway');
const { load, ai, until, suite } = require('./web_harness');
const fake = require('./fake_task_store');
const { test, run } = suite('v790-js');

const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'v790-'));
process.on('exit', () => fs.rmSync(dir, { recursive: true, force: true }));
const F = n => path.join(dir, n);
const fp = p => fs.existsSync(p) ? crypto.createHash('sha256').update(fs.readFileSync(p)).digest('hex') : 'absent';
/* 预览与写入的 Java 实现由 V790AnalysisTest、V790FileTransactionTest 覆盖，这里只替换桥 */
function bridge(m, a) {
  if (m === 'previewEdits') return JSON.stringify(JSON.parse(a[0]).map(e => ({ path: e.path, before: fp(e.path), line: '1', old: 'a', new: 'b', kind: '修改' })));
  if (m === 'applyEdits') {
    const want = JSON.parse(a[2]), l = JSON.parse(a[1]);
    if (l.some(e => fp(e.path) !== want[e.path])) return 'ERROR: 预览之后文件被改过，未修改任何文件';
    l.forEach(e => fs.writeFileSync(e.path, e.text)); return '[状态: verified] ' + l.length + ' 个文件';
  }
}
const two = [{ action: 'write', path: 'a.txt', text: '甲' }, { action: 'write', path: 'sub.txt', text: '乙' }];

test('相对路径解析后一起写入，指纹随预览带回', async () => {
  const c = load({ bridge }); c.sb.wsPath = dir;
  const r = await c.sb.runToolAsync('apply_edits', { edits: two });
  assert(/verified/.test(r), r); assert.strictEqual(fs.readFileSync(F('a.txt'), 'utf8') + fs.readFileSync(F('sub.txt'), 'utf8'), '甲乙');
  assert(path.isAbsolute(JSON.parse(c.calls.find(x => x[0] === 'applyEdits')[1][1])[0].path));
});
test('开启确认时拒绝：没有调用写入', async () => {
  const c = load({ bridge, storage: { apkstudio_confirm_exec: '1' } }); c.sb.wsPath = dir; c.sb.confirmExecOn = () => true; let msg = ''; c.sb.confirm = m => { msg = m; return false; };
  assert(/用户拒绝/.test(await c.sb.runToolAsync('apply_edits', { edits: two }))); assert(/2 个文件/.test(msg)); assert(!c.calls.some(x => x[0] === 'applyEdits'));
});
test('参数错误在执行前拒绝：空列表、缺字段、未知字段、越出工作区', async () => {
  const c = load({ bridge }); c.sb.wsPath = dir;
  for (const e of [[], [{ action: 'write', path: 'a' }], [{ action: 'replace', path: 'a', text: 'x' }], [{ action: 'write', path: 'a', text: 'x', foo: 1 }], [{ action: 'move', path: 'a', text: '' }], [{ action: 'write', path: '../../x', text: '' }], ['x']])
    assert(/^ERROR/.test(await c.sb.runToolAsync('apply_edits', { edits: e })), JSON.stringify(e));
  assert(!c.calls.some(x => /Edits/.test(x[0])));
});
test('注入模式不允许多文件修改', async () => {
  const c = load({ bridge }); c.sb.wsPath = dir; assert(c.sb.modeToolBlockReason('apply_edits', { edits: two }, 'inject', dir));
});
test('台账：用只改一次的文件作证据，文件本身没变化时不作证据', () => {
  const c = load({ bridge }), s = fake(); c.sb.wsPath = dir; fs.writeFileSync(F('m1'), '旧'); fs.writeFileSync(F('m2'), '旧');
  const E = (p, t) => ({ action: 'write', path: p, text: t }), begin = (id, edits) => JSON.parse(s.taskOp('toolBegin', JSON.stringify(Object.assign({ id: 't', callId: id, name: 'apply_edits', args: '' }, c.sb.ltToolSpec('apply_edits', { edits }))))), act = id => JSON.parse(JSON.parse(s.taskOp('toolDecide', JSON.stringify({ id: 't', callId: id }))).data).action;
  begin('a', [E('m1', '中'), E('m1', '新'), E('m2', '新')]); assert.strictEqual(act('a'), 'RERUN'); fs.writeFileSync(F('m2'), '新'); assert.strictEqual(act('a'), 'REUSE');
  begin('b', [E('m2', '新'), E('m1', '新')]); assert.strictEqual(act('b'), 'VERIFY');
});
test('签名密码移入加密区，localStorage 不留明文，界面仍能取到', () => {
  const c = load({ storage: { apkstudio_ksPass: 'pw-1', apkstudio_ksKeyPass: 'pw-2', apkstudio_ksPath: '/k.jks' } });
  assert(!JSON.stringify(c.store).includes('pw-')); assert.strictEqual(c.sb.secretGet('ksPass') + c.sb.secretGet('ksKeyPass'), 'pw-1pw-2'); assert.strictEqual(c.store.apkstudio_ksPath, '/k.jks');
});
test('连续打包失败超过上限：不再执行打包，成功一次清零', async () => {
  const pack = i => ['tool', { name: 'pack_apk', args: { output_name: 'o' + i }, id: 'p' + i }];
  const g = await start(0, [pack(1), pack(2), pack(3), 'text']);
  const c = load({ storage: ai(g.port, { apkstudio_repair_rounds: '1' }), bridge: m => m === 'packApkEx' ? '{"status":"failed","message":"打包失败[预检] dex 无效"}' : undefined });
  c.sb.wsPath = dir; c.sb.sendAgent('打包', c.sb.aiConfig()); assert(await until(() => !c.sb.agentRun)); g.close();
  assert.strictEqual(c.calls.filter(x => x[0] === 'packApkEx').length, 2);
  assert(/超过自动修复上限/.test(g.log[3].messages.filter(m => m.role === 'tool').pop().content));
  const r = { modeCfg: { repairRounds: 1 }, packFails: 2 }; c.sb.packCount(r, 'pack_apk', { status: 'verified' }, 'ok'); assert.strictEqual(c.sb.packBlocked(r), '');
});
run();
