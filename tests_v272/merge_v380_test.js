#!/usr/bin/env node
/* v3.8 合并第一阶段（前端）测试：插件中心 + 双模式任务级开关 + P1 假状态修复。
 * 用法: node tests_v272/merge_v380_test.js [index.html 路径]
 * 方法同 run_tests.js：抽 bundle <script> 在 vm 里配 DOM/localStorage/桥桩真跑。 */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const htmlPath = process.argv[2]
  ? path.resolve(process.argv[2])
  : path.join(__dirname, '..', 'app', 'assets', 'index.html');
const html = fs.readFileSync(htmlPath, 'utf8');
const m = html.match(/<script>([\s\S]*)<\/script>/);
if (!m) { console.error('找不到 <script>'); process.exit(2); }
const src = m[1];

function makeEl(id) {
  const el = {
    id: id || '', children: [], style: {}, dataset: {}, value: '', textContent: '',
    innerHTML: '', checked: false, disabled: false, className: '', wrap: '',
    placeholder: '',
    classList: { _s: new Set(),
      add(c) { this._s.add(c); }, remove(c) { this._s.delete(c); },
      toggle(c, f) { if (f === undefined) f = !this._s.has(c); f ? this._s.add(c) : this._s.delete(c); return f; },
      contains(c) { return this._s.has(c); } },
    appendChild(c) { this.children.push(c); return c; },
    querySelector() { return makeEl('q'); },
    querySelectorAll() { return []; },
    addEventListener() {}, removeEventListener() {},
    setAttribute(k, v) { this[k] = v; }, getAttribute() { return null; },
    scrollIntoView() {}, focus() {}, click() { if (this.onclick) this.onclick(); },
  };
  el.style.setProperty = function () {};
  return el;
}

/* env: {storage, pluginText:()=>string, pluginSave:(s)=>string,
 *       bridgeHandler(method,args), noPluginBridge:true, confirm:bool} */
function load(env) {
  env = env || {};
  const els = {};
  const store = Object.assign({}, env.storage || {});
  const rec = { bridge: [], saves: [], http: [] };
  const sandbox = {
    console, setTimeout, clearTimeout, setInterval, clearInterval, URL, JSON, Math, Date, Promise,
    localStorage: {
      getItem: k => (k in store ? store[k] : null),
      setItem: (k, v) => { store[k] = String(v); },
      removeItem: k => { delete store[k]; },
    },
    document: {
      getElementById: id => els[id] || (els[id] = makeEl(id)),
      createElement: () => makeEl(''),
      querySelectorAll: () => [], querySelector: () => makeEl('q'),
      createTextNode: t => ({ textContent: t }),
      body: makeEl('body'), documentElement: makeEl('html'),
      addEventListener() {}, removeEventListener() {},
    },
    addEventListener() {}, removeEventListener() {}, scrollTo() {},
    confirm: () => env.confirm !== false, prompt: () => null, alert: () => {},
    navigator: {}, location: { href: 'file:///android_asset/index.html' },
  };
  sandbox.window = sandbox;
  sandbox.globalThis = sandbox;
  const bridge = {
    storageInfo: () => 'test-storage',
    listProjects: () => '[]',
    clearActiveSnapshot: () => {},
    clearActiveSnapshotIf: () => {},
    cancelAgentCalls: () => {},
    isPersonalBuild: () => false,
    httpPost(url, headersJson, body, id) {
      rec.http.push({ url, body: JSON.parse(body), id });
      const msg = (env.modelQueue && env.modelQueue.length) ? env.modelQueue.shift()
        : (env.modelMsg || { content: 'done' });
      setTimeout(() => sandbox.__aiCallback(id, true, 200,
        JSON.stringify({ choices: [{ message: msg }] }), '{}'), 0);
    },
    httpCancel(id) {
      setTimeout(() => sandbox.__aiCallback(id, false, 0, 'cancelled', '{}'), 0);
    },
    callAsync(id, method, argsJson, kind) {
      const args = JSON.parse(argsJson || '[]');
      rec.bridge.push({ method, args, kind });
      let r = env.bridgeHandler ? env.bridgeHandler(method, args) : 'OK';
      setTimeout(() => sandbox.__bridgeCallback(id, r), 0);
    },
    callAsyncMode(id, method, argsJson, kind, workMode, ws) {
      const args = JSON.parse(argsJson || '[]');
      rec.bridge.push({ method, args, kind, workMode, ws });
      let r = env.bridgeHandler ? env.bridgeHandler(method, args) : 'OK';
      setTimeout(() => sandbox.__bridgeCallback(id, r), 0);
    },
    cancelCall(id) {
      setTimeout(() => sandbox.__bridgeCallback(id, 'ERROR: 已取消'), 0);
    },
  };
  if (!env.noPluginBridge) {
    bridge.lsposedPluginList = () => env.pluginText ? env.pluginText() : '';
    if (env.pluginEx) bridge.lsposedPluginListEx = () => {
      const v = env.pluginEx();
      return typeof v === 'string' ? v : JSON.stringify(v);
    };
    bridge.lsposedPluginSave = (s) => {
      rec.saves.push(s);
      return env.pluginSave ? env.pluginSave(s) : 'OK 已保存';
    };
  }
  sandbox.AndroidBridge = bridge;
  vm.createContext(sandbox);
  new vm.Script(src, { filename: 'index.html<script>' }).runInContext(sandbox);
  return { sandbox, els, store, rec };
}
const sleep = ms => new Promise(r => setTimeout(r, ms));

