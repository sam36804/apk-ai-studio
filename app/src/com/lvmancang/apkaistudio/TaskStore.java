package com.lvmancang.apkaistudio;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;

/** 长任务持久化：任务、步骤、检查点、事件日志、工具台账、产物。大结果存文件，库里只留引用。 */
final class TaskStore extends SQLiteOpenHelper {
    static final int VERSION = 3; // 9.1.8 step_id/attempt 台账 + 恢复三分类
    private static final int INLINE_MAX = 8000;
    private static final String[] CHILDREN =
            {"steps", "checkpoints", "journal", "tool_calls", "artifacts"};
    private final File blobs;

    TaskStore(Context ctx, String dbName) {
        super(ctx, dbName, null, VERSION);
        blobs = new File(ctx.getFilesDir(), dbName + "-blobs");
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        db.enableWriteAheadLogging();
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE tasks(id TEXT PRIMARY KEY, title TEXT NOT NULL,"
                + " goal TEXT NOT NULL, ws TEXT NOT NULL, pkg TEXT NOT NULL,"
                + " status TEXT NOT NULL, priority INTEGER NOT NULL DEFAULT 0,"
                + " policy TEXT NOT NULL DEFAULT '', model TEXT NOT NULL DEFAULT '',"
                + " current_step TEXT NOT NULL DEFAULT '',"
                + " error TEXT NOT NULL DEFAULT '', report TEXT NOT NULL DEFAULT '',"
                + " created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE steps(task_id TEXT NOT NULL, id TEXT NOT NULL,"
                + " ord INTEGER NOT NULL, status TEXT NOT NULL, data TEXT NOT NULL,"
                + " PRIMARY KEY(task_id, id))");
        db.execSQL("CREATE TABLE checkpoints(id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + " task_id TEXT NOT NULL, at INTEGER NOT NULL,"
                + " boundary TEXT NOT NULL, ref TEXT NOT NULL, sha TEXT NOT NULL)");
        db.execSQL("CREATE TABLE journal(id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + " task_id TEXT NOT NULL, at INTEGER NOT NULL,"
                + " event TEXT NOT NULL, detail TEXT NOT NULL)");
        db.execSQL("CREATE TABLE tool_calls(key TEXT PRIMARY KEY,"
                + " task_id TEXT NOT NULL, call_id TEXT NOT NULL, name TEXT NOT NULL,"
                + " args_sha TEXT NOT NULL, read_only INTEGER NOT NULL,"
                + " target TEXT NOT NULL, before_fp TEXT NOT NULL,"
                + " expected_fp TEXT NOT NULL, status TEXT NOT NULL,"
                + " result TEXT NOT NULL DEFAULT '', ref TEXT NOT NULL DEFAULT '',"
                + " started_at INTEGER NOT NULL, finished_at INTEGER NOT NULL DEFAULT 0,"
                + " operation_id TEXT NOT NULL DEFAULT '', category TEXT NOT NULL DEFAULT '',"
                + " step_id TEXT NOT NULL DEFAULT '', attempt INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE artifacts(task_id TEXT NOT NULL, path TEXT NOT NULL,"
                + " sha TEXT NOT NULL, kind TEXT NOT NULL, at INTEGER NOT NULL,"
                + " PRIMARY KEY(task_id, path))");
        for (String t : new String[]{"checkpoints", "journal", "tool_calls"})
            db.execSQL("CREATE INDEX idx_" + t + " ON " + t + "(task_id)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        // 9.0.17 v1->v2 operation_id/category；9.1.8 v2->v3 step_id/attempt。
        // 旧行留空/0 不伪造身份。
        if (from == 1 && to >= 2) {
            db.execSQL("ALTER TABLE tool_calls ADD COLUMN operation_id TEXT NOT NULL DEFAULT ''");
            db.execSQL("ALTER TABLE tool_calls ADD COLUMN category TEXT NOT NULL DEFAULT ''");
            db.execSQL("CREATE INDEX idx_tool_op ON tool_calls(task_id, operation_id)");
        }
        if (from <= 2 && to == 3) {
            db.execSQL("ALTER TABLE tool_calls ADD COLUMN step_id TEXT NOT NULL DEFAULT ''");
            db.execSQL("ALTER TABLE tool_calls ADD COLUMN attempt INTEGER NOT NULL DEFAULT 0");
            db.execSQL("CREATE INDEX idx_tool_step ON tool_calls(task_id, step_id)");
            return;
        }
        throw new IllegalStateException("没有从 " + from + " 到 " + to + " 的迁移");
    }

    /** 唯一入口：每个操作在一个事务内完成，失败整体回滚。 */
    synchronized String call(String op, JSONObject a) throws Exception {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            Object r = run(db, op, a);
            db.setTransactionSuccessful();
            return String.valueOf(r);
        } finally {
            db.endTransaction();
        }
    }

