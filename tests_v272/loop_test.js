// loop.js 纯逻辑测试：node loop_test.js（无真机/无桥，工具全是假执行器）
// 覆盖：轮次上限、角色调度（串行/白名单/同文件写锁/成环）、对比 diff、
// 状态机、闭环成功/崩溃修复/5 轮保留现场/partial 不冒充成功/签名冲突停、
// 测试脚本不支持步骤诚实标注、性能指标不可用不填假数。
'use strict';
const assert = require('assert');
const L = require('../app/web/loop.js');

let passed = 0;
function ok(name, fn) {
return Promise.resolve().then(fn).then(() => {
passed++; console.log('ok - ' + name);
});
}
const verified = (msg) => JSON.stringify({ status: 'verified', message: msg || 'ok', checks: [], warnings: []});
const partial = (msg) => JSON.stringify({ status: 'partial', message: msg || 'probe unconfirmed', checks: [], warnings: []});
const failed = (msg) => JSON.stringify({ status: 'failed', message: msg || 'boom', checks: [], warnings: []});
const PACK_OK = verified('打包完成') + '\n产物路径: /ws/out/mod.apk';
const NO_CRASH = '\nI/ActivityManager: ok';
const CRASH = '\nFATAL EXCEPTION: main\nProcess: com.example.app, PID: 123\njava.lang.NullPointerException';

function fakeExec(handlers, calls) {
return (name, args) => {
calls.push(name);
const h = handlers[name];
if (!h) return Promise.resolve('ERROR: 未知工具 ' + name);
return Promise.resolve(typeof h === 'function'? h(args, calls): h);
};
}
const happyHandlers = () => ({
manifest_info: JSON.stringify({ pkg: 'com.example.app', versionName: '1.0'}),
pack_apk: PACK_OK,
install_apk: verified('安装并探活成功'),
launch_app: verified('新进程存活'),
grab_logcat: NO_CRASH
});

