'use strict';
/* TaskStore 的内存替身：Android SQLite 在 Node 里不可用。文件指纹读真实文件，
 * 判定规则与 TaskRules.decide 一致（规则本身由 V780TaskRulesTest 覆盖）。 */
const fs = require('fs');
const crypto = require('crypto');
const sha = x => crypto.createHash('sha256').update(x).digest('hex');
const fp = p => !fs.existsSync(p) ? 'absent' : fs.statSync(p).isFile() ? sha(fs.readFileSync(p)) : '';
const ACTIVE = ['RUNNING', 'WAITING_MODEL', 'WAITING_TOOL', 'RECOVERING', 'VERIFYING'];
const NEXT = {
  DRAFT: ['PLANNED','RUNNING','PAUSED','FAILED','CANCELLED','NEEDS_RECOVERY'],
  PLANNED: ['RUNNING','PAUSED','FAILED','CANCELLED','NEEDS_RECOVERY'],
  RUNNING: ['PAUSED','FAILED','CANCELLED','WAITING_MODEL','WAITING_TOOL','RECOVERING','VERIFYING','PARTIAL','UNVERIFIED','NEEDS_RECOVERY'],
  WAITING_MODEL: ['PAUSED','FAILED','CANCELLED','RUNNING','WAITING_TOOL','RECOVERING','VERIFYING','PARTIAL','UNVERIFIED','NEEDS_RECOVERY'],
  WAITING_TOOL: ['PAUSED','FAILED','CANCELLED','RUNNING','WAITING_MODEL','RECOVERING','VERIFYING','PARTIAL','UNVERIFIED','NEEDS_RECOVERY'],
  PAUSED: ['FAILED','CANCELLED','RECOVERING','RUNNING','VERIFYING','PARTIAL','UNVERIFIED','NEEDS_RECOVERY'],
  RECOVERING: ['PAUSED','FAILED','CANCELLED','RUNNING','WAITING_MODEL','WAITING_TOOL','VERIFYING','PARTIAL','UNVERIFIED','NEEDS_RECOVERY'],
  VERIFYING: ['PAUSED','CANCELLED','VERIFIED','PARTIAL','UNVERIFIED','FAILED','NEEDS_RECOVERY','RUNNING'],
  PARTIAL: ['RECOVERING','CANCELLED'], UNVERIFIED: ['RECOVERING','CANCELLED'],
  FAILED: ['RECOVERING','CANCELLED'], NEEDS_RECOVERY: ['RECOVERING','CANCELLED'],
  VERIFIED: [], CANCELLED: [], SUCCEEDED: ['UNVERIFIED'],
};
const STEP_STATES = ['queued','running','paused','done','partial','unverified','failed','skipped','cancelled','interrupted','needs_recovery'];
function migrate(raw){ if(NEXT[raw]!==undefined) return raw==='SUCCEEDED'?'UNVERIFIED':raw;
  if(raw==='done')return 'UNVERIFIED'; if(raw==='failed')return 'FAILED'; return 'NEEDS_RECOVERY'; }
function toolStateOf(a){ if(a.tier===undefined||a.tier===null) return a.ok?'UNVERIFIED':'FAILED';
  return {verified:'VERIFIED',partial:'PARTIAL',unverified:'UNVERIFIED',failed:'FAILED'}[a.tier]||'UNVERIFIED'; }