    private Object run(SQLiteDatabase db, String op, JSONObject a) throws Exception {
        String id = a.optString("id");
        switch (op) {
            case "create": return create(db, a);
            case "move": return move(db, id, a.getString("status"), a.optString("reason"), a.optString("evidenceRef"));
            case "update": return update(db, id, a);
            case "steps": return steps(db, id, a.getJSONArray("steps"));
            case "checkpoint": return checkpoint(db, id, a);
            case "lastCheckpoint": return lastCheckpoint(db, id);
            case "journal":
                log(db, id, a.getString("event"), a.optString("detail"));
                return "";
            case "toolBegin": return toolBegin(db, id, a);
            case "toolEnd": return toolEnd(db, id, a);
            case "toolDecide": return toolDecide(db, id, a.getString("callId"));
            case "recoverPlan": return recoverPlan(db, id);
            case "artifact": return artifact(db, id, a);
            case "interrupted": return interrupted(db);
            case "list":
                return rows(db, "SELECT t.*, (SELECT COUNT(*) FROM steps s WHERE"
                        + " s.task_id=t.id) AS steps_total, (SELECT COUNT(*) FROM steps s"
                        + " WHERE s.task_id=t.id AND s.status='done') AS steps_done"
                        + " FROM tasks t ORDER BY updated_at DESC LIMIT 200");
            case "export": return export(db, id);
            case "delete": return delete(db, id);
            case "prune": return prune(db, a.getLong("beforeMs"));
            default: throw new IllegalArgumentException("未知操作 " + op);
        }
    }

    private Object create(SQLiteDatabase db, JSONObject a) throws Exception {
        long now = System.currentTimeMillis();
        ContentValues v = new ContentValues();
        v.put("id", a.getString("id"));
        v.put("title", a.getString("title"));
        v.put("goal", a.getString("goal"));
        v.put("ws", a.optString("ws"));
        v.put("pkg", a.optString("pkg"));
        v.put("policy", a.optString("policy"));
        v.put("model", a.optString("model"));
        v.put("priority", a.optInt("priority"));
        v.put("status", TaskRules.Status.DRAFT.name());
        v.put("created_at", now);
        v.put("updated_at", now);
        db.insertOrThrow("tasks", null, v);
        log(db, a.getString("id"), "TASK_CREATED", a.getString("title"));
        return "";
    }

    private TaskRules.Status status(SQLiteDatabase db, String id) {
        Cursor c = db.rawQuery("SELECT status FROM tasks WHERE id=?", new String[]{id});
        try {
            if (!c.moveToFirst()) throw new IllegalArgumentException("任务不存在 " + id);
            // 9.0.14 未知/旧状态安全迁移，不抛错拖垮整批恢复
            return TaskRules.migrate(c.getString(0));
        } finally {
            c.close();
        }
    }

    private Object move(SQLiteDatabase db, String id, String to, String reason,
                        String evidenceRef) throws Exception {
        TaskRules.Status from = status(db, id);
        TaskRules.Status next = TaskRules.parseOrNull(to);
        if (next == null || !TaskRules.canMove(from, next)) {
            // 非法迁移明确报错并记审计；返回错误标记（不抛错回滚 journal）
            String err = "任务状态不能从 " + from + " 变为 " + to;
            log(db, id, "STATUS_REJECTED", from + " -> " + to + "：" + err
                    + (evidenceRef.isEmpty() ? "" : " evidence=" + evidenceRef));
            return new JSONObject().put("ok", false).put("error", err);
        }
        if (from == next) return new JSONObject().put("ok", true);
        ContentValues v = new ContentValues();
        v.put("status", to);
        if (next == TaskRules.Status.FAILED || next == TaskRules.Status.PARTIAL
                || next == TaskRules.Status.UNVERIFIED
                || next == TaskRules.Status.NEEDS_RECOVERY) v.put("error", reason);
        if (next == TaskRules.Status.VERIFIED) v.put("error", "");
        touch(db, id, v);
        log(db, id, "STATUS", from + " -> " + to + (reason.isEmpty() ? "" : "：" + reason)
                + (evidenceRef.isEmpty() ? "" : " evidence=" + evidenceRef));
        return new JSONObject().put("ok", true);
    }

