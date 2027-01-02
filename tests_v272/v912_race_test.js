'use strict';
/* v9.1.3 阶段2：长任务竞态。真跑 chat.js 桥段（bridgeCallbacks 起至
 * 会话保存前），假定时器可控交错 + 种子随机压力。Java 侧 CallGate
 * 压力见 V912RaceAnalysisTest。真 WebView/真机不在此列（BLOCKED）。 */
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
let pass = 0;
function ok(c, m) { assert(c, m); pass++; console.log('PASS [v912race] ' + m); }

const chat = fs.readFileSync(__dirname + '/../app/web/chat.js', 'utf8');
const start = chat.indexOf('var bridgeCallbacks');
const end = chat.indexOf('// 会话自动保存/恢复');
assert(start >= 0 && end > start, 'chat.js 桥段标记存在');
const segment = chat.slice(start, end);

function makeEnv() {
  const timers = new Map(); let tid = 0, now = 0;
  const env = { calls: [], cancels: [], toasts: [], throwOnCall: false,
    throwOnCancel: false, gateAutoConfirm: true };
  function addTimer(fn, ms, interval) {
    const id = ++tid;
    timers.set(id, { fn, at: now + Math.max(0, ms || 0), interval: interval ? Math.max(1, ms) : 0 });
    return id;
  }
  const sb = {
    console, Promise, Math, Date, JSON, Object, Array, String, Number, Error,
    setTimeout: (fn, ms) => addTimer(fn, ms, false),
    setInterval: (fn, ms) => addTimer(fn, ms, true),
    clearTimeout: id => timers.delete(id),
    clearInterval: id => timers.delete(id),
    seq: 0, manualBusy: 0, unpackInFlight: 0, stopGateBlocked: false,
    stopGateGen: 0, stopGatePolling: false, stopGatePollGen: -1, stopGateTimer: null,
    wsPath: '/ws', agentRun: null, termCallId: '',
    $: () => ({ style: {} }),
    document: { querySelectorAll: () => [] },
    confirm: () => true,
    toast: m => env.toasts.push(String(m)),
    agentBusyNow: () => false, termBusyNow: () => false,
    pumpQueue: () => { env.pumped = (env.pumped || 0) + 1; },
    toolTimeoutSec: () => 60,
    B: {
      flightLogJs() {},
      callAsyncMode(id, method, args, kind) {
        if (env.throwOnCall) throw new Error('mock bridge down');
        env.calls.push({ id, method, args: JSON.parse(args), kind });
        if (method === 'killConfirmStatus' && env.gateAutoConfirm)
          queueMicrotask(() => sb.window.__bridgeCallback(id, 'CONFIRMED mock'));
      },
      cancelCall(id) {
        if (env.throwOnCancel) throw new Error('mock cancel down');
        env.cancels.push(id);
      },
    },
  };
  sb.window = sb;
  vm.createContext(sb);
  vm.runInContext(segment, sb);
  env.sb = sb;
  env.timerCount = () => timers.size;
  env.advance = ms => {
    const target = now + ms;
    for (;;) {
      let best = null, bestId = null;
      for (const [id, t] of timers) if (t.at <= target && (!best || t.at < best.at)) { best = t; bestId = id; }
      if (!best) break;
      now = best.at;
      if (best.interval) best.at = now + best.interval; else timers.delete(bestId);
      best.fn();
    }
    now = target;
  };
  env.residual = () => ({
    callbacks: Object.keys(sb.bridgeCallbacks).length,
    cancels: Object.keys(sb.bridgeCancels).length,
    timers: timers.size, manualBusy: sb.manualBusy,
  });
  env.assertZero = label => {
    const r = env.residual();
    assert(r.callbacks === 0 && r.cancels === 0 && r.timers === 0 && r.manualBusy === 0,
      label + ' 残留归零 ' + JSON.stringify(r));
  };
  return env;
}
const flush = async () => { await Promise.resolve(); await Promise.resolve(); };
function track(p) { const t = { n: 0, v: null }; p.then(v => { t.n++; t.v = v; }); return t; }

