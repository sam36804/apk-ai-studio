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
public abstract class BridgeWorkspaceFiles extends BridgeWorkspaceOpen {
    BridgeWorkspaceFiles(MainActivity host) { super(host); }
    @JavascriptInterface
    public String openWorkspaceSplits(String apkPath, String pkg,
                                      String splitsJson, boolean force) {
        // 主包+split 全程同一把工作区锁，旧解包不与新解包交叉落盘
        String safePkg = pkg == null ? ""
                : pkg.replaceAll("[^A-Za-z0-9_.-]", "_");
        if (safePkg.isEmpty() || safePkg.contains(".."))
            return "ERROR: 包名不合法";
        java.util.concurrent.locks.ReentrantLock lock = wsLockFor(
                new File(workspaceRoot(), safePkg).getAbsolutePath());
        try { lock.lockInterruptibly(); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: 已取消（等待同工作区解包锁时取消，未解包）";
        }
        try { return openWorkspaceSplitsLocked(apkPath, pkg, splitsJson, force); }
        finally { lock.unlock(); }
    }
    String openWorkspaceSplitsLocked(String apkPath, String pkg,
                                      String splitsJson, boolean force) {
        String r = openWorkspaceInternal(apkPath, pkg, force);
        if (r.startsWith("ERROR") || r.startsWith("STALE")) return r;
        try {
            JSONArray arr = new JSONArray(splitsJson == null ? "[]" : splitsJson);
            if (arr.length() == 0) {
                // 来源兜底：调用方没给 split 列表时，若 Manifest 声明 split
                // 依赖或已安装应用确有 split，用已安装 split 解包到 _splits。
                String[] installed = installedSplits(pkg);
                if (installed.length == 0
                        || !manifestIndicatesSplit(new File(apkPath)))
                    return r;
                arr = new JSONArray();
                for (String x : installed) arr.put(x);
            }
            // r 首行是工作区路径，force 时后续行是备份/恢复说明
            File ws = new File(r.split("\n", 2)[0]);
            recoverSplitBak(ws);
            java.util.Set<String> usedNames = new java.util.HashSet<String>();
            for (int i = 0; i < arr.length(); i++) {
                String sp = arr.optString(i);
                String name = new File(sp).getName().replaceAll("(?i)\\.apk$", "");
                if (!usedNames.add(name)) name = name + "-" + i;
                File dir = new File(ws, "_splits/" + name);
                if (dir.exists() && !force) continue;
                // 暂存解包整体替换：失败/取消不留半个 split，
                // 旧 split 在换入成功前保持完整
                File staging = new File(ws, "_splits/" + name
                        + ".tmp-open-" + System.nanoTime());
                staging.mkdirs();
                try {
                    extractZipTo(sp, staging);
                    host.checkInterrupted();
                    Packer.swapDirPreserving(staging, dir, null);
                    staging = null;
                } finally {
                    if (staging != null) Packer.deleteTree(staging);
                }
            }
            return r;
        } catch (InterruptedException e) {
            return "ERROR: 已取消（split 可能只解包了一部分，_splits 不完整）";
        } catch (Exception e) { return "ERROR: split 解包失败: " + e.getMessage(); }
    }


    /** split 子目录崩溃 bak 恢复：dir 缺失时 bak 是唯一副本先恢复；
     *  dir 已存在（换入完成）才清旧 bak；暂存残留可重建直接清。 */
    void recoverSplitBak(File ws) {
        File splits = new File(ws, "_splits");
        File[] kids = splits.listFiles();
        if (kids == null) return;
        java.util.Map<String, java.util.List<File>> baks =
                new java.util.HashMap<String, java.util.List<File>>();
        for (File k : kids) {
            String n = k.getName();
            int i = n.indexOf(".replace-bak-");
            if (i > 0) {
                String base = n.substring(0, i);
                java.util.List<File> l = baks.get(base);
                if (l == null) { l = new ArrayList<File>(); baks.put(base, l); }
                l.add(k);
            } else if (n.contains(".tmp-open-")) {
                Packer.deleteTree(k);
            }
        }
        for (java.util.Map.Entry<String, java.util.List<File>> e : baks.entrySet()) {
            File dir = new File(splits, e.getKey());
            java.util.List<File> l = e.getValue();
            java.util.Collections.sort(l, new java.util.Comparator<File>() {
                public int compare(File a, File b) {
                    return Long.compare(b.lastModified(), a.lastModified());
                }
            });
            if (!lexists(dir) && !l.isEmpty()) {
                if (l.get(0).renameTo(dir)) l.remove(0);
            }
            if (lexists(dir)) for (File bak : l) Packer.deleteTree(bak);
        }
    }