    private Object update(SQLiteDatabase db, String id, JSONObject a) throws Exception {
        ContentValues v = new ContentValues();
        for (String k : new String[]{"model", "current_step", "error", "report"})
            if (a.has(k)) v.put(k, a.getString(k));
        touch(db, id, v);
        return "";
    }

    private static void touch(SQLiteDatabase db, String id, ContentValues v) {
        v.put("updated_at", System.currentTimeMillis());
        if (db.update("tasks", v, "id=?", new String[]{id}) != 1)
            throw new IllegalArgumentException("任务不存在 " + id);
    }

    private Object steps(SQLiteDatabase db, String id, JSONArray list) throws Exception {
        status(db, id);
        db.delete("steps", "task_id=?", new String[]{id});
        for (int i = 0; i < list.length(); i++) {
            JSONObject s = list.getJSONObject(i);
            ContentValues v = new ContentValues();
            v.put("task_id", id);
            v.put("id", s.getString("id"));
            v.put("ord", i);
            String st = s.optString("status");
            if (!java.util.Arrays.asList("queued","running","paused","done","partial",
                    "unverified","failed","skipped","cancelled","interrupted",
                    "needs_recovery").contains(st))
                st = st.isEmpty() || "pending".equals(st) ? "queued" : "needs_recovery";
            v.put("status", st);
            v.put("data", s.toString());
            db.insertOrThrow("steps", null, v);
        }
        return "";
    }

    private Object checkpoint(SQLiteDatabase db, String id, JSONObject a) throws Exception {
        status(db, id);
        int schema = a.getJSONObject("data").optInt("schemaVersion", 1);
        if (!TaskRecovery.checkpointSchemaOk(schema)) throw new IllegalArgumentException(
                "检查点 schema v" + schema + " 高于本版 v"
                        + TaskRecovery.CHECKPOINT_SCHEMA + "，拒绝保存/恢复");
        byte[] data = a.getJSONObject("data").toString().getBytes("UTF-8");
        if (!TaskRecovery.checkpointSizeOk(data.length)) throw new IOException(
                "检查点过大/为空（" + data.length + " 字节，上限 "
                        + TaskRecovery.CHECKPOINT_MAX_BYTES + "），未保存，不假装已落盘");
        String ref = writeBlob(id, "ck-" + System.nanoTime(), data);
        // 9.1.8 落盘回读校验：回读哈希不一致不登记检查点
        if (!TaskRules.sha256(data).equals(TaskRules.fingerprint(new File(blobs, ref))))
            throw new IOException("检查点回读哈希不一致，未登记");
        ContentValues v = new ContentValues();
        v.put("task_id", id);
        v.put("at", System.currentTimeMillis());
        v.put("boundary", a.getString("boundary"));
        v.put("ref", ref);
        v.put("sha", TaskRules.sha256(data));
        db.insertOrThrow("checkpoints", null, v);
        touch(db, id, new ContentValues());
        log(db, id, "CHECKPOINT_SAVED", a.getString("boundary"));
        dropOldCheckpoints(db, id);
        return "";
    }

    /** 每个任务留最近 5 个，最新一个损坏时可退回上一个。 */
    private void dropOldCheckpoints(SQLiteDatabase db, String id) {
        Cursor c = db.rawQuery("SELECT id, ref FROM checkpoints WHERE task_id=?"
                + " ORDER BY id DESC LIMIT -1 OFFSET 5", new String[]{id});
        try {
            while (c.moveToNext()) {
                db.delete("checkpoints", "id=?", new String[]{c.getString(0)});
                new File(blobs, c.getString(1)).delete();
            }
        } finally {
            c.close();
        }
    }