(async () => {
  // 1 成功 + 重复回调 + 未知 id
  {
    const e = makeEnv(), sb = e.sb;
    const t = track(sb.bridgeCall('readFile', ['/a'], null, { timeoutSec: 5 }));
    const id = e.calls[0].id;
    sb.window.__bridgeCallback(id, 'OK1');
    sb.window.__bridgeCallback(id, 'OK2-duplicate');
    sb.window.__bridgeCallback('bc_unknown_x', 'OK3');
    await flush();
    ok(t.n === 1 && t.v === 'OK1', '成功终态唯一，重复/未知回调丢弃');
    ok(sb.__bridgeDiag && sb.__bridgeDiag.lateCallback === 1 &&
       sb.__bridgeDiag.unknownCallback === 1, '迟到/未知回调有诊断计数 ' +
       JSON.stringify(sb.__bridgeDiag));
    e.assertZero('成功路径'); ok(true, '成功路径残留归零');
  }
  // 2 迟到 UNCONFIRMED_STOP 不得复活闸门（真 bug 回归）
  {
    const e = makeEnv(), sb = e.sb;
    const t = track(sb.bridgeCall('readFile', ['/a'], null, { timeoutSec: 5 }));
    const id = e.calls[0].id;
    sb.window.__bridgeCallback(id, 'OK');
    await flush();
    const gen = sb.stopGateGen;
    sb.window.__bridgeCallback(id, 'late\n[[UNCONFIRMED_STOP]] x');
    sb.window.__bridgeCallback('bc_unknown_y', '[[UNCONFIRMED_STOP]] x');
    await flush();
    ok(t.v === 'OK' && sb.stopGateGen === gen && !sb.stopGateBlocked,
      '终态后迟到未确认标记不复活闸门');
    e.assertZero('迟到标记'); ok(true, '迟到标记残留归零');
  }
  // 3 取消先行、完成迟到；重复取消安全
  {
    const e = makeEnv(), sb = e.sb;
    const run = { pendingBridge: {} };
    const t = track(sb.bridgeCall('writeFile', ['/a', 'x'], run,
      { timeoutSec: 60, graceSec: 0.01 }));
    const id = e.calls[0].id;
    sb.cancelBridgeByOwner(run, 'user-stop');
    sb.cancelBridgeByOwner(run, 'user-stop');
    ok(e.cancels.filter(x => x === id).length === 1, '重复取消只向 Java 发一次');
    e.advance(20); await flush(); // 宽限到，未确认 -> 闸门（mock 自动 CONFIRMED 放行）
    ok(t.n === 1 && /取消未确认/.test(t.v), '取消宽限收尾且明示未确认: ' + t.v);
    sb.window.__bridgeCallback(id, 'OK-late');
    await flush();
    ok(t.n === 1, '取消终态后迟到完成不复活');
    e.assertZero('取消路径'); ok(true, '取消路径残留归零（含 owner 索引）');
    ok(Object.keys(run.pendingBridge).length === 0 && !run.currentCallId,
      'owner pending/currentCallId 已清');
  }
  // 4 超时与完成同时：先回调胜；先超时宽限胜
  {
    const e = makeEnv(), sb = e.sb;
    const t1 = track(sb.bridgeCall('readFile', ['/a'], null,
      { timeoutSec: 0.01, graceSec: 0.01 }));
    sb.window.__bridgeCallback(e.calls[0].id, 'OK-fast');
    e.advance(100); await flush();
    ok(t1.v === 'OK-fast', '超时前完成获胜，超时定时器已清');
    const t2 = track(sb.bridgeCall('readFile', ['/b'], null,
      { timeoutSec: 0.01, graceSec: 0.01 }));
    const id2 = e.calls[1].id;
    e.advance(30); await flush();
    ok(/超时未确认/.test(t2.v), '超时宽限收尾明示: ' + t2.v);
    sb.window.__bridgeCallback(id2, 'OK-late');
    await flush(); ok(t2.n === 1, '超时终态后迟到回调丢弃');
    e.assertZero('超时路径'); ok(true, '超时路径残留归零');
  }
  // 5 取消后超时再到：grace 定时器不得泄漏（真 bug 回归）
  {
    const e = makeEnv(), sb = e.sb;
    const run = { pendingBridge: {} };
    const t = track(sb.bridgeCall('writeFile', ['/a', 'x'], run,
      { timeoutSec: 0.02, graceSec: 0.05 }));
    sb.cancelBridgeByOwner(run, 'user-stop'); // grace 50ms
    e.advance(25); // 超时 20ms 触发（旧版覆盖 graceTimer 泄漏取消定时器）
    e.advance(100); await flush();
    ok(t.n === 1, '取消+超时竞态终态唯一');
    e.assertZero('取消后超时'); ok(true, '取消后超时无定时器残留');
  }
  // 6 cancelCall 抛错不得挂死（真 bug 回归）
  {
    const e = makeEnv(), sb = e.sb;
    e.throwOnCancel = true;
    const run = { pendingBridge: {} };
    const t = track(sb.bridgeCall('writeFile', ['/a', 'x'], run,
      { timeoutSec: 60, graceSec: 0.01 }));
    sb.cancelBridgeByOwner(run, 'user-stop');
    e.advance(30); await flush();
    ok(t.n === 1 && /取消未确认/.test(t.v), 'cancelCall 抛错仍宽限收尾不挂死');
    const t2 = track(sb.bridgeCall('readFile', ['/b'], null,
      { timeoutSec: 0.01, graceSec: 0.01 }));
    e.advance(50); await flush();
    ok(t2.n === 1 && /超时/.test(t2.v), '超时路径 cancelCall 抛错仍收尾');
    e.assertZero('cancel 抛错'); ok(true, 'cancel 抛错残留归零');
  }
  // 7 callAsync 同步抛错：清理 + 向 Java 请求取消已登记调用
  {
    const e = makeEnv(), sb = e.sb;
    e.throwOnCall = true;
    const t = track(sb.bridgeCall('readFile', ['/a'], null, { timeoutSec: 5 }));
    await flush();
    ok(/桥调用失败/.test(t.v), '同步抛错明示失败');
    ok(e.cancels.length === 1, '同步抛错后向 Java 发取消清理登记');
    e.assertZero('同步抛错'); ok(true, '同步抛错残留归零');
  }
  // 8 owner 隔离：取消 term 不误伤 run/ui
  {
    const e = makeEnv(), sb = e.sb;
    const run = { pendingBridge: {} };
    const a = track(sb.bridgeCall('runShellTimeout', ['x', false, 5], 'term',
      { timeoutSec: 60, graceSec: 0.01 }));
    const b = track(sb.bridgeCall('readFile', ['/a'], run, { timeoutSec: 60 }));
    const c = track(sb.bridgeCall('readFile', ['/b'], null, { timeoutSec: 60 }));
    sb.cancelBridgeByOwner('term', 'user-stop');
    e.advance(30); await flush();
    ok(a.n === 1 && b.n === 0 && c.n === 0, '按 owner 取消不误伤其他任务');
    sb.window.__bridgeCallback(e.calls[1].id, 'OKb');
    sb.window.__bridgeCallback(e.calls[2].id, 'OKc');
    await flush();
    ok(b.v === 'OKb' && c.v === 'OKc', '未取消任务正常完成');
    e.assertZero('owner 隔离'); ok(true, 'owner 隔离残留归零');
  }
  // 9 页面销毁：全部请求取消，迟到回调丢弃
  {
    const e = makeEnv(), sb = e.sb;
    const a = track(sb.bridgeCall('readFile', ['/a'], null,
      { timeoutSec: 60, graceSec: 0.01 }));
    const b = track(sb.bridgeCall('readFile', ['/b'], 'term',
      { timeoutSec: 60, graceSec: 0.01 }));
    ok(typeof sb.cancelAllBridgeCalls === 'function', '有页面销毁全取消入口');
    sb.cancelAllBridgeCalls('page-destroy');
    e.advance(30); await flush();
    ok(a.n === 1 && b.n === 1, '页面销毁全部收尾');
    e.assertZero('页面销毁'); ok(true, '页面销毁残留归零');
  }
  // 10 状态机终态分类
  {
    const e = makeEnv(), sb = e.sb;
    track(sb.bridgeCall('readFile', ['/a'], null, { timeoutSec: 60 }));
    const entry = sb.bridgeCancels[e.calls[0].id];
    ok(entry.state === 'RUNNING', '派发后状态 RUNNING，实际 ' + entry.state);
    sb.window.__bridgeCallback(e.calls[0].id, 'ERROR: 已取消');
    ok(entry.state === 'CANCELLED', '取消结果终态 CANCELLED，实际 ' + entry.state);
    e.assertZero('状态机'); ok(true, '状态机残留归零');
  }
  // 11 种子随机交错压力 >=500 + 50 次停止/重启循环
  {
    const e = makeEnv(), sb = e.sb;
    let seed = 20270101;
    const rnd = () => (seed = (seed * 1103515245 + 12345) & 0x7fffffff) / 0x7fffffff;
    let created = 0, settledOnce = 0;
    const trackers = [];
    for (let round = 0; round < 600; round++) {
      const run = { pendingBridge: {} };
      const owners = [run, 'term', null, 'unpack'];
      const n = 1 + Math.floor(rnd() * 3), ids = [];
      for (let i = 0; i < n; i++) {
        const owner = owners[Math.floor(rnd() * owners.length)];
        const method = owner === 'term' ? 'runShellTimeout'
          : (rnd() < 0.4 ? 'writeFile' : 'readFile');
        const args = method === 'runShellTimeout' ? ['x', false, 5]
          : method === 'writeFile' ? ['/a', 'x'] : ['/a'];
        const t = track(sb.bridgeCall(method, args, owner,
          { timeoutSec: 0.005 + rnd() * 0.02, graceSec: 0.005 }));
        trackers.push(t); created++;
        ids.push(e.calls[e.calls.length - 1].id);
      }
      const ops = 2 + Math.floor(rnd() * 5);
      for (let i = 0; i < ops; i++) {
        const id = ids[Math.floor(rnd() * ids.length)], r = rnd();
        if (r < 0.35) sb.window.__bridgeCallback(id, rnd() < 0.5 ? 'OK' : 'ERROR: boom');
        else if (r < 0.55) sb.cancelBridgeByOwner(owners[Math.floor(rnd() * owners.length)], 'stress');
        else if (r < 0.7) sb.window.__bridgeCallback(id, 'ERROR: 已取消');
        else if (r < 0.85) e.advance(Math.floor(rnd() * 30));
        else sb.window.__bridgeCallback('bc_unknown_' + round, 'OK');
      }
      e.advance(200); await flush();
      e.assertZero('压力轮 ' + round);
    }
    for (const t of trackers) { assert(t.n === 1, '每调用终态恰一次，实际 ' + t.n); settledOnce++; }
    ok(created >= 500 && settledOnce === created,
      '随机交错压力 ' + created + ' 调用终态唯一');
    let cycles = 0;
    for (let i = 0; i < 50; i++) {
      const run = { pendingBridge: {} };
      const t = track(sb.bridgeCall('writeFile', ['/a', 'x'], run,
        { timeoutSec: 60, graceSec: 0.005 }));
      const id = e.calls[e.calls.length - 1].id;
      sb.cancelBridgeByOwner(run, 'stop-cycle');
      e.advance(20); await flush();
      assert(t.n === 1, '停止周期收尾');
      sb.window.__bridgeCallback(id, 'OK-late'); // 迟到不复活
      const run2 = { pendingBridge: {} };
      const t2 = track(sb.bridgeCall('readFile', ['/a'], run2, { timeoutSec: 60 }));
      sb.window.__bridgeCallback(e.calls[e.calls.length - 1].id, 'OK-restart');
      await flush();
      assert(t2.v === 'OK-restart', '重启后新任务正常');
      e.assertZero('停止/重启 ' + i);
      cycles++;
    }
    ok(cycles === 50, '50 次停止/重启循环残留归零');
    console.log('STRESS created=' + created + ' diag=' + JSON.stringify(sb.__bridgeDiag) +
      ' residual=' + JSON.stringify(e.residual()));
  }
  console.log('V912RACE_PASS ' + pass);
})().catch(err => { console.error('FAIL [v912race] ' + (err && err.stack || err)); process.exit(1); });
