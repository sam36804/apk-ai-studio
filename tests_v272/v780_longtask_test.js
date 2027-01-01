'use strict';
/* v7.8.0：台账、检查点、恢复判定、暂停、总时限、上下文压缩、任务中心。 */
const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { start } = require('./mock_gateway');
const { load, ai, until, sleep, suite } = require('./web_harness');
const fake = require('./fake_task_store');
const { test, run } = suite('v780-js');

const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'v780-'));
process.on('exit', () => fs.rmSync(dir, { recursive: true, force: true }));
const F = n => path.join(dir, n);
/* hang：真实写入之后、回调之前卡住，模拟进程在此刻被杀 */
function files(hang) {
  return (m, a) => {
    if (m === 'readFile') return fs.existsSync(a[0]) ? fs.readFileSync(a[0], 'utf8') : 'ERROR: 不存在';
    if (m === 'writeFile') { if (hang === 'before') return 'never'; fs.writeFileSync(a[0], a[1]); return hang === 'after' ? 'never' : 'OK'; }
  };
}
function boot(g, store, o) {
  o = o || {};
  const c = load({ store: o.store, storage: ai(g.port, o.storage), secrets: o.secrets, bridge: o.bridge || files(), sync: Object.assign({ taskOp: store.taskOp }, o.sync) });
  c.sb.wsPath = dir; return c;
}
const write = (name, text, id) => ['tool', { name: 'write_file', args: { path: F(name), content: text }, id: id || 'c1' }];
const task = s => Object.values(s.db.tasks)[0];
const toolMsgs = p => p.messages.filter(m => m.role === 'tool');

test('正常任务：状态、台账、检查点、日志都落库，write OK 未验证终态 UNVERIFIED', async () => {
  const g = await start(0, [write('a.txt', '1'), 'text']), s = fake(), c = boot(g, s);
  c.sb.sendAgent('写文件', c.sb.aiConfig()); assert(await until(() => !c.sb.agentRun));
  assert(await until(() => task(s).status === 'UNVERIFIED'), task(s).status); g.close();
  assert.strictEqual(Object.values(s.db.calls)[0].status, 'UNVERIFIED');
  const ev = s.db.journal.map(j => j.event); ['TASK_CREATED', 'MODEL_STARTED', 'MODEL_COMPLETED', 'TOOL_STARTED', 'TOOL_UNVERIFIED', 'TASK_FINAL', 'RESULT_DELIVERED'].forEach(e => assert(ev.includes(e), e));
  assert(s.db.ck[task(s).id].map(x => x.boundary).includes('tool-done')); assert(/任务终态/.test(task(s).report)); assert(c.sb.aiLogAll().every(r => r.taskId === task(s).id), '请求记录任务号不一致');
});
for (const [when, count, want] of [['after', 1, /没有重复执行/], ['before', 2, /没有执行成功/]])
  test('写文件' + (when === 'after' ? '已落盘、回调前' : '落盘前') + '被杀：重启继续后' + (when === 'after' ? '复用，不重写' : '允许重做'), async () => {
    const name = when + '.txt', s = fake();
    let g = await start(0, [write(name, '新内容')]);
    const c = boot(g, s, { bridge: files(when) }); let writes = 0;
    c.sb.sendAgent('改文件', c.sb.aiConfig()); assert(await until(() => c.calls.some(x => x[0] === 'writeFile'))); await sleep(20); g.close(); writes++;
    g = await start(0, when === 'after' ? ['text'] : [write(name, '新内容', 'c9'), 'text']);
    const c2 = boot(g, s, { store: Object.assign({}, c.store, ai(g.port)), secrets: c.secrets });
    assert.strictEqual(task(s).status, 'RECOVERING'); c2.sb.resumePendingTask();
    assert(await until(() => !c2.sb.agentRun && g.log.length)); g.close();
    writes += c2.calls.filter(x => x[0] === 'writeFile').length;
    assert.strictEqual(writes, count); assert(want.test(toolMsgs(g.log[0])[0].content), toolMsgs(g.log[0])[0].content);
    assert.strictEqual(fs.readFileSync(F(name), 'utf8'), '新内容'); assert.strictEqual(Object.keys(s.db.tasks).length, 1); assert(await until(() => task(s).status === 'UNVERIFIED'), task(s).status);
    assert(s.db.journal.some(j => j.event === 'RECOVERY_DECISION'));
  });