    private Object lastCheckpoint(SQLiteDatabase db, String id) throws Exception {
        Cursor c = db.rawQuery("SELECT ref, sha, boundary, at FROM checkpoints"
                + " WHERE task_id=? ORDER BY id DESC", new String[]{id});
        try {
            while (c.moveToNext()) {
                File f = new File(blobs, c.getString(0));
                if (c.getString(1).equals(TaskRules.fingerprint(f)))
                    return new JSONObject().put("boundary", c.getString(2))
                            .put("at", c.getLong(3))
                            .put("data", new JSONObject(readBlob(c.getString(0))));
                log(db, id, "CHECKPOINT_CORRUPT", c.getString(0));
            }
            return "null";
        } finally {
            c.close();
        }
    }

    private Object toolBegin(SQLiteDatabase db, String id, JSONObject a) throws Exception {
        status(db, id);
        String target = a.optString("target"), callId = a.getString("callId");
        String name = a.getString("name"), args = a.getString("args");
        String operationId = a.optString("operationId");
        // 9.0.17 幂等台账：非只读同 operationId 已登记 -> 不重复执行。
        // 已 VERIFIED 复用结果；RUNNING/partial/unverified 结果未知先核查。
        if (!operationId.isEmpty() && !a.getBoolean("readOnly")) {
            Cursor dup = db.rawQuery("SELECT status, result, ref, name, step_id FROM tool_calls"
                    + " WHERE task_id=? AND operation_id=? AND operation_id<>''",
                    new String[]{id, operationId});
            try {
                if (dup.moveToFirst()) {
                    String st = dup.getString(0);
                    boolean reuse = "VERIFIED".equals(st) || "SUCCEEDED".equals(st);
                    log(db, id, reuse ? "TOOL_DUPLICATE_REUSE" : "TOOL_DUPLICATE_VERIFY",
                            dup.getString(3) + " operationId=" + operationId + " 状态 " + st);
                    return new JSONObject().put("duplicate", true)
                            .put("action", reuse ? "REUSE" : "VERIFY")
                            .put("status", st).put("operationId", operationId)
                            .put("stepId", dup.getString(4))
                            .put("result", dup.getString(2).isEmpty()
                                    ? dup.getString(1) : readBlob(dup.getString(2)));
                }
            } finally { dup.close(); }
        }
        ContentValues v = new ContentValues();
        v.put("key", key(id, callId));
        v.put("task_id", id);
        v.put("call_id", callId);
        v.put("name", name);
        v.put("args_sha", TaskRules.sha256(args.getBytes("UTF-8")));
        v.put("read_only", a.getBoolean("readOnly") ? 1 : 0);
        v.put("target", target);
        String before = target.isEmpty() ? "" : TaskRules.fingerprint(new File(target));
        String expected = target.isEmpty() ? "" : expected(target, a);
        // 多文件事务用一个文件代表整体；这个文件本身没有变化时不能作证据
        if (a.optBoolean("multi") && before.equals(expected)) before = expected = "";
        v.put("before_fp", before);
        v.put("expected_fp", expected);
        v.put("status", "RUNNING");
        v.put("operation_id", operationId);
        v.put("category", a.optString("category"));
        v.put("step_id", a.optString("stepId"));
        v.put("attempt", Math.max(0, a.optInt("attempt")));
        v.put("started_at", System.currentTimeMillis());
        db.insertOrThrow("tool_calls", null, v);
        log(db, id, "TOOL_STARTED", name + " " + target
                + (a.optString("stepId").isEmpty() ? "" : " stepId=" + a.optString("stepId"))
                + (operationId.isEmpty() ? "" : " operationId=" + operationId));
        return "";
    }

