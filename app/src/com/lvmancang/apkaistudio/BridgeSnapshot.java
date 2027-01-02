package com.lvmancang.apkaistudio;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.Base64;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.security.MessageDigest;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;


/**
 * v9.1.1 巨石拆分（纯重构，行为零变化）：自 MainActivity.Bridge 逐字搬移。
 * host 为所属 MainActivity；原内类对外部类的引用改走 host.，桥接口语义不变。
 */
public abstract class BridgeSnapshot extends BridgeInstall {
    BridgeSnapshot(MainActivity host) { super(host); }
    @JavascriptInterface
    public String snapshotBegin(String ws, String label) {
        return snapshotBegin(ws, label, "");
    }
    public String snapshotBegin(String ws, String label, String owner) {
        // 手工建快照（无 owner）不得在 Agent 运行中抢 active 登记
        if ((owner == null || owner.isEmpty())
                && agentActiveAnyBlock("手工建快照") != null)
            return Verify.failed(agentActiveAnyBlock("手工建快照")
                    .replaceFirst("^ERROR: ", "")
                    + "；本次未建快照、无快照不可回滚");
        // 票据在 begin 开始时发：迟到完成的旧 begin 不覆盖新任务 active
        final long ticket = activeSnap.beginTicket();
        // 与解包同锁：解包未落盘完不快照，旧解包不得在快照后落盘污染
        java.util.concurrent.locks.ReentrantLock lock = wsLockFor(ws);
        try { lock.lockInterruptibly(); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            activeSnap.clearIfTicketNotNewer(ticket);
            return Verify.failed("快照创建失败: 已取消（等待解包结束时取消）");
        }
        try {
            String id = Snapshot.begin(new File(ws), label);
            if (id == null || id.isEmpty())
                throw new Exception("快照创建返回空 id");
            // 票据更旧的迟到 begin 不覆盖新任务 active（set 返回 false）
            if (!activeSnap.set(ws, id, owner, ticket))
                return Verify.failed("快照创建失败: 已有更新的任务登记，"
                        + "本快照未生效（无快照不可回滚）");
            // cleanLimits 接线：自动保留最近 3 个/总量<=300MB/30天，保底最近1个（损坏/active/
            // .begin 不删）；本次快照与当前 active 都保护，迟到旧 begin
            // 的清理不误删新任务 active。清理失败不影响快照已创建。
            try {
                java.util.Set<String> protect =
                        new java.util.HashSet<String>();
                protect.add(id);
                String cur = activeSnap.protectIdFor(ws);
                if (cur != null) protect.add(cur);
                Snapshot.cleanLimits(new File(ws), 3,
                        300L * 1024 * 1024, 30L * 24 * 3600 * 1000,
                        protect, 1);
            } catch (Exception ignored) {}
            // 首行 id（JS 按首行解析），后续行快照范围报告：
            // 作用范围/排除区/不可回滚文件数与总大小显性化
            String scopeNote = "";
            try {
                scopeNote = "\n" + Snapshot.scopeOf(new File(ws), id)
                        .describe();
            } catch (Exception e) {
                scopeNote = "\n[快照范围] 范围报告生成失败（"
                        + e.getMessage() + "）；作用范围=工作区内除"
                        + "排除区 out/、_splits/、.snapshots/ 等外，"
                        + "工作区外路径不在回滚范围";
            }
            return id + scopeNote;
        } catch (Exception e) {
            // begin 失败不能保留旧 active，否则后续改动捕获进旧快照冒充本任务；
            // 但不误清更新任务的 active
            activeSnap.clearIfTicketNotNewer(ticket);
            String m = e.getMessage();
            return Verify.failed("快照创建失败: "
                    + (m == null ? e.getClass().getSimpleName() : m)
                    + "（无快照不可回滚）");
        } finally { lock.unlock(); }
    }

    @JavascriptInterface
    public String snapshotChanges(String ws, String id) {
        try {
            java.util.List<String> ch = Snapshot.changes(new File(ws), id);
            JSONArray arr = new JSONArray();
            for (String line : ch) {
                int a = line.indexOf('\t'), b = line.lastIndexOf('\t');
                JSONObject o = new JSONObject();
                o.put("kind", a < 0 ? "" : line.substring(0, a));
                o.put("rel", a < 0 ? line : (b > a ? line.substring(a + 1, b) : line.substring(a + 1)));
                o.put("status", b > a ? line.substring(b + 1) : "");
                arr.put(o);
            }
            return arr.toString();
        } catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }

    @JavascriptInterface
    public String snapshotRollback(String ws, String id, String rel) {
        String block = agentActiveBlock(ws, "手工回滚");
        if (block != null) return block;
        java.util.concurrent.locks.ReentrantLock lock = wsLockFor(ws);
        try { lock.lockInterruptibly(); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: 已取消（等待解包/快照操作结束时取消，未回滚）";
        }
        try {
            // 拿锁后复查：等待期间 Agent 可能已开始并登记 active
            block = agentActiveBlock(ws, "手工回滚");
            if (block != null) return block;
            String r;
            if (rel == null || rel.isEmpty()) {
                r = Snapshot.rollbackAll(new File(ws), id);
                // 整任务回滚后 active 失效，按 ws+id 清掉避免继续捕获
                activeSnap.clearIfWsId(ws, id);
                return r;
            }
            return Snapshot.rollbackFile(new File(ws), id, rel);
        } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        finally { lock.unlock(); }
    }

    @JavascriptInterface
    public String snapshotList(String ws) {
        try { return Snapshot.list(new File(ws)); }
        catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }

