// v3.4/v3.5 自主闭环 + 多 Agent 角色 + APK 对比 + 测试脚本 + 性能诚实标注
// staging 模块：可独立集成。只调用现有 Agent 工具（chat.js AGENT_TOOLS_V26）
// 与现有桥（runToolAsync / B.perfInfo / B.deviceInfo），不臆造新桥方法。
// 依赖（全部可选、运行时惰性检查，缺了明示不冒充）：
// core.js: esc / isObj / strOr / lsGet / lsSet（渲染与持久化时用）
// task.js: toolResultEnvelope（有则复用统一工具结果格式）
// chat.js: runToolAsync(name,args,run) / parseResult(r)（默认执行器）
// agent.js: sendAgent（仅提示词模式，见 INTEGRATION.md）
// JADX / Apktool / smali 真集成：本模块做不到，设备上也没有。替代见
// LOOP_TOOLCHAIN_NOTE：dex_search（strings/classes/methods）+ manifest_info/edit
// + arsc_strings/replace + dex_replace_string（等长）+ read_file/search_workspace。
// 不得把这些说成反编译/Smali 编辑：改不了方法逻辑、加不了类、改不了资源结构。
var Loop34 = (function () {
'use strict';

// ---------- 基础 ----------
function isObj(v) { return!!v && typeof v === 'object' &&!Array.isArray(v);}
function strOr(v, d) { return typeof v === 'string'? v: (d || '');}
function nowMs() { return Date.now();}
function clampInt(v, lo, hi, dflt) {
var n = parseInt(v, 10);
if (isNaN(n)) return dflt;
return Math.max(lo, Math.min(hi, n));
}
function trunc(s, n) {
s = String(s == null? '': s);
return s.length <= n? s: s.slice(0, n) + '…(共 ' + s.length + ' 字已截断)';
}

var MAX_REPAIR_ROUNDS = 5; // 硬上限：任务书默认 5 轮，本模块不允许调更高
var LOOP_TOOLCHAIN_NOTE =
'无 JADX/Apktool/smali 真集成（设备本地无此工具链，本模块不冒充）。' +
'替代：dex_search 搜 strings/classes/methods（classes 区分 defined/referenced）、' +
'manifest_info/manifest_edit 改版本/权限/exported、arsc_strings/arsc_replace_string 与 ' +
'dex_replace_string 整串等长替换、search_workspace/read_file 看工作区文本。' +
'做不到：Java 反编译浏览、Smali 方法级修改、新增类/方法、资源新增删除与 arsc 重建。';

// ---------- 现有工具目录（与 chat.js AGENT_TOOLS_V26 逐一核对，2026-12-21） ----------
// kind: read 只读 / write 写工作区 / device 设备动作 / meta 计划
var TOOL_CATALOG = {
todo_write: { kind: 'meta'},
project_memory_read: { kind: 'read'},
project_memory_write: { kind: 'write', file: '__project_memory__'},
list_dir: { kind: 'read'},
read_file: { kind: 'read'},
search_workspace: { kind: 'read'},
dex_search: { kind: 'read'},
analyze: { kind: 'read'},
manifest_info: { kind: 'read'},
arsc_strings: { kind: 'read'},
read_hex: { kind: 'read'},
grab_logcat: { kind: 'read'},
write_file: { kind: 'write', fileArg: 'path'},
replace_text: { kind: 'write', fileArg: 'path'},
copy_file: { kind: 'write', fileArg: 'to'},
move_file: { kind: 'write', fileArg: 'to'},
delete_file: { kind: 'write', fileArg: 'path'},
manifest_edit: { kind: 'write', file: 'AndroidManifest.xml'},
dex_replace_string: { kind: 'write', file: '*.dex'},
arsc_replace_string: { kind: 'write', file: 'resources.arsc'},
merge_splits: { kind: 'write', file: '__workspace__'},
// run_command 能写任意文件：按全局写锁处理，角色白名单外不得用
run_command: { kind: 'write', file: '__workspace__'},
pack_apk: { kind: 'device', file: '__workspace__'},
install_apk: { kind: 'device'},
launch_app: { kind: 'device'},
force_stop: { kind: 'device'}
};
function isKnownTool(name) {
return!!TOOL_CATALOG[name] || /^mcp__/.test(String(name || ''));
}
function toolWriteFile(name, args) {
var t = TOOL_CATALOG[name];
if (!t || t.kind!== 'write') return '';
if (t.file) return t.file;
return strOr(args && args[t.fileArg]) || '__workspace__';
}

// 工具结果档位：优先复用 chat.js parseResult；无则按同一规则自解析。
// 只有 verified 可宣称已验证；旧格式 OK 一律 unverified（与现有口径一致）。
function parseToolStatus(result) {
if (typeof parseResult === 'function') {
try {
var p = parseResult(result);
return { status: p.status, message: String(p.message || ''),
checks: p.checks || [], warnings: p.warnings || []};
} catch (e) { /* 落到自解析 */}
}
var text = String(result == null? '': result), t = text.trim();
if (t.charAt(0) === '{') {
try {
var o = JSON.parse(t);
if (o && ['verified', 'unverified', 'partial', 'failed'].indexOf(o.status) >= 0)
return { status: o.status, message: String(o.message || ''),
checks: Array.isArray(o.checks)? o.checks: [],
warnings: Array.isArray(o.warnings)? o.warnings: []};
} catch (e2) { /* 非 JSON 继续 */}
}
var m = text.match(/\[状态:\s*(verified|unverified|partial|failed)/);
if (m) return { status: m[1], message: text, checks: [], warnings: []};
if (/^ERROR/.test(text)) return { status: 'failed', message: text, checks: [], warnings: []};
if (/^PARTIAL/.test(text)) return { status: 'partial', message: text, checks: [], warnings: []};
return { status: 'unverified', message: text, checks: [], warnings: []};
}

// ---------- 失败分类：决定能不能自动修 ----------
// retryable=false 的失败自动重试无意义或有害（签名冲突要用户决定是否卸载清数据、
// 工具缺失、参数错），立即停并保留现场，不烧轮次。
function classifyFailure(phase, resultText, status) {
var text = String(resultText || '');
var kind = 'unknown', retryable = true, hint = '';
if (/INSTALL_FAILED_UPDATE_INCOMPATIBLE|签名.*(冲突|不一致)|signature.*mismatch/i.test(text)) {
kind = 'signature_conflict'; retryable = false;
hint = '签名冲突：自动修复不能擅自 uninstall_first（会清应用数据），须用户决定卸载重装或换签名';
} else if (/未知工具|无异步桥|无网络桥|工具缺失|not found.*tool/i.test(text)) {
kind = 'tool_missing'; retryable = false; hint = '工具/桥缺失，改代码修不了，先修环境';
} else if (/参数|须为|不合法|不能为空/.test(text) && status === 'failed') {
kind = 'invalid_input'; retryable = false; hint = '工具参数不合法，须改调用参数而非改 APK';
} else if (/超时|timeout/i.test(text)) {
kind = 'timeout'; retryable = true; hint = '超时可能是临时问题；连续超时应停并保留现场';
} else if (phase === 'crash' || /FATAL EXCEPTION/.test(text)) {
kind = 'crash'; hint = '读崩溃段顶帧定位类/方法，先判断是否与本次修改相关';
} else if (phase === 'pack') {
kind = 'build'; hint = '读打包验证项定位是 Manifest/dex/arsc/签名哪一环';
} else if (phase === 'install') {
kind = 'install'; hint = '看安装错误码；签名冲突见 signature_conflict 分支';
} else if (phase === 'launch') {
kind = 'launch'; hint = '启动探活未确认：查进程存活与崩溃段，不要只凭启动成功判功能正确';
} else if (phase === 'validate') {
kind = 'validate'; hint = '校验未过不进打包，先修校验项';
} else if (phase === 'modify') {
kind = 'modify'; hint = '修改工具失败：核对目标文件/整串是否精确匹配（dex/arsc 等长替换）';
} else if (phase === 'test') {
kind = 'test'; hint = '测试步骤失败：区分功能真坏与步骤/坐标/时序问题';
}
return { phase: phase || '', kind: kind, retryable: retryable, hint: hint,
status: status || '', excerpt: trunc(text, 1200)};
}

// ---------- 状态机 ----------
var LOOP_STATES = ['idle', 'planning', 'modifying', 'validating', 'packing',
'installing', 'launching', 'checking_log', 'testing', 'repairing',
'done', 'partial', 'failed_preserved', 'cancelled'];
var LOOP_TRANSITIONS = {
idle: ['planning', 'cancelled'],
planning: ['modifying', 'validating', 'failed_preserved', 'cancelled'],
modifying: ['validating', 'repairing', 'failed_preserved', 'cancelled'],
validating: ['packing', 'repairing', 'failed_preserved', 'cancelled'],
packing: ['installing', 'repairing', 'failed_preserved', 'cancelled'],
installing: ['launching', 'repairing', 'partial', 'failed_preserved', 'cancelled'],
launching: ['checking_log', 'repairing', 'partial', 'failed_preserved', 'cancelled'],
checking_log: ['testing', 'done', 'partial', 'repairing', 'failed_preserved', 'cancelled'],
testing: ['done', 'partial', 'repairing', 'failed_preserved', 'cancelled'],
repairing: ['modifying', 'failed_preserved', 'cancelled'],
done: [], partial: [], failed_preserved: [], cancelled: []
};
function canTransition(from, to) {
return (LOOP_TRANSITIONS[from] || []).indexOf(to) >= 0;
}
function transition(state, to) {
if (!canTransition(state.phase, to))
throw new Error('状态机非法转移 ' + state.phase + ' -> ' + to);
state.phase = to;
state.events.push({ at: nowMs(), type: 'phase', phase: to, round: state.round});
if (state.events.length > 200) state.events = state.events.slice(-200);
return state;
}

function createLoopState(opts) {
opts = opts || {};
return {
id: 'loop_' + nowMs() + '_' + Math.floor(Math.random() * 1e6),
goal: String(opts.goal || '').slice(0, 2000),
wsPath: strOr(opts.wsPath), pkg: strOr(opts.pkg),
snapshotId: strOr(opts.snapshotId), // 由调用方（agent.js 快照）传入，本模块不自建快照冒充
maxRounds: clampInt(opts.maxRounds, 1, MAX_REPAIR_ROUNDS, MAX_REPAIR_ROUNDS),
round: 0, phase: 'idle', startedAt: nowMs(), endedAt: 0,
rounds: [], events: [], failures: [], artifactPath: '',
preserved: false, report: null
};
}

// ---------- 多 Agent 角色 ----------
// 串行调度 + 工具白名单 + 同文件写锁。角色是同一模型的分工提示词，
// 不是多个真并发 Agent；报告里必须这样标注，不冒充多模型协作。
var ROLES = {
Planner: { write: false,
tools: ['todo_write', 'analyze', 'manifest_info', 'list_dir', 'project_memory_read'],
duty: '把目标拆成有依赖的步骤：目标/涉及文件/工具/风险/验证方法/预期产物。需求矛盾先提最关键澄清问题。只规划不改文件。'},
Analyst: { write: false,
tools: ['analyze', 'manifest_info', 'dex_search', 'arsc_strings',
'search_workspace', 'read_file', 'read_hex', 'list_dir', 'grab_logcat',
'project_memory_read'],
duty: '只读定位：类/方法/字符串/资源/Manifest 组件。引用具体文件与命中行；classes 区分 defined/referenced；加固厂商只引报告原文。'},
Developer: { write: true,
tools: ['read_file', 'search_workspace', 'dex_search', 'arsc_strings',
'project_memory_read', 'project_memory_write',
'write_file', 'replace_text', 'copy_file', 'move_file', 'delete_file',
'manifest_edit', 'dex_replace_string', 'arsc_replace_string', 'run_command'],
duty: '唯一可写工作区的角色。最小改动；dex/arsc 只能整串等长替换；改完逐项回报文件与工具档位。'},
Builder: { write: false,
tools: ['manifest_info', 'pack_apk'],
duty: '只打包：pack_apk 后核对产物路径/大小/验证项；failed 读原因交回 Developer，不自己改文件。'},
Tester: { write: false,
tools: ['install_apk', 'launch_app', 'force_stop', 'grab_logcat', 'read_file'],
duty: '安装（默认不 uninstall_first）→启动探活→抓崩溃段→跑测试步骤。只有 verified 才报已验证；无 FATAL 不等于功能正确。'},
Reviewer: { write: false,
tools: ['analyze', 'manifest_info', 'list_dir', 'read_file', 'search_workspace',
'project_memory_read'],
duty: '对照原始需求逐项核对：实现/未实现/未验证分开列；查改动清单与快照变更是否一致；不改文件。'}
};
var ROLE_ORDER = ['Planner', 'Analyst', 'Developer', 'Builder', 'Tester', 'Reviewer'];

function rolePrompt(role, ctx) {
var r = ROLES[role];
if (!r) throw new Error('未知角色 ' + role);
ctx = ctx || {};
return '' + r.duty +
'\n可用工具（白名单，之外不许调）：' + r.tools.join(', ') +
'\n目标：' + trunc(ctx.goal || '', 500) +
(ctx.failure? '\n上一轮失败（' + ctx.failure.kind + '）：' +
trunc(ctx.failure.excerpt, 800) + '\n修复提示：' + ctx.failure.hint: '') +
'\n硬规则：工具结果首行档位只有 verified 可宣称已验证，partial/unverified 必须明示；' +
'同一文件写串行，你是串行调度中的一环，不要假设有其他 Agent 同时在改；' +
LOOP_TOOLCHAIN_NOTE +
'边界：脱壳改 isVIP 解锁会员类不做；签名冲突不擅自卸载清数据。';
}

function planRolePipeline(goal, opts) {
opts = opts || {};
var files = Array.isArray(opts.files)? opts.files.slice(0, 50): [];
return ROLE_ORDER.map(function (role, i) {
return {
id: 'role_' + role.toLowerCase(), role: role,
title: role + '：' + ROLES[role].duty.slice(0, 60),
dependsOn: i? ['role_' + ROLE_ORDER[i - 1].toLowerCase()]: [],
files: role === 'Developer'? files: [],
prompt: rolePrompt(role, { goal: goal})
};
});
}

// 同文件写锁：同 key 排队串行；__workspace__ 全局锁与任何文件锁互斥
function createWriteLock() {
var tails = {}; // key -> Promise 尾
var held = {};
function keysFor(file) {
return file === '__workspace__'? ['__workspace__', '__any__']: [file, '__any__'];
}
return {
heldCount: function () { return Object.keys(held).length;},
withLock: function (file, fn) {
if (!file) return Promise.resolve().then(fn);
var keys = keysFor(file);
var wait = Promise.all(keys.map(function (k) { return tails[k] || Promise.resolve();}));
var release;
var mine = new Promise(function (res) { release = res;});
keys.forEach(function (k) { tails[k] = mine;});
return wait.then(function () {
held[file] = (held[file] || 0) + 1;
return Promise.resolve().then(fn).then(function (v) {
held[file]--; release(); return v;
}, function (e) { held[file]--; release(); throw e;});
});
}
};
}

// 角色任务串行调度：拓扑排序（依赖先行）→ 逐个执行（不并行，哪怕只读，
// 保证同一文件绝不并发写、状态不串扰）→ 白名单校验 → 写锁。
// task: {id, role, tool?, args?, files?, dependsOn?, run?(execTool)->Promise}
function scheduleRoleTasks(tasks, deps) {
deps = deps || {};
var execTool = deps.execTool || defaultExecTool;
var lock = deps.lock || createWriteLock();
tasks = Array.isArray(tasks)? tasks: [];
var byId = {};
tasks.forEach(function (t) {
if (!t ||!t.id) throw new Error('角色任务缺 id');
if (byId[t.id]) throw new Error('角色任务 id 重复 ' + t.id);
if (!ROLES[t.role]) throw new Error('未知角色 ' + t.role);
byId[t.id] = t;
});
var order = [], mark = {};
function visit(t, stack) {
if (mark[t.id] === 2) return;
if (mark[t.id] === 1) throw new Error('角色任务依赖成环：' + stack.concat(t.id).join('->'));
mark[t.id] = 1;
(t.dependsOn || []).forEach(function (d) {
if (!byId[d]) throw new Error('角色任务 ' + t.id + ' 依赖不存在的 ' + d);
visit(byId[d], stack.concat(t.id));
});
mark[t.id] = 2; order.push(t);
}
tasks.forEach(function (t) { visit(t, []);});

var results = [];
var chain = Promise.resolve();
order.forEach(function (t) {
chain = chain.then(function () {
var started = nowMs();
function record(status, message) {
var rec = { id: t.id, role: t.role, tool: t.tool || '',
status: status, message: trunc(message, 800),
durationMs: nowMs() - started};
results.push(rec); return rec;
}
if (t.tool) {
if (!isKnownTool(t.tool))
return record('failed', '未知工具 ' + t.tool + '（不在现有工具目录，已拒绝未执行）');
if (ROLES[t.role].tools.indexOf(t.tool) < 0)
return record('failed', '角色 ' + t.role + ' 白名单不含 ' + t.tool + '，已拒绝未执行');
}
var file = t.tool? toolWriteFile(t.tool, t.args || {})
: ((t.files && t.files[0]) || '');
var runOne = function () {
if (typeof t.run === 'function')
return Promise.resolve().then(function () {
return t.run(function (name, args) {
// run 回调里再调工具同样过白名单
if (!isKnownTool(name) || ROLES[t.role].tools.indexOf(name) < 0)
return Promise.resolve('ERROR: 角色 ' + t.role + ' 不许调 ' + name);
var f2 = toolWriteFile(name, args || {});
return lock.withLock(f2, function () { return execTool(name, args || {});});
});
});
if (t.tool) return execTool(t.tool, t.args || {});
return Promise.resolve('（无工具步骤，仅角色提示词）');
};
return lock.withLock(file, runOne).then(function (r) {
var p = parseToolStatus(r);
return record(p.status, typeof r === 'string'? r: JSON.stringify(r));
}, function (e) {
return record('failed', '执行抛错：' + ((e && e.message) || e));
});
});
});
return chain.then(function () { return results;});
}

// ---------- APK 对比 ----------
// 输入是归一化快照（见 snapshotFromExisting）。缺失字段进 unknown，
// 不把「两边都没数据」算成相同；无 hash 时同大小不等于同内容。
function setDiff(a, b) {
a = Array.isArray(a)? a: []; b = Array.isArray(b)? b: [];
var inA = {}, inB = {};
a.forEach(function (x) { inA[x] = 1;});
b.forEach(function (x) { inB[x] = 1;});
return {
added: b.filter(function (x) { return!inA[x];}),
removed: a.filter(function (x) { return!inB[x];}),
common: a.filter(function (x) { return inB[x];}).length
};
}
function fileMap(list) {
var m = {};
(Array.isArray(list)? list: []).forEach(function (f) {
if (!isObj(f)) return;
var name = strOr(f.path || f.name);
if (name) m[name] = { size: (typeof f.size === 'number'? f.size: null),
hash: strOr(f.hash || f.sha256)};
});
return m;
}
function compareApk(a, b) {
a = isObj(a)? a: {}; b = isObj(b)? b: {};
var unknown = [], changed = [];
['pkg', 'versionName', 'versionCode', 'label', 'entryActivity', 'signer'].forEach(function (k) {
var va = a[k], vb = b[k];
if (va === undefined || va === null || va === '' ||
vb === undefined || vb === null || vb === '') { unknown.push(k); return;}
if (String(va)!== String(vb)) changed.push({ field: k, from: va, to: vb});
});
var sizeDelta = (typeof a.size === 'number' && typeof b.size === 'number')
? b.size - a.size: null;
if (sizeDelta === null) unknown.push('size');
var fa = fileMap(a.files || a.largestFiles), fb = fileMap(b.files || b.largestFiles);
var fAdded = [], fRemoved = [], fChanged = [], fSameSizeNoHash = 0, fSame = 0;
Object.keys(fb).forEach(function (n) { if (!fa[n]) fAdded.push(n);});
Object.keys(fa).forEach(function (n) {
if (!fb[n]) { fRemoved.push(n); return;}
if (fa[n].hash && fb[n].hash) {
if (fa[n].hash!== fb[n].hash) fChanged.push({ name: n, sizeFrom: fa[n].size, sizeTo: fb[n].size});
else fSame++;
} else if (fa[n].size!== null && fb[n].size!== null && fa[n].size!== fb[n].size) {
fChanged.push({ name: n, sizeFrom: fa[n].size, sizeTo: fb[n].size});
} else { fSameSizeNoHash++;}
});
var dexA = (a.dexList || []).map(function (d) { return strOr(d && d.name);}).filter(Boolean);
var dexB = (b.dexList || []).map(function (d) { return strOr(d && d.name);}).filter(Boolean);
var result = {
changed: changed, unknown: unknown, sizeDelta: sizeDelta,
permissions: setDiff(a.permissions, b.permissions),
components: setDiff(a.components, b.components),
dex: setDiff(dexA, dexB),
files: { added: fAdded, removed: fRemoved, changed: fChanged,
sameByHash: fSame, sameSizeNoHash: fSameSizeNoHash},
warnings: []
};
if (fSameSizeNoHash)
result.warnings.push(fSameSizeNoHash + ' 个文件同大小但无 hash，不能断定内容相同');
if (unknown.length)
result.warnings.push('以下字段缺数据未对比（不算相同）：' + unknown.join(', '));
if (!(a.files || a.largestFiles) ||!(b.files || b.largestFiles))
result.warnings.push('文件清单缺失或只有 largestFiles（最大文件子集），文件对比不完整');
result.identical =!changed.length &&!fAdded.length &&!fRemoved.length &&
!fChanged.length &&!result.permissions.added.length &&
!result.permissions.removed.length &&!unknown.length &&!fSameSizeNoHash;
return result;
}
// 从现有 analyze 报告 + manifest_info 结果归一化（字段名按 chat.js 现状核对）
function snapshotFromExisting(report, manifest) {
report = isObj(report)? report: {};
manifest = isObj(manifest)? manifest: {};
var comps = Array.isArray(manifest.components)
? manifest.components.map(function (c) {
return isObj(c)? (strOr(c.type) + ':' + strOr(c.name)): String(c);
}).filter(function (x) { return x!== ':';})
: [].concat(report.activityNames || [], report.serviceNames || [],
report.receiverNames || [], report.providerNames || []);
return {
pkg: strOr(manifest.pkg || report.pkg),
versionName: strOr(manifest.versionName || report.versionName),
versionCode: (manifest.versionCode!== undefined? manifest.versionCode
: report.versionCode),
label: strOr(manifest.label || report.label),
entryActivity: strOr(manifest.entryActivity || report.entryActivity),
signer: strOr(manifest.signer || report.signer), // 现有报告未必有：空=未知
size: (typeof report.size === 'number'? report.size: null),
permissions: manifest.permissions || report.permissions || [],
components: comps,
dexList: report.dexList || [],
largestFiles: report.largestFiles || []
};
}
function compareText(c) {
var lines = ['APK 对比' + (c.identical? '：完全一致（已比字段内）': '：有差异')];
c.changed.forEach(function (x) {
lines.push('· ' + x.field + '：' + x.from + ' -> ' + x.to);});
if (c.sizeDelta!== null) lines.push('· 体积变化：' + (c.sizeDelta >= 0? '+': '') + c.sizeDelta + ' B');
if (c.permissions.added.length) lines.push('· 新增权限：' + c.permissions.added.join(', '));
if (c.permissions.removed.length) lines.push('· 移除权限：' + c.permissions.removed.join(', '));
if (c.components.added.length) lines.push('· 新增组件：' + c.components.added.join(', '));
if (c.components.removed.length) lines.push('· 移除组件：' + c.components.removed.join(', '));
if (c.dex.added.length || c.dex.removed.length)
lines.push('· Dex 增：' + c.dex.added.join(',') + ' 删：' + c.dex.removed.join(','));
lines.push('· 文件 增 ' + c.files.added.length + ' / 删 ' + c.files.removed.length +
' / 变 ' + c.files.changed.length + ' / hash 同 ' + c.files.sameByHash);
c.files.changed.slice(0, 20).forEach(function (f) {
lines.push(' 变 ' + f.name + ' ' + f.sizeFrom + ' -> ' + f.sizeTo);});
c.warnings.forEach(function (w) { lines.push('⚠️ ' + w);});
return lines.join('\n');
}

// ---------- 测试脚本步骤 ----------
// 现有工具能真做的：launch/force_stop/wait/grab_logcat 断言/shell（用户自备命令）。
// tap/input/back/screenshot/assert_ui：无 UIAutomator/截图桥，做不到就明示
// unsupported，不拿 shell input 冒充可靠 UI 自动化（坐标/权限/时序都不可控）。
var TEST_STEP_TYPES = {
launch: { supported: true, tool: 'launch_app'},
force_stop: { supported: true, tool: 'force_stop'},
wait: { supported: true},
grab_logcat: { supported: true, tool: 'grab_logcat'},
assert_no_crash: { supported: true, tool: 'grab_logcat'},
assert_log_contains: { supported: true, tool: 'grab_logcat'},
shell: { supported: true, tool: 'run_command',
note: '用户自备 shell 命令，设备相关，结果档位以 run_command 返回为准，未验证不报已验证'},
tap: { supported: false, reason: '无 UIAutomator/输入注入桥'},
input_text: { supported: false, reason: '无 UIAutomator/输入注入桥'},
back: { supported: false, reason: '无按键注入桥'},
screenshot: { supported: false, reason: '无截图桥（shell screencap 权限/路径未验证，不冒充）'},
assert_ui: { supported: false, reason: '无控件树读取桥'}
};
function normalizeTestSteps(steps) {
if (!Array.isArray(steps)) return [];
return steps.slice(0, 100).map(function (s, i) {
s = isObj(s)? s: { type: String(s || '')};
return { id: strOr(s.id) || ('t' + (i + 1)),
type: strOr(s.type), pkg: strOr(s.pkg),
ms: clampInt(s.ms, 0, 60000, 1000),
text: strOr(s.text), cmd: strOr(s.cmd),
continueOnFail: s.continueOnFail === true};
});
}
function defaultSmokeSteps(pkg) {
return normalizeTestSteps([
{ type: 'force_stop', pkg: pkg, continueOnFail: true},
{ type: 'launch', pkg: pkg},
{ type: 'wait', ms: 2000},
{ type: 'assert_no_crash', pkg: pkg}
]);
}
function hasCrashSegment(logText) {
var t = String(logText || '');
if (t.indexOf('【最近崩溃段') >= 0) return true;
if (t.indexOf('【未找到') >= 0) return false; // grab_logcat 已标注未见 FATAL
return /FATAL EXCEPTION/.test(t);
}
function runTestScript(steps, deps) {
deps = deps || {};
var execTool = deps.execTool || defaultExecTool;
var sleep = deps.sleep || function (ms) {
return new Promise(function (res) { setTimeout(res, ms);});};
var list = normalizeTestSteps(steps);
var results = [], chain = Promise.resolve(), stopped = false;
list.forEach(function (s) {
chain = chain.then(function () {
if (stopped) {
results.push({ id: s.id, type: s.type, status: 'skipped',
message: '前一步失败且未设 continueOnFail，已跳过'});
return;
}
var spec = TEST_STEP_TYPES[s.type];
var started = nowMs();
function rec(status, message) {
results.push({ id: s.id, type: s.type, status: status,
message: trunc(message, 800), durationMs: nowMs() - started});
if (status === 'failed' &&!s.continueOnFail) stopped = true;
}
if (!spec) { rec('failed', '未知测试步骤类型 ' + s.type); return;}
if (!spec.supported) {
// 不支持不算通过：记 unverified 并明示，继续后续可执行步骤
results.push({ id: s.id, type: s.type, status: 'unverified',
message: '不支持：' + spec.reason + '（未执行，不算通过）',
durationMs: 0});
return;
}
var p;
if (s.type === 'wait') p = sleep(s.ms).then(function () { return '已等待 ' + s.ms + 'ms';});
else if (s.type === 'launch') {
if (!s.pkg) { rec('failed', 'launch 缺 pkg'); return;}
p = execTool('launch_app', { pkg: s.pkg});
} else if (s.type === 'force_stop') {
if (!s.pkg) { rec('failed', 'force_stop 缺 pkg'); return;}
p = execTool('force_stop', { pkg: s.pkg});
} else if (s.type === 'shell') {
if (!s.cmd) { rec('failed', 'shell 缺 cmd'); return;}
p = execTool('run_command', { cmd: s.cmd});
} else p = execTool('grab_logcat', {}); // grab/assert_*
return Promise.resolve(p).then(function (r) {
var text = String(r == null? '': r);
if (s.type === 'assert_no_crash') {
if (hasCrashSegment(text)) rec('failed', '检出崩溃段：' + trunc(text, 600));
else rec('verified', '日志窗口内未见 FATAL 崩溃段（不等于功能正确）');
} else if (s.type === 'assert_log_contains') {
if (!s.text) rec('failed', 'assert_log_contains 缺 text');
else if (text.indexOf(s.text) >= 0) rec('verified', '日志含「' + s.text + '」');
else rec('failed', '日志未含「' + s.text + '」');
} else if (s.type === 'wait') rec('verified', text);
else {
var st = parseToolStatus(text);
rec(st.status, text);
}
}, function (e) { rec('failed', '执行抛错：' + ((e && e.message) || e));});
});
});
return chain.then(function () {
var failed = results.filter(function (r) { return r.status === 'failed';}).length;
var unverified = results.filter(function (r) {
return r.status === 'unverified' || r.status === 'partial';}).length;
return { steps: results, failed: failed, unverified: unverified,
status: failed? 'failed': unverified? 'partial': 'verified'};
});
}

// ---------- 性能指标诚实标注 ----------
// 可测（现有桥）：B.perfInfo 电量/运行时间/本应用(工坊)内存/CPU 核数；
// B.deviceInfo 机型/系统/ABI/存储/内存可用；闭环各阶段墙钟耗时（本模块计时）。
// 不可测：目标应用 CPU%/PSS、FPS/帧耗时、ANR 次数、精确冷启动（launch 工具
// 墙钟含探活等待，只能叫近似）。一律 null + 原因，绝不填假数。
var PERF_CATALOG = [
{ key: 'batteryPct', label: '电量%', source: 'B.perfInfo', scope: 'device'},
{ key: 'uptimeMin', label: '设备运行时间(分)', source: 'B.perfInfo', scope: 'device'},
{ key: 'studioMemMB', label: '工坊自身内存MB（不是目标应用）', source: 'B.perfInfo.appMemMB', scope: 'studio'},
{ key: 'cores', label: 'CPU 核数', source: 'B.perfInfo', scope: 'device'},
{ key: 'ramFreeMB', label: '系统可用内存MB', source: 'B.deviceInfo', scope: 'device'},
{ key: 'targetCpuPct', label: '目标应用 CPU%', source: null, scope: 'target',
reason: '无目标进程采样桥（需 root dumpsys/top 周期采样，未集成）'},
{ key: 'targetPssMB', label: '目标应用 PSS MB', source: null, scope: 'target',
reason: '无 dumpsys meminfo 桥，未集成'},
{ key: 'fps', label: '帧率 FPS', source: null, scope: 'target',
reason: '无帧统计桥（需 gfxinfo/Perfetto，未集成）'},
{ key: 'anrCount', label: 'ANR 次数', source: null, scope: 'target',
reason: 'logcat 只能事后看 ANR 段，无计数桥；不把未检出报成 0'},
{ key: 'coldStartMs', label: '冷启动耗时ms（精确）', source: null, scope: 'target',
reason: 'launch_app 探活墙钟含等待，只能作近似，见 phaseDurations.launch'}
];
function collectPerfSnapshot(deps) {
deps = deps || {};
var bridge = deps.bridge ||
(typeof B!== 'undefined'? B: null);
var perf = null, dev = null, errors = [];
if (bridge && bridge.perfInfo) {
try { perf = JSON.parse(bridge.perfInfo());} catch (e) { errors.push('perfInfo 解析失败');}
} else errors.push('无 B.perfInfo 桥');
if (bridge && bridge.deviceInfo) {
try { dev = JSON.parse(bridge.deviceInfo());} catch (e2) { errors.push('deviceInfo 解析失败');}
} else errors.push('无 B.deviceInfo 桥');
var values = {
batteryPct: perf && typeof perf.battery === 'number'? perf.battery: null,
uptimeMin: perf && typeof perf.uptimeMin === 'number'? perf.uptimeMin: null,
studioMemMB: perf && typeof perf.appMemMB === 'number'? perf.appMemMB: null,
cores: perf && typeof perf.cores === 'number'? perf.cores: null,
ramFreeMB: dev && typeof dev.ramFreeMB === 'number'? dev.ramFreeMB: null
};
var metrics = PERF_CATALOG.map(function (m) {
var v = values[m.key]!== undefined? values[m.key]: null;
return { key: m.key, label: m.label, scope: m.scope, source: m.source,
value: v, available: v!== null,
note: v!== null? ('实测，来源 ' + m.source)
: ('不可用：' + (m.reason || errors.join('；') || '桥未返回'))};
});
return { at: nowMs(), metrics: metrics, errors: errors,
phaseDurations: deps.phaseDurations || null};
}
function perfText(snap) {
var lines = ['性能快照（' + new Date(snap.at).toISOString() + '）'];
snap.metrics.forEach(function (m) {
lines.push('· ' + m.label + '：' +
(m.available? m.value: '不可用') + '（' + m.note + '）');
});
if (snap.phaseDurations) {
lines.push('· 闭环阶段墙钟ms（本模块计时，含工具探活等待）：' +
JSON.stringify(snap.phaseDurations));
}
return lines.join('\n');
}

// ---------- 默认执行器：接现有 runToolAsync ----------
function defaultExecTool(name, args, run) {
if (typeof runToolAsync!== 'function')
return Promise.resolve('ERROR: 无 runToolAsync（chat.js 未加载），工具未执行');
return Promise.resolve(runToolAsync(name, args || {}, run || null))
.then(function (r) { return String(r == null? '': r);},
function (e) { return 'ERROR: 工具执行失败：' + ((e && e.message) || e);});
}

// ---------- 自主闭环 ----------
// opts: {goal, wsPath, pkg, snapshotId, maxRounds(<=5), testSteps?,
// modifySteps?: [{tool,args}] | modify?: fn(round, failure, state)->Promise<string>,
// validate?: fn(state)->Promise<string>, packArgs?, isCancelled?: fn()->bool}
// deps: {execTool(name,args)->Promise<string>, run?, onEvent?, sleep?}
// 修改能力说明：modify 回调由集成方提供（模型/Agent 一轮或确定性步骤）；
// 没有 modify 且首轮失败时直接保留现场停止，不无意义重打包烧轮次。
// 失败一律保留现场：不自动回滚、不删产物、不卸载；报告给快照 id 与下一步。
function runLoop(opts, deps) {
opts = opts || {}; deps = deps || {};
var state = createLoopState(opts);
var lock = createWriteLock();
var execTool = deps.execTool || function (name, args) {
return defaultExecTool(name, args, deps.run);};
var sleep = deps.sleep || function (ms) {
return new Promise(function (res) { setTimeout(res, ms);});};
var phaseDurations = {};

function emit(type, data) {
state.events.push(Object.assign({ at: nowMs(), type: type,
round: state.round, phase: state.phase}, data || {}));
if (state.events.length > 200) state.events = state.events.slice(-200);
if (typeof deps.onEvent === 'function') {
try { deps.onEvent(state, type, data);} catch (e) { /* UI 回调不拖死闭环 */}
}
}
function cancelled() {
return typeof opts.isCancelled === 'function' && opts.isCancelled();
}
function timed(phase, fn) {
var t0 = nowMs();
return Promise.resolve().then(fn).then(function (v) {
phaseDurations[phase] = (phaseDurations[phase] || 0) + (nowMs() - t0);
return v;
}, function (e) {
phaseDurations[phase] = (phaseDurations[phase] || 0) + (nowMs() - t0);
throw e;
});
}
function callTool(name, args) {
var file = toolWriteFile(name, args || {}) ||
(name === 'pack_apk'? '__workspace__': '');
return lock.withLock(file, function () { return execTool(name, args || {});})
.then(function (r) { return String(r == null? '': r);},
function (e) { return 'ERROR: 工具执行失败：' + ((e && e.message) || e);});
}
function hasModify() {
return typeof opts.modify === 'function' ||
(Array.isArray(opts.modifySteps) && opts.modifySteps.length > 0);
}
function doModify(failure) {
if (typeof opts.modify === 'function')
return Promise.resolve()
.then(function () { return opts.modify(state.round, failure, state);})
.then(function (r) { return String(r == null? '': r);},
function (e) { return 'ERROR: 修改回调抛错：' + ((e && e.message) || e);});
if (Array.isArray(opts.modifySteps) && opts.modifySteps.length) {
var chain = Promise.resolve(), last = '';
opts.modifySteps.forEach(function (s) {
chain = chain.then(function () {
if (!isKnownTool(s.tool)) {
last = 'ERROR: 未知工具 ' + s.tool + '，已拒绝未执行'; return;
}
if (ROLES.Developer.tools.indexOf(s.tool) < 0) {
last = 'ERROR: Developer 白名单不含 ' + s.tool + '，已拒绝未执行'; return;
}
return callTool(s.tool, s.args || {}).then(function (r) { last = r;});
});
});
return chain.then(function () { return last;});
}
return Promise.resolve('（本轮无修改：仅验证现有工作区）');
}

function finish(phase, failure) {
transition(state, phase);
state.endedAt = nowMs();
state.preserved = phase === 'failed_preserved' || phase === 'partial';
state.report = buildReport(state, phaseDurations, failure);
emit('finish', { status: phase});
return state;
}
function failRound(roundRec, failure) {
roundRec.failure = failure;
state.failures.push(failure);
emit('failure', { kind: failure.kind, phase: failure.phase});
if (!failure.retryable)
return finish('failed_preserved', failure);
if (state.round >= state.maxRounds)
return finish('failed_preserved', failure);
if (!hasModify()) {
failure = Object.assign({}, failure, {
hint: failure.hint + '；且无 modify 回调/步骤可自动修复，保留现场停止（不无意义重打包）'});
return finish('failed_preserved', failure);
}
transition(state, 'repairing');
return sleep(0).then(function () { return runRound(failure);});
}

function runRound(prevFailure) {
state.round++;
var rec = { round: state.round, startedAt: nowMs(), steps: []};
state.rounds.push(rec);
function step(name, status, message) {
rec.steps.push({ name: name, status: status,
message: trunc(message, 800)});
emit('step', { name: name, status: status});
}
if (cancelled()) {
if (state.phase === 'idle') transition(state, 'planning');
return Promise.resolve(finish('cancelled', prevFailure));
}
if (state.phase === 'idle') transition(state, 'planning');
transition(state, 'modifying');
return timed('modify', function () { return doModify(prevFailure || null);})
.then(function (modText) {
var mp = parseToolStatus(modText);
step('modify', mp.status, modText);
if (mp.status === 'failed')
return failRound(rec, classifyFailure('modify', modText, mp.status));
if (cancelled()) return finish('cancelled', prevFailure);
transition(state, 'validating');
var validate = typeof opts.validate === 'function'
? function () { return opts.validate(state);}
: function () { return callTool('manifest_info', {});};
return timed('validate', validate).then(function (vText) {
vText = String(vText == null? '': vText);
var vp = parseToolStatus(vText);
// manifest_info 旧格式 JSON 无档位：能解析出 pkg 视为校验通过（unverified 标注）
var manifestOk = false;
try {
var brace = vText.indexOf('{');
if (brace >= 0) {
var mj = JSON.parse(vText.slice(brace));
manifestOk =!!(mj && (mj.pkg || mj.versionName));
}
} catch (e) { /* 非 JSON */}
step('validate', vp.status === 'failed'? 'failed'
: manifestOk? 'unverified': vp.status, vText);
if (vp.status === 'failed')
return failRound(rec, classifyFailure('validate', vText, vp.status));
if (cancelled()) return finish('cancelled', prevFailure);
transition(state, 'packing');
return timed('pack', function () {
return callTool('pack_apk', opts.packArgs || {});
}).then(function (packText) {
var pp = parseToolStatus(packText);
step('pack', pp.status, packText);
var m = packText.match(/产物路径[:：]\s*(\S+)/);
if (m && /\.apk$/i.test(m[1])) state.artifactPath = m[1];
if (pp.status === 'failed' ||!state.artifactPath) {
var f = classifyFailure('pack',
pp.status === 'failed'? packText
: '打包未回报产物路径，不能继续安装：' + trunc(packText, 400),
pp.status);
return failRound(rec, f);
}
if (cancelled()) return finish('cancelled', prevFailure);
transition(state, 'installing');
return timed('install', function () {
// 永不自动 uninstall_first：清数据须用户决定
return callTool('install_apk',
{ path: state.artifactPath, pkg: state.pkg,
uninstall_first: false});
}).then(function (instText) {
var ip = parseToolStatus(instText);
step('install', ip.status, instText);
if (ip.status === 'failed')
return failRound(rec, classifyFailure('install', instText, ip.status));
if (!state.pkg) {
step('launch', 'unverified', '包名未知，未启动/未查日志，不宣称已验证');
return finish('partial', classifyFailure('launch',
'包名未知：已打包安装但未启动探活，未验证', 'unverified'));
}
transition(state, 'launching');
return timed('launch', function () {
return callTool('launch_app', { pkg: state.pkg});
}).then(function (launchText) {
var lp = parseToolStatus(launchText);
step('launch', lp.status, launchText);
if (lp.status === 'failed')
return failRound(rec, classifyFailure('launch', launchText, lp.status));
transition(state, 'checking_log');
return timed('log', function () {
return callTool('grab_logcat', {});
}).then(function (logText) {
var crash = hasCrashSegment(logText);
step('crash_log', crash? 'failed': 'verified',
crash? logText: '日志窗口内未见 FATAL 崩溃段（不等于功能正确）');
if (crash)
return failRound(rec, classifyFailure('crash', logText, 'failed'));
var afterTests = function (testRes) {
if (testRes) {
step('test_script', testRes.status,
testRes.steps.map(function (s) {
return s.id + ':' + s.status;}).join(' '));
if (testRes.status === 'failed')
return failRound(rec, classifyFailure('test',
JSON.stringify(testRes.steps.filter(function (s) {
return s.status === 'failed';})), 'failed'));
}
// 成功门槛：安装+启动都 verified 且无崩溃（+测试 verified）
var unverified = [];
if (ip.status!== 'verified') unverified.push('install=' + ip.status);
if (lp.status!== 'verified') unverified.push('launch=' + lp.status);
if (testRes && testRes.status!== 'verified')
unverified.push('test=' + testRes.status);
if (unverified.length)
return finish('partial', classifyFailure('launch',
'未达已验证门槛：' + unverified.join(', ') +
'（重跑同一产物不会变 verified，保留现场交用户实看）',
'partial'));
rec.endedAt = nowMs();
return finish('done', null);
};
if (Array.isArray(opts.testSteps) && opts.testSteps.length) {
transition(state, 'testing');
return timed('test', function () {
return runTestScript(opts.testSteps,
{ execTool: callTool, sleep: sleep});
}).then(afterTests);
}
return afterTests(null);
});
});
});
});
});
})
.catch(function (e) {
// 闭环自身抛错也保留现场，不挂死、不假成功
var f = classifyFailure(state.phase,
'闭环内部错误：' + ((e && e.message) || e), 'failed');
f.retryable = false;
if (LOOP_TRANSITIONS[state.phase] &&
LOOP_TRANSITIONS[state.phase].indexOf('failed_preserved') >= 0)
return finish('failed_preserved', f);
state.phase = 'failed_preserved'; state.endedAt = nowMs();
state.preserved = true;
state.report = buildReport(state, phaseDurations, f);
return state;
});
}
return Promise.resolve().then(function () { return runRound(null);});
}

function buildReport(state, phaseDurations, lastFailure) {
return {
loopId: state.id, goal: state.goal, status: state.phase,
wsPath: state.wsPath, pkg: state.pkg,
snapshotId: state.snapshotId || '',
roundsUsed: state.round, maxRounds: state.maxRounds,
artifactPath: state.artifactPath || '',
durationMs: (state.endedAt || nowMs()) - state.startedAt,
phaseDurations: phaseDurations || {},
failures: state.failures.map(function (f) {
return { phase: f.phase, kind: f.kind, hint: f.hint,
excerpt: trunc(f.excerpt, 500)};}),
lastFailure: lastFailure? { phase: lastFailure.phase,
kind: lastFailure.kind, hint: lastFailure.hint}: null,
preserved:!!state.preserved,
unverified: state.phase === 'done'
? '安装/启动探活 verified 且日志窗口无 FATAL；具体功能是否符合需求仍须 Reviewer 对照核对/用户实看，未自动验证的不报已验证'
: '未达已验证门槛，见 failures/lastFailure；现场已保留（未自动回滚/删除/卸载）',
toolchain: LOOP_TOOLCHAIN_NOTE
};
}
function loopReportText(rep) {
var lines = ['🔁 自主闭环报告',
'目标：' + trunc(rep.goal, 200),
'状态：' + rep.status + ' · 轮次 ' + rep.roundsUsed + '/' + rep.maxRounds +
' · 耗时 ' + Math.round(rep.durationMs / 1000) + 's',
'产物：' + (rep.artifactPath || '无'),
'快照：' + (rep.snapshotId || '无（不可回滚，调用方未传入快照 id）')];
rep.failures.forEach(function (f, i) {
lines.push('失败' + (i + 1) + ' [' + f.phase + '/' + f.kind + '] ' + f.hint);
});
if (rep.preserved)
lines.push('现场已保留：未自动回滚/删除产物/卸载；可凭快照 id 手工回滚，或改需求后重跑');
lines.push(rep.unverified);
return lines.join('\n');
}

// 提示词模式：拼进 agent.js mandatory（单 Agent 按闭环协议执行时用）
function loopSystemPrompt() {
return '改包任务按 修改→校验(manifest_info)→pack_apk→' +
'install_apk(默认不 uninstall_first)→launch_app→grab_logcat 查崩溃段 执行；' +
'任一环 failed 读原因修复后重跑整环，自动修复最多 ' + MAX_REPAIR_ROUNDS +
' 轮，到上限停并保留现场给失败报告，不无限重试、不自动回滚。' +
'签名冲突不擅自卸载清数据，先问用户。安装/启动非 verified 或包名未知只能报 partial/未验证。' +
'多角色分工（Planner/Analyst/Developer/Builder/Tester/Reviewer）是同一模型的串行分工：' +
'先 todo_write 列角色步骤，Developer 是唯一写角色，同一文件写串行。' +
LOOP_TOOLCHAIN_NOTE;
}

// UI 渲染（可选，guarded）：把状态写进指定元素，集成方给容器即可
function renderLoopCard(state, el) {
if (!el || typeof document === 'undefined') return;
var escFn = (typeof esc === 'function')? esc: function (s) {
return String(s == null? '': s).replace(/[&<>"]/g, function (c) {
return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;'}[c];});};
el.innerHTML = '<b>🔁 自主闭环</b> ' + escFn(state.phase) +
' · 第 ' + state.round + '/' + state.maxRounds + ' 轮' +
state.rounds.map(function (r) {
return '<div class="small">轮 ' + r.round + '：' + r.steps.map(function (s) {
return escFn(s.name) + '=' + escFn(s.status);}).join(' → ') + '</div>';
}).join('') +
(state.report? '<pre class="small">' +
escFn(loopReportText(state.report)) + '</pre>': '');
}

var api = {
MAX_REPAIR_ROUNDS: MAX_REPAIR_ROUNDS,
TOOLCHAIN_NOTE: LOOP_TOOLCHAIN_NOTE,
TOOL_CATALOG: TOOL_CATALOG, isKnownTool: isKnownTool,
toolWriteFile: toolWriteFile, parseToolStatus: parseToolStatus,
classifyFailure: classifyFailure,
LOOP_STATES: LOOP_STATES, LOOP_TRANSITIONS: LOOP_TRANSITIONS,
canTransition: canTransition, transition: transition,
createLoopState: createLoopState,
ROLES: ROLES, ROLE_ORDER: ROLE_ORDER,
rolePrompt: rolePrompt, planRolePipeline: planRolePipeline,
createWriteLock: createWriteLock, scheduleRoleTasks: scheduleRoleTasks,
compareApk: compareApk, snapshotFromExisting: snapshotFromExisting,
compareText: compareText,
TEST_STEP_TYPES: TEST_STEP_TYPES, normalizeTestSteps: normalizeTestSteps,
defaultSmokeSteps: defaultSmokeSteps, hasCrashSegment: hasCrashSegment,
runTestScript: runTestScript,
PERF_CATALOG: PERF_CATALOG, collectPerfSnapshot: collectPerfSnapshot,
perfText: perfText,
defaultExecTool: defaultExecTool, runLoop: runLoop,
buildReport: buildReport, loopReportText: loopReportText,
loopSystemPrompt: loopSystemPrompt, renderLoopCard: renderLoopCard
};
if (typeof module!== 'undefined' && module.exports) module.exports = api;
return api;
})();
