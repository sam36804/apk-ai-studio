'use strict';
/* TaskStore 的内存替身：Android SQLite 在 Node 里不可用。文件指纹读真实文件，
 * 判定规则与 TaskRules.decide 一致（规则本身由 V780TaskRulesTest 覆盖）。 */
const fs = require('fs');
const crypto = require('crypto');
const sha = x => crypto.createHash('sha256').update(x).digest('hex');
const fp = p => !fs.existsSync(p) ? 'absent' : fs.statSync(p).isFile() ? sha(fs.readFileSync(p)) : '';
const ACTIVE = ['RUNNING', 'WAITING_MODEL', 'WAITING_TOOL', 'RECOVERING'];

module.exports = function create(state) {
  const db = state || { tasks: {}, steps: {}, ck: {}, journal: [], calls: {}, artifacts: [] };
  const log = (id, event, detail) => db.journal.push({ task_id: id, at: Date.now(), event, detail: detail || '' });
  const ops = {
    journal(a) { log(a.id, a.event, a.detail); },
    create(a) { db.tasks[a.id] = Object.assign({ status: 'DRAFT', current_step: '', error: '', report: '', created_at: Date.now(), updated_at: Date.now() }, a); log(a.id, 'TASK_CREATED'); },
    move(a) { const t = db.tasks[a.id]; if (t.status === a.status) return; log(a.id, 'STATUS', t.status + ' -> ' + a.status + (a.reason ? '：' + a.reason : '')); t.status = a.status; if (a.status === 'FAILED') t.error = a.reason; },
    update(a) { Object.assign(db.tasks[a.id], a); },
    steps(a) { db.steps[a.id] = a.steps; },
    checkpoint(a) { (db.ck[a.id] = db.ck[a.id] || []).push({ boundary: a.boundary, at: Date.now(), data: JSON.parse(JSON.stringify(a.data)) }); },
    lastCheckpoint(a) { const l = db.ck[a.id] || []; return l.length ? l[l.length - 1] : null; },
    toolBegin(a) {
      const key = a.id + a.callId; if (db.calls[key]) throw new Error('重复登记');
      const t = a.target || ''; let exp = '';
      if (a.deletes) exp = 'absent'; else if (a.text !== undefined) exp = sha(a.text); else if (a.source) exp = fp(a.source);
      else if (a.old !== undefined && fs.existsSync(t)) exp = sha(fs.readFileSync(t, 'utf8').split(a.old).join(a.new));
      let before = t && fp(t); if (a.multi && before === exp) before = exp = '';
      db.calls[key] = { name: a.name, readOnly: a.readOnly, target: t, before, exp, status: 'RUNNING', result: '' };
      log(a.id, 'TOOL_STARTED', a.name);
    },
    toolEnd(a) { const c = db.calls[a.id + a.callId]; c.status = a.ok ? 'SUCCEEDED' : 'FAILED'; c.result = a.result; if (a.ok && c.target) c.exp = fp(c.target); log(a.id, a.ok ? 'TOOL_COMPLETED' : 'TOOL_FAILED', c.name); },
    toolDecide(a) {
      const c = db.calls[a.id + a.callId]; if (!c) return { action: 'NOT_STARTED' };
      const now = c.target ? fp(c.target) : '', fin = c.status !== 'RUNNING', exp = c.status === 'FAILED' ? '' : c.exp;
      const action = fin ? (!exp || exp === now ? 'REUSE' : 'VERIFY') : c.readOnly ? 'RERUN' : !now ? 'VERIFY'
        : exp && exp === now ? 'REUSE' : c.before && c.before === now ? 'RERUN' : 'VERIFY';
      log(a.id, 'RECOVERY_DECISION', c.name + '：' + action);
      return { action, name: c.name, target: c.target, finished: fin, result: c.result };
    },
    artifact(a) { db.artifacts.push({ task_id: a.id, path: a.path, sha: fp(a.path) }); },
    interrupted() { return Object.values(db.tasks).filter(t => ACTIVE.includes(t.status)).map(t => { ops.move({ id: t.id, status: 'RECOVERING', reason: '上次运行被中断' }); return t; }); },
    list() { return Object.values(db.tasks).map(t => Object.assign({ steps_total: (db.steps[t.id] || []).length, steps_done: (db.steps[t.id] || []).filter(s => s.status === 'done').length }, t)); },
    export(a) { return { task: db.tasks[a.id], steps: db.steps[a.id] || [], journal: db.journal.filter(j => j.task_id === a.id), artifacts: db.artifacts.filter(x => x.task_id === a.id) }; },
    delete(a) { delete db.tasks[a.id]; }, prune() { return 0; },
  };
  return { db, taskOp(op, args) {
    try { const r = ops[op](JSON.parse(args)); return JSON.stringify({ ok: true, data: r === undefined ? '' : JSON.stringify(r) }); }
    catch (e) { return JSON.stringify({ ok: false, error: e.message }); }
  } };
};