    /* v9.0.15 Java 文件级备份桥：正文在私有目录 transactions/，
     * 前端只传 task/tx/目标路径与状态，不传备份路径、不拿正文。 */
    File backupRoot() { return new File(host.getFilesDir(), "transactions"); }
    @JavascriptInterface
    public String backupCapture(String taskId, String txId, String path, String tool) {
        try {
            FileBackupStore.Rec r = FileBackupStore.capture(
                    backupRoot(), taskId, txId, path, tool);
            return "OK\t" + r.toLine().trim();
        } catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }
    @JavascriptInterface
    public String backupMark(String taskId, String txId, String path, String state) {
        try {
            FileBackupStore.Rec r = FileBackupStore.mark(
                    backupRoot(), taskId, txId, path, state);
            return "OK\t" + r.toLine().trim();
        } catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }
    @JavascriptInterface
    public String backupList(String taskId) {
        try {
            StringBuilder b = new StringBuilder();
            for (FileBackupStore.Rec r : FileBackupStore.list(backupRoot(), taskId))
                b.append(r.toLine());
            return b.toString();
        } catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }
    @JavascriptInterface
    public String backupRollback(String taskId, String txId) {
        try { return FileBackupStore.rollback(backupRoot(), taskId, txId); }
        catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }
    @JavascriptInterface
    public String backupKeep(String taskId, String txId, boolean keep) {
        try {
            FileBackupStore.setKeep(backupRoot(), taskId, txId, keep);
            return "OK";
        } catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }
    @JavascriptInterface
    public String backupCleanup() {
        try {
            return FileBackupStore.cleanup(backupRoot(),
                    FileBackupStore.retentionMillis,
                    FileBackupStore.capBytes, System.currentTimeMillis());
        } catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }
    @JavascriptInterface
    public String backupStatus() {
        try { return FileBackupStore.status(backupRoot()); }
        catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }

    /**
     * 快照范围报告（P2-1）：id 非空报该快照范围+不可回滚统计；
     * id 空报开始前预览并明示无 active 快照时当前改动不进入
     * 回滚范围。active 状态以 Java 登记为准，不信前端传参。
     */
    @JavascriptInterface
    public String snapshotScope(String ws, String id) {
        try {
            if (ws == null || ws.isEmpty())
                return "[快照范围] 未选择工作区，无 active 快照，"
                        + "当前改动不进入回滚范围（不可回滚）";
            Snapshot.Active a = activeSnap.current();
            StringBuilder sb = new StringBuilder();
            if (a.isEmpty())
                sb.append("[快照] 无 active 快照，当前改动不进入"
                        + "回滚范围（不可回滚）\n");
            else
                sb.append("[快照] active 快照 ").append(a.id)
                  .append("（工作区 ").append(a.ws).append("）\n");
            if (id != null && !id.isEmpty())
                sb.append(Snapshot.scopeOf(new File(ws), id).describe());
            else
                sb.append(Snapshot.scopePreview(new File(ws)).describe());
            return sb.toString();
        } catch (Exception e) {
            return "ERROR: 快照范围报告失败: " + e.getMessage();
        }
    }

    @JavascriptInterface
    public String snapshotClean(String ws, int keep) {
        String block = agentActiveBlock(ws, "清理快照");
        if (block != null) return block;
        java.util.concurrent.locks.ReentrantLock lock = wsLockFor(ws);
        try { lock.lockInterruptibly(); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: 已取消（等待解包/快照操作结束时取消，未清理）";
        }
        try {
            block = agentActiveBlock(ws, "清理快照");
            if (block != null) return block;
            // Snapshot.clean：损坏快照与 .begin-* 不删；当前 active
            // 快照额外保护（不在最近 keep 个里也不删）。
            return Snapshot.clean(new File(ws), Math.max(0, keep),
                    activeSnap.protectIdFor(ws));
        } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        finally { lock.unlock(); }
    }

    @JavascriptInterface
    public String snapshotCleanLimits(String ws, int maxCount,
                                      long maxTotalBytes, long maxAgeMillis) {
        String block = agentActiveBlock(ws, "清理快照");
        if (block != null) return block;
        java.util.concurrent.locks.ReentrantLock lock = wsLockFor(ws);
        try { lock.lockInterruptibly(); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: 已取消（等待解包/快照操作结束时取消，未清理）";
        }
        try {
            block = agentActiveBlock(ws, "清理快照");
            if (block != null) return block;
            return Snapshot.cleanLimits(new File(ws), maxCount,
                    maxTotalBytes, maxAgeMillis,
                    activeSnap.protectIdFor(ws));
        } catch (Exception e) { return "ERROR: " + e.getMessage(); }
        finally { lock.unlock(); }
    }
    String joinLines(java.util.List<String> l) { return WorkspaceController.joinLines(l); }


    @JavascriptInterface
    public String packApkEx(String wsPath, String outputName, String newName,
                            int newCode, String ksPath, String ksPass,
                            String alias, String keyPass) {
        return packInternal(wsPath, outputName, newName, newCode,
                ksPath, ksPass, alias, keyPass, false);
    }




    // ---- v3.5 任务中心桥接 ----
    /**
     * 取工作区 dex 索引（哈希缓存）：先流式算文件内容哈希，
     * 命中直接复用；未命中走 DexIndex.fromFiles 文件窗口源
     * 分段读建索引（v4.4.0 大包索引，不再把全部 dex 读进
     * 堆），建后复核文件哈希（文件在索引期间被改则报错
     * 重试，不把新内容挂到旧哈希下）。无 dex 返回 null。
     * 加载抛 Throwable（含 OOM）不缓存、原样上抛给调用方明示。
     */
}
