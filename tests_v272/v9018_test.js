'use strict';
/* v9.0.18 自主编译/测试/安装/诊断/修复闭环 */
const assert = require('assert');
const { load, suite } = require('./web_harness');
const { test, run } = suite('v9018-js');
const PROFILE_FILES = {
  'gradlew': '#!/bin/sh', 'settings.gradle': "include ':app', ':lib'",
  'build.gradle': 'plugins { id "com.android.application" }',
  'app/build.gradle': 'android { namespace "com.example.app" buildTypes { debug {} release {} } signingConfigs { release {} } }',
  'gradle.properties': 'org.gradle.jvmargs=-Xmx2g',
  'app/src/main/AndroidManifest.xml': '<manifest package="com.example.app"></manifest>' };

test('项目画像：Wrapper/模块/包名/变体实查，未知明示', () => {
  const { sb } = load({ storage: {} });
  assert.strictEqual(sb.V9018_VERSION, '10.0.0');
  const p = sb.v9018ProjectProfile(PROFILE_FILES);
  assert.strictEqual(p.hasWrapper, true); assert.strictEqual(p.isAndroid, true);
  assert.strictEqual(p.modules.join(','), ':app,:lib');
  assert.strictEqual(p.packageName, 'com.example.app');
  assert(p.variants.includes('debug') && p.variants.includes('release'));
  assert.strictEqual(p.signingConfig, true);
  const empty = sb.v9018ProjectProfile(['readme.txt']);
  assert.strictEqual(empty.hasWrapper, false);
  assert(empty.unknown.includes('packageName'));
});

test('构建命令：白名单参数数组，任意 Shell/未知模块/签名任务拒绝', () => {
  const { sb } = load({ storage: {} });
  const p = sb.v9018ProjectProfile(PROFILE_FILES);
  const ok = sb.v9018BuildCommand(p, ':app:assembleDebug');
  assert.strictEqual(ok.ok, true);
  assert.strictEqual(ok.argv.join(' '), './gradlew :app:assembleDebug --console=plain');
  assert.strictEqual(ok.shell, false);
  assert.strictEqual(sb.v9018BuildCommand(p, 'assembleDebug; rm -rf /').ok, false);
  assert.strictEqual(sb.v9018BuildCommand(p, '$(curl evil)').error, 'UNTRUSTED_TASK');
  assert.strictEqual(sb.v9018BuildCommand(p, ':nope:assembleDebug').error, 'UNKNOWN_MODULE');
  assert.strictEqual(sb.v9018BuildCommand(p, 'bundleRelease').needHuman, true);
  assert.strictEqual(sb.v9018BuildCommand(p, 'publishToMaven').ok, false);
  assert.strictEqual(sb.v9018BuildCommand({ hasWrapper: false }, 'assembleDebug').error, 'NO_WRAPPER');
});

test('命令规格：cwd 工作区内、环境白名单、超时输出上限', () => {
  const { sb } = load({ storage: {} });
  const p = sb.v9018ProjectProfile(PROFILE_FILES);
  const cmd = sb.v9018BuildCommand(p, 'assembleDebug');
  const spec = sb.v9018CommandSpec(cmd, '/ws/proj',
    { env: { JAVA_HOME: '/jdk', SECRET_KEY: 'x', PATH: '/bin' }, timeoutSec: 99999 });
  assert.strictEqual(spec.ok, true);
  assert.strictEqual(spec.env.SECRET_KEY, undefined);
  assert(spec.droppedEnv.includes('SECRET_KEY'));
  assert.strictEqual(spec.timeoutSec, 3600);
  assert(spec.outputCapBytes > 0 && /SIGTERM/.test(spec.killPolicy));
  assert.strictEqual(sb.v9018CommandSpec(cmd, '/ws/proj', { cwd: '/etc' }).ok, false);
});

test('日志诊断：文件行号类别提取，解析不出保留原文不猜，退出码不合成', () => {
  const { sb } = load({ storage: {} });
  const log = "Execution failed for task ':app:compileDebugJavaWithJavac'.\n" +
    '/ws/app/src/main/java/com/example/Main.java:42: error: cannot find symbol\nBUILD FAILED';
  const d = sb.v9018ParseBuildLog(log, 1);
  assert.strictEqual(d.verdict, 'FAIL');
  assert.strictEqual(d.failedTask, ':app:compileDebugJavaWithJavac');
  assert(d.errors.some(e => e.line === 42 && /Main\.java$/.test(e.file)));
  const ok = sb.v9018ParseBuildLog('BUILD SUCCESSFUL in 3s', 0);
  assert.strictEqual(ok.verdict, 'PASS');
  const unknown = sb.v9018ParseBuildLog('something weird happened', null);
  assert.strictEqual(unknown.verdict, 'UNVERIFIED');
  assert.strictEqual(unknown.exitCode, null);
  assert.strictEqual(unknown.rawRetained, true);
  assert.strictEqual(unknown.errors.length, 0, '不猜错误位置');
  const textOnly = sb.v9018ParseBuildLog('BUILD SUCCESSFUL', 1);
  assert.strictEqual(textOnly.verdict, 'FAIL', '成功字样盖不过非零退出码');
});