    @JavascriptInterface
    public String reopenMerge(String apkPath, String pkg) {
        String safePkg0 = pkg == null ? ""
                : pkg.replaceAll("[^A-Za-z0-9_.-]", "_");
        if (safePkg0.isEmpty() || safePkg0.contains(".."))
            return "ERROR: 包名不合法";
        java.util.concurrent.locks.ReentrantLock lock = wsLockFor(
                new File(workspaceRoot(), safePkg0).getAbsolutePath());
        try { lock.lockInterruptibly(); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: 已取消（等待同工作区解包锁时取消，未合并）";
        }
        try { return reopenMergeLocked(apkPath, pkg); }
        finally { lock.unlock(); }
    }
    String reopenMergeLocked(String apkPath, String pkg) {
        File tmp = null;
        int updated = 0, kept = 0, removed = 0, keptDeleted = 0;
        int userDeleted = 0, userCreatedKept = 0, conflicts = 0;
        boolean started = false;
        try {
            String safePkg = pkg.replaceAll("[^A-Za-z0-9_.-]", "_");
            if (safePkg.isEmpty() || safePkg.contains(".."))
                return "ERROR: 包名不合法";
            File dir = new File(workspaceRoot(), safePkg);
            // 合并前同样先恢复崩溃 bak，不往不完整主目录里合并
            String recoverNote = recoverReplaceBak(safePkg, dir).trim();
            java.util.Map<String, String> orig = origHashes(dir);
            { String m=mutationGuard("reopen_merge",dir.getAbsolutePath());
              if(m==null)captureChecked(dir.getAbsolutePath()); }
            tmp = new File(workspaceRoot(), safePkg + ".tmp-merge-"
                    + System.nanoTime());
            tmp.mkdirs();
            ZipFile zip = new ZipFile(apkPath);
            try {
                // 与 extractZipTo 同闸门：预检条目/总量/压缩比+磁盘
                java.util.List<ZipEntry> entries =
                        new ArrayList<ZipEntry>();
                ZipGuard.Budget budget = new ZipGuard.Budget();
                Enumeration<? extends ZipEntry> en = zip.entries();
                java.util.Set<String> seenNames =
                        new java.util.HashSet<String>();
                while (en.hasMoreElements()) {
                    host.checkInterrupted();
                    ZipEntry e = en.nextElement();
                    // 重复条目同口径拒绝，不静默后覆盖前（P2-3）
                    ZipGuard.checkNoDuplicate(seenNames, e.getName());
                    budget.checkDeclared(e.getName(),
                            e.isDirectory() ? 0 : e.getSize(),
                            e.getCompressedSize());
                    entries.add(e);
                }
                ZipGuard.checkDisk(tmp, budget.declaredTotal());
                String canon = tmp.getCanonicalPath();
                for (ZipEntry e : entries) {
                    host.checkInterrupted();
                    File out = new File(tmp, e.getName());
                    if (!out.getCanonicalPath().startsWith(canon + File.separator)) continue;
                    if (e.isDirectory()) { out.mkdirs(); continue; }
                    budget.beginActual(e.getCompressedSize());
                    InputStream in = zip.getInputStream(e);
                    try {
                        extractEntry(in, out, budget, e.getName());
                    } finally { in.close(); }
                }
            } finally { zip.close(); }
            // 新版基线哈希取自新 APK 解包结果，绝不能对合并后的工作区
            // 重新哈希——那会把用户修改写进基线，下次合并被当未改覆盖掉。
            java.util.Map<String, String> newHashes =
                    new java.util.HashMap<String, String>();
            collectHashes(tmp, tmp, new StringBuilder(), newHashes);
            java.util.Map<String, String> baseline =
                    new java.util.HashMap<String, String>(newHashes);
            java.util.List<String> newRels =
                    new ArrayList<String>(newHashes.keySet());
            java.util.Collections.sort(newRels);
            started = true;
            for (String rel : newRels) {
                host.checkInterrupted();
                File srcF = new File(tmp, rel);
                File dst = new File(dir, rel);
                String oldHash = orig.get(rel);
                String newHash = newHashes.get(rel);
                if (!lexists(dst)) {
                    if (oldHash != null) {
                        // 用户删掉的文件：不恢复，基线记新版哈希，
                        // 下次合并仍识别为用户删除。
                        userDeleted++;
                        continue;
                    }
                    if (!ensureParentDirs(dir, rel, orig, newHashes)) {
                        conflicts++; kept++;
                        continue;
                    }
                    copyRec(srcF, dst);
                    updated++;
                    continue;
                }
                if (isSymlink(dst)) { kept++; conflicts++; continue; }
                if (dst.isDirectory()) {
                    // 文件↔目录互换：目录非空（含用户内容）不整删覆盖
                    String[] kids = dst.list();
                    if (kids != null && kids.length == 0
                            && oldHash != null) {
                        dst.delete();
                        copyRec(srcF, dst);
                        updated++;
                    } else { kept++; conflicts++; }
                    continue;
                }
                String dstHash = sha256(dst);
                if (dstHash.equals(newHash)) continue; // 已是新版内容
                if (oldHash == null) {
                    // 用户新建文件与新版同路径：不覆盖，保留用户文件
                    userCreatedKept++; kept++;
                    continue;
                }
                if (!oldHash.equals(dstHash)) { kept++; continue; }
                if (!ensureParentDirs(dir, rel, orig, newHashes)) {
                    conflicts++; kept++;
                    continue;
                }
                copyRec(srcF, dst);
                updated++;
            }
            // 新版已删除的文件：未改的清掉，改过/换成目录或链接的保留
            for (java.util.Map.Entry<String, String> e : orig.entrySet()) {
                host.checkInterrupted();
                String rel = e.getKey();
                if (newHashes.containsKey(rel)) continue;
                File dst = new File(dir, rel);
                if (!lexists(dst)) continue;
                if (isSymlink(dst) || dst.isDirectory()) {
                    baseline.put(rel, e.getValue());
                    keptDeleted++;
                    continue;
                }
                if (e.getValue().equals(sha256(dst))) {
                    if (deleteRecChecked(dst)) removed++;
                    else { baseline.put(rel, e.getValue()); keptDeleted++; }
                } else {
                    baseline.put(rel, e.getValue());
                    keptDeleted++;
                }
            }
            StringBuilder hb = new StringBuilder();
            java.util.List<String> keys = new ArrayList<String>(baseline.keySet());
            java.util.Collections.sort(keys);
            for (String rel : keys) {
                File bf = new File(tmp, rel);
                long sz = bf.isFile() ? bf.length()
                        : new File(dir, rel).length();
                hb.append(escapeHashRel(rel)).append('\t')
                        .append(baseline.get(rel)).append('\t')
                        .append(sz).append('\n');
            }
            writeBytesAtomic(new File(dir, ".orig_hashes"),
                    hb.toString().getBytes("UTF-8"));
            origHashCache.remove(dir.getAbsolutePath());
            File apk = new File(apkPath);
            writeBytesAtomic(new File(dir, ".opened"),
                    (apkPath + "\n" + apk.length() + "\n" + apk.lastModified())
                            .getBytes("UTF-8"));
            return dir.getAbsolutePath() + "\n合并完成：更新未改文件 " + updated
                    + " 个，保留你的修改 " + kept + " 个，清理新版已删文件 "
                    + removed + " 个"
                    + (userDeleted > 0 ? "，你删掉的文件未恢复 " + userDeleted + " 个" : "")
                    + (userCreatedKept > 0 ? "，你新建的同路径文件未覆盖 " + userCreatedKept + " 个" : "")
                    + (keptDeleted > 0 ? "，新版已删但你改过而保留 " + keptDeleted + " 个" : "")
                    + (conflicts > 0 ? "，文件/目录互换等冲突保留 " + conflicts + " 个" : "")
                    + (recoverNote.isEmpty() ? "" : "\n" + recoverNote);
        } catch (InterruptedException e) {
            return started
                    ? "PARTIAL 已取消：已更新 " + updated + " 个文件，基线未更新，可重新合并（你的修改/删除仍会被识别）"
                    : "ERROR: 已取消（未开始合并）";
        }
        catch (Exception e) {
            return started
                    ? "PARTIAL 合并中断：" + e.getMessage() + "（已更新 "
                            + updated + " 个文件，基线未更新，可重新合并）"
                    : "ERROR: " + e.getMessage();
        }
        finally { if (tmp != null) deleteRec(tmp); }
    }

