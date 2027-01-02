/* v9.1.3 阶段0/1 专项：版本一致、桥清单口径、dispatch 登记完整、
 * JS 调用名全部有 Java 落点、无错位注解。反射真跑见
 * V912BridgeCompatTest.java；真 WebView 需真机，本地 BLOCKED。 */
const fs = require('fs');
const assert = require('assert');
let pass = 0;
function ok(c, m) { assert(c, m); pass++; console.log('PASS [v912] ' + m); }
const root = __dirname + '/..';
const srcDir = root + '/app/src/com/lvmancang/apkaistudio/';
const bs = fs.readFileSync(root + '/build.sh', 'utf8');
ok(bs.includes('VERSION_NAME:-10.0.0') && bs.includes('VERSION_CODE:-186'),
   'build.sh 版本 9.1.4/code180');
const core = fs.readFileSync(root + '/app/web/core.js', 'utf8');
ok(core.includes("APP_VERSION='10.0.0'"), 'APP_VERSION 9.1.4');
for (const f of ['BuildLoop.java', 'Integration.java'])
  ok(fs.readFileSync(srcDir + f, 'utf8').includes('VERSION = "10.0.0"'),
     f + ' VERSION 9.1.4');

const chain = ['Bridge','BridgeMiscUpdate','BridgeAnalysis','BridgeDexTools',
 'BridgeSnapshot','BridgeInstall','BridgeManifestDexEdit','BridgeShellSandbox',
 'BridgeBundle','BridgeCapture','BridgePlugin','BridgeSearchFiles','BridgePack',
 'BridgeWorkspaceFiles','BridgeWorkspaceOpen','BridgeDevice','BridgeMcpHttp',
 'BridgeCore'];
let all = '';
for (const c of chain) all += fs.readFileSync(srcDir + c + '.java', 'utf8') + '\n';
const annPublic = [...all.matchAll(
  /@JavascriptInterface\s*\n\s*public\s+[\w<>\[\].]+\s+(\w+)\s*\(/g)]
  .map(m => m[1]);
ok(annPublic.length === 139, 'JS 暴露签名 139，实际 ' + annPublic.length);
ok(new Set(annPublic).size === 138, 'JS 暴露唯一名 138');
// 错位注解：注解行后跳过注释/空行须是 public 方法
let stray = 0;
for (const c of chain) {
  const lines = fs.readFileSync(srcDir + c + '.java', 'utf8').split('\n');
  lines.forEach((line, i) => {
    if (line.trim() !== '@JavascriptInterface') return;
    let j = i + 1;
    while (j < lines.length && (!lines[j].trim() ||
        /^\s*(\/\*|\*|\/\/)/.test(lines[j]))) j++;
    if (!/^\s*public\s/.test(lines[j] || '')) stray++;
  });
}
ok(stray === 0, '无错位 @JavascriptInterface，实际 ' + stray);

// dispatch：handled 与 KNOWN 必须相等（backup* 漏登记回归）
const bridge = fs.readFileSync(srcDir + 'Bridge.java', 'utf8');
const handled = new Set([...bridge.matchAll(/"(\w+)"\.equals\(m\)/g)]
  .map(m => m[1]));
const disp = fs.readFileSync(srcDir + 'BridgeDispatch.java', 'utf8');
const known = new Set([...disp.split('KNOWN')[1].split('));')[0]
  .matchAll(/"(\w+)"/g)].map(m => m[1]));
ok([...handled].every(n => known.has(n)),
   'dispatch handled 全部登记 KNOWN，漏=' +
   [...handled].filter(n => !known.has(n)).join(','));
ok([...known].every(n => handled.has(n)),
   'dispatch KNOWN 无幽灵登记，多=' +
   [...known].filter(n => !handled.has(n)).join(','));

// JS 调用名落点：bridgeCall 字面量须在 KNOWN；B. 直调须在暴露集
const webDir = root + '/app/web/';
let direct = new Set(), calls = new Set();
for (const f of fs.readdirSync(webDir).filter(f => f.endsWith('.js'))) {
  const t = fs.readFileSync(webDir + f, 'utf8');
  for (const m of t.matchAll(/\bB\.(\w+)/g)) direct.add(m[1]);
  for (const m of t.matchAll(/bridgeCall\('(\w+)'/g)) calls.add(m[1]);
}
ok([...calls].every(n => known.has(n)),
   'JS bridgeCall 全部有 dispatch 落点，缺=' +
   [...calls].filter(n => !known.has(n)).join(','));
ok([...direct].every(n => annPublic.includes(n)),
   'JS B. 直调全部已暴露，缺=' +
   [...direct].filter(n => !annPublic.includes(n)).join(','));
ok(!fs.readFileSync(webDir + 'v903.js', 'utf8')
     .includes("bridgeCall('deleteFile'"),
   'v903 回滚不再调不存在的 deleteFile');

// 清单文件口径（9.1.4 补齐 releases 交付，缺件明示 FAIL 不堆栈崩溃）
function readManifest(rel) {
  const p = root + rel;
  if (!fs.existsSync(p)) throw new Error('FAIL 交付缺件: ' + rel
    + ' 不存在（重跑 python3 tools/bridge_manifest.py 生成后随包交付）');
  return JSON.parse(fs.readFileSync(p, 'utf8'));
}
const manifest = readManifest('/releases/9.1.4/bridge_api_manifest.json');
ok(readManifest('/releases/9.1.3/bridge_api_manifest.json').methods.length === 139,
   'releases/9.1.3 清单随包补齐 139');
ok(manifest.methods.length === 139, '清单 methods 139');
ok(manifest.counts.jsExposedUniqueNames === 138, '清单唯一名 138');
ok(manifest.counts.strayAnnotations === 0, '清单错位注解 0');
ok(manifest.dispatch.handledNotKnown.length === 0, '清单 handledNotKnown 空');
ok(manifest.dispatch.bridgeCallJsNotKnown.length === 0,
   '清单 bridgeCallJsNotKnown 空');
ok(manifest.dispatch.directJsNotExposed.length === 0,
   '清单 directJsNotExposed 空');
ok(manifest.inheritanceChain.length === 18, '清单继承链 18 层');
for (const m of manifest.methods)
  assert(m.jsName && m.declaringClass && m.returnType &&
         Array.isArray(m.parameterTypes) && m.annotation && m.category,
         '清单条目字段齐全 ' + JSON.stringify(m));
ok(true, '清单条目字段齐全（名/声明类/返回/参数/注解/类别）');
console.log('V912_PASS ' + pass + ' bridgeMethods=' + annPublic.length +
            ' dispatchKnown=' + known.size);