    /** 能在执行前算出结果的写操作，记下预期指纹，中断后据此判断是否已生效。 */
    private static String expected(String target, JSONObject a) throws Exception {
        if (a.optBoolean("deletes")) return TaskRules.ABSENT;
        if (a.has("text")) return TaskRules.sha256(a.getString("text").getBytes("UTF-8"));
        if (a.has("source")) return TaskRules.fingerprint(new File(a.getString("source")));
        File f = new File(target);
        if (a.has("old") && f.isFile() && f.length() <= 4L * 1024 * 1024) {
            String s = WorkspaceController.decodeUtf8Strict(Files.readAllBytes(f.toPath()));
            if (s != null)
                return TaskRules.sha256(s.replace(a.getString("old"),
                        a.getString("new")).getBytes("UTF-8"));
        }
        return "";
    }

    private Object toolEnd(SQLiteDatabase db, String id, JSONObject a) throws Exception {
        String callId = a.getString("callId"), result = a.getString("result");
        boolean hasTier = a.has("tier") && !a.isNull("tier");
        String tier = hasTier ? a.optString("tier") : "";
        boolean legacyOk = a.optBoolean("ok");
        String toolState = TaskRules.toolStateOf(tier, legacyOk, hasTier);
        boolean ok = "VERIFIED".equals(toolState);
        ContentValues v = new ContentValues();
        v.put("status", toolState);
        v.put("finished_at", System.currentTimeMillis());
        if (result.length() > INLINE_MAX)
            v.put("ref", writeBlob(id, "tool-" + System.nanoTime(), result.getBytes("UTF-8")));
        else v.put("result", result);
        String[] key = {key(id, callId)};
        Cursor c = db.rawQuery("SELECT target, name, status FROM tool_calls WHERE key=?", key);
        try {
            if (!c.moveToFirst()) throw new IllegalArgumentException("没有登记的工具调用 " + callId);
            if (!"RUNNING".equals(c.getString(2))) {
                // 重复 end 不覆盖已定稿档位（FAILED 不得被后到 SUCCEEDED 洗掉）
                log(db, id, "TOOL_END_REJECTED", c.getString(1) + " 已是 "
                        + c.getString(2) + "，拒绝重复 end 为 " + toolState);
                return new JSONObject().put("ok", false)
                        .put("error", "工具调用已结束（" + c.getString(2) + "），重复 end 已拒绝");
            }
            // 成功后以实际落盘内容为准，恢复时用来发现外部改动
            if (ok && !c.getString(0).isEmpty())
                v.put("expected_fp", TaskRules.fingerprint(new File(c.getString(0))));
            db.update("tool_calls", v, "key=?", key);
            log(db, id, "TOOL_" + toolState, c.getString(1)
                    + " " + c.getString(0) + (v.containsKey("expected_fp")
                            ? " sha256=" + v.getAsString("expected_fp") : ""));
        } finally {
            c.close();
        }
        return "";
    }

    private Object toolDecide(SQLiteDatabase db, String id, String callId) throws Exception {
        Cursor c = db.rawQuery("SELECT name, read_only, target, before_fp, expected_fp,"
                + " status, result, ref, operation_id FROM tool_calls WHERE key=?",
                new String[]{key(id, callId)});
        try {
            JSONObject r = new JSONObject();
            // 执行前必先登记，没有登记就是没有执行
            if (!c.moveToFirst()) return r.put("action", "NOT_STARTED");
            String target = c.getString(2), st = c.getString(5);
            String now = target.isEmpty() ? "" : TaskRules.fingerprint(new File(target));
            boolean finished = !st.equals("RUNNING");
            TaskRules.Action act = TaskRules.decideByState(st, c.getInt(1) == 1,
                    c.getString(3), c.getString(4), now);
            log(db, id, "RECOVERY_DECISION", c.getString(0) + " " + target + "：" + act
                    + "（上次状态 " + st + "）");
            return r.put("action", act.name()).put("name", c.getString(0))
                    .put("target", target).put("finished", finished)
                    .put("operationId", c.getString(8))
                    .put("result", c.getString(7).isEmpty()
                            ? c.getString(6) : readBlob(c.getString(7)));
        } finally {
            c.close();
        }
    }