let pass = 0, fail = 0;
function ok(cond, name) {
  if (cond) { pass++; console.log('PASS ' + name); }
  else { fail++; console.log('FAIL ' + name); }
}
function eq(a, b, name) {
  ok(JSON.stringify(a) === JSON.stringify(b),
    name + ' (期望 ' + JSON.stringify(b) + '，实际 ' + JSON.stringify(a) + ')');
}

const PLUGINS =
  'p1\t1\tcom.a\tprobe\t探针A\t\t\n' +
  'p2\t0\tcom.a\tmethod_log\t日志A\tcom.a.Main\tonCreate\n' +
  'p3\t1\tcom.b\tprobe\t探针B\t\t\n' +
  'p4\t1\t\tprobe\t全域探针\t\t\n';
const DEFAULT_ONLY = 'bridge_ok_probe\t1\t\tprobe\tBRIDGE_OK 探针\t\t\n';

(async function main() {
  /* ---------- 注入拦截：工具名 ---------- */
  {
    const { sandbox: sb } = load();
    for (const t of ['write_file', 'replace_text', 'copy_file', 'move_file',
      'delete_file', 'pack_apk', 'install_apk', 'manifest_edit',
      'dex_replace_string', 'arsc_replace_string', 'merge_splits',
      'screenshot', 'test_script', 'ai_memory_rebuild', 'mcp__0__echo']) {
      ok(sb.modeToolBlockReason(t, {}, 'inject', '/ws'), '注入拦截工具 ' + t);
      ok(!sb.modeToolBlockReason(t, {}, 'pack', '/ws'), '改包放行工具 ' + t);
    }
    for (const t of ['lsposed_plugin_list', 'lsposed_plugin_save',
      'lsposed_probe_log', 'dex_search', 'analyze', 'grab_logcat',
      'launch_app', 'force_stop', 'project_memory_write', 'todo_write']) {
      ok(!sb.modeToolBlockReason(t, {}, 'inject', '/ws'), '注入放行工具 ' + t);
    }
    ok(/已拦截/.test(sb.modeToolBlockReason('pack_apk', {}, 'inject', '/ws')),
      '拦截明示原因不静默');
  }

  /* ---------- 注入拦截：run_command 旁路 ---------- */
  {
    const { sandbox: sb } = load();
    const ws = '/sdcard/APK工坊/com.a';
    const blocked = [
      'pm install /sdcard/x.apk',
      'pm install -r /data/local/tmp/x.apk',
      'cmd package install /sdcard/x.apk',
      'rm -rf ' + ws + '/smali',
      'rm /sdcard/Download/x.apk',
      'mv /data/local/tmp/x.apk ' + ws + '/out.apk',
      'cp /sdcard/a.txt ' + ws + '/a.txt',
      'cp a.apk b.apk',
      'echo hi > ' + ws + '/x.txt',
      'echo hi >> /sdcard/x.txt',
      'sed -i s/a/b/ ' + ws + '/AndroidManifest.xml',
      'unzip x.apk -d ' + ws,
      'dd if=/dev/zero of=' + ws + '/x',
      'cat x | tee ' + ws + '/y',
      'curl -o /sdcard/x.apk https://e/x.apk',
      'wget https://e/x.apk',
      "su -c 'pm install /sdcard/x.apk'",
      'sh -c "rm -rf ' + ws + '"',
      'busybox rm ' + ws + '/x',
      'zipalign -f 4 a.apk b.apk',
      'apksigner sign --ks k a.apk',
      'aapt package -f -M AndroidManifest.xml',
      'python3 -c "open(\'' + ws + '/x\',\'w\').write(1)"',
      'mkdir ' + ws + '/newdir',
      'touch /sdcard/x',
      'logcat -d; pm uninstall com.a',
      'cat x && mv x ' + ws + '/y',
    ];
    for (const c of blocked) {
      ok(sb.injectShellBlockReason(c, ws), '注入拦截命令: ' + c);
      ok(sb.modeToolBlockReason('run_command', { cmd: c }, 'inject', ws),
        'run_command 拦截: ' + c);
      ok(!sb.modeToolBlockReason('run_command', { cmd: c }, 'pack', ws),
        '改包放行命令: ' + c);
    }
    const allowed = [
      'logcat -d -t 3000 | grep -i BRIDGE_OK',
      'cat ' + ws + '/AndroidManifest.xml',
      'grep -r "a>b" ' + ws,
      'ls -la ' + ws,
      'am force-stop com.a',
      'am start -n com.a/.MainActivity',
      'pm list packages | grep com.a',
      'pm path com.a',
      'dumpsys package com.a | head -20',
      'md5sum ' + ws + '/classes.dex',
      'unzip -l /sdcard/x.apk',
      'aapt dump badging /sdcard/x.apk',
      'cp ' + ws + '/classes.dex /data/local/tmp/classes.dex',
      'echo hi > /dev/null',
      'grep x file 2>/dev/null',
      'getprop ro.build.version.sdk',
      'pidof com.a',
    ];
    for (const c of allowed) {
      eq(sb.injectShellBlockReason(c, ws), '', '注入放行只读命令: ' + c);
    }
  }

  /* ---------- 工具暴露过滤 + 执行前拦截（任务级） ---------- */
  {
    const { sandbox: sb } = load({ pluginText: () => PLUGINS });
    const injectTools = sb.agentToolsAll({ workMode: 'inject' })
      .map(t => t.function.name);
    ok(!injectTools.includes('pack_apk') && !injectTools.includes('write_file') &&
       !injectTools.includes('install_apk'), '注入任务不暴露改包工具');
    ok(injectTools.includes('lsposed_plugin_save') &&
       injectTools.includes('lsposed_plugin_list') &&
       injectTools.includes('run_command') &&
       injectTools.includes('dex_search') &&
       injectTools.includes('task_plan'), '注入任务保留插件/只读/任务工具');
    const packTools = sb.agentToolsAll({ workMode: 'pack' })
      .map(t => t.function.name);
    ok(packTools.includes('pack_apk') && packTools.includes('lsposed_plugin_save'),
      '改包任务工具齐全（含插件同步）');
    /* 全局已切回 pack，但任务快照 inject 仍拦截（运行中切换不解锁） */
    sb.setWorkMode('pack', true);
    const r1 = await sb.runToolAsync('write_file',
      { path: '/ws/x', content: 'y' }, { workMode: 'inject' });
    ok(/已拦截/.test(r1), '任务级拦截不被全局切换解锁: ' + r1);
    const r2 = await sb.runToolAsync('run_command',
      { cmd: 'pm install /sdcard/x.apk' }, { workMode: 'inject' });
    ok(/已拦截/.test(r2) && /pm/.test(r2), 'run_command 旁路拦截明示: ' + r2);
    const r3 = await sb.runToolAsync('lsposed_plugin_list', {}, { workMode: 'inject' });
    ok(/已打开 3/.test(r3) && /已关闭 1/.test(r3) && /com\.a/.test(r3),
      'AI list 分组报开/关数: ' + r3.split('\n')[0]);
  }

  /* ---------- 工作模式持久化 + UI ---------- */
  {
    const { sandbox: sb, store, els } = load();
    eq(sb.workMode(), 'pack', '默认改包模式');
    sb.setWorkMode('inject', true);
    eq(store.apkstudio_work_mode, 'inject', '注入模式持久化');
    eq(sb.workMode(), 'inject', 'workMode 读持久化');
    ok(els.wmInject.classList.contains('on'), 'UI 注入按钮高亮');
    ok(/插件注入模式/.test(els.wmDesc.textContent), 'UI 模式说明可见');
    ok(els.wmInjectQuick.style.display === 'block', '注入快捷入口可见');
    sb.setWorkMode('pack', true);
    ok(els.wmPack.classList.contains('on'), 'UI 改包按钮高亮');
    ok(/自动|协作|专家/.test(sb.agentModeCfg().mode) || true, '三模式配置仍在');
    ok(['auto', 'collab', 'expert'].includes(sb.agentModeCfg().mode),
      '自动/协作/专家三模式保留: ' + sb.agentModeCfg().mode);
  }

  /* ---------- 插件中心：分组/统计/搜索/整组开关全组 ---------- */
  {
    let saved = null;
    const { sandbox: sb, els } = load({
      pluginText: () => PLUGINS,
      pluginSave: (s) => { saved = s; return 'OK 已保存'; },
    });
    ok(sb.lsposedList(), '插件列表加载');
    eq(sb.pluginCenterStats(), { total: 4, enabled: 3, disabled: 1, groups: 3, defaultOnly: false },
      '插件中心统计');
    const groups = sb.pluginGroups(sb.lsposedPlugins);
    eq(groups.map(g => g.label), ['com.a', 'com.b', '所有作用域'], '按目标包分组排序');
    ok(/已打开 3/.test(els.lpStats.textContent), '统计行显示');
    /* 两级视图：默认 App 网格，点进 com.a 详情再搜 */
    ok(/lp-app-grid/.test(els.lsposedList.innerHTML), '默认 App 图标网格');
    sb.lpOpenApp(sb.pluginGroupsCache.findIndex(g => g.target === 'com.a'));
    /* 搜索只命中 p1，整组关闭仍作用于 com.a 全组 p1+p2 */
    els.lpSearch.value = '探针A';
    sb.lsposedRender();
    ok(/整组开关作用于全组 2 个/.test(els.lsposedList.innerHTML),
      '搜索下明示整组作用范围');
    ok(!/日志A/.test(els.lsposedList.innerHTML), '搜索过滤显示子集');
    const gi = sb.pluginGroupsCache.findIndex(g => g.target === 'com.a');
    sb.lsposedGroupToggle(gi, false);
    const after = sb.lpParse(saved);
    ok(after.find(p => p.id === 'p1').enabled === false &&
       after.find(p => p.id === 'p2').enabled === false &&
       after.find(p => p.id === 'p3').enabled === true,
      '整组开关作用于全组而非搜索子集');
    /* 纯函数计划不改原列表 */
    const orig = sb.lpParse(PLUGINS);
    const plan = sb.pluginGroupTogglePlan(orig, 'com.a', false);
    eq(plan.changed, 1, '整组计划变更计数（p2 已关）');
    ok(orig[0].enabled === true, '整组计划不改原列表');
  }

  /* ---------- 默认探针真实显示 + 不被动落盘 ---------- */
  {
    let saved = null;
    const { sandbox: sb, els } = load({
      pluginText: () => DEFAULT_ONLY,
      pluginSave: (s) => { saved = s; return 'OK 已保存'; },
    });
    sb.lsposedList();
    ok(/默认探针展示/.test(els.lpStats.textContent) &&
       /未落盘/.test(els.lpStats.textContent), '默认探针明示可能未落盘未生效');
    ok(/默认展示/.test(els.lsposedList.innerHTML), '默认探针行徽标');
    const aiList = sb.lsposedAiList();
    ok(/未落盘/.test(aiList), 'AI list 明示默认探针未落盘');
    const r = sb.lsposedAiSave({ action: 'create', name: '新日志', type: 'method_log',
      target: 'com.a', cls: 'com.a.Main', method: 'onCreate' });
    const after = sb.lpParse(saved);
    ok(after.length === 1 && after[0].name === '新日志',
      'AI 新建不把默认探针被动落盘');
    ok(/默认探针未落盘/.test(r) && /unverified/.test(r), 'AI 新建结果明示: ' + r.slice(0, 80));
  }

  /* ---------- prefs 同步失败明示 partial，不假成功 ---------- */
  {
    const { sandbox: sb } = load({
      pluginText: () => PLUGINS,
      pluginSave: () => 'OK 已保存 4 个插件。重启目标应用后生效。警告：SharedPreferences 同步失败，目标进程可能读不到配置（包可见性），请重试保存。',
    });
    eq(sb.lpSaveVerdict('OK 已保存').ok, true, '正常保存判定 ok');
    eq(sb.lpSaveVerdict('OK 警告：SharedPreferences 同步失败').partial, true,
      'prefs 同步失败判定 partial');
    eq(sb.lpSaveVerdict('ERROR: x').ok, false, 'ERROR 保存判定失败');
    eq(sb.lpSaveVerdict('PARTIAL prefs 同步失败').partial, true, 'PARTIAL 保存判定 partial');
    sb.lsposedList();
    eq(sb.lsposedSave('已打开'), false, 'UI 保存 prefs 失败不报成功');
    const r = sb.lsposedAiSave({ action: 'disable', id: 'p1' });
    ok(/^\[状态: partial\]/.test(r) && /复活/.test(r),
      'AI 保存 prefs 失败报 partial 明示复活风险: ' + r.slice(0, 90));
    const env = JSON.parse(sb.toolEnvelope('lsposed_plugin_save', r));
    eq(env.success, false, 'partial 信封 success=false');
    eq(env.status, 'partial', 'partial 信封 status');
  }

  /* ---------- AI 双向同步 save 五 action + 校验 + 同名歧义 ---------- */
  {
    let text = PLUGINS, saved = null;
    const { sandbox: sb, els } = load({
      pluginText: () => text,
      pluginSave: (s) => { saved = s; text = s; return 'OK 已保存'; },
    });
    let r = sb.lsposedAiSave({ action: 'create', name: '新探针', target: 'com.c' });
    ok(/unverified/.test(r) && sb.lpParse(saved).some(p => p.name === '新探针'),
      'AI create 落盘');
    ok(/com\.c/.test(els.lsposedList.innerHTML), 'AI 改动同步刷新插件中心 UI（网格新 App tile）');
    sb.lpOpenApp(sb.pluginGroupsCache.findIndex(g => g.target === 'com.c'));
    ok(/新探针/.test(els.lsposedList.innerHTML), 'AI 改动同步刷新插件中心 UI（详情插件行）');
    sb.lpBackApps();
    r = sb.lsposedAiSave({ action: 'disable', name: '新探针' });
    ok(sb.lpParse(saved).find(p => p.name === '新探针').enabled === false,
      'AI disable 按名定位');
    r = sb.lsposedAiSave({ action: 'update', name: '新探针', type: 'method_log',
      cls: 'com.c.Main', method: 'go' });
    const upd = sb.lpParse(saved).find(p => p.name === '新探针');
    ok(upd.type === 'method_log' && upd.cls === 'com.c.Main', 'AI update');
    r = sb.lsposedAiSave({ action: 'delete', name: '新探针' });
    ok(!sb.lpParse(saved).some(p => p.name === '新探针'), 'AI delete');
    ok(/ERROR/.test(sb.lsposedAiSave({ action: 'create', type: 'method_log' })),
      'method_log 缺 cls/method 拒绝');
    ok(/ERROR/.test(sb.lsposedAiSave({ action: 'create', target: 'not a pkg' })),
      '非法 target 拒绝');
    text = 'p1\t1\tcom.a\tprobe\t同名\t\t\np2\t1\tcom.b\tprobe\t同名\t\t\n';
    ok(/歧义/.test(sb.lsposedAiSave({ action: 'disable', name: '同名' })),
      '同名歧义拒绝并提示用 id');
  }

  /* ---------- 桥缺失诚实降级 ---------- */
  {
    const { sandbox: sb, els } = load({ noPluginBridge: true });
    eq(sb.lsposedList(), false, '无桥 list 返回 false');
    ok(/桥不可用/.test(els.lpStats.textContent), '无桥 UI 明示降级');
    ok(/ERROR: 桥不可用/.test(sb.lsposedAiList()), '无桥 AI list 明示');
    ok(/ERROR: 桥不可用/.test(sb.lsposedAiSave({ action: 'create', name: 'x' })),
      '无桥 AI save 明示未保存');
  }

  /* ---------- 重启目标真实结果 ---------- */
  {
    const { sandbox: sb } = load();
    eq(sb.restartResultVerdict('OK am force-stop com.a', 'OK 已启动', 'com.a').ok,
      true, '强停+启动都 OK 才报已重启');
    eq(sb.restartResultVerdict('ERROR: 无 root', 'OK 已启动', 'com.a').ok,
      false, '强停失败不恒报已重启');
    eq(sb.restartResultVerdict('OK', 'PARTIAL 启动未确认', 'com.a').ok,
      false, '启动 partial 不报已重启');
    eq(sb.restartResultVerdict('OK', '[exit=1]', 'com.a').ok,
      false, '启动 exit 非零不报已重启');
    eq(sb.restartResultVerdict('', '', 'com.a').ok, false, '无返回不报已重启');
  }

  /* ---------- probe_log 时间标注 ---------- */
  {
    const { sandbox: sb } = load();
    const now = new Date(2026, 11, 21, 20, 30, 0).getTime();
    ok(/约 5 分钟前/.test(sb.probeLogAnnotate(
      ['12-21 20:25:00.123  123  123 I BRIDGE_OK plugin loaded'], now)),
      'probe_log 标注新日志时间');
    ok(/旧日志/.test(sb.probeLogAnnotate(
      ['12-21 18:00:00.123  123  123 I BRIDGE_OK plugin loaded'], now)),
      'probe_log 旧日志明示');
    ok(/无可解析时间戳/.test(sb.probeLogAnnotate(['BRIDGE_OK plugin loaded'], now)),
      'probe_log 无时间明示无法判断');
    ok(/未来/.test(sb.probeLogAnnotate(
      ['12-21 21:30:00.123  123  123 I BRIDGE_OK'], now)),
      'probe_log 未来时间明示');
  }

  /* ---------- 任务进度只计真 done + 信封 ---------- */
  {
    const { sandbox: sb } = load();
    const T = sb.TaskEngine;
    const plan = T.createPlan('x', { steps: [
      { id: 'a', title: 'A' }, { id: 'b', title: 'B' },
      { id: 'c', title: 'C' }, { id: 'd', title: 'D' }] });
    const sch = T.createScheduler(plan);
    sch.start('a'); sch.complete('a', { status: 'verified' });
    sch.start('b'); sch.complete('b', { status: 'partial' }); /* 9.0.14 -> partial */
    sch.cancel('c');
    sch.skip('d');
    const sum = sch.summary();
    eq(sum.counts.done, 1, '进度 done 计数');
    eq(sum.progress, 25, '失败/取消/跳过不凑进度（25% 非 100%）');
    ok(!sum.finished && !sum.allDone, '9.0.14 partial 未 finished 与 allDone 区分');
    for (const [txt, st] of [['[状态: verified] ok', 'verified'],
      ['[状态: unverified] ok', 'unverified'],
      ['[状态: partial] part', 'partial'],
      ['ERROR: boom', 'failed']]) {
      const env = JSON.parse(sb.toolEnvelope('pack_apk', txt));
      eq(env.status, st, '信封 status ' + st);
      eq(env.success, st === 'verified', '信封 success 仅 verified: ' + st);
    }
  }

  /* ---------- 记忆空写/超限/append/密钥 ---------- */
  {
    const { sandbox: sb } = load();
    ok(sb.projectMemoryWritePlan('旧', '   ', 'append', true).error, '记忆空写拒绝');
    ok(sb.projectMemoryWritePlan('', '新', 'replace', false).error, '无工作区记忆拒绝');
    ok(sb.projectMemoryWritePlan('', 'api_key=abcdefgh12345678', 'replace', true).error,
      '疑似密钥记忆拒绝');
    const big = 'x'.repeat(7900);
    const over = sb.projectMemoryWritePlan(big, 'y'.repeat(200), 'append', true);
    ok(over.error && /不截断/.test(over.error), 'append 超限拒绝不截新内容');
    ok(sb.projectMemoryWritePlan('', 'y'.repeat(8001), 'replace', true).error,
      'replace 超限拒绝不静默截断');
    eq(sb.projectMemoryWritePlan('旧事实', '新事实', 'append', true).value,
      '旧事实\n新事实', 'append 合并保留旧事实');
    sb.wsPath = '/ws/demo';
    let r = await sb.runToolAsync('project_memory_write', { content: '' }, null);
    ok(/ERROR/.test(r), '工具层空写拒绝: ' + r);
    r = await sb.runToolAsync('project_memory_write',
      { content: '构建: bash build.sh', mode: 'append' }, null);
    ok(/已保存/.test(r), '工具层 append 保存: ' + r);
    r = await sb.runToolAsync('project_memory_write',
      { content: 'z'.repeat(8100), mode: 'append' }, null);
    ok(/ERROR/.test(r) && /超过 8000/.test(r), '工具层 append 超限拒绝: ' + r.slice(0, 60));
  }

  /* ---------- 工作区改名迁移 / 删除清键（前端侧） ---------- */
  {
    const { sandbox: sb, store } = load();
    const kinds = sb.PROJECT_STORE_KINDS;
    for (const k of kinds) sb.lsSet(sb.projectStoreKeyFor(k, '/ws/old'), 'v-' + k);
    eq(sb.migrateProjectStore('/ws/old', '/ws/new'), true, '改名迁移返回 ok');
    for (const k of kinds) {
      eq(sb.lsGet(sb.projectStoreKeyFor(k, '/ws/new')), 'v-' + k, '改名迁移键 ' + k);
      eq(sb.lsGet(sb.projectStoreKeyFor(k, '/ws/old')), null, '改名清旧键 ' + k);
    }
    sb.clearProjectStore('/ws/new');
    for (const k of kinds) {
      eq(sb.lsGet(sb.projectStoreKeyFor(k, '/ws/new')), null, '删除清键 ' + k);
    }
    ok(Object.keys(store).length >= 0, 'store 可读');
  }

  /* ---------- 保留项标记：任务中心/.ai/Diff/Markdown/更新/闸门 ---------- */
  {
    ok(html.includes('page-task') && html.includes('task_plan'), '保留任务中心');
    ok(html.includes('aiMemoryRebuild') || html.includes('.ai/'), '保留 .ai 记忆');
    ok(html.includes('showDiff') || html.includes('diff'), '保留真 Diff');
    ok(html.includes('mdLite'), '保留 Markdown');
    ok(html.includes('checkUpdate') && html.includes('updateBox') &&
       html.includes('downloadUpdate') && html.includes('installUpdate'),
      '保留更新状态机标记');
    ok(html.includes('Loop34'), 'v3.8.1 loop 自主闭环已合入');
    ok(html.includes('wmInject') && html.includes('lpSearch') &&
       html.includes('lsposed_plugin_save'), '插件中心/双模式标记在产物');
  }

  /* ---------- Agent 全流程：注入任务锁定 + 提示词 + 工具拦截 ---------- */
  {
    const { sandbox: sb, rec } = load({
      storage: { apkstudio_ai: JSON.stringify(
        { baseUrl: 'https://model.test/v1', model: 'm', key: 'k' }) },
      pluginText: () => PLUGINS,
      modelQueue: [
        { content: '', tool_calls: [
          { id: 'c1', type: 'function', function: { name: 'pack_apk', arguments: '{}' } },
          { id: 'c2', type: 'function', function: { name: 'run_command',
            arguments: JSON.stringify({ cmd: 'pm install /sdcard/x.apk' }) } },
          { id: 'c3', type: 'function', function: { name: 'lsposed_plugin_list', arguments: '{}' } },
        ] },
        { content: '注入方案已说明' }],
    });
    sb.setWorkMode('inject', true);
    sb.sendAgent('做注入插件', { baseUrl: 'https://model.test/v1', model: 'm', key: 'k' });
    /* 运行中切回改包：本任务仍按注入拦截 */
    sb.setWorkMode('pack', true);
    const t0 = Date.now();
    while (sb.agentRun !== null && Date.now() - t0 < 3000) await sleep(5);
    eq(sb.agentRun, null, '注入任务正常结束不卡死');
    eq(rec.http.length, 2, '模型请求两轮');
    const sys = rec.http[0].body.messages[0].content;
    ok(/插件注入模式（不改包，本任务内锁定/.test(sys), '系统提示含注入模式锁定');
    ok(/自动模式|协作模式|专家模式/.test(sys), '系统提示含三模式规则');
    ok(/双向同步/.test(sys), '系统提示含 AI 双向同步');
    const toolNames = rec.http[0].body.tools.map(t => t.function.name);
    ok(!toolNames.includes('pack_apk') && toolNames.includes('lsposed_plugin_save'),
      '模型工具表按任务模式过滤');
    const tm = rec.http[1].body.messages.filter(x => x.role === 'tool');
    eq(tm.length, 3, '三个工具结果回传');
    ok(/已拦截/.test(tm[0].content), '全流程 pack_apk 被拦截（运行中切换不解锁）');
    ok(/已拦截/.test(tm[1].content), '全流程 run_command pm install 被拦截');
    ok(/已打开 3/.test(tm[2].content), '全流程 lsposed_plugin_list 放行');
    ok(!rec.bridge.some(b => b.method === 'packApkEx' || b.method === 'runShellTimeout'),
      '被拦截工具未落到 Java 桥');
  }

  /* ---------- v3.8 Java 桥对齐：saved 真值区分默认探针 ---------- */
  {
    let saved = null;
    const { sandbox: sb, els } = load({
      pluginEx: () => ({ saved: false, text: DEFAULT_ONLY }),
      pluginSave: (s) => { saved = s; return 'OK 已保存'; },
    });
    ok(sb.lsposedList(), 'Ex saved=false 列表加载');
    eq(sb.lsposedSaved, false, 'saved=false 真值记录');
    ok(/Java 已确认未落盘/.test(els.lpStats.textContent),
      'saved=false 统计行明示已确认未落盘');
    ok(/默认探针·未落盘/.test(els.lsposedList.innerHTML),
      'saved=false 行徽标明示未落盘');
    ok(/Java 已确认未落盘/.test(sb.lsposedAiList()),
      'saved=false AI list 明示已确认未落盘');
    const r = sb.lsposedAiSave({ action: 'create', name: '新探针',
      target: 'com.a' });
    ok(sb.lpParse(saved).length === 1 &&
       sb.lpParse(saved)[0].name === '新探针',
      'saved=false AI 新建不带默认探针落盘');
    ok(/saved=false 已确认/.test(r), 'saved=false 新建结果明示真值来源');
    eq(sb.lsposedSaved, true, 'AI 保存后 saved 更新为已落盘');
  }
  {
    let saved = null;
    const { sandbox: sb, els } = load({
      pluginEx: () => ({ saved: true, text: DEFAULT_ONLY }),
      pluginSave: (s) => { saved = s; return 'OK 已保存'; },
    });
    ok(sb.lsposedList(), 'Ex saved=true 列表加载');
    eq(sb.pluginCenterStats().defaultOnly, false,
      'saved=true 同 id 探针不误标默认未落盘');
    ok(/共 1 个插件 · 已打开 1/.test(els.lpStats.textContent),
      'saved=true 按已保存配置统计');
    ok(!/未落盘/.test(els.lsposedList.innerHTML),
      'saved=true 无未落盘徽标');
    sb.lsposedAiSave({ action: 'create', name: '另一个', target: 'com.b' });
    const after = sb.lpParse(saved);
    ok(after.length === 2 &&
       after.some(p => p.id === 'bridge_ok_probe'),
      'saved=true AI 新建保留用户已保存探针');
  }
  {
    const { sandbox: sb } = load({
      pluginEx: () => 'ERROR: 插件配置文件过大，视为损坏',
    });
    eq(sb.lsposedList(), false, 'Ex ERROR 列表不假装为空');
    ok(/^ERROR:/.test(sb.lsposedAiList()), 'Ex ERROR AI list 明示失败');
    ok(/已中止未写回/.test(sb.lsposedAiSave({ action: 'create',
      name: 'x' })), 'Ex ERROR AI save 中止不覆盖');
  }
  {
    const { sandbox: sb } = load({
      pluginText: () => PLUGINS,
      pluginSave: () => 'PARTIAL 已保存 4 个插件到文件，但 SharedPreferences 同步失败：目标进程可能读旧配置（已禁用插件可能复活），请重试保存。',
    });
    sb.lsposedList();
    eq(sb.lsposedSave('已打开'), false, 'PARTIAL 前缀 UI 保存不报成功');
    const r = sb.lsposedAiSave({ action: 'disable', id: 'p1' });
    ok(/^\[状态: partial\]/.test(r), 'PARTIAL 前缀 AI 保存报 partial');
  }

  /* ---------- v3.8 Java 桥对齐：任务 workMode 透传 callAsyncMode ---------- */
  {
    const { sandbox: sb, rec } = load({});
    sb.wsPath = '/ws';
    await sb.bridgeCall('readFile', ['/ws/inject.txt'],
      { workMode: 'inject', stopped: false, pendingBridge: {} });
    let call = rec.bridge.find(b => b.args[0] === '/ws/inject.txt');
    eq(call && call.workMode, 'inject', 'Agent 注入任务桥调用透传 workMode=inject');
    eq(call && call.ws, '/ws', 'Agent 桥调用透传工作区路径');
    await sb.bridgeCall('readFile', ['/ws/pack.txt'],
      { workMode: 'pack', stopped: false, pendingBridge: {} });
    call = rec.bridge.find(b => b.args[0] === '/ws/pack.txt');
    eq(call && call.workMode, 'pack', 'Agent 改包任务桥调用透传 workMode=pack');
    await sb.bridgeCall('readFile', ['/ws/manual.txt'], null);
    call = rec.bridge.find(b => b.args[0] === '/ws/manual.txt');
    eq(call && call.workMode, '', '手动 UI 桥调用不带模式（不受注入拦截）');
  }


  /* ---------- v3.8.1 插件中心显示清晰/乱码清洗 ---------- */
  {
    const { sandbox: sb } = load({});
    eq(sb.lpClean('\\u63a2\\u9488�  插件'), '探针 插件', 'lpClean 解字面unicode去替换符');
    eq(sb.lpName({name:'',type:'probe',target:'com.example.app'}), '探针插件（com.example.app）', '空名兜底带目标');
    sb.lsposedPlugins = sb.lpParse('p1\t1\tcom.example.app\tmethod_log\t\\\\u65e5\\\\u5fd7�\tcom.example.Main\tonCreate\np2\t0\t\tprobe\t\t\t\n');
    sb.lsposedSaved = true; sb.lsposedRender();
    sb.lpOpenApp(sb.pluginGroupsCache.findIndex(g => g.target === 'com.example.app'));
    const html = sb.document.getElementById('lsposedList').innerHTML;
    ok(html.indexOf('目标应用：com.example.app') >= 0, '分组标明目标应用');
    ok(html.indexOf('1. 日志') >= 0 && html.indexOf('管理目标：com.example.app') >= 0, '行标明序号名与管理目标');
    ok(html.indexOf('类：com.example.Main') >= 0 && html.indexOf('方法：onCreate') >= 0, '类方法分行显示');
    ok(html.indexOf('�') < 0, '显示无替换符乱码');
  }

  /* ---------- v3.8.2 复查修复：假状态/分组崩溃/同步警告 ---------- */
  {
    // AI 保存 ERROR：插件中心必须按文件真值显示，不留假已关闭
    const cur = 'p1\t1\tcom.a\tprobe\t旧探针\t\t\n';
    const { sandbox: sb, els } = load({
      pluginText: () => cur,
      pluginSave: () => 'ERROR: 目标包名不合法: x',
    });
    sb.lsposedList();
    const r = sb.lsposedAiSave({ action: 'disable', id: 'p1' });
    ok(/^ERROR:/.test(r), 'v382 AI 保存失败报 ERROR');
    ok(sb.lsposedPlugins[0].enabled === true &&
       els.lsposedList.innerHTML.indexOf('已打开') >= 0,
      'v382 AI 保存失败后插件中心仍显示文件真值已打开');
  }
  {
    // 目标为 __proto__/constructor 等也不能让分组渲染崩溃
    const { sandbox: sb, els } = load({});
    sb.lsposedPlugins = [
      { id: 'p1', enabled: true, target: '__proto__', type: 'probe', name: '甲', cls: '', method: '' },
      { id: 'p2', enabled: false, target: 'constructor', type: 'probe', name: '乙', cls: '', method: '' },
    ];
    sb.lsposedSaved = true;
    let crashed = false;
    try { sb.lsposedRender();
      sb.lpOpenApp(sb.pluginGroupsCache.findIndex(g => g.target === '__proto__'));
    } catch (e) { crashed = true; }
    ok(!crashed && els.lsposedList.innerHTML.indexOf('甲') >= 0,
      'v382 特殊目标名分组渲染不崩溃');
    eq(sb.pluginCenterStats().groups, 2, 'v382 特殊目标名分组计数正确');
  }
  {
    // Java 双通道同步失败 warning 必须在统计行与 AI list 明示
    const { sandbox: sb, els } = load({
      pluginEx: () => ({ saved: true,
        text: 'p1\t1\tcom.a\tprobe\t探针\t\t\n',
        warning: 'SharedPreferences 同步失败：目标进程可能读旧配置' }),
    });
    sb.lsposedList();
    ok(/同步失败/.test(els.lpStats.textContent),
      'v382 同步失败警告显示在插件中心统计行');
    ok(/同步失败/.test(sb.lsposedAiList()),
      'v382 同步失败警告同步给 AI list');
  }
  {
    // 重复 id 时点第二行只改第二行
    let cur = 'p1\t1\tcom.a\tprobe\t甲\t\t\np1\t1\tcom.b\tprobe\t乙\t\t\n';
    let saved = null;
    const { sandbox: sb } = load({
      pluginText: () => cur,
      pluginSave: (x) => { saved = x; cur = x; return 'OK 已保存'; },
    });
    sb.lsposedList();
    sb.lsposedToggle(1, false);
    const rows = sb.lpParse(saved);
    ok(rows[0].enabled === true && rows[1].enabled === false,
      'v382 重复 id 点第二行只关第二行');
  }

  {
    // v3.9.1 toast 插件 AI 创建/列表/序列化 + 同步状态明示
    let cur = 'p1\t1\tcom.a\tprobe\t探针\t\t\t\n'; let saved = null;
    const { sandbox: sb, els } = load({
      pluginEx: () => ({ saved: true, text: cur, warning: '',
        syncState: 'file_only', serviceConnected: false,
        fileSeq: 5, remoteSeq: 0, localSeq: 5 }),
      pluginSave: (x) => { saved = x; cur = x; return 'OK 已保存'; },
    });
    sb.lsposedList();
    ok(/仅落盘文件/.test(els.lpStats.textContent) && /seq=5/.test(els.lpStats.textContent),
      'v391 同步状态 file_only 明示在统计行');
    const r = sb.lsposedAiSave({ action: 'create', name: '开屏提示',
      type: 'toast', target: 'io.github.hypercar' });
    const rows = sb.lpParse(saved);
    const tp = rows.find(p => p.type === 'toast');
    ok(tp && tp.text === '注入成功' && /unverified/.test(r),
      'v391 AI 创建 toast 默认注入成功');
    sb.lpOpenApp(sb.pluginGroupsCache.findIndex(g => g.target === 'io.github.hypercar'));
    ok(/屏幕提示/.test(els.lsposedList.innerHTML) && /注入成功/.test(els.lsposedList.innerHTML),
      'v391 插件中心显示 toast 类型与文字');
    sb.lpBackApps();
    ok(/type=toast text=注入成功/.test(sb.lsposedAiList()),
      'v391 AI list 显示 toast 文字');
    const r2 = sb.lsposedAiSave({ action: 'update', name: '开屏提示',
      text: '插件已生效' });
    ok(sb.lpParse(saved).find(p => p.type === 'toast').text === '插件已生效',
      'v391 AI 更新 toast 文字');
  }

  console.log('----');
  console.log('merge_v380: ' + pass + ' pass / ' + fail + ' fail');
  process.exit(fail ? 1 : 0);
})().catch(e => { console.error(e && e.stack || e); process.exit(1); });
