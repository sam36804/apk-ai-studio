'use strict';
/* v8.0.0：证据账本、有界修复、测试保护、验收、交付报告、模型选择、截图输入。 */
const assert = require('assert');
const { start } = require('./mock_gateway');
const { load, ai, until, suite } = require('./web_harness');
const fake = require('./fake_task_store');
const { test, run } = suite('v800-js');

const call = (name, args, id) => ['tool', { name, args, id }];
const pack = i => call('pack_apk', { output_name: 'o' + i }, 'p' + i);
const fail = why => JSON.stringify({ status: 'failed', message: '打包失败[预检] ' + why });
const SHA = 'ab'.repeat(32);
const packed = JSON.stringify({ status: 'verified', message: '打包完成\n产物路径: /ws/out/a.apk\nSHA-256: ' + SHA });
const edit = (path, i) => call('replace_text', { path, expected_old: 'a' + i, replacement: 'b' + i }, 'e' + i);
/* opt.packs 依次作为各次打包的返回；其余写操作都成功 */
async function agent(script, opt) {
  opt = opt || {};
  const g = await start(0, script), s = fake(), packs = (opt.packs || []).slice();
  const c = load({ storage: ai(g.port, opt.storage), sync: Object.assign({ taskOp: s.taskOp }, opt.sync),
    bridge: (m, a) => m === 'packApkEx' ? packs.length > 1 ? packs.shift() : packs[0] : opt.bridge && opt.bridge(m, a) });
  if (opt.confirm) c.sb.confirm = opt.confirm;
  c.sb.wsPath = '/ws';
  c.sb.sendAgent(opt.goal || '把应用标题改掉', c.sb.aiConfig());
  assert(await until(() => !c.sb.agentRun), '任务没有结束'); g.close();
  return { c, g, s, task: Object.values(s.db.tasks)[0], report: Object.values(s.db.tasks)[0].report,
    tool: id => g.log[g.log.length - 1].messages.filter(m => m.tool_call_id === id).map(m => m.content)[0],
    methods: m => c.calls.filter(x => x[0] === m).length };
}