test('文件被外部改过：判为结果不明，要求先核查', async () => {
  const s = fake(); let g = await start(0, [write('x.txt', '新')]); const c = boot(g, s, { bridge: files('after') });
  c.sb.sendAgent('改', c.sb.aiConfig()); await until(() => c.calls.some(x => x[0] === 'writeFile')); await sleep(20); g.close(); fs.writeFileSync(F('x.txt'), '别人改的');
  g = await start(0, ['text']); const c2 = boot(g, s, { store: Object.assign({}, c.store, ai(g.port)), secrets: c.secrets }); c2.sb.resumePendingTask();
  assert(await until(() => !c2.sb.agentRun && g.log.length)); g.close(); assert(/结果无法确认/.test(toolMsgs(g.log[0])[0].content));
});
test('工具成功、模型请求失败：任务是暂停不是失败，继续后不重做工具', async () => {
  const s = fake(), g = await start(0, [write('b.txt', '1'), ['status', { code: 401 }]]), c = boot(g, s);
  c.sb.sendAgent('写', c.sb.aiConfig()); assert(await until(() => !c.sb.agentRun)); assert.strictEqual(task(s).status, 'PAUSED'); assert(/认证失败/.test(task(s).error)); assert(s.db.journal.some(j => j.event === 'MODEL_FAILED' && /HTTP_401/.test(j.detail))); g.close();
  const g2 = await start(0, ['text']); c.store.apkstudio_ai = ai(g2.port).apkstudio_ai; c.sb.ltResume(task(s).id);
  assert(await until(() => !c.sb.agentRun && g2.log.length)); g2.close();
  assert.strictEqual(c.calls.filter(x => x[0] === 'writeFile').length, 1); assert(await until(() => task(s).status === 'UNVERIFIED'), task(s).status);
});
test('台账写不进去：工具不执行', async () => {
  const s = fake(), g = await start(0, [write('n.txt', '1'), 'text']);
  const c = boot(g, s, { sync: { taskOp: (op, a) => op === 'toolBegin' ? '{"ok":false,"error":"磁盘满"}' : s.taskOp(op, a) } });
  c.sb.sendAgent('写', c.sb.aiConfig()); assert(await until(() => !c.sb.agentRun)); g.close();
  assert(!fs.existsSync(F('n.txt'))); assert(/台账写入失败/.test(toolMsgs(g.log[1])[0].content));
});
test('暂停在步骤边界生效，继续后接着做', async () => {
  const s = fake(), g = await start(0, [write('p.txt', '1'), 'text']), c = boot(g, s);
  c.sb.sendAgent('写', c.sb.aiConfig()); c.sb.pauseAgent();
  assert(await until(() => c.sb.agentRun.paused)); await sleep(30); const n = g.log.length; assert.strictEqual(task(s).status, 'PAUSED');
  await sleep(80); assert.strictEqual(g.log.length, n); c.sb.resumeAgent(); assert(await until(() => !c.sb.agentRun)); assert(await until(() => task(s).status === 'UNVERIFIED'), task(s).status); g.close();
});
test('任务总时限：到点停下并保留断点', async () => {
  const s = fake(), g = await start(0, [write('d.txt', '1'), 'text']), c = boot(g, s, { storage: { apkstudio_task_deadline_h: '1' } });
  c.sb.sendAgent('写', c.sb.aiConfig()); c.sb.agentRun.startedAt -= 3700000; assert(await until(() => !c.sb.agentRun)); g.close();
  assert.strictEqual(g.log.length, 0); assert(/总时长/.test(task(s).error)); assert(c.sb.pendingTask());
});
test('上下文超预算：路径、类名、哈希、报错保留，事实与判断分开，工具配对完整', () => {
  const c = load({ storage: { apkstudio_ai_models: JSON.stringify({ text: 'small||20000|tools' }) } }), hash = 'ab'.repeat(32), msgs = [{ role: 'system', content: '系统' }, { role: 'user', content: '目标' }];
  for (let i = 0; i < 60; i++) msgs.push({ role: 'assistant', content: '我猜是第 ' + i + ' 个', tool_calls: [{ id: 'k' + i, type: 'function', function: { name: 'read_file', arguments: '{"path":"/ws/f' + i + '"}' } }] },
    { role: 'tool', tool_call_id: 'k' + i, content: i === 3 ? 'java.lang.IllegalStateException: 关键报错 com.demo.app.Login\nsha256 ' + hash : '普通内容 '.repeat(300) });
  const r = { text: '目标', ltSince: Date.now() }, out = c.sb.ltContext(r, msgs, { model: 'small' }, 2000), all = JSON.stringify(out);
  assert(all.length < 20000, all.length); assert(all.includes('关键报错 com.demo.app.Login') && all.includes(hash)); assert(all.includes('【原始任务】目标'));
  const d = out[2].content; assert(!d.includes('## 模型当时') || d.indexOf('## 工具结果') < d.indexOf('## 模型当时'));
  const ids = new Set(); out.forEach(m => { (m.tool_calls || []).forEach(t => ids.add(t.id)); if (m.role === 'tool') assert(ids.has(m.tool_call_id), '孤儿 ' + m.tool_call_id); });
  assert.strictEqual(c.sb.ltContext(r, msgs.slice(0, 4), { model: 'small' }, 0).length, 4);
});
test('摘要再次压缩时，早先的报错仍在', () => {
  const { sb } = load({ storage: {} }); let d = sb.digestMsgs([{ role: 'tool', tool_call_id: 'a', content: 'ERROR: /ws/a.smali 第 3 行' }], 4000);
  for (let i = 0; i < 5; i++) d = sb.digestMsgs([{ role: 'user', content: d }, { role: 'tool', tool_call_id: 'b', content: 'x'.repeat(900) }], 1200);
  assert(d.includes('/ws/a.smali 第 3 行')); assert(d.length < 1500);
});
test('计划：阶段与完成标准进入请求；旧任务的计划不混进来', async () => {
  const s = fake(), g = await start(0, [['tool', { name: 'task_plan', args: { goal: 'g', steps: [{ id: 's1', title: '盘点', stage: '项目盘点', verify: '列出清单' }] } }], ['tool', { name: 'task_step', args: { id: 's1', status: 'running' }, id: 'c2' }], 'text']), c = boot(g, s);
  c.sb.saveTaskPlan('旧', [{ id: 'old', title: '旧步骤', verify: 'v' }]); await sleep(5);
  c.sb.sendAgent('做', c.sb.aiConfig()); assert(await until(() => !c.sb.agentRun)); g.close();
  assert(!JSON.stringify(g.log[0].messages.slice(1)).includes('旧步骤')); const last = g.log[2].messages.slice(-1)[0].content;
  assert(/这次只处理步骤 s1/.test(last) && /完成标准：列出清单/.test(last)); assert.strictEqual(s.db.steps[task(s).id][0].stage, '项目盘点'); assert(s.db.journal.some(j => j.event === 'PLAN_SAVED'));
  assert(/没有写完成标准/.test(c.sb.saveTaskPlan('g', [{ id: 'a', title: 'A' }])));
});
test('任务中心：显示状态与错误，内容转义；日志可看，可删除', async () => {
  const s = fake(), g = await start(0, [['status', { code: 401 }]]), c = boot(g, s);
  c.sb.sendAgent('<img src=x>任务', c.sb.aiConfig()); await until(() => !c.sb.agentRun); g.close(); c.sb.ltRenderList();
  const h = c.$('taskListOut').innerHTML; assert(/已暂停/.test(h) && /认证失败/.test(h) && /继续/.test(h)); assert(!/<img/.test(h));
  c.sb.ltLogUi(task(s).id); assert(/TASK_CREATED/.test(c.$('taskLogOut').textContent)); c.sb.ltDeleteUi(task(s).id); assert.strictEqual(Object.keys(s.db.tasks).length, 0); assert(!c.sb.pendingTask());
});
run();