    /** 9.0.17 恢复前核对：任务状态/工作区/未知非幂等操作/已完成计数。
     * 只读核查不改状态；未知副作用由上层标 NEEDS_RECOVERY 先核查。 */
    private Object recoverPlan(SQLiteDatabase db, String id) throws Exception {
        JSONObject task = rows(db, "SELECT * FROM tasks WHERE id=?", id).getJSONObject(0);
        String ws = task.optString("ws");
        JSONArray unknown = rows(db, "SELECT name, target, operation_id, status, started_at"
                + " FROM tool_calls WHERE task_id=? AND read_only=0"
                + " AND status IN ('RUNNING','PARTIAL','UNVERIFIED') ORDER BY started_at", id);
        JSONArray done = rows(db, "SELECT COUNT(*) AS n FROM tool_calls"
                + " WHERE task_id=? AND status IN ('VERIFIED','SUCCEEDED')", id);
        boolean wsExists = !ws.isEmpty() && new File(ws).isDirectory();
        TaskRecovery.Decision decision = TaskRecovery.classify(
                task.optString("status"), unknown.length(), ws.isEmpty() || wsExists, true);
        JSONObject r = new JSONObject().put("taskId", id)
                .put("status", task.optString("status"))
                .put("workspace", ws)
                .put("workspaceExists", wsExists)
                .put("recoveryClass", decision.classification.name())
                .put("recoveryReason", decision.reason)
                .put("unknownOps", unknown)
                .put("finishedOps", done.length() > 0 ? done.getJSONObject(0).optLong("n") : 0)
                .put("resumable", decision.resumable);
        log(db, id, "RECOVERY_PLAN", "status=" + task.optString("status")
                + " unknownOps=" + unknown.length() + " wsExists=" + r.getBoolean("workspaceExists"));
        return r;
    }