test('改后未打包就说完成：要求补做，打包后报告列出证据与哈希', async () => {
  const r = await agent([call('list_dir', {}, 'r1'), edit('smali/a.smali', 1), ['text', '已完成'], pack(1), 'text'], { packs: [packed] });
  const nudge = r.g.log[3].messages.filter(m => m.role === 'user').pop().content;
  assert(/【验收检查】/.test(nudge) && /没有打包验证/.test(nudge), nudge);
  assert(await until(() => r.task.status === 'PARTIAL'), r.task.status); /* 打包已验但未安装/证据未独立复核 */
  for (const h of ['用户目标', '阶段验收', '实际执行步骤', '修改文件清单', '关键改动摘要', '构建命令和结果', '测试项目和结果',
    '生成产物与 SHA-256', '已知问题', '未完成事项', '风险与回滚方式', '使用的模型及切换记录', '失败和恢复记录'])
    assert(r.report.includes('## ' + h), '报告缺 ' + h);
  assert(r.report.includes('/ws/out/a.apk') && r.report.includes(SHA), r.report);
  assert(r.report.includes('/ws/smali/a.smali：a1 → b1'), r.report);
  assert(/^# 交付报告：未完全验证/.test(r.report), '没做安装测试也没建计划，不能报已验证');
  assert(/13\. 交付报告：通过/.test(r.report) && /9\. 测试：未执行/.test(r.report), r.report);
});
test('模型坚持不补做：最多催两次，报告写明未验证', async () => {
  const r = await agent([edit('smali/a.smali', 1), ['text', '已完成']]);
  assert.strictEqual(r.g.log.filter(p => /【验收检查】/.test(String(p.messages[p.messages.length - 1].content))).length, 2);
  assert(/构建：未执行/.test(r.report) && !/交付报告：已验证/.test(r.report), r.report);
});
test('打包一直失败：任务记为失败，报告列未解决错误和修复轮次', async () => {
  const r = await agent([edit('smali/a.smali', 1), pack(1), edit('smali/a.smali', 2), pack(2), ['text', '已完成']], { packs: [fail('dex 第 3 行无效')] });
  assert.strictEqual(r.task.status, 'FAILED'); assert(/验收未通过：打包失败/.test(r.task.error), r.task.error);
  assert(/^# 交付报告：有未解决的错误/.test(r.report));
  assert(/修复第 1 轮，目标 打包：[\s\S]*结果 无进展/.test(r.report), r.report);
  assert(r.s.db.ck[r.task.id].length, '失败任务须留检查点才能继续');
});
test('连续两轮错误不变：停止修复，后续写操作不执行', async () => {
  const r = await agent([edit('smali/a.smali', 1), pack(1), edit('smali/a.smali', 2), pack(2), edit('smali/a.smali', 3), pack(3),
    edit('smali/a.smali', 4), 'text'], { packs: [fail('同一个错误 耗时 17ms'), fail('同一个错误 耗时 208ms'), fail('同一个错误 耗时 9ms')] });
  assert.strictEqual(r.methods('replaceText'), 3);
  assert(/错误没有变化/.test(r.tool('e4')), r.tool('e4'));
});
test('报错行号变化算有进展，不提前停止', async () => {
  const r = await agent([edit('smali/a.smali', 1), pack(1), edit('smali/a.smali', 2), pack(2), edit('smali/a.smali', 3), pack(3),
    edit('smali/a.smali', 4), 'text'], { packs: [fail('第 10 行无效'), fail('第 52 行无效'), fail('第 90 行无效')] });
  assert.strictEqual(r.methods('replaceText'), 4);
});
test('达到修复轮数上限：停止；修好则计数清零', async () => {
  const r = await agent([edit('smali/a.smali', 1), pack(1), edit('smali/a.smali', 2), pack(2), edit('smali/a.smali', 3), 'text'],
    { packs: [fail('甲'), fail('乙')], storage: { apkstudio_repair_rounds: '1' } });
  assert.strictEqual(r.methods('replaceText'), 2); assert(/已用完 1 轮/.test(r.tool('e3')), r.tool('e3'));
  const ok = await agent([edit('smali/a.smali', 1), pack(1), edit('smali/a.smali', 2), pack(2), edit('smali/a.smali', 3), pack(3), edit('smali/a.smali', 4), pack(4), 'text'],
    { packs: [fail('甲'), packed, fail('乙'), packed], storage: { apkstudio_repair_rounds: '1' } });
  assert.strictEqual(ok.methods('replaceText'), 4);
});
test('修复期间不能删测试、跳过测试、减少断言', async () => {
  const bad = [call('delete_file', { path: 'tests/ATest.java' }, 'x1'),
    call('replace_text', { path: 'tests/ATest.java', expected_old: 'assertEquals(1,a); assertTrue(b);', replacement: 'assertTrue(b);' }, 'x2'),
    call('replace_text', { path: 'tests/ATest.java', expected_old: '@Test', replacement: '@Ignore @Test' }, 'x3'),
    call('run_command', { cmd: 'rm -rf tests/' }, 'x4')];
  const r = await agent([edit('smali/a.smali', 1), pack(1), ...bad, 'text'], { packs: [fail('甲')] });
  for (const id of ['x1', 'x2', 'x3', 'x4']) assert(/不得靠削弱测试/.test(r.tool(id)), id + ' ' + r.tool(id));
  assert.strictEqual(r.methods('fileOp'), 0); assert.strictEqual(r.methods('runShellEx'), 0);
});
test('全部阶段有证据时报告为已验证完成', async () => {
  const ok = '[状态: verified] 已确认';
  const r = await agent([call('list_dir', {}, 'r1'), call('task_plan', { goal: 'g', steps: [{ id: 's1', title: '改标题', verify: '安装启动' }] }, 'pl'),
    edit('smali/a.smali', 1), pack(1), call('install_apk', { path: '/ws/out/a.apk', pkg: 'com.a' }, 'i1'),
    call('task_step', { id: 's1', status: 'done', output: '已打包安装' }, 'st'), 'text'],
    { packs: [packed], bridge: m => m === 'installApk' ? ok + '\ndoneAllowed=true' : undefined });
  assert(/^# 交付报告：已验证完成/.test(r.report), r.report.slice(0, 1500));
  assert(await until(() => r.task.status === 'UNVERIFIED'), r.task.status); /* 闭环已验但证据未独立复核，不标 VERIFIED */
});
test('修复期间新建测试文件放行，覆盖后断言变少则拦截', async () => {
  const files = { '/ws/tests/Old.java': 'assertTrue(a); assertTrue(b);' };
  const bridge = (m, a) => m === 'readFile' ? files[a[0]] !== undefined ? files[a[0]] : 'ERROR: ' + a[0] + ': open failed: ENOENT (No such file or directory)' : undefined;
  const r = await agent([edit('smali/a.smali', 1), pack(1), call('write_file', { path: 'tests/New.java', content: 'assertTrue(x);' }, 'w1'),
    call('write_file', { path: 'tests/Old.java', content: 'assertTrue(a);' }, 'w2'), 'text'], { packs: [fail('甲')], bridge });
  assert(!/削弱/.test(r.tool('w1')), r.tool('w1')); assert(/减少 .*断言/.test(r.tool('w2')), r.tool('w2'));
});
test('失败的修改不算改动；修改前的测试失败不把任务判为失败', () => {
  const c = load({}), s = c.sb.clNew('g', {});
  c.sb.clObserve(s, 'test_script', {}, '步骤 1 失败\n[状态: failed] 测试脚本有失败步骤', 'unverified');
  c.sb.clObserve(s, 'dex_replace_string', { old: 'a', new: 'b' }, '[状态: failed 失败] 没找到', 'failed');
  assert.strictEqual(s.mods.length, 0); assert.strictEqual(c.sb.clOpenFailures(s).length, 0);
  assert.strictEqual(c.sb.clResult(s, c.sb.clStages(s, {})), 'readonly');
});
test('v7.9 的检查点没有账本字段，也能继续', async () => {
  const r = await agent([edit('smali/a.smali', 1), ['status', { code: 401 }]]);
  const blobs = r.s.db.ck[r.task.id]; blobs.forEach(k => { delete k.data.cl; });
  const g = await start(0, ['text']); r.c.store.apkstudio_ai = ai(g.port).apkstudio_ai;
  delete r.c.store.apkstudio_pending_task;
  const c = load({ store: r.c.store, secrets: r.c.secrets, sync: { taskOp: r.s.taskOp } });
  c.sb.wsPath = '/ws'; c.sb.ltResume(r.task.id);
  assert(await until(() => !c.sb.agentRun && g.log.length)); g.close();
  assert(await until(() => r.s.db.tasks[r.task.id].status === 'UNVERIFIED'), r.s.db.tasks[r.task.id].status);
});
test('平时改测试要用户确认，拒绝则不执行', async () => {
  let asked = '';
  const r = await agent([call('delete_file', { path: 'tests/ATest.java' }, 'x1'), 'text'], { confirm: m => { asked = m; return false; } });
  assert(/删除测试文件/.test(asked)); assert.strictEqual(r.methods('fileOp'), 0); assert(/用户拒绝/.test(r.tool('x1')));
});
test('删除边界：整个工作区拒绝；工作区外须确认', async () => {
  const asked = [];
  const r = await agent([call('delete_file', { path: '/ws' }, 'x1'), call('delete_file', { path: '/sdcard/Download/keep.apk' }, 'x2'),
    call('run_command', { cmd: 'rm -rf /sdcard/DCIM', root: true }, 'x3'), 'text'], { confirm: m => { asked.push(m); return false; } });
  assert(/不允许删除/.test(r.tool('x1')), r.tool('x1'));
  assert(asked.some(m => m.includes('/sdcard/Download/keep.apk')) && asked.some(m => m.includes('rm -rf /sdcard/DCIM')), asked.join('\n'));
  assert.strictEqual(r.methods('fileOp') + r.methods('runShellEx'), 0);
});
test('只读任务：不催补做，报告标为只读', async () => {
  const r = await agent([call('list_dir', {}, 'r1'), ['text', '包里有三个目录']], { goal: '看看有什么' });
  assert.strictEqual(r.g.log.length, 2); assert(/^# 交付报告：只读任务/.test(r.report), r.report);
});
test('账本随检查点保存，恢复后轮数不清零重来', async () => {
  const r = await agent([edit('smali/a.smali', 1), pack(1), edit('smali/a.smali', 2), pack(2), ['status', { code: 401 }]], { packs: [fail('甲'), fail('乙')] });
  assert.strictEqual(r.task.status, 'PAUSED');
  const g = await start(0, ['text']); r.c.store.apkstudio_ai = ai(g.port).apkstudio_ai;
  const c = load({ store: r.c.store, secrets: r.c.secrets, sync: { taskOp: r.s.taskOp } });
  c.sb.wsPath = '/ws'; c.sb.ltResume(r.task.id);
  assert(await until(() => !c.sb.agentRun && g.log.length)); g.close();
  const report = r.s.db.tasks[r.task.id].report;
  assert(/修复第 1 轮/.test(report) && /失败和恢复记录[\s\S]*步恢复/.test(report), report);
});
test('模型选择：默认不换；按任务类型选；缺工具能力时换；记录原因', async () => {
  const models = 'fast1 | fast | 0 | tools\ncoder | coding | 0 | tools';
  const set = byTask => ({ apkstudio_ai_models: JSON.stringify({ text: models, auto: true, byTask }) });
  const a = await agent(['text'], { storage: set(false) });
  assert.strictEqual(a.g.log[0].model, 'm1'); assert(/用户指定的当前模型/.test(a.report) || /只读/.test(a.report));
  assert.strictEqual((await agent(['text'], { storage: set(true), goal: '修复启动崩溃' })).g.log[0].model, 'coder');
  const s = await agent(['text'], { storage: set(true), goal: '版本号是多少' });
  assert.strictEqual(s.g.log[0].model, 'fast1'); assert(/简单任务，按标签 fast/.test(s.report), s.report);
  const stats = port => ({ apkstudio_ai_model_stats: JSON.stringify({ ['http://127.0.0.1:' + port + '/v1 m1']: { ok: 0, fail: 0, caps: { tools: false } } }) });
  const c = load({ storage: Object.assign(set(false), ai(1), stats(1)) });
  const sel = c.sb.aiSelectModel(c.sb.aiConfig(), '改一下', ['tools']);
  assert.strictEqual(sel.cfg.model, 'fast1'); assert(/不支持 tools/.test(sel.reason));
});
test('截图只发给声明图像输入的模型', async () => {
  const shot = m => m === 'screenshot' ? '[状态: verified] 截图已保存: /ws/tests/s.png (10 字节)' : undefined;
  const opt = vision => ({ bridge: shot, sync: { imageDataUrl: () => 'data:image/png;base64,AAAA' },
    storage: vision ? { apkstudio_ai_models: JSON.stringify({ text: 'eye | | 0 | tools,vision', auto: true }) } : {} });
  const a = await agent([call('screenshot', {}, 's1'), 'text'], opt(true));
  const last = a.g.log[1].messages.pop();
  assert.strictEqual(a.g.log[1].model, 'eye'); assert.strictEqual(last.content[1].image_url.url, 'data:image/png;base64,AAAA');
  const b = await agent([call('screenshot', {}, 's1'), 'text'], opt(false));
  assert.strictEqual(b.g.log[1].model, 'm1'); assert(/截图没有发送给你/.test(b.g.log[1].messages.pop().content));
});
test('沙箱命令提交了改动也算修改，须重新打包', () => {
  const c = load({});
  const s = c.sb.clNew('g', {});
  c.sb.clObserve(s, 'pack_apk', {}, '[状态: verified] 打包完成\n产物路径: /w/out/a.apk', 'verified');
  c.sb.clObserve(s, 'run_command', { cmd: 'sed -i s/a/b/ smali/A.smali' }, 'x\n[sandbox] 已提交 copied 3 文件/9 字节 diff 新增 0 修改 1 删除 0', 'unverified');
  assert(c.sb.clGaps(s, { rounds: 5, minutes: 60 }).some(g => /pack_apk/.test(g)));
  assert.strictEqual(c.sb.clStale(s).join(), 'build');
  const n = s.mods.length;
  c.sb.clObserve(s, 'run_command', { cmd: 'grep -r a . 2>/dev/null', sandbox: false }, 'ERROR 字样的输出', 'unverified');
  c.sb.clObserve(s, 'run_command', { cmd: 'sed -i s/a/b/ res/values/strings.xml', sandbox: false }, '[exit=0]', 'unverified');
  assert.strictEqual(s.mods.length, n + 1); assert(s.mods[n].apk);
});
test('应用代码里的 test 名称不算测试；工作区目录名不影响分类', () => {
  const c = load({}), lim = { rounds: 5, minutes: 60 }, ws = '/sdcard/tests/out';
  const s = c.sb.clNew('g', { ws });
  s.failSince = Date.now();
  const gate = (name, args) => c.sb.clGate(s, name, args, ws, lim, true);
  for (const p of ['smali/com/x/ABTest.smali', 'smali/com/x/test/A.smali'])
    assert(!gate('delete_file', { path: ws + '/' + p }).block, p);
  assert(!gate('run_command', { cmd: 'rm -rf ' + ws + '/smali/com/x/test/' }).block);
  assert(/削弱/.test(gate('run_command', { cmd: 'rm -rf ' + ws + '/tests/' }).block));
  assert(/\.\./.test(gate('run_command', { cmd: 'rm -rf ../../x' }).confirm || ''));
  c.sb.clObserve(s, 'write_file', { path: ws + '/smali/A.smali', content: 'x' }, 'OK', 'unverified');
  assert(s.mods[0].apk);
});
test('进程在写入后被杀：恢复后改动进清单，中断前完成的打包不算改动', () => {
  const c = load({}), s = c.sb.clNew('g', { ws: '/w' });
  c.sb.clRecovered(s, { name: 'write_file', known: true, target: '/w/smali/a.smali', note: '中断前已生效，恢复时复用结果' });
  c.sb.clRecovered(s, { name: 'pack_apk', known: true, target: '', note: 'n', result: '[状态: verified] 产物路径: /w/out/a.apk', status: 'verified' });
  c.sb.clRecovered(s, { name: 'force_stop', known: true, target: '', note: 'n' });
  assert.strictEqual(s.mods.map(m => m.target + ':' + m.apk).join(), '/w/smali/a.smali:true');
  assert.strictEqual(c.sb.clGaps(s, { rounds: 5, minutes: 60 }).length, 0);
});
test('MCP 远程调用留下参数摘要和结果，凭证打码', async () => {
  const log = [], c = load({ sync: { flightLogJs: (cat, msg) => log.push([cat, msg]) } });
  c.sb.wsPath = '/ws';
  await c.sb.mcpRemoteHandle({ id: 1, method: 'tools/call', params: { name: 'run_command', arguments: { cmd: 'echo Bearer sk-abcdef1234567890' } } });
  assert.strictEqual(log.length, 1);
  assert(log[0][0] === 'MCP_CALL' && /^run_command .*->/.test(log[0][1]), log[0][1]);
  assert(!log[0][1].includes('sk-abcdef1234567890'), log[0][1]);
});
run();
