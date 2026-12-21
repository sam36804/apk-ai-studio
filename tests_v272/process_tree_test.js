#!/usr/bin/env node
/* v2.7.2 第2步桌面模拟：长命令停止后进程树全灭 + 已输出不丢，循环 20 次。
 * 方法与生产同构（setsid 进程组 + kill -9 进程组），但这是桌面 Linux 模拟：
 * 真机 su 杀 root 子进程、Android /proc 权限、setsid 可用性桌面验不了。
 */
'use strict';
const { spawn } = require('child_process');
const fs = require('fs');
const sleep = ms => new Promise(r => setTimeout(r, ms));
function alive(pid) {
  try {
    const st = fs.readFileSync('/proc/' + pid + '/stat', 'utf8');
    const rp = st.lastIndexOf(')');
    return rp >= 0 && st.charAt(rp + 2) !== 'Z' && st.charAt(rp + 2) !== 'X';
  } catch (e) { return false; }
}
async function one(i) {
  const child = spawn('sh', ['-c',
    'echo out-' + i + '; sleep 30 & echo child:$!; echo err-' + i + ' >&2; wait'],
    { detached: true }); // setsid：自成进程组，pgid=pid
  let out = '', err = '';
  child.stdout.on('data', d => { out += d; });
  child.stderr.on('data', d => { err += d; });
  const t0 = Date.now();
  while (!/child:\d+/.test(out) && Date.now() - t0 < 3000) await sleep(10);
  const m = out.match(/child:(\d+)/);
  if (!m) throw new Error('第' + i + '次子进程未启动 out=' + out);
  const childPid = parseInt(m[1], 10);
  if (!alive(childPid)) throw new Error('第' + i + '次子进程启动即死');
  process.kill(-child.pid, 'SIGKILL'); // 杀整个进程组（生产 killProcessTree 同理）
  const exited = await Promise.race([
    new Promise(r => child.on('exit', () => r(true))),
    sleep(3000).then(() => false)]);
  if (!exited) throw new Error('第' + i + '次主进程未退出');
  const deadline = Date.now() + 3000;
  while (alive(childPid) && Date.now() < deadline) await sleep(20);
  if (alive(childPid)) throw new Error('第' + i + '次子进程未灭 pid=' + childPid);
  await sleep(20); // 等管道已输出读完
  if (out.indexOf('out-' + i) < 0 || err.indexOf('err-' + i) < 0)
    throw new Error('第' + i + '次已输出丢失 out=' + JSON.stringify(out) +
      ' err=' + JSON.stringify(err));
}
(async () => {
  try {
    for (let i = 0; i < 20; i++) await one(i);
    console.log('PASS [step2-proc] 20 次长命令停止模拟：进程组全灭、已输出(stdout+stderr)不为空');
    console.log('step2-proc: 1 pass / 0 fail（桌面模拟，真机 su 杀树未验）');
  } catch (e) {
    console.log('FAIL [step2-proc] ' + (e && e.message || e));
    process.exit(1);
  }
})();