module.exports = function create(state) {
  const db = state || { tasks: {}, steps: {}, ck: {}, journal: [], calls: {}, artifacts: [] };
  const log = (id, event, detail) => db.journal.push({ task_id: id, at: Date.now(), event, detail: detail || '' });
  const ops = {
    journal(a) { log(a.id, a.event, a.detail); },
    create(a) { db.tasks[a.id] = Object.assign({ status: 'DRAFT', current_step: '', error: '', report: '', created_at: Date.now(), updated_at: Date.now() }, a); log(a.id, 'TASK_CREATED'); },
    move(a) { const t = db.tasks[a.id]; if (!t) throw new Error('任务不存在 ' + a.id);
      const from = migrate(t.status);
      if (NEXT[a.status] === undefined || (from !== a.status && !NEXT[from].includes(a.status))) {
        const err = '任务状态不能从 ' + from + ' 变为 ' + a.status;
        log(a.id, 'STATUS_REJECTED', from + ' -> ' + a.status + '：' + err + (a.evidenceRef ? ' evidence=' + a.evidenceRef : ''));
        return { ok: false, error: err }; }
      if (from === a.status) { t.status = a.status; return { ok: true }; }
      log(a.id, 'STATUS', from + ' -> ' + a.status + (a.reason ? '：' + a.reason : '') + (a.evidenceRef ? ' evidence=' + a.evidenceRef : ''));
      t.status = a.status;
      if (['FAILED','PARTIAL','UNVERIFIED','NEEDS_RECOVERY'].includes(a.status)) t.error = a.reason;
      if (a.status === 'VERIFIED') t.error = '';
      return { ok: true }; },
    update(a) { Object.assign(db.tasks[a.id], a); },
    steps(a) { db.steps[a.id] = (a.steps || []).map(s => Object.assign({}, s, {
      status: STEP_STATES.includes(s.status) ? s.status
        : (!s.status || s.status === 'pending') ? 'queued' : 'needs_recovery' })); },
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
    toolEnd(a) { const c = db.calls[a.id + a.callId]; if (!c) throw new Error('没有登记的工具调用 ' + a.callId);
      const st = toolStateOf(a);
      if (c.status !== 'RUNNING') { log(a.id, 'TOOL_END_REJECTED', c.name + ' 已是 ' + c.status + '，拒绝重复 end 为 ' + st);
        return { ok: false, error: '工具调用已结束（' + c.status + '），重复 end 已拒绝' }; }
      c.status = st; c.result = a.result; if (st === 'VERIFIED' && c.target) c.exp = fp(c.target);
      log(a.id, 'TOOL_' + st, c.name); return { ok: true }; },
    toolDecide(a) {
      const c = db.calls[a.id + a.callId]; if (!c) return { action: 'NOT_STARTED' };
      const now = c.target ? fp(c.target) : '', fin = c.status !== 'RUNNING';
      let action;
      if (!fin) action = c.readOnly ? 'RERUN' : !now ? 'VERIFY'
        : c.exp && c.exp === now ? 'REUSE' : c.before && c.before === now ? 'RERUN' : 'VERIFY';
      else if (c.status === 'VERIFIED' || c.status === 'SUCCEEDED')
        action = (!c.exp || c.exp === now) ? 'REUSE' : 'VERIFY';
      else if (c.status === 'FAILED') action = 'REUSE';
      else action = 'VERIFY';
      log(a.id, 'RECOVERY_DECISION', c.name + '：' + action);
      return { action, name: c.name, target: c.target, finished: fin, result: c.result };
    },
    artifact(a) { db.artifacts.push({ task_id: a.id, path: a.path, sha: fp(a.path) }); },
    interrupted() { const out = [];
      Object.values(db.tasks).forEach(t => { try {
        if (NEXT[t.status] === undefined) { log(t.id, 'STATUS_MIGRATED', t.status + ' -> NEEDS_RECOVERY（未知旧状态）'); t.status = 'NEEDS_RECOVERY'; out.push(t); }
        else if (t.status === 'SUCCEEDED') { ops.move({ id: t.id, status: 'UNVERIFIED', reason: '旧版 SUCCEEDED 无证据口径迁移' }); out.push(t); }
        else if (ACTIVE.includes(t.status)) { ops.move({ id: t.id, status: 'RECOVERING', reason: '上次运行被中断' }); out.push(t); }
      } catch (e) { log(t.id, 'RECOVERY_ROW_FAILED', e.message); } });
      return out; },
    list() { return Object.values(db.tasks).map(t => Object.assign({ steps_total: (db.steps[t.id] || []).length, steps_done: (db.steps[t.id] || []).filter(s => s.status === 'done').length }, t)); },
    export(a) { return { task: db.tasks[a.id], steps: db.steps[a.id] || [], journal: db.journal.filter(j => j.task_id === a.id), artifacts: db.artifacts.filter(x => x.task_id === a.id) }; },
    delete(a) { delete db.tasks[a.id]; },
    prune(a) { let n = 0; Object.values(db.tasks).forEach(t => {
      if (['VERIFIED','CANCELLED'].includes(t.status) && (t.updated_at || 0) < a.beforeMs) { delete db.tasks[t.id]; n++; } });
      return n; },
  };
  return { db, taskOp(op, args) {
    try { const r = ops[op](JSON.parse(args)); return JSON.stringify({ ok: true, data: r === undefined ? '' : JSON.stringify(r) }); }
    catch (e) { return JSON.stringify({ ok: false, error: e.message }); }
  } };
};
