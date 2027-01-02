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
public abstract class BridgeDexTools extends BridgeSnapshot {
    BridgeDexTools(MainActivity host) { super(host); }
    DexIndexCache<DexIndex>.Lease dexIndexFor(String ws) throws Throwable {
        final java.util.List<File> fs = wsDexFiles(ws);
        if (fs.isEmpty()) return null;
        host.checkInterrupted();
        final String hash = DexIndexCache.hashFiles(fs);
        host.checkInterrupted();
        DexIndexCache<DexIndex>.Lease lease = dexIndexCache.acquire(hash,
                new DexIndexCache.Loader<DexIndex>() {
            public DexIndex load() throws Throwable {
                host.checkInterrupted();
                // 内存守卫：堆高压先 GC 复查，临界仍高则明示拒绝建
                // 索引，不硬扛到 OOM 闪退中断任务（索引可稍后重试）。
                if (MemoryGuard.heapPressure(MemoryGuard.usedHeap(),
                        MemoryGuard.maxHeap())) {
                    Runtime.getRuntime().gc();
                    if (MemoryGuard.heapCritical(MemoryGuard.usedHeap(),
                            MemoryGuard.maxHeap()))
                        throw new IllegalStateException(
                            MemoryGuard.heavyRefuseMessage(
                                    "dex_index",
                                    MemoryGuard.usedHeap(),
                                    MemoryGuard.maxHeap()));
                }
                try {
                    return DexIndex.fromFiles(fs);
                } catch (IllegalStateException e) {
                    // 索引内部取消检查点抛 IllegalStateException，
                    // 映射回 InterruptedException 走统一取消文案
                    if (Thread.currentThread().isInterrupted())
                        throw new InterruptedException("已取消（dex 索引中断）");
                    throw e;
                }
                }
            });
        // 竞态复核：哈希计算/缓存命中与使用之间 dex 可能已被改
        // （另一工具刚落盘），拿旧索引当现内容会误报。复读哈希
        // 不一致就清缓存报错重试，不静默用过期索引。
        try {
            host.checkInterrupted();
            if (!hash.equals(DexIndexCache.hashFiles(fs))) {
                dexIndexCache.clearIfKey(hash);
                throw new java.io.IOException(
                        "dex 文件在索引期间发生变化，请重试");
            }
        } catch (Throwable e) {
            lease.close(); // 取消/哈希异常不得漏租约（fd 永不释放）
            throw e;
        }
        // 缓存常驻封顶（v5.0.1）：估算超限或当前高压时只用不留，
        // 租约释放后索引即 close 回收，不长期占住大半堆；
        // 下次用重建（重建前入口守卫会先清+GC 复查）。
        try {
            long est = lease.get().estimatedRetainedBytes();
            if (!MemoryGuard.shouldRetainDexCache(
                    MemoryGuard.usedHeap(), MemoryGuard.maxHeap(), est)) {
                dexIndexCache.clearIfKey(hash);
                host.flightLog("MEM", "dex 索引不保留缓存: 估算常驻 "
                        + est + " 字节 堆已用 "
                        + MemoryGuard.usedHeap() + "/"
                        + MemoryGuard.maxHeap());
            }
        } catch (Throwable ignored) {}
        return lease;
    }
    String dexError(String what, Throwable e) {
        if (e instanceof InterruptedException) return "ERROR: 已取消";
        if (e instanceof OutOfMemoryError) {
            // OOM 清 dex 索引缓存释放堆，不崩进程（v4.4.27）
            dexIndexCache.clear();
            return "ERROR: " + what + "内存不足（OOM），已释放 dex "
                    + "索引缓存，请缩小范围/关掉其他应用后重试";
        }
        String m = e.getMessage();
        return "ERROR: " + what + "失败: "
                + e.getClass().getSimpleName()
                + (m == null || m.isEmpty() ? "" : ": " + m);
    }
    @JavascriptInterface
    public String dexIndex(final String ws) {
        return withHeavyLock("dex_index", new java.util.concurrent.Callable<String>() {
            public String call() { return dexIndexLocked(ws); }
        });
    }
    String dexIndexLocked(String ws) {
        try {
            DexIndexCache<DexIndex>.Lease lease = dexIndexFor(ws);
            if (lease == null) return "ERROR: 工作区无 classes*.dex";
            try { return lease.get().indexSummary(); }
            finally { lease.close(); }
        } catch (Throwable e) { return dexError("dex 索引", e); }
    }
    /**
     * v4.4.2 统一搜索：跨 dex 类/方法/字段/字符串（哈希缓存
     * 文件窗口索引，不整份 dex 进堆）+ 工作区文本/assets
     * 逐行流式。结果结构化带跳转目标（smali 参数/文件行）。
     * 无 dex 时只搜文件并明示，不假装搜过 dex。
     */
    public String unifiedSearch(final String ws, final String keyword,
                                final int limit) {
        return withHeavyLock("unified_search", new java.util.concurrent.Callable<String>() {
            public String call() {
                return unifiedSearchLocked(ws, keyword, limit);
            }
        });
    }
    String unifiedSearchLocked(String ws, String keyword, int limit) {
        try {
            if (keyword == null || keyword.trim().isEmpty())
                return "ERROR: 填关键词";
            File root = new File(ws == null ? "" : ws);
            if (!root.isDirectory())
                return "ERROR: 工作区目录不存在：" + ws;
            DexIndex idx = null;
            DexIndexCache<DexIndex>.Lease lease = null;
            java.util.List<String> dexNames =
                    new ArrayList<String>();
            String dexErr = null;
            try {
                lease = dexIndexFor(ws);
                idx = lease == null ? null : lease.get();
                for (File f : wsDexFiles(ws)) dexNames.add(f.getName());
            } catch (InterruptedException e) {
                throw e;
            } catch (OutOfMemoryError e) {
                // OOM 不继续硬搜文件：清索引缓存释放堆，明示 ERROR
                dexIndexCache.clear();
                return "ERROR: 统一搜索内存不足（dex 索引阶段 OOM），"
                        + "已释放 dex 索引缓存，请缩小范围或稍后重试";
            } catch (Throwable e) {
                // 守卫拒绝不降级只搜文件（v5.0.1）：临界堆下文件
                // 扫描同样分配，明示拒绝等堆释放后重试
                if (MemoryGuard.isGuardRefusal(e.getMessage()))
                    return "ERROR: " + e.getMessage();
                dexErr = e.getClass().getSimpleName() + ": "
                        + e.getMessage();
            }
            UnifiedSearch.Result r;
            try {
                r = UnifiedSearch.search(
                    root, keyword, limit, idx, dexNames,
                    new UnifiedSearch.CancelCheck() {
                        public void check()
                                throws InterruptedException {
                            host.checkInterrupted();
                        }
                    });
            } finally { if (lease != null) lease.close(); }
            if (dexErr != null)
                r.errors.add(0, "dex 索引失败（本次只搜了文件）: "
                        + dexErr);
            JSONObject o = new JSONObject();
            o.put("total", r.total);
            o.put("truncated", r.truncated);
            o.put("dexCount", r.dexCount);
            o.put("filesScanned", r.filesScanned);
            o.put("filesSkippedBinary", r.filesSkippedBinary);
            o.put("longLinesTruncated", r.longLinesTruncated);
            JSONObject byKind = new JSONObject();
            for (java.util.Map.Entry<String, Integer> e
                    : r.totalByKind.entrySet())
                byKind.put(e.getKey(), e.getValue().intValue());
            o.put("totalByKind", byKind);
            JSONObject shownKind = new JSONObject();
            for (java.util.Map.Entry<String, Integer> e
                    : r.shownByKind.entrySet())
                shownKind.put(e.getKey(), e.getValue().intValue());
            o.put("shownByKind", shownKind);
            JSONArray errs = new JSONArray();
            for (String e : r.errors) errs.put(e);
            o.put("errors", errs);
            JSONArray hits = new JSONArray();
            for (UnifiedSearch.Hit h : r.hits) {
                JSONObject j = new JSONObject();
                j.put("kind", h.kind);
                j.put("title", h.title);
                j.put("detail", h.detail);
                j.put("dexName", h.dexName);
                j.put("owner", h.owner);
                j.put("name", h.name);
                j.put("signature", h.signature);
                j.put("defined", h.defined);
                j.put("path", h.path);
                j.put("line", h.line);
                hits.put(j);
            }
            o.put("hits", hits);
            return o.toString();
        } catch (InterruptedException e) {
            return "ERROR: 已取消";
        } catch (OutOfMemoryError e) {
            dexIndexCache.clear();
            return "ERROR: 统一搜索内存不足（OOM），已释放 dex "
                    + "索引缓存，请缩小范围/关掉其他应用后重试";
        } catch (Throwable e) {
            return "ERROR: 统一搜索失败: "
                    + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? ""
                            : ": " + e.getMessage());
        }
    }
    @JavascriptInterface
    public String dexXref(final String ws, final String kind,
                          final String query) {
        return dexXref(ws, kind, query, 200);
    }
    public String dexXref(final String ws, final String kind,
                          final String query, final int limit) {
        return withHeavyLock("dex_xref", new java.util.concurrent.Callable<String>() {
            public String call() {
                return dexXrefLocked(ws, kind, query, limit);
            }
        });
    }
    String dexXrefLocked(String ws, String kind, String query,
                                 int limit) {
        try {
            DexIndexCache<DexIndex>.Lease lease = dexIndexFor(ws);
            if (lease == null) return "ERROR: 工作区无 classes*.dex";
            int lim = limit <= 0 ? 200 : Math.min(1000, limit);
            try { return lease.get().xrefText(kind == null ? "" : kind,
                    query == null ? "" : query, lim); }
            finally { lease.close(); }
        } catch (Throwable e) { return dexError("xref", e); }
    }
    @JavascriptInterface
    public String methodDetail(final String ws, final String cls,
                               final String method) {
        return withHeavyLock("method_detail", new java.util.concurrent.Callable<String>() {
            public String call() {
                return methodDetailLocked(ws, cls, method);
            }
        });
    }
    String methodDetailLocked(String ws, String cls, String method) {
        try {
            DexIndexCache<DexIndex>.Lease lease = dexIndexFor(ws);
            if (lease == null) return "ERROR: 工作区无 classes*.dex";
            try { return lease.get().methodDetailTextCapped(
                    (cls == null ? "" : cls) + "->"
                    + (method == null ? "" : method), 200000)
                    + "\n注：smali 风格反汇编子集，未覆盖指令已标注；"
                    + "Java 反编译未集成 JADX，不冒充。"; }
            finally { lease.close(); }
        } catch (Throwable e) { return dexError("方法详情", e); }
    }

    // ---- 阶段3：jadx 只读反编译 + DexKit 混淆定位（只读）----
    // 两者均同进程运行、未做独立进程隔离：重型锁串行 +
    // MemoryGuard 入口守卫（heavyMustRefuse 临界拒绝）+
    // 后端输入封顶/堆估算。桥方法不带 @JavascriptInterface，
    // 只经 callAsync dispatch（过 InjectGuard/取消登记）。
    public String jadxDecompile(final String ws, final String cls,
                                final String method,
                                final String signature,
                                final String dexName,
                                final int offset,
                                final int maxChars) {
        return withHeavyLock("jadx_decompile",
                new java.util.concurrent.Callable<String>() {
            public String call() {
                return jadxDecompileLocked(ws, cls, method, signature,
                        dexName, offset, maxChars);
            }
        });
    }
    String jadxDecompileLocked(String ws, String cls,
                                       String method, String signature,
                                       String dexName, int offset,
                                       int maxChars) {
        try {
            host.checkInterrupted();
            java.util.List<File> dexes = wsDexFiles(ws);
            if (dexes.isEmpty()) return "ERROR: 工作区无 classes*.dex";
            long workspaceBytes = 0;
            for (File f : dexes) workspaceBytes += f.length();
            java.util.List<File> inputs =
                    new java.util.ArrayList<File>();
            if (dexName != null && !dexName.isEmpty()) {
                for (File f : dexes)
                    if (f.getName().equals(dexName)) inputs.add(f);
                if (inputs.isEmpty())
                    return "ERROR: 指定 dexName=" + dexName
                            + " 不在工作区，未反编译";
            } else if (dexes.size() == 1) {
                inputs.addAll(dexes);
            } else {
                // 多 dex 大包降级：索引定位目标类所在单 dex，
                // 只喂该 dex，不整包 load。守卫拒绝不回退全量。
                StringBuilder reason = new StringBuilder();
                int[] dup = new int[]{1};
                File target = null;
                StringBuilder cand = new StringBuilder();
                for (File f : dexes) {
                    if (cand.length() > 0) cand.append(", ");
                    cand.append(f.getName()).append("(")
                        .append(f.length()).append("B)");
                }
                try {
                    target = locateDexFor(ws, cls,
                            method == null ? "" : method,
                            signature == null ? "" : signature, "",
                            reason, dup);
                } catch (InterruptedException e) {
                    throw e;
                } catch (OutOfMemoryError e) {
                    throw e;
                } catch (Throwable e) {
                    if (MemoryGuard.isGuardRefusal(e.getMessage()))
                        return "ERROR: " + e.getMessage();
                    // v7.4.0 定位失败不回退全量 dex（堆守卫按全量
                    // 估算必拒）：明示请指定 dexName 并列候选
                    return "ERROR: 无法定位类 " + cls + " 所在 dex（"
                            + e.getClass().getSimpleName() + ": "
                            + e.getMessage() + "），未反编译；"
                            + "请指定 dexName 只喂单 dex，候选: "
                            + cand;
                }
                if (target != null) {
                    inputs.add(target);
                } else if (inputs.isEmpty()) {
                    return "ERROR: 未找到可反编译的类 " + cls
                            + "（" + reason + "；先用 dex_search "
                            + "classes 确认 defined 全名，或指定 "
                            + "dexName 只喂单 dex，候选: " + cand + "）";
                }
            }
            host.checkInterrupted();
            // 释放 dex 索引缓存堆给 jadx（守卫估算只按单 dex 输入，
            // 索引常驻会把已用堆顶高误拒）
            dexIndexCache.clear();
            return JadxBackend.decompile(inputs, workspaceBytes,
                    dexes.size(), cls, method, signature, offset,
                    maxChars, MemoryGuard.usedHeap(),
                    MemoryGuard.maxHeap());
        } catch (InterruptedException e) {
            return "ERROR: 已取消（jadx 反编译未完成，只读无写回）";
        } catch (OutOfMemoryError e) {
            dexIndexCache.clear();
            return "ERROR: jadx 反编译内存不足（OOM），已释放 dex "
                    + "索引缓存；请指定 dexName 只喂单 dex、缩小"
                    + "目标类或重开 App 后重试（同进程运行无隔离，"
                    + "守卫为估算不保证不 OOM）";
        } catch (IllegalArgumentException e) {
            return "ERROR: " + e.getMessage();
        } catch (IllegalStateException e) {
            return "ERROR: " + e.getMessage();
        } catch (Throwable e) {
            return dexError("jadx 反编译", e);
        }
    }
    public String dexkitQuery(final String ws, final String mode,
                              final String paramsJson) {
        return withHeavyLock("dexkit_query",
                new java.util.concurrent.Callable<String>() {
            public String call() {
                return dexkitQueryLocked(ws, mode, paramsJson);
            }
        });
    }
    String dexkitQueryLocked(String ws, String mode,
                                     String paramsJson) {
        try {
            host.checkInterrupted();
            java.util.List<File> dexes = wsDexFiles(ws);
            if (dexes.isEmpty()) return "ERROR: 工作区无 classes*.dex";
            java.util.Map<String, String> params =
                    new java.util.HashMap<String, String>();
            if (paramsJson != null && !paramsJson.trim().isEmpty()) {
                JSONObject o = new JSONObject(paramsJson);
                java.util.Iterator<String> keys = o.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    Object v = o.opt(k);
                    if (v instanceof JSONArray) {
                        JSONArray arr = (JSONArray) v;
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < arr.length(); i++) {
                            if (i > 0) sb.append(",");
                            sb.append(arr.optString(i));
                        }
                        params.put(k, sb.toString());
                    } else if (v != null
                            && v != JSONObject.NULL) {
                        params.put(k, String.valueOf(v));
                    }
                }
            }
            host.checkInterrupted();
            dexIndexCache.clear();
            return DexKitBackend.query(dexes, mode, params,
                    MemoryGuard.usedHeap(), MemoryGuard.maxHeap());
        } catch (InterruptedException e) {
            return "ERROR: 已取消（DexKit 查询未完成，只读无写回）";
        } catch (OutOfMemoryError e) {
            dexIndexCache.clear();
            return "ERROR: DexKit 查询内存不足（OOM），已释放 dex "
                    + "索引缓存；请收窄条件/缩小 dex 范围或重开 "
                    + "App 后重试（native 同进程无隔离）";
        } catch (IllegalArgumentException e) {
            return "ERROR: " + e.getMessage();
        } catch (IllegalStateException e) {
            return "ERROR: " + e.getMessage();
        } catch (Throwable e) {
            return dexError("DexKit 查询", e);
        }
    }

    // ---- v4.2 迭代2-5：smali 导出/校验/方法补丁 + arsc 条目级编辑 ----
    // 注意：这些方法不带 @JavascriptInterface——只能经 callAsync
    // dispatch 进入（过 InjectGuard/取消/超时闸门），JS 直达会
    // 绕过注入拦截与取消登记。dispatch 表已登记全部方法名。
    /** smali 导出文本上限（字符）：边生成边封顶，超限截断并打
     *  不可补丁标记（v4.4.27，旧版全量生成后才截断）。 */
    /** 整类导出方法数上限：大类超限明示截断，建议按方法导出。 */
    /** smali 输入文本上限（字符）。 */

    /** 跨 dex 试探时的良性失败：该 dex 本就未定义目标。 */
    boolean isBenignDexMiss(String err) { return WorkspaceController.isBenignDexMiss(err); }

    /**
     * 用哈希缓存索引定位目标类/方法所在 dex（新工具走缓存，
     * 不再逐 dex 读入重建索引试探）。返回 dex 文件；未定义
     * 返回 null 并把原因写入 reason；索引构建失败抛异常，
     * 调用方回退逐 dex 试探并保留各 dex 失败原因。
     * duplicateCount[0] 回填定义次数（>1 表示多 dex 重复定义）。
     */
    File locateDexFor(String ws, String cls, String method,
                              String signature, String dexName,
                              StringBuilder reason,
                              int[] duplicateCount) throws Throwable {
        java.util.List<File> fs = wsDexFiles(ws);
        if (fs.isEmpty()) {
            reason.append("工作区无 classes*.dex");
            return null;
        }
        DexIndexCache<DexIndex>.Lease lease = dexIndexFor(ws);
        if (lease == null) {
            reason.append("工作区无 classes*.dex");
            return null;
        }
        DexIndex idx = lease.get();
        try {
        int dexIdx = -1;
        if (method == null || method.isEmpty()) {
            DexIndex.ClassEntry ce = idx.classEntry(cls);
            if (ce == null || !ce.defined) {
                reason.append("class not defined in dex: ").append(cls);
                return null;
            }
            dexIdx = ce.dexIndex;
            duplicateCount[0] = Math.max(1, ce.definedCount);
        } else {
            DexIndex.MethodDetail d = idx.methodDetail(cls, method,
                    signature == null || signature.isEmpty()
                            ? null : signature);
            if (d == null) {
                reason.append("method not found: ").append(cls)
                        .append("->").append(method);
                return null;
            }
            if (!d.defined) {
                reason.append("method referenced-only, not defined: ")
                        .append(d.full);
                return null;
            }
            dexIdx = d.dexIndex;
            duplicateCount[0] = 1;
            for (DexIndex.MethodEntry me : idx.methods()) {
                if (me.full.equals(d.full)) {
                    duplicateCount[0] =
                            Math.max(1, me.definitionCount);
                    break;
                }
            }
        }
        if (dexIdx < 0 || dexIdx >= fs.size()) {
            reason.append("索引定位 dex 序号越界: ").append(dexIdx);
            return null;
        }
        File f = fs.get(dexIdx);
        if (dexName != null && !dexName.isEmpty()
                && !f.getName().equals(dexName)) {
            reason.append("目标定义在 ").append(f.getName())
                    .append("，与指定 dexName=").append(dexName)
                    .append(" 不一致，未处理");
            return null;
        }
        return f;
        } finally { lease.close(); }
    }

    public String smaliExport(final String ws, final String cls,
                              final String method,
                              final String signature,
                              final String dexName) {
        return withHeavyLock("smali_export", new java.util.concurrent.Callable<String>() {
            public String call() {
                return smaliExportLocked(ws, cls, method, signature,
                        dexName);
            }
        });
    }
    String smaliExportLocked(String ws, String cls, String method,
                              String signature, String dexName) {
        try {
            host.checkInterrupted();
            StringBuilder reason = new StringBuilder();
            int[] dup = new int[]{1};
            File target = null;
            String indexErr = null;
            try {
                target = locateDexFor(ws, cls, method, signature,
                        dexName, reason, dup);
            } catch (InterruptedException e) {
                throw e;
            } catch (OutOfMemoryError e) {
                throw e; // OOM 不回退逐 dex 试探加重，外层清缓存
            } catch (Throwable e) {
                // 守卫拒绝绝不回退逐 dex 整份试探（v5.0.1 根因：
                // method_detail 被守卫拒后 smali_export 把拒绝当
                // 索引不可用，整份读 dex 建第二份索引顶爆 main）
                if (MemoryGuard.isGuardRefusal(e.getMessage()))
                    return "ERROR: " + e.getMessage();
                indexErr = e.getClass().getSimpleName() + ": "
                        + e.getMessage();
            }
            if (target == null && indexErr == null)
                return "ERROR: 未找到可导出的类/方法\n" + reason;
            StringBuilder errs = new StringBuilder();
            java.util.List<File> candidates = new ArrayList<File>();
            if (target != null) {
                candidates.add(target);
            } else {
                // 索引不可用：回退逐 dex 试探，保留每个 dex 的
                // 失败原因；一处成功但其它 dex 有非良性失败时
                // 明示，不静默只报成功。
                errs.append("dex 索引定位失败（").append(indexErr)
                        .append("），回退逐 dex 试探\n");
                for (File f : wsDexFiles(ws)) {
                    if (dexName != null && !dexName.isEmpty()
                            && !f.getName().equals(dexName)) continue;
                    candidates.add(f);
                }
            }
            String foundDex = null;
            String foundText = null;
            java.util.List<String> alsoIn = new ArrayList<String>();
            for (File f : candidates) {
                host.checkInterrupted();
                try {
                    String out;
                    if (target != null && f.equals(target)) {
                        // 索引已定位：复用缓存索引导出，不再整份
                        // 读 dex + 重建第二份索引（14:30 OOM 放大项）
                        DexIndexCache<DexIndex>.Lease lease =
                                dexIndexFor(ws);
                        if (lease == null)
                            throw new IllegalStateException(
                                    "dex 索引不可用");
                        try {
                            out = (method == null || method.isEmpty())
                                ? SmaliEngine.exportClassCapped(
                                        lease.get(), cls,
                                        SMALI_EXPORT_MAX_CHARS,
                                        SMALI_EXPORT_MAX_METHODS).text
                                : SmaliEngine.exportMethodCapped(
                                        lease.get(), cls, method,
                                        signature == null
                                                || signature.isEmpty()
                                            ? null : signature,
                                        SMALI_EXPORT_MAX_CHARS).text;
                        } finally { lease.close(); }
                    } else {
                        byte[] data = readGuardedFile(f,
                                "smali 导出 dex");
                        out = (method == null || method.isEmpty())
                            ? SmaliEngine.exportClassCapped(data, cls,
                                    SMALI_EXPORT_MAX_CHARS,
                                    SMALI_EXPORT_MAX_METHODS).text
                            : SmaliEngine.exportMethodCapped(data, cls,
                                    method,
                                    signature == null
                                            || signature.isEmpty()
                                        ? null : signature,
                                    SMALI_EXPORT_MAX_CHARS).text;
                    }
                    if (foundText == null) {
                        foundDex = f.getName();
                        foundText = out;
                    } else {
                        alsoIn.add(f.getName());
                    }
                } catch (Throwable e) {
                    if (e instanceof InterruptedException)
                        throw (InterruptedException) e;
                    if (e instanceof OutOfMemoryError)
                        throw (OutOfMemoryError) e;
                    String m = String.valueOf(e.getMessage());
                    if (!isBenignDexMiss(m))
                        errs.append(f.getName()).append(": ")
                                .append(m).append('\n');
                }
            }
            if (foundText == null)
                return "ERROR: 未找到可导出的类/方法\n" + errs
                        + reason;
            host.checkInterrupted();
            StringBuilder sb = new StringBuilder();
            sb.append("# dex: ").append(foundDex).append('\n');
            if (dup[0] > 1)
                sb.append("# 警告: 目标在 ").append(dup[0])
                        .append(" 处重复定义（多 dex），此处导出 ")
                        .append(foundDex)
                        .append(" 的定义，其余定义未导出\n");
            if (!alsoIn.isEmpty())
                sb.append("# 警告: 目标还在 ").append(alsoIn)
                        .append(" 中有定义，未导出\n");
            if (errs.length() > 0)
                sb.append("# 警告: 其它 dex 试探失败（非未定义）:\n# ")
                        .append(errs.toString().replace("\n", "\n# "))
                        .append('\n');
            if (foundText.length() > SMALI_EXPORT_MAX_CHARS) {
                // 截断必须明示且不可拿去补丁：打 UNSUPPORTED
                // 标记，smali_patch 会拒绝含标记的文本。
                sb.append(foundText.substring(0,
                        SMALI_EXPORT_MAX_CHARS));
                sb.append("\n# ").append(SmaliEngine.UNSUPPORTED_MARKER)
                        .append(" 导出已截断（原 ")
                        .append(foundText.length()).append(" 字符，上限 ")
                        .append(SMALI_EXPORT_MAX_CHARS)
                        .append("）：请按方法导出，不要用截断文本补丁\n");
            } else {
                sb.append(foundText);
            }
            sb.append("\n# ").append(SmaliEngine.SUPPORTED_NOTE);
            return sb.toString();
        } catch (Throwable e) { return dexError("smali 导出", e); }
    }
    public String smaliValidate(String text) {
        try {
            host.checkInterrupted();
            String t = text == null ? "" : text;
            if (t.length() > SMALI_INPUT_MAX_CHARS)
                return Verify.failed("smali 文本过大（" + t.length()
                        + " 字符，上限 " + SMALI_INPUT_MAX_CHARS
                        + "），未校验");
            SmaliEngine.ValidationResult r =
                SmaliEngine.validateSmali(t);
            host.checkInterrupted();
            java.util.List<String> warns = new ArrayList<String>();
            for (SmaliEngine.Issue issue : r.issues)
                if (!issue.error) warns.add(issue.toString());
            // 有 warning 不报 verified（Verify.result 中央降档）
            return Verify.result(r.ok ? Verify.VERIFIED : Verify.FAILED,
                r.summary() + "\n" + SmaliEngine.SUPPORTED_NOTE,
                Verify.list("smali 解析/汇编子集校验（错误带行号）"),
                warns);
        } catch (InterruptedException e) {
            return Verify.failed("已取消");
        } catch (Exception e) {
            return Verify.failed("smali 校验异常: " + e.getMessage());
        }
    }
    public String smaliPatch(String ws, String cls, String method,
                             String signature, String smali,
                             String dexName) {
        return smaliPatch(ws, cls, method, signature, smali, dexName, "");
    }
    /** backend 分发：空/legacy=自研引擎快速路径（等长/加长，引用须已在
     *  id 池）；dexlib2=结构级整 dex 重写（新增引用/类/方法/payload，
     *  见 Dexlib2Backend.NOTE）。未知 backend 明确拒绝不猜。 */
    public String smaliPatch(String ws, String cls, String method,
                             String signature, String smali,
                             String dexName, String backend) {
        if (backend == null || backend.isEmpty()
                || "legacy".equals(backend))
            return smaliPatchLegacy(ws, cls, method, signature, smali,
                    dexName);
        if ("dexlib2".equals(backend))
            return smaliPatchDexlib2(ws, cls, method, signature, smali,
                    dexName);
        return Verify.failed("未知 backend=" + backend
                + "（只支持 legacy/dexlib2），未修改");
    }
    String smaliPatchLegacy(String ws, String cls, String method,
                             String signature, String smali,
                             String dexName) {
        if (smali != null && smali.length() > SMALI_INPUT_MAX_CHARS)
            return Verify.failed("smali 文本过大（" + smali.length()
                    + " 字符，上限 " + SMALI_INPUT_MAX_CHARS
                    + "），未修改");
        java.util.concurrent.locks.ReentrantLock lock;
        try { lock = lockWs(ws); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Verify.failed("已取消（等待同工作区锁时取消，未修改）");
        }
        boolean written = false;
        try {
            host.checkInterrupted();
            String gate = heavyGate("smali_patch");
            if (gate != null)
                return Verify.failed(gate.replaceFirst("^ERROR: ", "")
                        + "，未修改");
            // 先用缓存索引定位：唯一定义只补该 dex；重复定义或
            // 索引不可用才逐 dex 试探（保留各 dex 失败原因）。
            StringBuilder reason = new StringBuilder();
            int[] dup = new int[]{1};
            File located = null;
            String indexErr = null;
            try {
                located = locateDexFor(ws, cls, method, signature,
                        dexName, reason, dup);
            } catch (InterruptedException e) {
                throw e;
            } catch (Throwable e) {
                if (MemoryGuard.isGuardRefusal(e.getMessage()))
                    return Verify.failed(e.getMessage() + "，未修改");
                indexErr = e.getClass().getSimpleName() + ": "
                        + e.getMessage();
            }
            if (located == null && indexErr == null)
                return Verify.failed("smali 方法补丁失败，未修改\n"
                        + reason + "\n" + SmaliEngine.SUPPORTED_NOTE);
            java.util.List<File> targets = new ArrayList<File>();
            if (located != null && dup[0] <= 1) {
                targets.add(located);
            } else {
                for (File f : wsDexFiles(ws))
                    if (dexName == null || dexName.isEmpty()
                            || f.getName().equals(dexName))
                        targets.add(f);
            }
            if (targets.isEmpty())
                return Verify.failed("工作区无目标 dex，未修改");
            // 先在内存对全部候选 dex 试补丁：恰好一个成功才落盘，
            // 多个成功说明目标不唯一，要求指定 dexName，不猜。
            File hitFile = null;
            SmaliEngine.PatchResult hit = null;
            byte[] hitOriginal = null;
            StringBuilder errs = new StringBuilder();
            StringBuilder benign = new StringBuilder();
            if (indexErr != null)
                errs.append("dex 索引定位失败（").append(indexErr)
                        .append("），回退逐 dex 试探\n");
            if (dup[0] > 1)
                errs.append("目标在 ").append(dup[0])
                        .append(" 处重复定义，逐 dex 试探\n");
            for (File f : targets) {
                host.checkInterrupted();
                byte[] data = readGuardedFile(f, "smali 补丁 dex");
                SmaliEngine.PatchResult r = SmaliEngine.patchMethod(
                    data, cls, method,
                    signature == null || signature.isEmpty()
                            ? null : signature,
                    smali == null ? "" : smali);
                if (r.ok) {
                    if (hit != null)
                        return Verify.failed(
                            "目标方法在多个 dex 中都可补丁（"
                            + hitFile.getName() + " 与 " + f.getName()
                            + "），请指定 dexName，未修改\n" + errs);
                    hit = r; hitFile = f; hitOriginal = data;
                } else if (isBenignDexMiss(r.error)) {
                    benign.append(f.getName()).append(": ")
                            .append(r.error).append('\n');
                } else {
                    errs.append(f.getName()).append(": ")
                            .append(r.error).append('\n');
                }
            }
            if (hit == null)
                return Verify.failed("smali 方法补丁失败，未修改\n"
                    + errs + benign + SmaliEngine.SUPPORTED_NOTE);
            // 补丁与原 dex 字节相同 = 无实际变更，不落盘不报 verified
            if (java.util.Arrays.equals(hit.newDex, hitOriginal))
                return Verify.unverified(
                        "补丁后 dex 与原文件字节相同，无实际变更，未写入",
                        Verify.list(hit.summary()));
            host.checkInterrupted();
            captureCheckedStrict(ws, hitFile.getAbsolutePath());
            written = true; // 写动作开始：此后异常都可能已落盘
            writeBytesAtomic(hitFile, hit.newDex);
            dexIndexCache.clear();
            // 落盘复读：字节须与补丁产物逐字节一致，且 dex 校验通过
            byte[] reread = java.nio.file.Files.readAllBytes(
                    hitFile.toPath());
            if (!java.util.Arrays.equals(reread, hit.newDex))
                return Verify.failed("补丁已落盘但复读字节与补丁产物"
                    + "不一致，请用快照回滚",
                    Verify.list(hit.summary()));
            String verr = DexTools.validateError(reread);
            if (verr != null)
                return Verify.failed("补丁已落盘但复读 dex 校验失败: "
                    + verr + "，请用快照回滚",
                    Verify.list(hit.summary()));
            java.util.List<String> checks = Verify.list(
                "内存汇编+DexTools.validate 通过后才落盘",
                "落盘复读 " + hitFile.getName()
                        + " 与补丁产物逐字节一致且 dex 校验通过",
                hit.summary());
            if (benign.length() > 0)
                checks.add("其余 dex 未定义该方法:\n" + benign);
            java.util.List<String> warns =
                    new ArrayList<String>(hit.warnings);
            // 其它 dex 有非良性失败（重复定义补不了等）：保留原因
            // 并降档，不假 verified
            if (errs.length() > 0)
                warns.add("其它 dex 补丁试探失败（可能有未补的重复"
                        + "定义）:\n" + errs);
            return Verify.result(
                warns.isEmpty() ? Verify.VERIFIED : Verify.PARTIAL,
                "smali 方法补丁完成: " + hitFile.getName() + " "
                + hit.target + "\n" + SmaliEngine.SUPPORTED_NOTE,
                checks, warns);
        } catch (InterruptedException e) {
            return Verify.failed(written
                    ? "已取消，但补丁可能已落盘，请用快照核对/回滚"
                    : "已取消（未落盘）");
        } catch (Exception e) {
            return Verify.failed("smali 方法补丁失败: " + e.getMessage()
                    + (written ? "（补丁可能已落盘，请用快照核对/回滚）"
                               : "（未落盘）"));
        } finally { lock.unlock(); }
    }
    /** dexlib2 结构级补丁：重型锁串行 + 入口内存守卫（heavyGate 临界
     *  拒绝不回退）+ 单 dex 上限/堆估算守卫（Dexlib2Backend 内）；
     *  落盘前内存整写+结构校验+回读，落盘后复读逐字节+校验。 */
    String smaliPatchDexlib2(final String ws, final String cls,
                                     final String method,
                                     final String signature,
                                     final String smali,
                                     final String dexName) {
        if (smali != null && smali.length() > SMALI_INPUT_MAX_CHARS)
            return Verify.failed("smali 文本过大（" + smali.length()
                    + " 字符，上限 " + SMALI_INPUT_MAX_CHARS
                    + "），未修改");
        java.util.concurrent.locks.ReentrantLock lock;
        try { lock = lockWs(ws); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Verify.failed("已取消（等待同工作区锁时取消，未修改）");
        }
        try {
            return withHeavyLock("smali_patch_dexlib2",
                    new java.util.concurrent.Callable<String>() {
                public String call() {
                    return smaliPatchDexlib2Locked(ws, cls, method,
                            signature, smali, dexName);
                }
            });
        } finally { lock.unlock(); }
    }
    String smaliPatchDexlib2Locked(String ws, String cls,
                                           String method,
                                           String signature,
                                           String smali,
                                           String dexName) {
        boolean written = false;
        try {
            host.checkInterrupted();
            java.util.List<File> dexes = wsDexFiles(ws);
            if (dexes.isEmpty())
                return Verify.failed("工作区无 classes*.dex，未修改");
            File target = null;
            if (dexName != null && !dexName.isEmpty()) {
                for (File f : dexes)
                    if (f.getName().equals(dexName)) target = f;
                if (target == null)
                    return Verify.failed("指定 dexName=" + dexName
                            + " 不在工作区，未修改");
            } else if (dexes.size() == 1) {
                target = dexes.get(0);
            } else {
                // 多 dex：按目标类定义定位；新类/重复定义须指定 dexName，
                // 不猜落点。守卫拒绝不回退逐 dex 整份读。
                String effCls = Dexlib2Backend.declaredClass(smali);
                if (effCls == null) effCls = cls;
                StringBuilder reason = new StringBuilder();
                int[] dup = new int[]{1};
                try {
                    target = locateDexFor(ws, effCls, "", "", "",
                            reason, dup);
                } catch (Throwable e) {
                    if (e instanceof InterruptedException)
                        throw (InterruptedException) e;
                    return Verify.failed("dex 定位失败，未修改: "
                            + e.getMessage());
                }
                if (target == null)
                    return Verify.failed("多 dex 工作区无法定位目标类 "
                            + effCls + "（" + reason
                            + "），请指定 dexName，未修改");
                if (dup[0] > 1)
                    return Verify.failed("目标类在 " + dup[0]
                            + " 个 dex 重复定义，请指定 dexName，未修改");
            }
            if (target.length() > Dexlib2Backend.MAX_DEX_BYTES)
                return Verify.failed("目标 dex " + target.getName()
                        + " 过大（" + target.length() + " 字节，上限 "
                        + Dexlib2Backend.MAX_DEX_BYTES
                        + "）：dexlib2 整写内存峰值过高，未修改\n"
                        + Dexlib2Backend.NOTE);
            byte[] data = readGuardedFile(target, "dexlib2 补丁 dex");
            host.checkInterrupted();
            Dexlib2Backend.Result r = Dexlib2Backend.patch(data, cls,
                    method, signature, smali == null ? "" : smali);
            if (!r.ok)
                return Verify.failed("dexlib2 补丁失败，未修改: "
                        + r.error + "\n" + Dexlib2Backend.NOTE);
            if (java.util.Arrays.equals(r.newDex, data))
                return Verify.unverified(
                        "补丁后 dex 与原文件字节相同，无实际变更，未写入",
                        Verify.list(r.summary()));
            host.checkInterrupted();
            captureCheckedStrict(ws, target.getAbsolutePath());
            written = true;
            writeBytesAtomic(target, r.newDex);
            dexIndexCache.clear();
            byte[] reread = java.nio.file.Files.readAllBytes(
                    target.toPath());
            if (!java.util.Arrays.equals(reread, r.newDex))
                return Verify.failed("补丁已落盘但复读字节与产物不一致，"
                        + "请用快照回滚", Verify.list(r.summary()));
            String verr = DexTools.validateError(reread);
            if (verr != null)
                return Verify.failed("补丁已落盘但复读 dex 校验失败: "
                        + verr + "，请用快照回滚",
                        Verify.list(r.summary()));
            java.util.List<String> checks = Verify.list(
                    "dexlib2 整 dex 重写+结构校验+回读通过后才落盘",
                    "落盘复读 " + target.getName()
                            + " 与产物逐字节一致且 dex 校验通过",
                    r.summary());
            return Verify.result(
                    r.warnings.isEmpty() ? Verify.VERIFIED : Verify.PARTIAL,
                    "dexlib2 补丁完成: " + target.getName() + " "
                    + r.mode + " " + r.target + "\n"
                    + Dexlib2Backend.NOTE,
                    checks, new ArrayList<String>(r.warnings));
        } catch (InterruptedException e) {
            return Verify.failed(written
                    ? "已取消，但补丁可能已落盘，请用快照核对/回滚"
                    : "已取消（未落盘）");
        } catch (OutOfMemoryError e) {
            return Verify.failed("dexlib2 补丁内存不足（OOM）"
                    + (written ? "，补丁可能已落盘，请用快照核对/回滚"
                               : "，未落盘") + oomDiagnostic());
        } catch (Exception e) {
            return Verify.failed("dexlib2 补丁失败: " + e.getMessage()
                    + (written ? "（补丁可能已落盘，请用快照核对/回滚）"
                               : "（未落盘）"));
        }
    }
    public String arscEntries(String ws, int limit) {
        return arscEntries(ws, limit, 0);
    }
    /** 分页列条目：offset 跳过前 N 条，limit 每页条数（上限 1000）。 */
    public String arscEntries(String ws, int limit, int offset) {
        try {
            host.checkInterrupted();
            File f = new File(ws, "resources.arsc");
            if (!f.isFile()) return "ERROR: 工作区无 resources.arsc";
            byte[] data = readGuardedFile(f, "resources.arsc 条目分页");
            host.checkInterrupted();
            int total = Arsc.countStringEntries(data);
            int lim = Math.max(1, Math.min(1000, limit));
            int off = Math.max(0, offset);
            java.util.List<Arsc.StringEntry> page =
                Arsc.listStringEntries(data, off, lim);
            host.checkInterrupted();
            StringBuilder sb = new StringBuilder();
            sb.append("arsc 字符串条目共 ").append(total)
              .append(" 条，offset=").append(off)
              .append(" 显示 ").append(page.size()).append(" 条");
            if (off + page.size() < total)
                sb.append("，下一页 offset=").append(off + page.size());
            sb.append('\n');
            for (Arsc.StringEntry e : page) {
                String v = e.value == null ? "" : e.value;
                if (v.length() > 500)
                    v = v.substring(0, 500) + "…(共" + v.length() + "字)";
                sb.append(e.resIdText()).append(' ')
                  .append(e.packageName).append(':')
                  .append(e.typeName).append('/').append(e.key)
                  .append(" cfg").append(e.configIndex)
                  .append(" = \"").append(v).append("\"\n");
            }
            sb.append(Arsc.EDIT_NOTE);
            return sb.toString();
        } catch (Throwable e) { return dexError("arsc 条目", e); }
    }
    public String arscConsistency(String ws) {
        try {
            host.checkInterrupted();
            File f = new File(ws, "resources.arsc");
            if (!f.isFile()) return Verify.failed("工作区无 resources.arsc");
            byte[] data = readGuardedFile(f, "resources.arsc 一致性检查");
            host.checkInterrupted();
            Arsc.ConsistencyReport r = Arsc.checkConsistency(data);
            host.checkInterrupted();
            // warnings（如 style span 越界）不吞：中央降档不报 verified
            return Verify.result(r.ok ? Verify.VERIFIED : Verify.FAILED,
                r.summary() + "\n" + Arsc.EDIT_NOTE,
                Verify.list("arsc 结构/引用一致性检查"), r.warnings);
        } catch (InterruptedException e) {
            return Verify.failed("已取消");
        } catch (Exception e) {
            return Verify.failed("arsc 一致性检查失败: "
                    + e.getMessage());
        }
    }
    public String arscEntryEdit(String ws, String resIdText,
                                String newValue) {
        java.util.concurrent.locks.ReentrantLock lock;
        try { lock = lockWs(ws); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Verify.failed("已取消，未修改");
        }
        boolean written = false;
        try {
            host.checkInterrupted();
            int resId;
            try {
                resId = Arsc.parseResId(resIdText);
            } catch (IllegalArgumentException e) {
                return Verify.failed(e.getMessage() + "，未修改");
            }
            File f = new File(ws, "resources.arsc");
            if (!f.isFile()) return Verify.failed("工作区无 resources.arsc");
            byte[] data = readGuardedFile(f, "resources.arsc 条目改值");
            String value = newValue == null ? "" : newValue;
            Arsc.EditResult r = Arsc.setStringEntryValue(data, resId,
                    value);
            if (r.data == null)
                return Verify.failed("arsc 条目改值无改动，未落盘");
            if (java.util.Arrays.equals(r.data, data))
                return Verify.unverified(
                        "条目值与新值相同，无实际变更，未写入",
                        Verify.list(r.note));
            host.checkInterrupted();
            captureCheckedStrict(ws, f.getAbsolutePath());
            written = true;
            writeBytesAtomic(f, r.data);
            // 落盘复读：字节一致 + 一致性 + 每个目标 config 值一致
            byte[] reread = readGuardedFile(f,
                    "resources.arsc 条目改值落盘复读");
            if (!java.util.Arrays.equals(reread, r.data))
                return Verify.failed("arsc 条目改值已落盘但复读字节"
                        + "不一致，请用快照回滚");
            Arsc.ConsistencyReport cr = Arsc.checkConsistency(reread);
            int matched = 0;
            int mismatched = 0;
            for (Arsc.StringEntry e : Arsc.listStringEntries(reread,
                    Integer.MAX_VALUE)) {
                if (e.resId != resId) continue;
                if (value.equals(e.value)) matched++;
                else mismatched++;
            }
            if (!cr.ok || matched != r.entries || mismatched > 0)
                return Verify.failed("arsc 条目改值已落盘但复读不一致"
                    + "（匹配 config " + matched + "/" + r.entries
                    + "，不一致 " + mismatched
                    + "），请用快照回滚\n" + cr.summary());
            java.util.List<String> warns =
                    new ArrayList<String>(r.warnings);
            for (String w : cr.warnings)
                if (!warns.contains(w)) warns.add(w);
            return Verify.result(
                warns.isEmpty() ? Verify.VERIFIED : Verify.PARTIAL,
                "arsc 条目已改值 resId=" + resIdText + "，影响 config 条目 "
                + r.entries + " 个\n" + Arsc.EDIT_NOTE,
                Verify.list("落盘复读字节一致且各 config 条目值一致",
                        "arsc 一致性检查通过"), warns);
        } catch (InterruptedException e) {
            return Verify.failed(written
                    ? "已取消，但改值可能已落盘，请用快照核对/回滚"
                    : "已取消（未落盘）");
        } catch (Exception e) {
            return Verify.failed("arsc 条目改值失败: " + e.getMessage()
                    + (written ? "（可能已落盘，请用快照核对/回滚）"
                               : "（未落盘）"));
        } finally { lock.unlock(); }
    }
    public String arscReplaceAnyLength(String ws, String oldS,
                                       String newS) {
        java.util.concurrent.locks.ReentrantLock lock;
        try { lock = lockWs(ws); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Verify.failed("已取消，未修改");
        }
        boolean written = false;
        try {
            host.checkInterrupted();
            if (oldS != null && oldS.equals(newS))
                return Verify.unverified(
                        "old 与 new 相同，无实际变更，未写入", null);
            File f = new File(ws, "resources.arsc");
            if (!f.isFile()) return Verify.failed("工作区无 resources.arsc");
            byte[] data = readGuardedFile(f, "resources.arsc 任意长度替换");
            // 落盘复读基线：替换前整串精确计数
            int beforeOld = 0, beforeNew = 0;
            for (Arsc.Entry e : Arsc.listStrings(data, "",
                    Integer.MAX_VALUE)) {
                if (oldS != null && oldS.equals(e.value)) beforeOld++;
                if (newS != null && newS.equals(e.value)) beforeNew++;
            }
            Arsc.EditResult r = Arsc.replaceStringAnyLength(data, oldS,
                newS == null ? "" : newS);
            if (r.data == null || r.entries == 0)
                return Verify.failed("没找到整串精确匹配的 arsc 字符串，"
                        + "未修改\n" + Arsc.EDIT_NOTE);
            if (java.util.Arrays.equals(r.data, data))
                return Verify.unverified(
                        "替换后字节相同，无实际变更，未写入", null);
            host.checkInterrupted();
            captureCheckedStrict(ws, f.getAbsolutePath());
            written = true;
            writeBytesAtomic(f, r.data);
            byte[] reread = readGuardedFile(f,
                    "resources.arsc 任意长度替换落盘复读");
            if (!java.util.Arrays.equals(reread, r.data))
                return Verify.failed("arsc 任意长度替换已落盘但复读"
                        + "字节不一致，请用快照回滚");
            Arsc.ConsistencyReport cr = Arsc.checkConsistency(reread);
            if (!cr.ok)
                return Verify.failed("arsc 任意长度替换已落盘但一致性"
                        + "检查失败，请用快照回滚\n" + cr.summary());
            int afterOld = 0, afterNew = 0;
            for (Arsc.Entry e : Arsc.listStrings(reread, "",
                    Integer.MAX_VALUE)) {
                if (oldS != null && oldS.equals(e.value)) afterOld++;
                if (newS != null && newS.equals(e.value)) afterNew++;
            }
            java.util.List<String> problems =
                    Verify.arscRereadProblems(beforeOld, beforeNew,
                            afterOld, afterNew, r.entries, oldS, newS);
            if (!problems.isEmpty())
                return Verify.failed("arsc 任意长度替换已落盘但复读计数"
                        + "不一致：" + problems + "，请用快照回滚",
                        problems);
            java.util.List<String> warns =
                    new ArrayList<String>(r.warnings);
            for (String w : cr.warnings)
                if (!warns.contains(w)) warns.add(w);
            return Verify.result(
                warns.isEmpty() ? Verify.VERIFIED : Verify.PARTIAL,
                "arsc 任意长度替换完成，命中池条目 " + r.entries
                + " 条\n" + Arsc.EDIT_NOTE,
                Verify.list("整池重建后一致性检查通过",
                        "落盘复读字节一致，旧串整串 " + beforeOld + "->"
                        + afterOld + " 条、新串整串 " + beforeNew + "->"
                        + afterNew + " 条"), warns);
        } catch (InterruptedException e) {
            return Verify.failed(written
                    ? "已取消，但替换可能已落盘，请用快照核对/回滚"
                    : "已取消（未落盘）");
        } catch (Exception e) {
            return Verify.failed("arsc 任意长度替换失败: "
                    + e.getMessage()
                    + (written ? "（可能已落盘，请用快照核对/回滚）"
                               : "（未落盘）"));
        } finally { lock.unlock(); }
    }
}
