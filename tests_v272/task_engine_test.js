#!/usr/bin/env node
/* task.js 任务引擎测试：node tests_v272/task_engine_test.js
 * 纯逻辑真跑（require 真模块 + vm 模拟浏览器全局），失败 exit 1。 */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const T = require(path.join(__dirname, '..', 'app', 'web', 'task.js'));

let pass = 0, fail = 0;
const failures = [];
function ok(cond, name) {
  if (cond) { pass++; } else { fail++; failures.push(name); console.log('FAIL: ' + name); }
}
function eq(actual, expected, name) {
  ok(JSON.stringify(actual) === JSON.stringify(expected),
    name + ' (期望 ' + JSON.stringify(expected) + '，实际 ' + JSON.stringify(actual) + ')');
}
function throwsCode(fn, code, name) {
  try { fn(); ok(false, name + '（未抛错）'); }
  catch (e) { ok(e.code === code, name + '（code=' + e.code + '）'); }
}
const NOW = 1767225600000; /* 固定时间，确定性 */

/* ---------- 双兼容：浏览器全局（无 module/window/DOM） ---------- */
(function browserCompat() {
  const src = fs.readFileSync(path.join(__dirname, '..', 'app', 'web', 'task.js'), 'utf8');
  ok(src.indexOf('</' + 'script>') < 0, 'task.js 不含闭合 script 标签（可安全拼接）');
  ok(!/\/\*@[^\n]*\*\//.test(src.replace(/\/\*[\s\S]*?\*\//g, '')), 'task.js 无 assemble 占位符残留风险');
  const sandbox = { console, Date, JSON, Math };
  sandbox.globalThis = sandbox;
  vm.createContext(sandbox);
  vm.runInContext(src, sandbox);
  ok(sandbox.TaskEngine && typeof sandbox.TaskEngine.createPlan === 'function', '浏览器环境挂全局 TaskEngine');
  ok(sandbox.module === undefined, '浏览器环境无 module 也不报错');
})();

/* ---------- 5. 模式 ---------- */
eq(T.getModeConfig('auto').maxFixRounds, 5, 'auto 修复轮数默认 5');
eq(T.getModeConfig('expert').maxParallel, 1, 'expert 单步串行');
eq(T.getModeConfig('collab').confirmBeforeWrite, true, 'collab 写前确认');
eq(T.getModeConfig().name, 'collab', '无模式默认 collab');
eq(T.getModeConfig('auto', { maxFixRounds: 2 }).maxFixRounds, 2, '模式参数可覆盖');
throwsCode(() => T.getModeConfig('turbo'), 'UNKNOWN_MODE', '未知模式抛错');
eq(T.resolveModeName('turbo'), 'collab', 'resolveModeName 未知回退 collab');
ok(T.getModeConfig('auto').stepTimeoutMs > 0 && T.getModeConfig('auto').taskTimeoutMs > 0, '模式含步骤/任务超时');

/* ---------- 1. TaskPlanner ---------- */
(function planner() {
  const plan = T.createPlan('把应用改名并打包安装验证', { mode: 'auto', pkg: 'com.example' }, { now: NOW });
  eq(plan.order, ['inspect', 'modify', 'build', 'install', 'verify'], '默认流水线拓扑序');
  ok(plan.validation.ok, '默认计划校验通过');
  const modify = plan.steps.find(s => s.id === 'modify');
  ok(modify.tool && modify.risk && modify.verification && modify.expectedArtifacts.length,
    '步骤含工具/风险/验证/预期产物');
  eq(plan.steps[0].readOnly, true, '分析步骤只读');
  eq(modify.readOnly, false, '修改步骤为写');

  const readOnly = T.createPlan('分析这个 APK 的加固情况', {}, { now: NOW });
  eq(readOnly.order, ['inspect', 'verify'], '纯分析目标不臆造修改/打包步骤');

  const custom = T.createPlan('自定义', { steps: [
    { id: 'b', title: '后', dependsOn: ['a'], tool: 'read_file' },
    { id: 'a', title: '先', tool: 'analyze' },
    { id: 'c', title: '并行只读', dependsOn: ['a'], tool: 'search_workspace' }
  ] }, { now: NOW });
  eq(custom.order, ['a', 'b', 'c'], '自定义步骤拓扑排序（稳定）');
  eq(custom.steps[0].readOnly, true, 'read_file 推断只读');

  const cyclic = T.createPlan('环', { steps: [
    { id: 'a', title: 'A', dependsOn: ['b'] }, { id: 'b', title: 'B', dependsOn: ['a'] }
  ] }, { now: NOW });
  ok(!cyclic.validation.ok && /成环/.test(cyclic.validation.errors.join()), '环依赖被校验拦截并报路径');
  throwsCode(() => T.topoSort(cyclic.steps), 'DEPENDENCY_CYCLE', 'topoSort 环抛错');

  const missing = T.validatePlan([{ id: 'a', title: 'A', dependsOn: ['ghost'] }]);
  ok(!missing.ok && /不存在/.test(missing.errors.join()), '缺失依赖被拦截');
  throwsCode(() => T.topoSort([{ id: 'a', title: 'A', dependsOn: ['ghost'] }]), 'MISSING_DEPENDENCY', 'topoSort 缺失依赖抛错');
  ok(!T.validatePlan([{ id: 'a', title: 'A' }, { id: 'a', title: 'A2' }]).ok, '重复 id 被拦截');
  ok(!T.validatePlan([{ id: 'a', title: 'A', dependsOn: ['a'] }]).ok, '自依赖被拦截');
  const warned = T.validatePlan([{ id: 'a', title: '写东西', tool: 'write_file' }]);
  ok(warned.ok && warned.warnings.length >= 2, '无验证/无产物只警告不拦截');
  throwsCode(() => T.createPlan('  '), 'EMPTY_GOAL', '空目标抛错');
})();

/* ---------- 2. TaskScheduler ---------- */
(function scheduler() {
  const plan = T.createPlan('自定义', { mode: 'auto', steps: [
    { id: 'a', title: '读1', tool: 'read_file' },
    { id: 'b', title: '读2', tool: 'search_workspace' },
    { id: 'c', title: '写', tool: 'write_file', dependsOn: ['a', 'b'] },
    { id: 'd', title: '再读', tool: 'analyze', dependsOn: ['c'] }
  ] }, { now: NOW });
  const sch = T.createScheduler(plan);
  eq(sch.nextRunnable().map(s => s.id), ['a', 'b'], '只读步骤可并行进入下一批');
  ok(T.canRunParallel(plan.steps[0], plan.steps[1]), '只读+只读可并行');
  ok(!T.canRunParallel(plan.steps[0], plan.steps[2]), '只读+写不可并行');
  ok(!T.canRunParallel(plan.steps[2], plan.steps[2]), '写+写/自身不可并行');
  ok(!T.canRunParallel({ tool: 'unknown_tool_xyz' }, plan.steps[0]), '未知工具按写处理（安全侧）');
  throwsCode(() => sch.start('c'), 'NOT_RUNNABLE', '依赖未完成不能启动');
  sch.start('a'); sch.start('b');
  eq(sch.nextRunnable().length, 0, '只读运行中写步骤不进批');
  sch.complete('a', { status: 'verified' });
  ok(sch.getStep('a').verified, 'verified 结果落 done 且 verified=true');
  sch.complete('b'); /* 无结果 */
  eq(sch.getStep('b').status, 'unverified', '9.0.14 无结果落 unverified 不落 done');
  ok(!sch.getStep('b').verified && sch.getStep('b').resultStatus === 'unverified',
    '无结果完成明示 unverified，不冒充已验证');
  eq(sch.nextRunnable().length, 0, 'unverified 不满足依赖，下游不运行');
  sch.retry('b'); sch.start('b'); sch.complete('b', { status: 'verified' });
  eq(sch.nextRunnable().map(s => s.id), ['c'], '依赖齐后写步骤可运行');
  sch.start('c');
  sch.complete('c', { status: 'partial' });
  eq(sch.getStep('c').status, 'partial', '9.0.14 partial 落 partial 不落 done/failed');
  eq(sch.nextRunnable().length, 0, '依赖失败后下游不运行');
  sch.retry('c');
  eq(sch.getStep('c').status, 'queued', 'partial 可重试回 queued');
  eq(sch.getStep('c').retryCount, 1, '重试计数');
  sch.start('c'); sch.pause('c');
  eq(sch.getStep('c').status, 'paused', 'running 可暂停');
  sch.resume('c');
  eq(sch.getStep('c').status, 'queued', '继续回 queued 待调度（不假装在跑）');
  sch.start('c'); sch.complete('c', { status: 'verified' });
  sch.skip('d');
  const sum = sch.summary();
  eq(sum.counts.done, 3, 'summary done 计数');
  eq(sum.counts.skipped, 1, 'summary skipped 计数');
  ok(sum.finished && !sum.allDone, 'summary finished/allDone 区分');
  throwsCode(() => sch.transition('a', 'running'), 'INVALID_TRANSITION', 'done 不能直接 running');
  throwsCode(() => sch.start('ghost'), 'STEP_NOT_FOUND', '不存在步骤抛错');

  /* 全局暂停/取消 */
  const sch2 = T.createScheduler(plan);
  sch2.start('a'); sch2.pause();
  eq(sch2.getStep('a').status, 'paused', '全局暂停停 running');
  eq(sch2.nextRunnable().length, 0, '全局暂停无可运行步骤');
  sch2.resume();
  ok(!sch2.paused && sch2.getStep('a').status === 'queued', '全局继续恢复调度');
  sch2.cancel();
  ok(sch2.summary().counts.cancelled === 4, '全局取消全部未终结步骤');

  /* 重启恢复：running -> interrupted */
  const sch3 = T.createScheduler(plan);
  sch3.start('a'); sch3.complete('a', { status: 'verified' }); sch3.start('b');
  const snap = sch3.snapshot({ now: NOW });
  const marked = T.markInterrupted(snap, { now: NOW });
  eq(marked.interruptedSteps, ['b'], 'markInterrupted 标记 running 步骤');
  eq(snap.steps.find(s => s.id === 'b').status, 'running', 'markInterrupted 不改原快照');
  const restored = T.restoreScheduler(snap);
  eq(restored.getStep('b').status, 'interrupted', '恢复后 running 变 interrupted');
  eq(restored.getStep('a').status, 'done', '恢复保留已完成步骤');
  ok(restored.paused, '有中断步骤时恢复后先暂停');
  restored.resume(); restored.retry('b');
  eq(restored.nextRunnable().map(s => s.id), ['b'], '中断步骤重试后可运行');

  /* 失败记录带分类 */
  const sch4 = T.createScheduler(plan);
  sch4.start('a'); sch4.fail('a', new Error('network timeout'));
  eq(sch4.getStep('a').error.category, 'transient', 'fail 记录错误分类');
})();

/* ---------- 3. ErrorRecovery ---------- */
(function recovery() {
  eq(T.classifyError('network timeout').category, 'transient', '分类 transient');
  eq(T.classifyError({ status: 429, message: 'slow down' }).category, 'transient', '分类 429 transient');
  eq(T.classifyError('invalid argument: path').category, 'input', '分类 input');
  eq(T.classifyError('文件不存在: /x').category, 'input', '分类文件不存在 input');
  eq(T.classifyError('unknown tool: foo').category, 'tool_missing', '分类 tool_missing');
  eq(T.classifyError('aapt resource linking failed，打包失败').category, 'build', '分类 build');
  eq(T.classifyError('FATAL EXCEPTION: main').category, 'runtime', '分类 runtime');
  eq(T.classifyError('安装失败 INSTALL_FAILED').category, 'runtime', '分类安装失败 runtime');
  eq(T.classifyError('???').category, 'unclear', '分类 unclear');
  ok(T.classifyError('timeout').retryable, 'transient 可原样重试');
  ok(!T.classifyError('invalid argument').retryable && T.classifyError('invalid argument').fixable,
    'input 不可原样重试但可修复后重试');
  ok(!T.isRetryable('???', 0, 5), 'unclear 不盲目重试');
  ok(!T.isRetryable('timeout', 5, 5), '达轮数上限不可重试');

  const rec = T.createRecovery(); /* 默认 5 */
  eq(rec.maxRounds, 5, '修复轮数默认 5');
  for (let i = 0; i < 5; i++) {
    ok(rec.canRetry('build failed'), '第 ' + (i + 1) + ' 轮前可重试');
    rec.recordRound({ error: 'build failed', action: '改资源', now: NOW });
  }
  ok(rec.exhausted() && !rec.canRetry('build failed'), '5 轮后耗尽停止');
  const over = rec.recordRound({ error: 'build failed', now: NOW });
  ok(over.overLimit, '超上限轮次仍记录并标注');
  eq(rec.rounds().length, 6, '每轮都有记录');
  ok(/已达上限/.test(rec.summary()), 'summary 明示达上限');
  eq(T.createRecovery({ maxRounds: 2 }).maxRounds, 2, '轮数上限可配置');
  eq(T.createRecovery({ mode: 'expert' }).maxRounds, 5, '轮数上限可由模式给');
  eq(T.createRecovery({ maxRounds: 0 }).canRetry('timeout'), false, '上限 0 不重试');
  throwsCode(() => T.createRecovery({ maxRounds: -1 }), 'INVALID_CONFIG', '负轮数抛错');
  const rec2 = T.createRecovery();
  eq(rec2.nextBackoffMs('timeout'), 1000, 'transient 退避起步 1s');
  rec2.recordRound({ error: 'timeout', now: NOW });
  eq(rec2.nextBackoffMs('timeout'), 2000, 'transient 退避翻倍');
  eq(rec2.nextBackoffMs('invalid argument'), 0, '非 transient 不退避先修复');
})();

/* ---------- 4. ResultValidator ---------- */
(function validator() {
  const reqs = ['改名成功', '能安装启动', '图标已换'];
  const r = T.validateRequirements(reqs, {
    r1: { status: 'verified', evidence: '回读 label=新名' },
    r2: { status: 'verified' } /* 无证据 */
    /* r3 无证据条目 */
  }, { now: NOW });
  eq(r.items.map(i => i.status), ['verified', 'unverified', 'unverified'],
    '无证据/无细节一律 unverified');
  ok(!r.ok && r.hasUnverified && !r.hasFailed, '有未验证时 ok=false');
  ok(/未验证/.test(r.report) && /不得宣称全部完成/.test(r.report), '报告明示未验证');
  const failed = T.validateRequirements(reqs, { r1: { status: 'failed', detail: 'label 未变' } });
  ok(failed.hasFailed && /存在失败项/.test(failed.report), '失败项报告结论');
  const allOk = T.validateRequirements(['a'], [{ id: 'r1', status: 'verified', detail: '证据' }]);
  ok(allOk.ok && /全部需求已验证/.test(allOk.report), '全 verified 才 ok');
  ok(!T.validateRequirements([], {}).ok, '无需求条目不算完成');
  const plan = T.createPlan('分析', {}, { now: NOW });
  eq(T.ResultValidator.requirementsFromPlan(plan).length, plan.steps.length, '可从计划生成需求条目');
})();

/* ---------- 6. Diff ---------- */
(function diff() {
  const d = T.diffLines('a\nb\nc\nd\ne\n', 'a\nb\nX\nd\ne\nf\n');
  eq(d.added, 2, 'diff 增行计数');
  eq(d.deleted, 1, 'diff 删行计数');
  ok(d.text.indexOf('--- a') === 0 && /@@ -1,5 \+1,6 @@/.test(d.text), 'unified 头与 hunk 头');
  ok(d.text.indexOf('-c') >= 0 && d.text.indexOf('+X') >= 0 && d.text.indexOf(' a') >= 0,
    'diff 含删/增/上下文行');
  ok(!d.truncated, '小 diff 不截断');

  /* LCS 对齐而非整段替换：中间共同行保留 */
  const d2 = T.diffLines('1\n2\n3\n4\n5', '1\n9\n3\n8\n5', { contextLines: 0 });
  eq(d2.ops.filter(o => o.type === ' ').map(o => o.text), ['1', '3', '5'], 'LCS 保留中间共同行');
  eq([d2.added, d2.deleted], [2, 2], 'LCS 增删计数');

  eq(T.diffLines('same\n', 'same\n').text, '（无差异）', '无差异明示');
  const ins = T.diffLines('', 'new\n');
  ok(/@@ -0,0 \+1,1 @@/.test(ins.text), '纯新增 hunk 起始行符合 unified 约定');

  const bigOld = Array.from({ length: 200 }, (_, i) => 'line' + i).join('\n');
  const bigNew = bigOld.replace('line100', 'CHANGED');
  const capped = T.diffLines(bigOld, bigNew, { maxOutputLines: 20, contextLines: 100 });
  ok(capped.truncated && /diff 输出已截断/.test(capped.text), '输出超限截断并明示');
  eq([capped.added, capped.deleted], [1, 1], '截断时增删计数仍准确');

  const tooBig = T.diffLines(bigOld, bigNew, { maxLines: 50 });
  ok(tooBig.truncated && tooBig.added === null && /未做 diff/.test(tooBig.text),
    '超大文件不做 diff 并明示（不冒充）');
  const prefix = T.diffLines(bigOld, bigNew, { maxLines: 50, onTooLarge: 'prefix' });
  ok(prefix.truncated && /仅比对前 50 行/.test(prefix.text), 'prefix 模式明示只比对前段');

  const noAlign = T.diffLines('a1\na2\na3', 'b1\nb2\nb3', { maxCells: 1 });
  ok(noAlign.alignmentSkipped && /未做行级对齐/.test(noAlign.text), 'LCS 超限整段显示并明示');
  eq([noAlign.added, noAlign.deleted], [3, 3], '未对齐时计数准确');
})();

/* ---------- 7. 工具注册表 + 信封 ---------- */
(function registryAndEnvelope() {
  const reg = T.ToolRegistry.create();
  const tool = reg.registerTool('read_file', 'fs', { type: 'object', properties: { path: { type: 'string' } }, required: ['path'] }, 5000, true);
  eq(tool.timeoutMs, 5000, 'registerTool 位置参数');
  eq(tool.readOnly, true, 'registerTool readOnly');
  throwsCode(() => reg.registerTool('read_file', 'fs', {}, 1, true), 'DUPLICATE_TOOL', '重复注册抛错');
  reg.registerTool({ name: 'read_file', category: 'fs', schema: {}, timeoutMs: 9, readOnly: true, overwrite: true });
  eq(reg.getTool('read_file').timeoutMs, 9, '对象形式+overwrite 注册');
  eq(reg.registerTool('write_file', 'fs', {}, null, undefined).readOnly, false, '未声明 readOnly 按写');
  ok(reg.validateArgs('read_file', {}).ok, '无 required 时参数校验通过');
  reg.registerTool('need', 'x', { type: 'object', properties: { n: { type: 'integer' } }, required: ['n'] }, 100, false);
  ok(!reg.validateArgs('need', {}).ok, '缺必填参数拦截');
  ok(!reg.validateArgs('need', { n: 1.5 }).ok, '参数类型拦截');
  ok(reg.validateArgs('need', { n: 2 }).ok, '参数合法通过');
  eq(reg.validateArgs('ghost', {}).category, 'tool_missing', '未注册工具校验报 tool_missing');
  eq(reg.listTools('fs').length, 2, '按类别列工具');

  /* 默认注册表顶层 API */
  T.registerTool('task_test_tool', 'test', {}, 1000, true);
  ok(T.getTool('task_test_tool') && T.listTools('test').length === 1, '顶层 registerTool/getTool/listTools');

  const okEnv = T.makeEnvelope(true, 'pack_apk', { status: 'verified', path: '/x.apk' }, null, { now: NOW });
  ok(okEnv.success && okEnv.status === 'verified' && !okEnv.truncated, 'verified 信封 success');
  const unv = T.makeEnvelope(true, 'pack_apk', { path: '/x.apk' }, null, { now: NOW });
  ok(!unv.success && unv.status === 'unverified', 'unverified 不算 success');
  const partial = T.makeEnvelope(true, 'install_apk', { status: 'partial' }, null, { now: NOW });
  ok(!partial.success && partial.status === 'partial', 'partial 不算 success');
  const errEnv = T.makeEnvelope(true, 'pack_apk', null, new Error('打包失败'), { now: NOW });
  ok(!errEnv.success && errEnv.status === 'failed' && errEnv.error.category === 'build', 'error 信封 failed+分类');
  ok(T.makeEnvelope({ success: true, verified: true, operation: 'x', data: 1 }).success,
    '显式 verified 才 success');

  /* 长结果截断：合法 JSON、不超长、标注 truncated */
  const longText = 'x'.repeat(50000);
  const truncEnv = T.makeEnvelope(true, 'read_file', longText, null, { maxLength: 1000, now: NOW });
  ok(truncEnv.truncated && truncEnv.originalLength > 50000, '长字符串截断标注');
  const truncJson = JSON.stringify(truncEnv);
  ok(truncJson.length <= 1000, '截断后 JSON 不超上限（' + truncJson.length + '）');
  eq(JSON.parse(truncJson).operation, 'read_file', '截断后仍是合法 JSON');
  const truncObj = T.makeEnvelope(true, 'analyze', { blob: longText, status: 'verified' }, null, { maxLength: 800 });
  ok(truncObj.truncated && truncObj.data.truncated && JSON.stringify(truncObj).length <= 800,
    '长对象截断为预览且合法 JSON');
  const circular = { a: 1 }; circular.self = circular;
  ok(JSON.parse(T.envelopeToJson(T.makeEnvelope(true, 'x', circular, null), 500)).operation === 'x',
    '循环引用数据不炸信封');

  eq(T.wrapToolResult('pack_apk', '{"status":"verified","message":"ok"}').success, true, 'wrap 结构化 verified');
  eq(T.wrapToolResult('pack_apk', 'OK done').status, 'unverified', 'wrap 旧格式 OK 降 unverified');
  eq(T.wrapToolResult('pack_apk', 'PARTIAL half').success, false, 'wrap PARTIAL 不算 success');
  eq(T.wrapToolResult('pack_apk', 'ERROR: 打包失败').status, 'failed', 'wrap ERROR failed');
})();

/* ---------- 8. ProjectMemory ---------- */
(function projectMemory() {
  const input = {
    project: { name: '示例', pkg: 'com.example', workspace: '/ws/x', version: '1.0', mode: 'auto' },
    architecture: { summary: '单 Activity', modules: ['core', 'chat'], buildCommands: ['./build.sh'] },
    files: [{ path: 'b.js', size: 10, hash: 'h2' }, { path: 'a.js', size: 5, hash: 'h1' }],
    symbols: [{ name: 'sendAgent', kind: 'function', file: 'agent.js', line: 42 }],
    taskHistory: [{ at: '2026-12-21T00:00:00Z', goal: '改名', status: 'verified', summary: '完成' }],
    decisions: [{ title: '用 LCS', decision: '行级 diff', reason: '不掐头去尾' }],
    knownIssues: [{ title: '大 dex 整份读入', severity: 'medium' }]
  };
  const mem = T.buildProjectMemory(input, { now: NOW });
  eq(Object.keys(mem.files).sort(), T.ProjectMemory.FILES.slice().sort(), '.ai/ 七文件齐全');
  const project = JSON.parse(mem.files['.ai/project.json']);
  eq(project.pkg, 'com.example', 'project.json 内容');
  ok(project.generatedAt && project.sourceHash === mem.meta.sourceHash, 'project.json 带时间戳与源 hash');
  ok(mem.files['.ai/architecture.md'].indexOf('源hash: ' + mem.meta.sourceHash) >= 0, 'md 带源 hash 头');
  ok(mem.files['.ai/architecture.md'].indexOf('未确认') >= 0, '缺失架构信息写未确认不臆造');
  const fileIndex = JSON.parse(mem.files['.ai/file_index.json']);
  eq(fileIndex.files.map(f => f.path), ['a.js', 'b.js'], 'file_index 排序');
  eq(JSON.parse(mem.files['.ai/symbol_index.json']).symbols[0].name, 'sendAgent', 'symbol_index 内容');
  ok(/改名/.test(mem.files['.ai/task_history.md']), 'task_history 内容');
  ok(/用 LCS/.test(mem.files['.ai/decisions.md']), 'decisions 内容');
  ok(/大 dex/.test(mem.files['.ai/known_issues.md']), 'known_issues 内容');

  const empty = T.buildProjectMemory({}, { now: NOW });
  ok(/暂无记录/.test(empty.files['.ai/task_history.md']), '空历史明示暂无记录');
  eq(JSON.parse(empty.files['.ai/project.json']).pkg, null, '空项目字段 null 不臆造');

  ok(!T.isMemoryStale(mem.meta, input.files).stale, '源未变不失效');
  ok(T.isMemoryStale(mem.meta, [{ path: 'a.js', size: 6, hash: 'h1x' }, { path: 'b.js', size: 10, hash: 'h2' }]).stale,
    '源 hash 变化判失效');
  ok(T.isMemoryStale({}, input.files).stale, '缺 sourceHash 判失效');
  ok(T.isMemoryStale(mem.files['.ai/project.json'], input.files).stale === false, '可直接传 project.json 文本');
  ok(T.isMemoryStale(mem.meta, input.files, { maxAgeMs: 1000, now: NOW + 2000 }).stale, '超龄判失效');
  eq(T.ProjectMemory.computeSourceHash(input.files), T.ProjectMemory.computeSourceHash(input.files.slice().reverse()),
    '源 hash 与文件顺序无关');
  const hist = T.ProjectMemory.appendTaskHistory([], { goal: 'g', now: NOW });
  eq(hist[0].status, 'unverified', '历史默认 unverified 不冒充已验证');
})();

console.log('\ntask_engine_test: ' + pass + ' passed, ' + fail + ' failed');
if (fail) { console.log('失败项:\n- ' + failures.join('\n- ')); process.exit(1); }
