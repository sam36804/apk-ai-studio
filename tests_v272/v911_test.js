/* v9.1.1 拆巨石专项：纯重构，行为零变化。
 * 验：MainActivity 行数压到 2000 内、桥 @JavascriptInterface 方法清单
 * 与拆分前基线（139 个签名条目，含重载）一致、版本 9.1.1、职责文件齐全。 */
const fs = require('fs');
const assert = require('assert');
const dir = __dirname + '/../app/src/com/lvmancang/apkaistudio/';
const main = fs.readFileSync(dir + 'MainActivity.java', 'utf8');
const mainLines = main.split('\n').length;
assert(mainLines < 2000, 'MainActivity 行数须 <2000，实际 ' + mainLines);
assert(main.includes('class MainActivity extends ActivityProcessBase'), 'MainActivity 继承进程层');
assert(main.includes('new Bridge(this)'), '桥构造传 host');
const parts = ['ActivityProcessBase','BridgeCore','BridgeMcpHttp','BridgeDevice',
 'BridgeWorkspaceOpen','BridgeWorkspaceFiles','BridgePack','BridgeSearchFiles',
 'BridgePlugin','BridgeCapture','BridgeBundle','BridgeShellSandbox',
 'BridgeManifestDexEdit','BridgeInstall','BridgeSnapshot','BridgeDexTools',
 'BridgeAnalysis','BridgeMiscUpdate','Bridge'];
let all = '';
for (const p of parts) {
  const t = fs.readFileSync(dir + p + '.java', 'utf8');
  assert(t.length > 1000, p + ' 非空');
  all += t + '\n';
}
const names = [...all.matchAll(/@JavascriptInterface\s*\n\s*public\s+[\w<>\[\].]+\s+(\w+)\s*\(/g)]
  .map(m => m[1]).sort();
assert.strictEqual(names.length, 139, 'JS 桥方法条目数须与拆分前一致 139，实际 ' + names.length);
for (const n of ['callAsync','packApk','captureExecute','installApk','snapshotRollback',
                 'dexReplace','mcpRemoteSave','lsposedPluginSave','httpPost','taskOp'])
  assert(names.includes(n), '桥方法缺失 ' + n);
const core = fs.readFileSync(__dirname + '/../app/web/core.js', 'utf8');
assert(core.includes("APP_VERSION='10.0.0'"), 'APP_VERSION 9.1.3');
const bs = fs.readFileSync(__dirname + '/../build.sh', 'utf8');
assert(bs.includes('VERSION_NAME:-10.0.0') && bs.includes('VERSION_CODE:-186'), 'build.sh 版本');
console.log('V911_PASS 6 MainActivityLines=' + mainLines + ' bridgeMethods=' + names.length);