    private Object artifact(SQLiteDatabase db, String id, JSONObject a) throws Exception {
        String path = a.getString("path");
        String sha = TaskRules.fingerprint(new File(path));
        if (sha.isEmpty() || sha.equals(TaskRules.ABSENT))
            throw new IOException("产物不存在 " + path);
        ContentValues v = new ContentValues();
        v.put("task_id", id);
        v.put("path", path);
        v.put("sha", sha);
        v.put("kind", a.optString("kind"));
        v.put("at", System.currentTimeMillis());
        db.insertWithOnConflict("artifacts", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        log(db, id, "ARTIFACT", path + " sha256=" + sha);
        return sha;
    }

    /** 进程启动时调用：中间态转 RECOVERING，旧 SUCCEEDED 迁 UNVERIFIED，
     * 未知状态迁 NEEDS_RECOVERY；单行坏数据隔离，不拖垮整批恢复。 */
    private Object interrupted(SQLiteDatabase db) throws Exception {
        JSONArray out = new JSONArray(), all = rows(db, "SELECT * FROM tasks");
        for (int i = 0; i < all.length(); i++) {
            JSONObject t = all.getJSONObject(i);
            String id = t.optString("id"), raw = t.optString("status");
            try {
                TaskRules.Status parsed = TaskRules.parseOrNull(raw);
                if (parsed == null) {
                    ContentValues v = new ContentValues();
                    v.put("status", "NEEDS_RECOVERY");
                    touch(db, id, v);
                    log(db, id, "STATUS_MIGRATED", raw + " -> NEEDS_RECOVERY（未知旧状态）");
                    t.put("status", "NEEDS_RECOVERY"); out.put(t);
                } else if (parsed == TaskRules.Status.SUCCEEDED) {
                    move(db, id, "UNVERIFIED", "旧版 SUCCEEDED 无证据口径迁移", "");
                    t.put("status", "UNVERIFIED"); out.put(t);
                } else if (TaskRules.isActive(parsed)) {
                    // 9.0.17 有结果未知的非幂等操作 -> NEEDS_RECOVERY 先核查
                    JSONArray unk = rows(db, "SELECT COUNT(*) AS n FROM tool_calls"
                            + " WHERE task_id=? AND read_only=0 AND status='RUNNING'", id);
                    long n = unk.length() > 0 ? unk.getJSONObject(0).optLong("n") : 0;
                    if (n > 0) {
                        move(db, id, "NEEDS_RECOVERY",
                                "上次中断且有 " + n + " 个非幂等操作结果未知，先核查", "");
                        t.put("status", "NEEDS_RECOVERY");
                    } else {
                        move(db, id, "RECOVERING", "上次运行被中断", "");
                        t.put("status", "RECOVERING");
                    }
                    out.put(t);
                }
            } catch (Exception e) {
                try { log(db, id, "RECOVERY_ROW_FAILED", String.valueOf(e.getMessage())); }
                catch (Exception ignored) {}
            }
        }
        return out;
    }

    private Object export(SQLiteDatabase db, String id) throws Exception {
        status(db, id);
        JSONObject o = new JSONObject().put("task",
                rows(db, "SELECT * FROM tasks WHERE id=?", id).getJSONObject(0));
        for (String t : CHILDREN)
            o.put(t, rows(db, "SELECT * FROM " + t + " WHERE task_id=? ORDER BY rowid", id));
        return o;
    }

    private Object delete(SQLiteDatabase db, String id) {
        if (TaskRules.isActive(status(db, id)))
            throw new IllegalStateException("任务还在执行，先停止再删除");
        for (String t : CHILDREN) db.delete(t, "task_id=?", new String[]{id});
        db.delete("tasks", "id=?", new String[]{id});
        File[] fs = new File(blobs, id).listFiles();
        if (fs != null) for (File f : fs) f.delete();
        new File(blobs, id).delete();
        return "";
    }

    /** 只清理已结束的任务，暂停和失败的留给用户决定。 */
    private Object prune(SQLiteDatabase db, long beforeMs) throws Exception {
        JSONArray l = rows(db, "SELECT id FROM tasks WHERE status IN"
                + " ('VERIFIED','CANCELLED') AND updated_at<" + beforeMs);
        for (int i = 0; i < l.length(); i++) delete(db, l.getJSONObject(i).getString("id"));
        return l.length();
    }

    private static void log(SQLiteDatabase db, String id, String event, String detail) {
        ContentValues v = new ContentValues();
        v.put("task_id", id);
        v.put("at", System.currentTimeMillis());
        v.put("event", event);
        v.put("detail", detail.length() > 1000 ? detail.substring(0, 1000) : detail);
        db.insertOrThrow("journal", null, v);
        // 9.1.8 日志上限：每任务保留最近 JOURNAL_MAX_ROWS 条，防无限增长
        db.execSQL("DELETE FROM journal WHERE task_id=? AND id NOT IN"
                + " (SELECT id FROM journal WHERE task_id=? ORDER BY id DESC LIMIT "
                + TaskRecovery.JOURNAL_MAX_ROWS + ")", new Object[]{id, id});
    }

    private static String key(String id, String callId) throws Exception {
        return TaskRules.sha256((id + "\n" + callId).getBytes("UTF-8"));
    }

    private String writeBlob(String id, String name, byte[] data) throws IOException {
        if (!id.matches("[A-Za-z0-9_-]+")) throw new IOException("任务 ID 不合法");
        File dir = new File(blobs, id);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建 " + dir);
        // 9.1.8 原子写：临时文件+fsync+回读哈希+原子改名，进程中断不留半文件冒充
        File tmp = new File(dir, name + ".tmp-" + System.nanoTime());
        File dst = new File(dir, name);
        try {
            FileOutputStream o = new FileOutputStream(tmp);
            try { o.write(data); o.getFD().sync(); } finally { o.close(); }
            if (!TaskRules.sha256(data).equals(TaskRules.fingerprint(tmp)))
                throw new IOException("blob 回读哈希不一致，未落盘 " + name);
            if (!tmp.renameTo(dst)) throw new IOException("blob 原子改名失败 " + name);
        } finally {
            if (tmp.exists()) tmp.delete();
        }
        return id + "/" + name;
    }

    private String readBlob(String ref) throws IOException {
        return new String(Files.readAllBytes(new File(blobs, ref).toPath()), "UTF-8");
    }

    private static JSONArray rows(SQLiteDatabase db, String sql, String... args)
            throws Exception {
        Cursor c = db.rawQuery(sql, args);
        try {
            JSONArray out = new JSONArray();
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                for (int i = 0; i < c.getColumnCount(); i++)
                    o.put(c.getColumnName(i), c.getType(i) == Cursor.FIELD_TYPE_INTEGER
                            ? (Object) c.getLong(i) : c.getString(i));
                out.put(o);
            }
            return out;
        } finally {
            c.close();
        }
    }
}