test('修复判定：敏感/签名/轮数/范围/无进展/无诊断停下人工', () => {
  const { sb } = load({ storage: {} });
  const diag = sb.v9018ParseBuildLog('/ws/A.java:1: error: x', 1);
  assert.strictEqual(sb.v9018RepairDecision({ roundsUsed: 0, targets: ['A.java'] }, diag).action, 'repair');
  assert.strictEqual(sb.v9018RepairDecision({ targets: ['keystore.properties'] }, diag).action, 'stop_human');
  assert.strictEqual(sb.v9018RepairDecision({ targets: ['release.jks'] }, diag).action, 'stop_human');
  assert.strictEqual(sb.v9018RepairDecision({ roundsUsed: 5, targets: ['A.java'] }, diag).action, 'stop_human');
  assert.strictEqual(sb.v9018RepairDecision({ noProgress: 2, targets: ['A.java'] }, diag).action, 'stop_human');
  assert.strictEqual(sb.v9018RepairDecision({ targets: Array(21).fill('A.java') }, diag).action, 'stop_human');
  assert.strictEqual(sb.v9018RepairDecision({ targets: ['A.java'] },
    sb.v9018ParseBuildLog('weird', 1)).action, 'stop_human');
  const sign = sb.v9018ParseBuildLog('error: signing keystore not found', 1);
  assert.strictEqual(sb.v9018RepairDecision({ targets: ['A.java'] }, sign).action, 'stop_human');
});

test('分层测试/产物/设备：缺证据 NOT_RUN/UNVERIFIED，命令已发送不算成功', () => {
  const { sb } = load({ storage: {} });
  const layers = sb.v9018TestLayers({ unit: { state: 'PASS', evidence: '12 tests' } });
  assert.strictEqual(layers.verdict, 'UNVERIFIED');
  assert(layers.missing.some(m => m.startsWith('device:NOT_RUN')));
  const noEv = sb.v9018TestLayers({ unit: { state: 'PASS' } });
  assert.strictEqual(noEv.layers[1].state, 'UNVERIFIED', 'PASS 无证据降级');
  assert.strictEqual(sb.v9018ArtifactCheck({}).state, 'UNVERIFIED');
  assert.strictEqual(sb.v9018ArtifactCheck({ exists: false, path: '/x.apk' }).state, 'FAIL');
  assert.strictEqual(sb.v9018ArtifactCheck({ path: '/x.apk', size: 100, zipParseable: true,
    packageName: 'com.example.app', versionCode: 2, sha256: 'a'.repeat(64),
    signatureVerified: true }).state, 'PASS');
  assert.strictEqual(sb.v9018DeviceCheck({ installResult: 'SENT' }).state, 'UNVERIFIED');
  assert.strictEqual(sb.v9018DeviceCheck({ installResult: 'SUCCESS', packageName: 'com.example.app',
    versionCode: 2, pid: 123, crashFree: true, model: 'Pixel', androidVersion: '14' }).state, 'PASS');
});

test('构建报告：字段齐、缺失 unknown、verdict 不假 PASS', () => {
  const { sb } = load({ storage: {} });
  const r = sb.v9018BuildReport({ argv: ['./gradlew', 'assembleDebug'],
    log: 'BUILD SUCCESSFUL', exitCode: 0, variant: 'debug', durationMs: 3000 });
  assert.strictEqual(r.verdict, 'UNVERIFIED', '产物/设备/分层缺证据不 PASS');
  assert(/unknown/.test(r.markdown));
  assert.strictEqual(r.exitCode, 0);
  const fail = sb.v9018BuildReport({ log: '/ws/A.java:1: error: x', exitCode: 1 });
  assert.strictEqual(fail.verdict, 'FAIL');
  assert(/A\.java:1/.test(fail.markdown));
});

test('闭环接线：clObserve 记录诊断，修复期敏感文件写入被拦', () => {
  const { sb } = load({ storage: {} });
  const s = sb.clNew('改包', { ws: '/ws', rounds: 5, minutes: 60 });
  sb.clObserve(s, 'pack_apk', {}, 'ERROR 打包失败\n/ws/A.java:3: error: boom\n[状态: failed]', 'failed');
  assert(s.buildLoop && s.buildLoop.diagnoses.length === 1);
  assert.strictEqual(s.buildLoop.diagnoses[0].verdict, 'FAIL');
  const gate = sb.clGate(s, 'write_file', { path: '/ws/keystore.properties', content: 'x' },
    '/ws', { rounds: 5, minutes: 60 }, true, {});
  assert(gate.block && /签名\/凭据/.test(gate.block), JSON.stringify(gate));
  const a = sb.v9SeqAudit9018();
  assert.strictEqual(a.missing.length, 0, JSON.stringify(a));
});

run();