    /**
     * 确保 rel 的父目录链是目录。祖先是文件时：该文件是旧版未改文件且
     * 新版已无此文件（文件→目录互换）才删掉建目录；用户改过/新建的
     * 祖先文件不删，返回 false 让调用方记冲突保留。
     */
    boolean ensureParentDirs(File dir, String rel,
                                     java.util.Map<String, String> orig,
                                     java.util.Map<String, String> newHashes)
            throws Exception {
        String[] parts = rel.split("/");
        File cur = dir;
        StringBuilder curRel = new StringBuilder();
        for (int i = 0; i < parts.length - 1; i++) {
            if (curRel.length() > 0) curRel.append('/');
            curRel.append(parts[i]);
            cur = new File(cur, parts[i]);
            if (isSymlink(cur)) return false;
            if (cur.isDirectory()) continue;
            if (lexists(cur)) {
                String aRel = curRel.toString();
                String oh = orig.get(aRel);
                if (oh == null || newHashes.containsKey(aRel)
                        || !oh.equals(sha256(cur)))
                    return false;
                if (!deleteRecChecked(cur)) return false;
            }
            if (!cur.mkdirs() && !cur.isDirectory()) return false;
        }
        return true;
    }



    // sha256 缓存：path -> {size, mtime, hash}，文件没变不重算；
    // 超大文件不算哈希（标 modifiedUnknown），避免列目录卡死。
    String sha256Cached(File f) throws Exception {
        String key = f.getAbsolutePath();
        Object[] c = shaCache.get(key);
        if (c != null && ((Long) c[0]).longValue() == f.length()
                && ((Long) c[1]).longValue() == f.lastModified())
            return (String) c[2];
        String h = sha256(f);
        if (shaCache.size() > 2000) shaCache.clear();
        shaCache.put(key, new Object[]{Long.valueOf(f.length()),
                Long.valueOf(f.lastModified()), h});
        return h;
    }

