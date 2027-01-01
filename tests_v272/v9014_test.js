'use strict';
/* v9.0.14 状态机与事务语义统一：四层状态、终态判定、宽松判断封堵、
 * 旧数据迁移、重启恢复、持久化失败不假装。 */
const assert = require('assert'), fs = require('fs'), vm = require('vm');
let store = {};
const sb = { console, Date, Math, JSON, Promise, setTimeout, wsPath: '/ws',
  localStorage: { getItem: k => store[k] || null, setItem: (k, v) => store[k] = v,
    removeItem: k => delete store[k] },
  toast: () => {}, parseResult: t => {
    t = String(t == null ? '' : t);
    const m = t.match(/^\[状态:\s*(verified|unverified|partial|failed)\b/);
    if (m) return { status: m[1] };
    if (t.indexOf('ERROR') === 0) return { status: 'failed' };
    if (t.indexOf('PARTIAL') === 0) return { status: 'partial' };
    try { const j = JSON.parse(t); if (j && j.status) return { status: j.status }; } catch (e) {}
    return { status: 'unverified' };
  } };
vm.createContext(sb);
['v900.js', 'v901.js', 'v902.js', 'v905.js', 'v9014.js']
  .forEach(f => vm.runInContext(fs.readFileSync(__dirname + '/../app/web/' + f, 'utf8'), sb));
let n = 0; const ok = (c, m) => { assert(c, m); n++; };

/* 四层状态分开 + 转换表 */
ok(sb.V9014_TASK_TERMINAL.join() === 'VERIFIED,PARTIAL,UNVERIFIED,FAILED,NEEDS_RECOVERY,CANCELLED', 'terminal set');
ok(!Object.values(sb.V9014_TASK_TRANSITIONS).flat().includes('SUCCEEDED'), 'SUCCEEDED 不再是迁移目标');
let t = { status: 'RUNNING' };
ok(sb.v9014Transition('task', t, 'VERIFYING', '答完').ok && t.status === 'VERIFYING', 'RUNNING->VERIFYING');
ok(sb.v9014Transition('task', t, 'VERIFIED', '证据PASS', 'evidence:PASS').ok, 'VERIFYING->VERIFIED');
ok(!sb.v9014Transition('task', t, 'RUNNING', '复活').ok && t.status === 'VERIFIED', 'VERIFIED 终态不可逆');
ok(t.history.some(h => h.result === 'REJECTED_ILLEGAL' && h.from === 'VERIFIED'), '非法迁移记审计');
ok(t.history[1].evidenceRef === 'evidence:PASS', '审计含证据引用');
let t2 = { status: 'PARTIAL' };
ok(!sb.v9014Transition('task', t2, 'VERIFIED').ok, 'PARTIAL 不直达 VERIFIED');
ok(sb.v9014Transition('task', t2, 'RECOVERING', '用户继续').ok, 'PARTIAL 用户继续回 RECOVERING');
let t3 = { status: 'BOGUS' };
ok(!sb.v9014Transition('task', t3, 'RUNNING').ok, '未知当前状态拒绝');
let st = { status: 'running' };
ok(sb.v9014Transition('step', st, 'partial').ok, 'step partial 独立态');
ok(!sb.v9014Transition('step', st, 'done').ok, 'step partial 不直达 done');
let tc = { status: 'RUNNING' };
ok(sb.v9014Transition('tool', tc, 'UNVERIFIED').ok && !sb.v9014Transition('tool', tc, 'VERIFIED').ok, 'tool 终态不可覆盖');
let tx = { status: 'PREPARED' };
ok(sb.v9014Transition('transaction', tx, 'NEEDS_RECOVERY').ok, 'tx PREPARED->NEEDS_RECOVERY');
ok(sb.v9014Transition('transaction', tx, 'ROLLED_BACK').ok, 'tx NEEDS_RECOVERY->ROLLED_BACK');

/* 工具档位允许列表 */
ok(sb.v9014ToolTier('[状态: verified] 好') === 'verified', 'tier verified');
ok(sb.v9014ToolTier('PARTIAL 已提交') === 'partial', 'tier partial');
ok(sb.v9014ToolTier('OK') === 'unverified', 'plain OK unverified');
ok(sb.v9014ToolTier(true) === 'unverified', '布尔 true 不是证明');
ok(sb.v9014ToolTier(false) === 'failed', '布尔 false failed');
ok(sb.v9014ToolTier('OK\n[事务台账] 写后登记失败 x') === 'partial', '台账登记失败降 partial');
ok(!sb.v9014ToolOk('partial') && !sb.v9014ToolOk('unverified') && sb.v9014ToolOk('verified'), '只有 verified 是成功');

/* 终态判定表 */
const F = sb.v9014FinalState;
ok(F({ evidenceVerdict: 'PASS', clResult: 'verified', toolTiers: ['verified'],
  planNodes: [{ id: 'modify', status: 'done' }] }).status === 'VERIFIED', '证据PASS+全verified=VERIFIED');
ok(F({ evidenceVerdict: 'UNKNOWN', clResult: 'verified', toolTiers: ['verified'] }).status === 'UNVERIFIED',
  '工具成功但证据失败/未知不 VERIFIED');
ok(F({ evidenceVerdict: 'PASS', clResult: 'verified', toolTiers: ['partial'] }).status === 'PARTIAL',
  'partial 工具不完成');
ok(F({ evidenceVerdict: 'PASS', clResult: 'verified', toolTiers: ['unverified'] }).status === 'UNVERIFIED',
  'unverified 工具不完成');
ok(F({ evidenceVerdict: 'FAIL', clResult: 'verified', toolTiers: ['verified'] }).status === 'FAILED', '证据 FAIL');
ok(F({ needsRecovery: true, evidenceVerdict: 'PASS' }).status === 'NEEDS_RECOVERY', '不确定副作用优先');
ok(F({ keep: true }).status === 'PAUSED', '保留断点非终态');
ok(F({ discard: true }).status === 'CANCELLED', '取消');
ok(F({ clFailed: '打包失败' }).status === 'FAILED', '闭环未解决失败');
ok(F({ evidenceVerdict: 'PASS', clResult: 'readonly', toolTiers: ['verified'] }).status === 'VERIFIED', '只读可 VERIFIED');
ok(F({ evidenceVerdict: 'PASS', clResult: 'verified', toolTiers: ['verified'],
  planNodes: [{ id: 'test', status: 'pending' }], hasMods: true }).status === 'PARTIAL', '必需节点未完成 PARTIAL');
ok(F({ evidenceVerdict: 'PASS', clResult: 'verified', toolTiers: ['verified'],
  planNodes: [{ id: 'test', status: 'pending', optional: true }] }).status === 'VERIFIED', '可选节点不阻塞');

/* 旧数据迁移 */
ok(sb.v9014MigrateTaskStatus('SUCCEEDED') === 'UNVERIFIED', '旧 SUCCEEDED->UNVERIFIED');
ok(sb.v9014MigrateTaskStatus('done') === 'UNVERIFIED', '旧 done->UNVERIFIED');
ok(sb.v9014MigrateTaskStatus('WHAT') === 'NEEDS_RECOVERY', '未知->NEEDS_RECOVERY');
ok(sb.v9014MigrateTaskStatus('RUNNING') === 'PAUSED', '中间态重启 PAUSED');
ok(sb.v9014MigrateTaskStatus('VERIFIED') === 'VERIFIED', '新终态保留');
ok(sb.v9014MigrateStepStatus('running') === 'interrupted', 'step running 重启 interrupted');
ok(sb.v9014MigrateStepStatus('bogus') === 'needs_recovery', 'step 未知 needs_recovery');

/* v9 任务接线：finish 先 VERIFYING，BFS 不路过 VERIFYING */
store = {};
let run = { taskId: 't1', cfg: { model: 'm' }, toolLog: [], step: 0 };
sb.v9SeqStart(run, '写文件');
sb.v9SeqFinish(run, '完成', { keep: false });
ok(sb.v9SeqGet('t1').status === 'VERIFYING', 'finish 先 VERIFYING 不标完成');
ok(sb.v9SeqPath('RUNNING', 'VERIFIED') === null, 'BFS 不路过 VERIFYING 补路到终态');
ok(sb.v9SeqMove(sb.v9SeqGet('t1'), 'UNVERIFIED', '证据不足', 'evidence:UNKNOWN').ok, 'VERIFYING->UNVERIFIED');
ok(sb.v9SeqGet('t1').history.some(h => h.evidenceRef === 'evidence:UNKNOWN'), 'v9 审计证据引用');

/* 节点档位：partial/unverified 不标 done */
store = {};
let run2 = { taskId: 't2', cfg: {}, toolLog: [] };
sb.v9SeqStart(run2, '改标题并打包安装');
sb.v9SeqPlanStart(run2, '改标题并打包安装');
sb.v9SeqToolObserved(run2, 'write_file', 'partial');
let nodes = sb.v9SeqGet('t2').plan.nodes;
ok(nodes.find(x => x.id === 'modify').status === 'partial', 'node partial');
ok(!nodes.find(x => x.id === 'build').optional, '目标含打包 build 必需');
sb.v9SeqToolObserved(run2, 'pack_apk', 'unverified');
ok(sb.v9SeqGet('t2').plan.nodes.find(x => x.id === 'build').status === 'unverified', 'node unverified');
let plan2 = sb.v9SeqPlan('写个文件', null);
ok(plan2.nodes.find(x => x.id === 'build').optional, '纯写文件 build 可选');

/* 重启恢复 + 损坏存储隔离 */
store.apkstudio_v9_tasks = JSON.stringify([
  { id: 'a', status: 'VERIFYING', history: [] },
  { id: 'b', status: 'SUCCEEDED', history: [] },
  { id: 'c', status: 'BOGUS', history: [] },
  { id: 'd', status: 'VERIFIED', history: [] }]);
sb.v9SeqBootRecover();
let list = sb.v9SeqLoad();
ok(list.find(x => x.id === 'a').status === 'PAUSED', 'boot VERIFYING->PAUSED');
ok(list.find(x => x.id === 'b').status === 'UNVERIFIED', 'boot SUCCEEDED->UNVERIFIED');
ok(list.find(x => x.id === 'c').status === 'NEEDS_RECOVERY', 'boot 未知->NEEDS_RECOVERY');
ok(list.find(x => x.id === 'd').status === 'VERIFIED', 'boot VERIFIED 不动');
store.apkstudio_v9_tasks = '{corrupt';
ok(sb.v9SeqLoad().length === 0 && store['apkstudio_v9_tasks.corrupt'] === '{corrupt',
  '损坏存储隔离保留不静默清空');

/* 静态扫描：宽松判断只剩白名单 UI 刷新点 */
const web = __dirname + '/../app/web/';
for (const f of ['longtask.js', 'closedloop.js', 'delivery.js', 'v902.js', 'v906.js', 'v909.js', 'v9013.js', 'v9014.js']) {
  const src = fs.readFileSync(web + f, 'utf8');
  ok(!/status!==?'failed'/.test(src), f + ' 无 status!==failed 宽松判断');
}
const chat = fs.readFileSync(web + 'chat.js', 'utf8');
const loose = chat.split('\n').filter(l => /status!==?'failed'/.test(l));
ok(loose.length <= 3, 'chat 宽松点仅 UI 刷新白名单: ' + loose.join(' | '));
ok(!/ltMove\(run,'SUCCEEDED'/.test(fs.readFileSync(web + 'longtask.js', 'utf8')), 'longtask 不再迁移 SUCCEEDED');
ok(sb.v9SeqAudit9014().ok, 'audit');
console.log('V9014_PASS ' + n);