(async () => {
await ok('轮次上限硬封顶 5、默认 5、下限 1', () => {
assert.strictEqual(L.createLoopState({}).maxRounds, 5);
assert.strictEqual(L.createLoopState({ maxRounds: 99}).maxRounds, 5);
assert.strictEqual(L.createLoopState({ maxRounds: 3}).maxRounds, 3);
assert.strictEqual(L.createLoopState({ maxRounds: 0}).maxRounds, 1);
assert.strictEqual(L.createLoopState({ maxRounds: 'x'}).maxRounds, 5);
});

await ok('状态机合法/非法转移', () => {
const s = L.createLoopState({});
assert.strictEqual(L.canTransition('idle', 'planning'), true);
assert.strictEqual(L.canTransition('idle', 'done'), false);
assert.strictEqual(L.canTransition('done', 'modifying'), false);
L.transition(s, 'planning'); L.transition(s, 'modifying');
L.transition(s, 'validating'); L.transition(s, 'packing');
assert.throws(() => L.transition(s, 'done'), /非法转移/);
assert.strictEqual(s.phase, 'packing');
});

await ok('工具目录只含现有工具、写文件归属正确', () => {
for (const n of ['pack_apk', 'install_apk', 'launch_app', 'grab_logcat',
'dex_search', 'arsc_replace_string', 'manifest_edit', 'todo_write',
      'replace_text', 'project_memory_read', 'project_memory_write'])
assert.strictEqual(L.isKnownTool(n), true, n);
assert.strictEqual(L.isKnownTool('jadx_decompile'), false);
assert.strictEqual(L.isKnownTool('apktool_decode'), false);
assert.strictEqual(L.toolWriteFile('write_file', { path: 'a/b.txt'}), 'a/b.txt');
assert.strictEqual(L.toolWriteFile('run_command', { cmd: 'x'}), '__workspace__');
assert.strictEqual(L.toolWriteFile('dex_search', {}), '');
assert.ok(/无 JADX\/Apktool/.test(L.TOOLCHAIN_NOTE));
});

await ok('角色流水线顺序与依赖、提示词含白名单与工具链说明', () => {
const plan = L.planRolePipeline('改版本号', { files: ['AndroidManifest.xml']});
assert.deepStrictEqual(plan.map(p => p.role), L.ROLE_ORDER);
assert.deepStrictEqual(plan[0].dependsOn, []);
assert.deepStrictEqual(plan[2].dependsOn, ['role_analyst']);
assert.deepStrictEqual(plan[2].files, ['AndroidManifest.xml']);
assert.ok(/白名单/.test(plan[2].prompt) && /无 JADX/.test(plan[2].prompt));
assert.ok(!L.ROLES.Analyst.tools.includes('write_file'));
assert.ok(L.ROLES.Developer.tools.includes('write_file'));
assert.ok(!L.ROLES.Builder.tools.includes('write_file'));
});

await ok('角色调度串行 + 同文件写不并发', async () => {
let active = 0, maxActive = 0;
const calls = [];
const exec = (name) => new Promise(res => {
active++; maxActive = Math.max(maxActive, active); calls.push(name);
setTimeout(() => { active--; res(verified(name));}, 5);
});
const res = await L.scheduleRoleTasks([
{ id: 'a', role: 'Developer', tool: 'write_file', args: { path: 'x.txt', content: '1'}},
{ id: 'b', role: 'Developer', tool: 'write_file', args: { path: 'x.txt', content: '2'}},
{ id: 'c', role: 'Builder', tool: 'pack_apk', args: {}, dependsOn: ['a', 'b']}
], { execTool: exec});
assert.strictEqual(maxActive, 1, '串行调度下并发应为 1');
assert.deepStrictEqual(calls, ['write_file', 'write_file', 'pack_apk']);
assert.ok(res.every(r => r.status === 'verified'));
});

await ok('写锁同文件排队、全局锁互斥、只读不锁', async () => {
const lock = L.createWriteLock();
let active = 0, maxActive = 0;
const job = (file) => lock.withLock(file, () => new Promise(res => {
active++; maxActive = Math.max(maxActive, active);
setTimeout(() => { active--; res(file);}, 5);
}));
await Promise.all([job('a.txt'), job('a.txt'), job('__workspace__')]);
assert.strictEqual(maxActive, 1);
});

await ok('角色白名单外/未知工具拒绝未执行、依赖成环抛错', async () => {
const calls = [];
const res = await L.scheduleRoleTasks([
{ id: 'a', role: 'Analyst', tool: 'write_file', args: { path: 'x', content: 'y'}},
{ id: 'b', role: 'Developer', tool: 'jadx_decompile', args: {}}
], { execTool: fakeExec({}, calls)});
assert.deepStrictEqual(calls, []);
assert.ok(res.every(r => r.status === 'failed'));
assert.throws(() => L.scheduleRoleTasks([
{ id: 'a', role: 'Planner', dependsOn: ['b']},
{ id: 'b', role: 'Planner', dependsOn: ['a']}
], {}), /成环/);
});

await ok('APK 对比 diff：字段/权限/组件/文件/未知不算相同', () => {
const a = { pkg: 'com.x', versionName: '1.0', versionCode: 1, size: 1000,
permissions: ['CAMERA', 'INTERNET'], components: ['activity:Main'],
dexList: [{ name: 'classes.dex'}],
files: [{ name: 'classes.dex', size: 500, hash: 'aaa'},
{ name: 'res/a.png', size: 100}, { name: 'old.txt', size: 10}]};
const b = { pkg: 'com.x', versionName: '1.1', versionCode: 2, size: 1200,
permissions: ['INTERNET', 'RECORD_AUDIO'],
components: ['activity:Main', 'service:S'],
dexList: [{ name: 'classes.dex'}, { name: 'classes2.dex'}],
files: [{ name: 'classes.dex', size: 600, hash: 'bbb'},
{ name: 'res/a.png', size: 100}, { name: 'new.txt', size: 10}]};
const c = L.compareApk(a, b);
assert.strictEqual(c.identical, false);
assert.strictEqual(c.sizeDelta, 200);
assert.deepStrictEqual(c.permissions.added, ['RECORD_AUDIO']);
assert.deepStrictEqual(c.permissions.removed, ['CAMERA']);
assert.deepStrictEqual(c.components.added, ['service:S']);
assert.deepStrictEqual(c.dex.added, ['classes2.dex']);
assert.deepStrictEqual(c.files.added, ['new.txt']);
assert.deepStrictEqual(c.files.removed, ['old.txt']);
assert.strictEqual(c.files.changed.length, 1);
assert.strictEqual(c.files.sameSizeNoHash, 1);
assert.ok(c.unknown.includes('signer'));
assert.ok(c.warnings.some(w => /无 hash/.test(w)));
assert.ok(/有差异/.test(L.compareText(c)));
const same = L.compareApk(
{ pkg: 'com.x', versionName: '1', versionCode: 1, label: 'X',
entryActivity: 'Main', signer: 's1', size: 10, permissions: [],
components: [], dexList: [], files: [{ name: 'a', size: 1, hash: 'h'}]},
{ pkg: 'com.x', versionName: '1', versionCode: 1, label: 'X',
entryActivity: 'Main', signer: 's1', size: 10, permissions: [],
components: [], dexList: [], files: [{ name: 'a', size: 1, hash: 'h'}]});
assert.strictEqual(same.identical, true);
});

await ok('snapshotFromExisting 映射现有报告字段', () => {
const snap = L.snapshotFromExisting(
{ pkg: 'com.x', permissions: ['INTERNET'], dexList: [{ name: 'classes.dex', size: 9}],
largestFiles: [{ name: 'classes.dex', size: 9}], activityNames: ['Main']},
{ pkg: 'com.x', versionName: '2.0', versionCode: 3,
components: [{ type: 'activity', name: 'Main'}]});
assert.strictEqual(snap.versionName, '2.0');
assert.deepStrictEqual(snap.components, ['activity:Main']);
assert.strictEqual(snap.signer, '');
});

await ok('闭环一轮成功：顺序 修改→校验→打包→安装→启动→日志', async () => {
const calls = [];
const st = await L.runLoop(
{ goal: '改名', wsPath: '/ws', pkg: 'com.example.app', snapshotId: 'snap1',
modifySteps: [{ tool: 'manifest_edit', args: { label: '新名'}}]},
{ execTool: fakeExec(Object.assign(happyHandlers(),
{ manifest_edit: verified('已改')}), calls)});
assert.strictEqual(st.phase, 'done');
assert.strictEqual(st.round, 1);
assert.strictEqual(st.artifactPath, '/ws/out/mod.apk');
assert.deepStrictEqual(calls, ['manifest_edit', 'manifest_info', 'pack_apk',
'install_apk', 'launch_app', 'grab_logcat']);
assert.ok(/自主闭环报告/.test(L.loopReportText(st.report)));
assert.strictEqual(st.report.snapshotId, 'snap1');
});

await ok('崩溃后自动修复第 2 轮成功，modify 收到失败上下文', async () => {
const calls = []; let logN = 0; const seenFailures = [];
const handlers = happyHandlers();
handlers.grab_logcat = () => (++logN === 1? CRASH: NO_CRASH);
const st = await L.runLoop(
{ goal: '修崩溃', wsPath: '/ws', pkg: 'com.example.app',
modify: (round, failure) => {
seenFailures.push(failure && failure.kind);
return Promise.resolve(verified('第' + round + '轮修改'));
}},
{ execTool: fakeExec(handlers, calls)});
assert.strictEqual(st.phase, 'done');
assert.strictEqual(st.round, 2);
assert.deepStrictEqual(seenFailures, [null, 'crash']);
assert.strictEqual(st.failures.length, 1);
});

await ok('打包一直失败：恰好 5 轮后保留现场、不回滚不卸载', async () => {
const calls = [];
const handlers = happyHandlers();
handlers.pack_apk = failed('dex 校验失败');
const st = await L.runLoop(
{ goal: 'x', wsPath: '/ws', pkg: 'com.example.app', maxRounds: 99,
snapshotId: 'snap9',
modify: () => Promise.resolve(verified('改了'))},
{ execTool: fakeExec(handlers, calls)});
assert.strictEqual(st.phase, 'failed_preserved');
assert.strictEqual(st.round, 5);
assert.strictEqual(st.preserved, true);
assert.strictEqual(calls.filter(c => c === 'pack_apk').length, 5);
assert.ok(!calls.includes('install_apk'));
assert.ok(/现场已保留/.test(L.loopReportText(st.report)));
assert.ok(/snap9/.test(L.loopReportText(st.report)));
});

await ok('install partial 不冒充成功，停为 partial', async () => {
const calls = []; const handlers = happyHandlers();
handlers.install_apk = partial('探活未确认');
const st = await L.runLoop(
{ goal: 'x', wsPath: '/ws', pkg: 'com.example.app',
modify: () => Promise.resolve(verified('改了'))},
{ execTool: fakeExec(handlers, calls)});
assert.strictEqual(st.phase, 'partial');
assert.strictEqual(st.round, 1);
assert.ok(/未达已验证门槛/.test(st.report.unverified) ||
/partial/.test(JSON.stringify(st.report)));
});

await ok('签名冲突不可自动修：1 轮停、绝不 uninstall_first', async () => {
const calls = []; const seenArgs = [];
const handlers = happyHandlers();
handlers.install_apk = (args) => {
seenArgs.push(args);
return failed('INSTALL_FAILED_UPDATE_INCOMPATIBLE 签名冲突');
};
const st = await L.runLoop(
{ goal: 'x', wsPath: '/ws', pkg: 'com.example.app',
modify: () => Promise.resolve(verified('改了'))},
{ execTool: fakeExec(handlers, calls)});
assert.strictEqual(st.phase, 'failed_preserved');
assert.strictEqual(st.round, 1);
assert.strictEqual(seenArgs[0].uninstall_first, false);
assert.strictEqual(st.failures[0].kind, 'signature_conflict');
assert.strictEqual(st.failures[0].retryable, false);
});

await ok('无 modify 能力失败不烧轮次；包名未知 partial', async () => {
const calls = []; const handlers = happyHandlers();
handlers.pack_apk = failed('坏了');
const st = await L.runLoop({ goal: 'x', wsPath: '/ws', pkg: 'com.example.app'},
{ execTool: fakeExec(handlers, calls)});
assert.strictEqual(st.phase, 'failed_preserved');
assert.strictEqual(st.round, 1);

const calls2 = [];
const st2 = await L.runLoop({ goal: 'x', wsPath: '/ws', pkg: ''},
{ execTool: fakeExec(happyHandlers(), calls2)});
assert.strictEqual(st2.phase, 'partial');
assert.ok(!calls2.includes('launch_app'));
});

await ok('取消在轮次边界生效', async () => {
const calls = []; let n = 0;
const st = await L.runLoop(
{ goal: 'x', wsPath: '/ws', pkg: 'com.example.app',
isCancelled: () => (++n > 1),
modify: () => Promise.resolve(verified('改了'))},
{ execTool: fakeExec(happyHandlers(), calls)});
assert.strictEqual(st.phase, 'cancelled');
});

await ok('测试脚本：支持步骤真跑、不支持明示 unverified 不算通过', async () => {
const calls = [];
const res = await L.runTestScript([
{ type: 'launch', pkg: 'com.example.app'},
{ type: 'tap', text: '确定'},
{ type: 'screenshot'},
{ type: 'assert_no_crash'},
{ type: 'assert_log_contains', text: 'ActivityManager'}
], { execTool: fakeExec(happyHandlers(), calls),
sleep: () => Promise.resolve()});
assert.strictEqual(res.status, 'partial');
assert.strictEqual(res.failed, 0);
assert.strictEqual(res.unverified, 2);
assert.ok(res.steps.filter(s => s.status === 'unverified')
.every(s => /不支持/.test(s.message)));
const crashRes = await L.runTestScript([{ type: 'assert_no_crash'}],
{ execTool: () => Promise.resolve(CRASH)});
assert.strictEqual(crashRes.status, 'failed');
const smoke = L.defaultSmokeSteps('com.example.app');
assert.deepStrictEqual(smoke.map(s => s.type),
['force_stop', 'launch', 'wait', 'assert_no_crash']);
});

await ok('性能：可测实测、不可测 null+原因、工坊内存不冒充目标', () => {
const snap = L.collectPerfSnapshot({ bridge: {
perfInfo: () => JSON.stringify({ battery: 80, uptimeMin: 600, appMemMB: 120, cores: 8}),
deviceInfo: () => JSON.stringify({ ramFreeMB: 2048})
}, phaseDurations: { pack: 3000, launch: 1500}});
const byKey = {};
snap.metrics.forEach(m => { byKey[m.key] = m;});
assert.strictEqual(byKey.batteryPct.value, 80);
assert.strictEqual(byKey.studioMemMB.value, 120);
assert.ok(/不是目标应用/.test(byKey.studioMemMB.label));
for (const k of ['targetCpuPct', 'targetPssMB', 'fps', 'anrCount', 'coldStartMs']) {
assert.strictEqual(byKey[k].value, null, k);
assert.strictEqual(byKey[k].available, false, k);
assert.ok(/不可用/.test(byKey[k].note), k);
}
assert.ok(/不可用/.test(L.perfText(snap)));
const noBridge = L.collectPerfSnapshot({ bridge: null});
assert.ok(noBridge.metrics.every(m => m.value === null));
});

await ok('失败分类与档位解析口径', () => {
assert.strictEqual(L.parseToolStatus('OK done').status, 'unverified');
assert.strictEqual(L.parseToolStatus('ERROR: x').status, 'failed');
assert.strictEqual(L.parseToolStatus(verified()).status, 'verified');
assert.strictEqual(L.classifyFailure('pack', 'x', 'failed').kind, 'build');
assert.strictEqual(L.classifyFailure('install', '签名不一致', 'failed').retryable, false);
assert.ok(/最多 5/.test(L.loopSystemPrompt()));
});

console.log('\nALL PASS ' + passed + ' 组');
})().catch(e => { console.error('FAIL', e); process.exit(1);});