    @JavascriptInterface
    public String listDir(String path) {
        try {
            host.checkInterrupted();
            File dir = new File(path == null ? "" : path);
            if (!dir.exists())
                return "ERROR: 目录不存在: " + path + "（不是空目录）";
            if (!dir.isDirectory())
                return "ERROR: 不是目录: " + path;
            File[] files = dir.listFiles();
            if (files == null)
                return "ERROR: 目录不可读: " + path + "（不是空目录）";
            JSONArray arr = new JSONArray();
            if (files != null) {
                java.util.Arrays.sort(files, new java.util.Comparator<File>() {
                    public int compare(File a, File b) {
                        if (a.isDirectory() != b.isDirectory())
                            return a.isDirectory() ? -1 : 1;
                        return a.getName().compareToIgnoreCase(b.getName());
                    }
                });
                java.util.Map<String, String> orig = null;
                File wsRoot = null;
                File probe = dir;
                while (probe != null) {
                    if (new File(probe, ".orig_hashes").exists()) { wsRoot = probe; break; }
                    probe = probe.getParentFile();
                }
                java.util.Map<String, Long> origSz = null;
                if (wsRoot != null) {
                    orig = origHashes(wsRoot);
                    origSz = origSizes(wsRoot);
                }
                // 列目录哈希预算：大文件/多文件不卡死界面，超预算标未知不猜
                long hashBudget = 32L * 1024 * 1024;
                int shown = 0;
                for (File f : files) {
                    host.checkInterrupted();
                    if (f.getName().equals(".opened")
                            || f.getName().equals(".orig_hashes")) continue;
                    if (shown >= 2000) {
                        // 截断仍保持合法 JSON 数组，末尾放标记项不污染结构
                        JSONObject t = new JSONObject();
                        t.put("name", "…(已截断，共 " + files.length + " 项)");
                        t.put("path", dir.getAbsolutePath());
                        t.put("dir", false); t.put("size", 0);
                        t.put("mtime", 0); t.put("modified", false);
                        t.put("modifiedUnknown", true);
                        t.put("truncated", true);
                        arr.put(t);
                        break;
                    }
                    shown++;
                    JSONObject o = new JSONObject();
                    o.put("name", f.getName());
                    o.put("path", f.getAbsolutePath());
                    o.put("dir", f.isDirectory());
                    o.put("symlink", isSymlink(f));
                    o.put("size", f.isDirectory() ? 0 : f.length());
                    o.put("mtime", f.lastModified());
                    boolean modified = false, modifiedUnknown = false;
                    if (orig != null && !f.isDirectory() && !isSymlink(f)) {
                        String rel = wsRoot.toURI().relativize(f.toURI()).getPath();
                        String oh = orig.get(rel);
                        Long osz = origSz == null ? null : origSz.get(rel);
                        if (oh == null) modified = true;
                        else if (osz != null && osz.longValue() != f.length())
                            modified = true; // 大小已变，不用哈希
                        else if (shaCache.get(f.getAbsolutePath()) != null)
                            modified = !oh.equals(sha256Cached(f));
                        else if (f.length() > 16L * 1024 * 1024
                                || f.length() > hashBudget)
                            modifiedUnknown = true; // 大文件列目录不现算哈希
                        else {
                            hashBudget -= f.length();
                            modified = !oh.equals(sha256Cached(f));
                        }
                    } else if (orig != null && isSymlink(f)) {
                        modifiedUnknown = true;
                    }
                    o.put("modified", modified);
                    o.put("modifiedUnknown", modifiedUnknown);
                    arr.put(o);
                }
            }
            return arr.toString();
        } catch (InterruptedException e) { return "ERROR: 已取消"; }
        catch (Exception e) {
            return "ERROR: 列目录失败: " + e.getMessage()
                    + "（不是空目录）";
        }
    }


