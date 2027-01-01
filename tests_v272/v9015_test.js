'use strict';
/* v9.0.15 Java 文件级备份：前端只留索引、正文不进 localStorage、
 * 备份失败 fail-closed、重启从 Java 查询回滚、legacy 明示。 */
const assert = require('assert'), fs = require('fs'), vm = require('vm');
let store = {};
let bridgeLog = [];
let javaRecs = {}; // txId -> [line]
function recLine(task, tx, path, exists, state, postHash) {
  return ['0', task, tx, exists ? 'file' : 'absent', path, exists ? '1' : '0',
    exists ? '5' : '0', exists ? 'a'.repeat(64) : '', '1700000000000', state,
    postHash ? '1' : '0', postHash || '', 'write_file', ''].join('\t');
}
const sb = { console, Date, Math, JSON, Promise, setTimeout, wsPath: '/ws',
  localStorage: { getItem: k => store[k] || null,
    setItem: (k, v) => store[k] = v, removeItem: k => delete store[k] },
  toast: () => {}, confirm: () => true,
  v9SeqToolGate: () => ({ allow: true }),
  v9SeqGet: () => null, v9SeqPut: () => {},
  bridgeTextTruncated: () => false,
  bridgeCall: (m, args) => { bridgeLog.push(m);
    if (m === 'backupCapture') {
      const [task, tx, path] = args;
      if (path.indexOf('fail') >= 0) return Promise.resolve('ERROR: 空间不足');
      const line = recLine(task, tx, path, path.indexOf('new') < 0, 'backed_up', '');
      (javaRecs[tx] = javaRecs[tx] || []).push(line);
      return Promise.resolve('OK\t' + line);
    }
    if (m === 'backupMark') {
      const [task, tx, path, state] = args;
      return Promise.resolve('OK\t' + recLine(task, tx, path, true, state, 'b'.repeat(64)));
    }
    if (m === 'backupList') {
      return Promise.resolve(Object.values(javaRecs).flat().join('\n'));
    }
    if (m === 'backupRollback') return Promise.resolve('已回滚 /ws/a.txt ✓');
    if (m === 'readFile') return Promise.resolve('hello');
    return Promise.resolve('OK');
  } };
vm.createContext(sb);
['v900.js','v901.js','v902.js','v903.js','v904.js','v905.js','v906.js','v907.js','v908.js','v909.js','v9015.js'].forEach(f =>
  vm.runInContext(fs.readFileSync(__dirname + '/../app/web/' + f, 'utf8'), sb));
let n = 0; const ok = (c, m) => { assert(c, m); n++; };

(async () => {
  ok(sb.V9015_VERSION === '9.0.15', 'version');
  let run = { v9taskId: 't1' };
  let r = await sb.v9SeqToolPre(run,
    { name: 'write_file', args: { path: '/ws/a.txt' } });
  ok(r === null, '备份成功放行');
  ok(bridgeLog.includes('backupCapture'), '走 Java backupCapture');
  ok(run.v9backups[0].backupRef === 'java' && !run.v9backups[0].content,
    '索引无正文');
  ok(run.v9backups[0].sha256.length === 64, '索引带真实 SHA-256');
  ok(!/hello/.test(store.apkstudio_v9_backups || ''), 'localStorage 无正文');
  ok(JSON.parse(store.apkstudio_v9_backups)[0].content === null,
    '落盘索引 content=null');

  await sb.v9SeqToolPost(run, { name: 'write_file', args: { path: '/ws/a.txt' } },
    '[状态: verified] ok');
  ok(run.v9backups[0].state === 'committed' &&
     run.v9backups[0].postHash === 'b'.repeat(64), '写后 Java 登记 postHash');

  /* 备份失败 fail-closed */
  let run2 = { v9taskId: 't2' };
  r = await sb.v9SeqToolPre(run2,
    { name: 'write_file', args: { path: '/ws/fail.txt' } });
  ok(/^ERROR:/.test(r) && /禁止写入/.test(r), '备份失败禁止写入');

  /* 删除不存在拒绝 */
  let run3 = { v9taskId: 't3' };
  r = await sb.v9SeqToolPre(run3,
    { name: 'delete_file', args: { path: '/ws/new.txt' } });
  ok(/^ERROR:/.test(r), '删除不存在拒绝');

  /* 重启：索引丢失，从 Java 查询回滚 */
  let run4 = { v9taskId: 't1' };
  let msg = await sb.v9SeqRollback(run4);
  ok(/已回滚/.test(msg) && bridgeLog.includes('backupList') &&
     bridgeLog.includes('backupRollback'), '重启从 Java 查询并回滚: ' + msg);

  /* legacy 正文记录明示 */
  store.apkstudio_v9_backups = JSON.stringify([{ txId: 'old', taskId: 't9',
    path: '/ws/a.txt', exists: true, content: 'hello',
    hash: sb.v9SeqHash('hello'), state: 'committed',
    postHash: sb.v9SeqHash('hello') }]);
  let run5 = { v9taskId: 't9' };
  msg = await sb.v9SeqRollback(run5);
  ok(/legacy/.test(msg), 'legacy 回滚明示: ' + msg);

  console.log('V9015_PASS ' + n);
})().catch(e => { console.error(e); process.exit(1); });