    @JavascriptInterface
    public String readFile(String path) {
        try {
            File f = new File(path);
            if (f.length() > 4 * 1024 * 1024)
                return "ERROR: 文件太大（" + f.length() + " 字节），用分段读取";
            FileInputStream in = new FileInputStream(f);
            byte[] data = new byte[(int) f.length()];
            try {
                int off = 0, n;
                while ((n = in.read(data, off, data.length - off)) > 0) off += n;
            } finally {
                try { in.close(); } catch (Exception ignored) {}
            }
            for (byte b : data) if (b == 0) return "ERROR: 二进制文件，不能文本编辑";
            return new String(data, "UTF-8");
        } catch (Exception e) {
            return "ERROR: " + e.getMessage();
        }
    }


    @JavascriptInterface
    public String writeFile(String path, String content) {
        java.util.concurrent.locks.ReentrantLock lock = null;
        try { lock = lockWsForPath(path); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: 已取消（等待同工作区锁时取消，未落盘）";
        }
        try { return writeFileLocked(path, content); }
        finally { if (lock != null) lock.unlock(); }
    }
    String writeFileLocked(String path, String content) {
        try {
            host.checkInterrupted();
            File target = new File(path);
            if (target.isDirectory() && !isSymlink(target))
                return "ERROR: 目标是目录: " + path;
            String mut = mutationGuard("write_file", path);
            if (mut == null) captureChecked(path);
            writeBytesAtomic(target,
                    (content == null ? "" : content).getBytes("UTF-8"));
            return "OK" + rollbackScopeNote(path) + mutationDone(mut);
        } catch (InterruptedException e) {
            return "ERROR: 已取消（未落盘，原文件未动）";
        }
        catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }

    java.util.List<TextEdits.Edit> editsOf(String json) throws Exception {
        JSONArray a = new JSONArray(json);
        java.util.List<TextEdits.Edit> out = new ArrayList<TextEdits.Edit>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            TextEdits.Edit e = new TextEdits.Edit();
            e.action = o.getString("action");
            e.path = o.getString("path");
            e.old = o.optString("expected_old");
            e.text = o.optString("text");
            e.count = o.optInt("expected_count", 1);
            out.add(e);
        }
        return out;
    }

    /** 只计算不写盘：返回每个文件的变更片段和当前指纹。 */
    public String previewEdits(String editsJson) {
        try {
            JSONArray files = new JSONArray();
            for (TextEdits.Result r : TextEdits.compute(editsOf(editsJson))) {
                String[] h = TextEdits.hunk(r.oldText, r.newText);
                files.put(new JSONObject().put("path", r.path).put("before", r.before)
                        .put("line", h[0]).put("old", h[1]).put("new", h[2])
                        .put("kind", r.oldText == null ? "新建" : r.newText == null ? "删除" : "修改"));
            }
            return files.toString();
        } catch (Exception e) {
            return "ERROR: 未修改任何文件：" + e.getMessage();
        }
    }

    /** expectedJson 为 {路径: 预览时的指纹}；期间文件变过就整体拒绝。 */
    public String applyEdits(String ws, String editsJson, String expectedJson) {
        java.util.concurrent.locks.ReentrantLock lock = null;
        try {
            lock = lockWs(ws);
            JSONObject expected = new JSONObject(expectedJson);
            java.util.List<TextEdits.Result> rs = TextEdits.compute(editsOf(editsJson));
            java.util.List<FileTransaction.Change> changes =
                    new ArrayList<FileTransaction.Change>();
            StringBuilder sum = new StringBuilder();
            for (TextEdits.Result r : rs) {
                if (!r.before.equals(expected.optString(r.path)))
                    return "ERROR: 预览之后文件被改过，未修改任何文件：" + r.path;
                byte[] data = r.newText == null ? null : r.newText.getBytes("UTF-8");
                changes.add(new FileTransaction.Change(new File(r.path), data, r.before));
                sum.append("\n- ").append(r.oldText == null ? "新建 " : data == null ? "删除 " : "修改 ")
                        .append(r.path).append(data == null ? "" : " SHA-256 " + TaskRules.sha256(data));
            }
            String root = new File(ws).getCanonicalPath() + File.separator;
            for (FileTransaction.Change c : changes)
                if (!c.target.getPath().startsWith(root))
                    return "ERROR: 路径在工作区外，未修改任何文件：" + c.target;
            for (FileTransaction.Change c : changes) captureCheckedStrict(ws, c.target.getPath());
            host.checkInterrupted();
            FileTransaction.apply(new File(ws), new File(host.getFilesDir(), "tx"), changes,
                    new FileTransaction.Check() {
                public String problem(File f, byte[] d) { return ""; }
            });
            return "[状态: verified] " + changes.size() + " 个文件已一起修改并逐个复读确认" + sum
                    + rollbackScopeNote(changes.get(0).target.getPath());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: 已取消，未修改任何文件";
        } catch (Exception e) {
            return "ERROR: 多文件修改未生效：" + e.getMessage();
        } finally {
            if (lock != null) lock.unlock();
        }
    }

    /**
     * 精确文本补丁：只有旧文本出现次数与 expectedCount 完全一致才写入。
     * 与普通 writeFile 不同，该方法在同工作区锁内完成读取、匹配、快照捕获和原子写入，
     * 防止 AI 基于过期内容覆盖用户刚刚修改的文件。
     */
    @JavascriptInterface
    public String replaceText(String path, String expectedOld,
                              String replacement, int expectedCount) {
        java.util.concurrent.locks.ReentrantLock lock = null;
        try {
            if (path == null || expectedOld == null || expectedOld.length() == 0)
                return "ERROR: path/expectedOld 不能为空";
            if (expectedOld.length() > 1024 * 1024
                    || (replacement != null && replacement.length() > 4 * 1024 * 1024))
                return "ERROR: 补丁文本过大";
            if (expectedCount < 1 || expectedCount > 10000)
                return "ERROR: expectedCount 须为 1..10000";
            lock = lockWsForPath(path);
            host.checkInterrupted();
            File target = new File(path);
            if (!target.isFile() || isSymlink(target))
                return "ERROR: 目标必须是普通文件，且不能是符号链接";
            if (target.length() > 4L * 1024 * 1024)
                return "ERROR: 文件超过 4MB，拒绝整文件补丁";
            // 直接读字节，不用 readFile 的 "ERROR:" 前缀判错
            //（正文以 ERROR: 开头会被误拒，v3.7 线此修合入）
            byte[] raw = java.nio.file.Files.readAllBytes(target.toPath());
            for (byte b : raw) if (b == 0)
                return "ERROR: 二进制文件，不能文本补丁";
            String before = WorkspaceController.decodeUtf8Strict(raw);
            if (before == null)
                return "ERROR: 文件不是 UTF-8 编码（可能是 GBK 等），"
                        + "文本补丁会损坏其它内容，已拒绝；文件未修改";
            int count = 0;
            int from = 0;
            while (true) {
                int at = before.indexOf(expectedOld, from);
                if (at < 0) break;
                count++;
                from = at + expectedOld.length();
            }
            if (count != expectedCount)
                return "ERROR: 补丁匹配次数不符；期望 " + expectedCount
                        + " 次，实际 " + count + " 次；文件未修改";
            String replacementText = replacement == null ? "" : replacement;
            long resultLength = (long) before.length()
                    + ((long) replacementText.length() - expectedOld.length()) * count;
            if (resultLength < 0 || resultLength > 8L * 1024 * 1024)
                return "ERROR: 补丁结果超过 8MB，拒绝写入";
            StringBuilder out = new StringBuilder((int) resultLength);
            int pos = 0;
            from = 0;
            while (true) {
                int at = before.indexOf(expectedOld, from);
                if (at < 0) break;
                out.append(before, pos, at);
                out.append(replacementText);
                pos = at + expectedOld.length();
                from = pos;
            }
            out.append(before, pos, before.length());
            String result = writeFileLocked(path, out.toString());
            if (!result.startsWith("OK")) return result;
            String scopeNote = result.substring(2);
            // 回读逐字比对才报 verified，不凭写入调用成功假报
            String after = new String(
                    java.nio.file.Files.readAllBytes(target.toPath()),
                    "UTF-8");
            if (!after.equals(out.toString()))
                return "[状态: partial] 精确补丁已写入但回读内容与预期"
                        + "不一致，请重新读取文件确认；匹配 " + count + " 处";
            return "[状态: verified] 精确补丁已原子写入并回读确认；匹配 " + count
                    + " 处；原文件 " + before.length() + " 字符，新文件 "
                    + out.length() + " 字符；SHA-256 " + sha256(target)
                    + scopeNote;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: 已取消，文件未修改";
        } catch (Exception e) {
            return "ERROR: 精确补丁失败: " + e.getMessage();
        } finally {
            if (lock != null) lock.unlock();
        }
    }

    @JavascriptInterface
    public String listProjects() {
      synchronized (listProjectsLock) {
        try {
            File[] dirs = workspaceRoot().listFiles();
            JSONArray arr = new JSONArray();
            if (dirs != null) for (File d : dirs) {
                if (!d.isDirectory()) continue;
                String dn = d.getName();
                if (dn.contains(".tmp-open-") || dn.contains(".tmp-merge-")
                        || dn.contains(".replace-bak-")
                        || dn.contains(".replace-tmp-")
                        || dn.startsWith(".trash-")) continue;
                JSONObject o = new JSONObject();
                o.put("name", d.getName());
                o.put("path", d.getAbsolutePath());
                WorkspaceController.SizeResult sr =
                        WorkspaceController.dirSizeApprox(d);
                o.put("size", sr.size);
                o.put("sizeApprox", true);
                o.put("sizeCached", sr.cached);
                o.put("sizeTruncated", sr.truncated);
                o.put("sizeExcludes", ".snapshots,out,.sandbox,_splits");
                File snaps = new File(d, ".snapshots");
                File[] sf = snaps.listFiles();
                int snapCount = 0;
                if (sf != null) for (File x : sf)
                    if (x.isDirectory() && !isSymlink(x)
                            && !x.getName().startsWith(".")) snapCount++;
                o.put("snapshots", snapCount);
                arr.put(o);
            }
            return arr.toString();
        } catch (Exception e) {
            return "ERROR: 项目列表失败: " + e.getMessage()
                    + "（不是无项目）";
        }
      }
    }

    /** 目录大小迭代遍历（v5.0.1）：旧递归每层 listFiles 全量
     *  分配 File 数组，大工作区+快照并行两次遍历堆冲 235MB。
     *  改显式栈单次遍历、可中断检查；语义不变（不跟随链接）。 */
}
