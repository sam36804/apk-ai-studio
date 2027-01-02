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
public abstract class BridgeCapture extends BridgePlugin {
    BridgeCapture(MainActivity host) { super(host); }
    File captureDir() {
        File d = new File(host.getFilesDir(), "capture");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }
    String captureReadText(File f) { return CaptureController.captureReadText(f); }
    /** P1-4：记录损坏明示+备份后抛错，绝不静默空表覆盖历史。 */
    java.util.List<CaptureBlock.Record> captureLoadRecords()
            throws Exception {
        File f = new File(captureDir(), "records.json");
        String t = captureReadText(f);
        try { return CaptureBlock.recordsFromJson(t); }
        catch (IllegalArgumentException e) {
            String backupNote = "";
            try {
                File bak = new File(captureDir(), "records.json.corrupt-"
                        + System.currentTimeMillis());
                writeBytesAtomic(bak, (t == null ? "" : t)
                        .getBytes("UTF-8"));
                backupNote = "；原文件已备份到 " + bak.getAbsolutePath();
            } catch (Exception be) {
                backupNote = "；备份失败：" + be.getMessage()
                        + "（原文件未动）";
            }
            throw new Exception(e.getMessage() + backupNote
                    + "。本次操作未执行、未覆盖记录");
        }
    }
    void captureSaveRecords(
            java.util.List<CaptureBlock.Record> records) throws Exception {
        writeBytesAtomic(new File(captureDir(), "records.json"),
                CaptureBlock.recordsToJson(records).getBytes("UTF-8"));
        String back = captureReadText(
                new File(captureDir(), "records.json"));
        if (back == null || CaptureBlock.recordsFromJson(back).size()
                != records.size())
            throw new Exception("屏蔽记录落盘回读校验失败");
    }
    String captureInstalledVersion(String pkg) {
        try {
            if (pkg == null || pkg.trim().isEmpty()) return "";
            PackageInfo pi = host.getPackageManager().getPackageInfo(
                    pkg.trim(), 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (Exception e) { return ""; }
    }
    boolean captureHasLibApp(String ws) { return CaptureController.captureHasLibApp(ws); }
    CaptureBlock.Evidence captureFindEvidence(String cls,
            String method, String signature) {
        return CaptureController.captureFindEvidence(captureLastLocate, cls, method, signature);
    }
    /** 删除插件并回读确认不存在；返回是否原本存在。失败抛错。 */
    boolean captureRemovePlugin(String pluginId)
            throws Exception {
        String cur = lsposedPluginList();
        if (cur == null || cur.startsWith("ERROR"))
            throw new Exception("读插件配置失败：" + cur);
        java.util.List<PluginConfig.Plugin> list =
                PluginConfig.parse(cur);
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--)
            if (pluginId.equals(list.get(i).id)) {
                list.remove(i); removed = true;
            }
        if (removed) {
            String save = lsposedPluginSave(
                    PluginConfig.serialize(list));
            if (save == null || save.startsWith("ERROR"))
                throw new Exception("插件删除保存失败：" + save);
        }
        for (PluginConfig.Plugin q : PluginConfig.parse(
                lsposedPluginList()))
            if (pluginId.equals(q.id))
                throw new Exception("回读仍有插件 " + pluginId);
        return removed;
    }
    /**
     * P1-4 换 plan 清旧产物：keepPlan 之外的实际产物逐项清并回读，
     * 成功才清字段；任一失败抛错（调用方中止、不更新记录）。
     */
    String captureCleanArtifacts(CaptureBlock.Record rec,
            String keepPlan) throws Exception {
        StringBuilder note = new StringBuilder();
        if (!"domain".equals(keepPlan) && rec.ruleFile != null
                && !rec.ruleFile.trim().isEmpty()) {
            File f = new File(rec.ruleFile.trim());
            // 规则文件只许删 capture 私有目录内，记录被改指向
            // 工作区/任意路径时拒绝，不当清理工具删任意文件。
            String capCanon = captureDir().getCanonicalPath();
            if (!f.getCanonicalPath().startsWith(capCanon + File.separator))
                throw new Exception("旧域名规则文件不在抓包私有目录内，拒绝删除: "
                        + rec.ruleFile);
            boolean existed = f.isFile();
            if (existed && !f.delete())
                throw new Exception("旧域名规则文件删除失败，未换方案："
                        + rec.ruleFile);
            if (f.exists())
                throw new Exception("旧域名规则文件仍在，未换方案："
                        + rec.ruleFile);
            note.append(existed ? "已删旧域名规则文件；"
                    : "旧域名规则文件本已不存在；");
            rec.ruleFile = "";
        }
        if (!"plugin".equals(keepPlan) && rec.pluginId != null
                && !rec.pluginId.trim().isEmpty()) {
            boolean existed = captureRemovePlugin(rec.pluginId.trim());
            note.append(existed ? "已删旧插件并回读确认；"
                    : "旧插件本已不存在；");
            rec.pluginId = "";
        }
        return note.toString();
    }

    File capturesDir() {
        File d = new File(captureDir(), "captures");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }
    CaptureBlock.CaptureFileRef captureLoadCurrentRef() {
        return CaptureController.parseCurrentRef(captureReadText(
                new File(captureDir(), "current.json")));
    }

    @JavascriptInterface
    public String captureImport(String text, String modeIgnored,
            String pkg, String ver) {
        return captureImportInternal(text, pkg, ver,
                "本地导入（粘贴/路径）");
    }

    /**
     * v5.3.2 导入落文件：抓包 JSON 存 captures/capture-<时间>.json
     * （个人版原文原样；公开版脱敏 schema v1，原文不落盘），对话
     * 只带 ≤约2000字摘要+文件引用。写文件/摘要/当前指针任一失败
     * 明示 ERROR 且不切换当前引用，绝不回退整包拼文字进对话。
     * 多次导入文件并存，current.json 指针与摘要/工具同指一份。
     */
    String captureImportInternal(String text, String pkg,
            String ver, String sourceLabel) {
        File newFile = null;
        try {
            // P1-1：mode 参数忽略，口径只看构建变体盲注入标记
            CaptureBlock.ImportResult r =
                    CaptureBlock.importCaptureForBuild(text,
                            personalBuild(), pkg, ver);
            boolean personal = personalBuild();
            String stored = personal ? text
                    : CaptureBlock.desensitizedSchemaJson(r);
            byte[] bytes = stored.getBytes("UTF-8");
            String sha = CaptureBlock.sha256HexBytes(bytes);
            java.util.Date now = new java.util.Date();
            String importedAt = new java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                    .format(now);
            String fileName = "capture-" + new java.text
                    .SimpleDateFormat("yyyyMMdd-HHmmss-SSS",
                            java.util.Locale.US).format(now) + ".json";
            newFile = new File(capturesDir(), fileName);
            writeBytesAtomic(newFile, bytes);
            byte[] back = java.nio.file.Files.readAllBytes(
                    newFile.toPath());
            if (!sha.equals(CaptureBlock.sha256HexBytes(back)))
                throw new Exception("抓包文件落盘回读 sha256 不一致");
            CaptureBlock.CaptureFileRef ref =
                    new CaptureBlock.CaptureFileRef();
            ref.name = fileName;
            ref.relPath = "captures/" + fileName;
            ref.sha256 = sha;
            ref.importedAt = importedAt;
            ref.source = sourceLabel;
            ref.entryCount = r.entries.size();
            ref.targetPackage = r.targetPackage;
            ref.mode = r.mode;
            String summary = CaptureBlock.buildAiSummary(r, ref);
            writeBytesAtomic(new File(captureDir(), "current.json"),
                    CaptureBlock.Json.write(
                            CaptureBlock.fileRefToMap(ref))
                            .getBytes("UTF-8"));
            if (captureLoadCurrentRef() == null
                    || !fileName.equals(captureLoadCurrentRef().name))
                throw new Exception("当前抓包文件指针回读不一致");
            captureLastImport = r;
            captureLastLocate = null;
            java.util.Map<String, Object> out =
                    CaptureBlock.importToMap(r);
            out.put("file", CaptureBlock.fileRefToMap(ref));
            out.put("aiSummary", summary);
            out.put("summaryChars", summary.length());
            // P1-3：落盘摘要剥离 sample/正文/头值
            java.util.Map<String, Object> persist =
                    CaptureBlock.importPersistMap(r);
            persist.put("importedAt", importedAt);
            persist.put("file", CaptureBlock.fileRefToMap(ref));
            persist.put("aiSummary", summary);
            try {
                writeBytesAtomic(new File(captureDir(), "import.json"),
                        CaptureBlock.Json.write(persist)
                                .getBytes("UTF-8"));
            } catch (Exception e) {
                r.warnings.add("导入记录落盘失败（抓包文件与当前引用"
                        + "已保存，本次会话仍可用）：" + e.getMessage());
                out.put("warnings", r.warnings);
            }
            return CaptureBlock.Json.write(out);
        } catch (IllegalArgumentException e) {
            if (newFile != null && newFile.isFile()) newFile.delete();
            return "ERROR: " + e.getMessage()
                    + "（未导入，未把抓包拼进对话）";
        } catch (Throwable e) {
            if (newFile != null && newFile.isFile()) newFile.delete();
            return "ERROR: 抓包导入失败: " + e.getClass().getSimpleName()
                    + ": " + e.getMessage()
                    + "（当前引用未切换，未把抓包拼进对话）";
        }
    }

    /**
     * v5.3.2 AI 抓包工具桥（capture_stats/search/get，只读）：
     * 每次重读当前文件并校验 sha256，摘要与工具同指一份；文件
     * 缺失/损坏/被改动明示 ERROR，不回退拼文字。args.file 可指定
     * captures/ 内其它抓包文件（只认文件名，防路径穿越）。
     */
    @JavascriptInterface
    public String captureQuery(String tool, String argsJson) {
        try {
            java.util.Map<String, Object> args =
                    new java.util.LinkedHashMap<String, Object>();
            if (argsJson != null && !argsJson.trim().isEmpty()) {
                Object o = CaptureBlock.Json.parse(argsJson);
                if (!(o instanceof java.util.Map))
                    return "ERROR: capture 工具参数须为对象，未查询";
                @SuppressWarnings("unchecked")
                java.util.Map<String, Object> m =
                        (java.util.Map<String, Object>) o;
                args = m;
            }
            CaptureBlock.CaptureFileRef ref;
            File file;
            String fileArg = CaptureBlock.trim(
                    CaptureBlock.str(args.get("file")));
            if (!fileArg.isEmpty()) {
                String base = fileArg;
                int slash = Math.max(base.lastIndexOf('/'),
                        base.lastIndexOf('\\'));
                if (slash >= 0) base = base.substring(slash + 1);
                if (!base.matches("capture-[A-Za-z0-9_.-]+\\.json")
                        || base.contains(".."))
                    return "ERROR: file 只认 captures/ 内的 "
                            + "capture-<时间>.json 文件名，未查询";
                file = new File(capturesDir(), base);
                if (!file.isFile())
                    return "ERROR: 抓包文件不存在: captures/" + base
                            + "，未查询（不回退其它文件）";
                ref = new CaptureBlock.CaptureFileRef();
                ref.name = base;
                ref.relPath = "captures/" + base;
                ref.source = "指定文件（非当前引用）";
                ref.importedAt = new java.text.SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                        .format(new java.util.Date(
                                file.lastModified()));
            } else {
                ref = captureLoadCurrentRef();
                if (ref == null)
                    return "ERROR: 还没有当前抓包文件，先在抓包页导入"
                            + "或从服务器拉取，未查询";
                if (!ref.name.matches(
                        "capture-[A-Za-z0-9_.-]+\\.json")
                        || ref.name.contains(".."))
                    return "ERROR: 当前抓包文件指针不合法（" + ref.name
                            + "），请重新导入，未查询";
                file = new File(capturesDir(), ref.name);
                if (!file.isFile())
                    return "ERROR: 当前抓包文件丢失: " + ref.relPath
                            + "，请重新导入，未查询（不回退拼文字）";
            }
            long capLen = file.length();
            long capMax = (long) CaptureBlock.MAX_INPUT_CHARS * 3L;
            if (capLen > capMax)
                return "ERROR: 抓包文件过大（" + capLen + " 字节，上限 "
                        + capMax + "），已拒绝整读未查询；请重新导入"
                        + "较小抓包或分片";
            byte[] bytes = java.nio.file.Files.readAllBytes(
                    file.toPath());
            String sha = CaptureBlock.sha256HexBytes(bytes);
            if (ref.sha256.isEmpty()) ref.sha256 = sha;
            else if (!ref.sha256.equalsIgnoreCase(sha))
                return "ERROR: 当前抓包文件 sha256 与导入记录不一致"
                        + "（文件可能被改动），已拒绝查询，请重新导入";
            String text;
            try {
                text = java.nio.charset.Charset.forName("UTF-8")
                        .newDecoder()
                        .onMalformedInput(java.nio.charset
                                .CodingErrorAction.REPORT)
                        .onUnmappableCharacter(java.nio.charset
                                .CodingErrorAction.REPORT)
                        .decode(java.nio.ByteBuffer.wrap(bytes))
                        .toString();
            } catch (Exception e) {
                return "ERROR: 当前抓包文件不是合法 UTF-8，"
                        + "已拒绝查询，请重新导入";
            }
            CaptureBlock.ImportResult r =
                    CaptureBlock.importCaptureForQuery(text,
                            personalBuild(), ref.targetPackage, "");
            ref.entryCount = r.entries.size();
            if (ref.targetPackage.isEmpty())
                ref.targetPackage = r.targetPackage;
            ref.mode = r.mode;
            if ("capture_stats".equals(tool))
                return CaptureBlock.captureStatsText(r, ref);
            if ("capture_report".equals(tool))
                return CaptureNetwork.report(r);
            if ("capture_search".equals(tool)) {
                Integer status = null;
                Object st = args.get("status");
                if (st instanceof Number)
                    status = ((Number) st).intValue();
                else if (st != null
                        && !CaptureBlock.str(st).trim().isEmpty()) {
                    try {
                        status = Integer.parseInt(
                                CaptureBlock.str(st).trim());
                    } catch (Exception e) {
                        return "ERROR: capture_search status 须为"
                                + "整数状态码，未查询";
                    }
                }
                int page = CaptureBlock.intOf(args.get("page"), 1);
                Object ps = args.containsKey("page_size")
                        ? args.get("page_size") : args.get("pageSize");
                int pageSize = CaptureBlock.intOf(ps,
                        CaptureBlock.SEARCH_PAGE_SIZE_MAX);
                return CaptureBlock.captureSearchText(r, ref,
                        CaptureBlock.str(args.get("domain")),
                        CaptureBlock.str(args.get("keyword")),
                        CaptureBlock.str(args.get("method")),
                        status, page, pageSize);
            }
            if ("capture_get".equals(tool)) {
                java.util.List<Integer> ids =
                        new ArrayList<Integer>();
                Object one = args.get("id");
                if (one instanceof Number)
                    ids.add(((Number) one).intValue());
                else if (one != null
                        && !CaptureBlock.str(one).trim().isEmpty()) {
                    try {
                        ids.add(Integer.parseInt(
                                CaptureBlock.str(one).trim()));
                    } catch (Exception e) {
                        return "ERROR: capture_get id 须为整数，未查询";
                    }
                }
                Object many = args.get("ids");
                if (many instanceof java.util.List) {
                    for (Object v : (java.util.List<?>) many) {
                        if (v instanceof Number)
                            ids.add(((Number) v).intValue());
                        else if (v != null && !CaptureBlock.str(v)
                                .trim().isEmpty()) {
                            try {
                                ids.add(Integer.parseInt(
                                        CaptureBlock.str(v).trim()));
                            } catch (Exception e) {
                                return "ERROR: capture_get ids 须为"
                                        + "整数数组，未查询";
                            }
                        }
                    }
                } else if (many != null) {
                    return "ERROR: capture_get ids 须为整数数组，未查询";
                }
                return CaptureBlock.captureGetText(r, ref, ids);
            }
            return "ERROR: 未知抓包工具 " + tool + "，未查询";
        } catch (IllegalArgumentException e) {
            return "ERROR: 抓包文件查询失败: " + e.getMessage()
                    + "（未查询，不回退拼文字）";
        } catch (Throwable e) {
            return "ERROR: 抓包文件查询失败: "
                    + e.getClass().getSimpleName() + ": "
                    + e.getMessage() + "（未查询）";
        }
    }

    @JavascriptInterface
    public String captureLocate(final String ws, final String host,
            final String pathsJson, final String pkg) {
        return withHeavyLock("capture_locate",
                new java.util.concurrent.Callable<String>() {
            public String call() {
                try {
                    String h = CaptureBlock.lower(
                            CaptureBlock.trim(host));
                    if (!CaptureBlock.isValidHost(h))
                        return "ERROR: 域名不合法（服务端复核）："
                                + host + "，未定位";
                    java.util.List<String> paths =
                            new ArrayList<String>();
                    Object po = CaptureBlock.Json.parse(
                            pathsJson == null || pathsJson.isEmpty()
                                    ? "[]" : pathsJson);
                    if (po instanceof java.util.List)
                        for (Object o : (java.util.List<?>) po)
                            paths.add(String.valueOf(o));
                    CaptureBlock.LocateResult r = null;
                    boolean hasWs = ws != null && !ws.trim().isEmpty();
                    if (hasWs) {
                        DexIndexCache<DexIndex>.Lease lease =
                                dexIndexFor(ws.trim());
                        if (lease == null) {
                            r = CaptureBlock.locate(null, h, paths, pkg);
                            r.notes.add("工作区无 classes*.dex，未搜代码");
                        } else {
                            try {
                                r = CaptureBlock.locate(lease.get(), h,
                                        paths, pkg);
                            } finally { lease.close(); }
                        }
                        if (captureHasLibApp(ws.trim()))
                            r.notes.add("检测到 libapp.so（Flutter）："
                                    + "Dart 广告逻辑不在 dex 里，"
                                    + "Java 层定位不到的部分只能走"
                                    + "域名规则");
                        // DexKit find_usage 确认（主干后端，降级明示）
                        try {
                            JSONObject dp = new JSONObject();
                            dp.put("usingString", h);
                            dp.put("limit", "20");
                            String dk = dexkitQueryLocked(ws.trim(),
                                    "find_usage", dp.toString());
                            r.dexkitSummary =
                                    CaptureBlock.dexkitUsageSummary(dk, h);
                        } catch (Throwable e) {
                            r.dexkitSummary = "DexKit find_usage "
                                    + "不可用（降级明示）："
                                    + e.getClass().getSimpleName()
                                    + ": " + e.getMessage();
                        }
                        // jadx 方法上下文确认（best 落方法才接）
                        if (r.best != null) {
                            try {
                                String jx = jadxDecompileLocked(
                                        ws.trim(), r.best.cls,
                                        r.best.method, r.best.signature,
                                        "", 0, 4000);
                                r.jadxSummary = CaptureBlock
                                        .jadxContextSnippet(jx, h, 2000);
                            } catch (Throwable e) {
                                r.jadxSummary = "jadx 上下文不可用"
                                        + "（降级明示）："
                                        + e.getClass().getSimpleName()
                                        + ": " + e.getMessage();
                            }
                        } else {
                            r.jadxSummary = "jadx 上下文未接：定位未落"
                                    + "具体方法，无可反编译目标"
                                    + "（降级域名规则）";
                        }
                    } else {
                        r = CaptureBlock.locate(null, h, paths, pkg);
                        r.notes.add("未打开目标 APK 工作区，未搜代码");
                        r.dexkitSummary = "DexKit find_usage 未接："
                                + "无工作区（降级明示）";
                        r.jadxSummary = "jadx 上下文未接：无工作区"
                                + "（降级明示）";
                    }
                    captureLastLocate = r;
                    return CaptureBlock.Json.write(
                            CaptureBlock.locateToMap(r));
                } catch (Throwable e) {
                    return dexError("抓包定位", e);
                }
            }
        });
    }

    /** 方案预览：服务端会话证据+中置信门（P1-5/6），不信前端 best。 */
    @JavascriptInterface
    public String capturePlan(String payloadJson) {
        try {
            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> in =
                    (java.util.Map<String, Object>)
                            CaptureBlock.Json.parse(payloadJson);
            String host = CaptureBlock.lower(
                    CaptureBlock.trim(CaptureBlock.str(in.get("host"))));
            if (!CaptureBlock.isValidHost(host))
                return "ERROR: 域名不合法（服务端复核）：" + host
                        + "，未生成方案";
            String pkg = CaptureBlock.trim(
                    CaptureBlock.str(in.get("targetPackage")));
            if (!pkg.isEmpty() && !CaptureBlock.isValidPackage(pkg))
                return "ERROR: 目标包名不合法（服务端复核）：" + pkg;
            String ver = CaptureBlock.str(in.get("targetVersion"));
            String cat = "";
            if (captureLastImport != null)
                for (CaptureBlock.Candidate c
                        : captureLastImport.candidates)
                    if (c.host.equals(host)) cat = c.categoryLabel;
            if (cat.isEmpty())
                cat = CaptureBlock.str(in.get("categoryLabel"));
            // 证据只取服务端最近定位；前端 best 一律忽略
            CaptureBlock.Evidence best = null;
            boolean userSelected = false;
            String selCls = CaptureBlock.trim(
                    CaptureBlock.str(in.get("selectedCls")));
            String selMethod = CaptureBlock.trim(
                    CaptureBlock.str(in.get("selectedMethod")));
            String selSig = CaptureBlock.trim(
                    CaptureBlock.str(in.get("selectedSignature")));
            if (captureLastLocate != null
                    && host.equals(captureLastLocate.host)) {
                if (!selCls.isEmpty() && !selMethod.isEmpty()) {
                    best = captureFindEvidence(selCls, selMethod, selSig);
                    userSelected = best != null;
                    if (best == null)
                        return "ERROR: 所选方法不在服务端定位证据里"
                                + "（服务端复核）：" + selCls + "->"
                                + selMethod + "，请重新定位后选";
                } else {
                    best = captureLastLocate.best;
                }
            }
            boolean confirmed = CaptureBlock.bool(in.get("confirmed"));
            int distinct = captureLastLocate != null
                    && host.equals(captureLastLocate.host)
                    ? captureLastLocate.distinctMethods : 0;
            CaptureBlock.PluginGate gate = CaptureBlock.pluginGate(
                    best, distinct, confirmed, userSelected);
            PluginConfig.Plugin plugin = gate.allowed
                    ? CaptureBlock.pluginPlan(host, pkg, best) : null;
            java.util.Map<String, Object> out =
                    new java.util.LinkedHashMap<String, Object>();
            out.put("host", host);
            // P1-6 domainRule 服务端按 host 生成
            out.put("domainRule", CaptureBlock.domainRuleText(
                    host, pkg, ver, cat));
            out.put("pluginPreview", CaptureBlock.pluginPreview(plugin));
            out.put("pluginGateWarning", gate.warning);
            out.put("needsConfirm", gate.needsConfirm);
            out.put("needsSelection", gate.needsSelection);
            if (captureLastLocate != null
                    && host.equals(captureLastLocate.host))
                out.put("methodOptions", CaptureBlock.locateToMap(
                        captureLastLocate).get("methodOptions"));
            if (plugin != null) {
                java.util.Map<String, Object> pm =
                        new java.util.LinkedHashMap<String, Object>();
                pm.put("id", plugin.id); pm.put("enabled", false);
                pm.put("target", plugin.target); pm.put("type", plugin.type);
                pm.put("name", plugin.name); pm.put("cls", plugin.cls);
                pm.put("method", plugin.method);
                pm.put("signature", plugin.signature);
                pm.put("returnSpec", plugin.returnSpec);
                pm.put("text", plugin.text);
                out.put("plugin", pm);
                out.put("pluginNote", gate.warning);
            } else {
                out.put("plugin", null);
                out.put("pluginNote", gate.warning
                        + "；优先域名规则");
            }
            // 影子计数取服务端导入会话，不信前端 entriesLite
            if (captureLastImport != null) {
                out.put("shadow", CaptureBlock.shadowCount(
                        captureLastImport.entries, host));
            } else {
                java.util.Map<String, Object> sh =
                        CaptureBlock.shadowCount(
                                new ArrayList<CaptureBlock.Entry>(), host);
                sh.put("note", "服务端无本次导入会话（重启后需重新导入），"
                        + "影子计数为 0，不拿前端自报数冒充");
                out.put("shadow", sh);
            }
            out.put("repackNote", CaptureBlock.repackNote());
            out.put("priorityNote", "方案优先级：域名规则 > 插件拦截 > "
                    + "改包（抓包流程改包只说明不自动执行）");
            return CaptureBlock.Json.write(out);
        } catch (Throwable e) {
            return "ERROR: 生成屏蔽方案失败: " + e.getMessage();
        }
    }

    /**
     * 影子/执行（P1-4/5/6 服务端复核版）。payload.plan=shadow/domain/
     * plugin；host/target 复核、domainRule 服务端生成、插件须对上
     * 服务端定位证据且过中置信门、记录字段取服务端会话。换 plan 先
     * 清旧产物。失败明示不假报。
     */
    @JavascriptInterface
    public String captureExecute(String payloadJson) {
        java.util.List<CaptureBlock.Record> records = null;
        CaptureBlock.Record rec = null;
        boolean isNew = false, cleanedOld = false;
        try {
            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> in =
                    (java.util.Map<String, Object>)
                            CaptureBlock.Json.parse(payloadJson);
            String plan = CaptureBlock.str(in.get("plan"));
            if (!"shadow".equals(plan) && !"domain".equals(plan)
                    && !"plugin".equals(plan))
                return "ERROR: plan 须为 shadow/domain/plugin，未执行";
            String host = CaptureBlock.lower(CaptureBlock.trim(
                    CaptureBlock.str(in.get("host"))));
            if (!CaptureBlock.isValidHost(host))
                return "ERROR: 域名不合法（服务端复核）：" + host
                        + "，未执行";
            String pkg = CaptureBlock.trim(
                    CaptureBlock.str(in.get("targetPackage")));
            if ("plugin".equals(plan) && pkg.isEmpty())
                return "ERROR: 插件方案目标包名为空（服务端复核），"
                        + "未执行；先填目标包名";
            if (!pkg.isEmpty() && !CaptureBlock.isValidPackage(pkg))
                return "ERROR: 目标包名不合法（服务端复核）：" + pkg
                        + "，未执行";
            String ver = CaptureBlock.str(in.get("targetVersion"));
            // 插件证据/门在动任何产物前先复核完
            CaptureBlock.Evidence evidence = null;
            PluginConfig.Plugin plugin = null;
            if ("plugin".equals(plan)) {
                if (captureLastLocate == null
                        || !host.equals(captureLastLocate.host))
                    return "ERROR: 服务端无该域名定位会话（重启/未定位），"
                            + "插件执行已拒绝，请先定位再执行；"
                            + "域名规则不受影响";
                Object po = in.get("plugin");
                String pCls = "", pMethod = "", pSig = "";
                if (po instanceof java.util.Map) {
                    @SuppressWarnings("unchecked")
                    java.util.Map<String, Object> pm =
                            (java.util.Map<String, Object>) po;
                    pCls = CaptureBlock.trim(CaptureBlock.str(pm.get("cls")));
                    pMethod = CaptureBlock.trim(
                            CaptureBlock.str(pm.get("method")));
                    pSig = CaptureBlock.trim(
                            CaptureBlock.str(pm.get("signature")));
                }
                String selCls = CaptureBlock.trim(
                        CaptureBlock.str(in.get("selectedCls")));
                String selMethod = CaptureBlock.trim(
                        CaptureBlock.str(in.get("selectedMethod")));
                if (!selCls.isEmpty()) { pCls = selCls; pMethod = selMethod; }
                evidence = captureFindEvidence(pCls, pMethod, pSig);
                if (evidence == null)
                    return "ERROR: 插件类方法不在服务端定位证据里"
                            + "（服务端复核）：" + pCls + "->" + pMethod
                            + "，已拒绝写入任意插件";
                /* 截断时唯一性未确认：distinct<=1 也不能当已选，
                 * 须用户在方法列表明确选定（selCls 非空）。 */
                boolean userSelected = !selCls.isEmpty()
                        || (captureLastLocate.distinctMethods <= 1
                            && !captureLastLocate.truncated);
                CaptureBlock.PluginGate gate = CaptureBlock.pluginGate(
                        evidence, captureLastLocate.distinctMethods,
                        CaptureBlock.bool(in.get("confirmed")),
                        userSelected);
                if (!gate.allowed)
                    return "ERROR: " + gate.warning + "，未执行插件方案";
                // 插件字段服务端重生成，前端 id/name/returnSpec 不采信
                plugin = CaptureBlock.pluginPlan(host, pkg, evidence);
                if (plugin == null || plugin.target.isEmpty())
                    return "ERROR: 插件方案生成失败（target 为空），未执行";
            }
            records = captureLoadRecords();
            String recordId = CaptureBlock.str(in.get("recordId"));
            for (CaptureBlock.Record r : records)
                if (!recordId.isEmpty() && recordId.equals(r.id)) rec = r;
            if (rec == null) {
                rec = new CaptureBlock.Record();
                rec.id = "cap" + System.currentTimeMillis();
                rec.createdAt = new java.text.SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                        .format(new java.util.Date());
                isNew = true;
            } else if (!host.equals(rec.host)) {
                return "ERROR: 记录 " + rec.id + " 域名是 " + rec.host
                        + "，与本次 " + host + " 不一致（服务端复核），"
                        + "未执行";
            }
            // 换 plan 清旧产物（同 plan 重执行覆盖同产物不先清）
            String cleanNote = "";
            if (!isNew && !plan.equals(rec.plan)
                    && !"revoked".equals(rec.status)) {
                cleanNote = captureCleanArtifacts(rec, plan);
                cleanedOld = true;
            }
            if ("revoked".equals(rec.status)) {
                rec.ruleFile = ""; rec.pluginId = "";
            }
            // 记录字段取服务端会话，不信前端自报
            String cat = "";
            boolean sensitive = false;
            int shadowHits = 0;
            if (captureLastImport != null) {
                sensitive = captureLastImport.sensitive;
                for (CaptureBlock.Candidate c
                        : captureLastImport.candidates)
                    if (c.host.equals(host)) cat = c.categoryLabel;
                Object sh = CaptureBlock.shadowCount(
                        captureLastImport.entries, host)
                        .get("shadowHits");
                if (sh instanceof Number)
                    shadowHits = ((Number) sh).intValue();
            }
            String confidence = "未定位（域名规则/影子）";
            String location = "域名规则/未落方法";
            if (captureLastLocate != null
                    && host.equals(captureLastLocate.host)) {
                confidence = captureLastLocate.confidenceLabel + "（"
                        + captureLastLocate.confidence + "）";
                if (evidence != null)
                    location = evidence.cls + "->" + evidence.method
                            + evidence.signature;
                else if (captureLastLocate.best != null)
                    location = captureLastLocate.best.cls + "->"
                            + captureLastLocate.best.method
                            + captureLastLocate.best.signature;
            }
            rec.targetPackage = pkg;
            rec.targetVersion = ver;
            rec.host = host;
            rec.category = cat;
            rec.confidence = confidence;
            rec.location = location;
            rec.shadowHits = shadowHits;
            rec.sensitive = sensitive;
            rec.mode = CaptureBlock.modeForBuild(personalBuild());
            String resultNote;
            if ("shadow".equals(plan)) {
                rec.plan = "shadow";
                rec.status = "shadow";
                resultNote = cleanNote + "影子验证已记录：将拦 " + host
                        + "（服务端导入回放命中 " + rec.shadowHits
                        + " 次），不真拦、非真机实时";
            } else if ("domain".equals(plan)) {
                String ruleText = CaptureBlock.domainRuleText(host, pkg,
                        ver, cat);
                File rulesDir = new File(captureDir(), "rules");
                if (!rulesDir.isDirectory()) rulesDir.mkdirs();
                File ruleFile = new File(rulesDir, rec.id + ".txt");
                writeBytesAtomic(ruleFile, ruleText.getBytes("UTF-8"));
                String back = captureReadText(ruleFile);
                if (!ruleText.equals(back))
                    throw new Exception("域名规则写后回读不一致，"
                            + "未宣称成功");
                rec.plan = "domain";
                rec.status = "written";
                rec.ruleFile = ruleFile.getAbsolutePath();
                resultNote = cleanNote + "域名规则已由服务端按 host 生成"
                        + "并回读确认：" + rec.ruleFile
                        + "。注意：须导入广告拦截助手（DNS/SNI）后才真拦，"
                        + "工坊内写文件本身不拦截";
            } else {
                String cur = lsposedPluginList();
                if (cur == null || cur.startsWith("ERROR"))
                    throw new Exception("读现有插件配置失败，未写入："
                            + cur);
                java.util.List<PluginConfig.Plugin> list =
                        PluginConfig.parse(cur);
                for (int i = list.size() - 1; i >= 0; i--)
                    if (plugin.id.equals(list.get(i).id)) list.remove(i);
                list.add(plugin);
                String save = lsposedPluginSave(
                        PluginConfig.serialize(list));
                if (save == null || save.startsWith("ERROR"))
                    throw new Exception("插件配置写入失败，未宣称成功："
                            + save);
                boolean found = false;
                for (PluginConfig.Plugin q : PluginConfig.parse(
                        lsposedPluginList()))
                    if (plugin.id.equals(q.id) && !q.enabled) found = true;
                if (!found)
                    throw new Exception("插件写后回读未确认（id="
                            + plugin.id + " 未以禁用状态出现），"
                            + "未宣称成功：" + save);
                rec.plan = "plugin";
                rec.status = "written";
                rec.pluginId = plugin.id;
                rec.location = plugin.cls + "->" + plugin.method
                        + plugin.signature;
                resultNote = cleanNote + "插件已写入并回读确认（默认禁用 id="
                        + plugin.id + "，服务端按定位证据生成）："
                        + "到插件中心手动打开开关、重启目标后生效。"
                        + "保存结果：" + save;
            }
            if (isNew) records.add(rec);
            captureSaveRecords(records);
            java.util.Map<String, Object> out =
                    new java.util.LinkedHashMap<String, Object>();
            out.put("ok", true);
            out.put("note", resultNote);
            out.put("record", CaptureBlock.recordToMap(rec));
            return CaptureBlock.Json.write(out);
        } catch (Throwable e) {
            // 已清旧产物又执行失败：把记录落成影子态与实况对齐再报错
            if (cleanedOld && records != null && rec != null) {
                try {
                    rec.plan = "shadow"; rec.status = "shadow";
                    captureSaveRecords(records);
                } catch (Throwable ignored) {}
                return "ERROR: 抓包屏蔽执行失败（旧产物已清理、记录已"
                        + "改影子态）: " + e.getMessage();
            }
            return "ERROR: 抓包屏蔽执行失败: "
                    + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    @JavascriptInterface
    public String captureRecords() {
        try {
            java.util.List<Object> arr = new ArrayList<Object>();
            for (CaptureBlock.Record r : captureLoadRecords()) {
                java.util.Map<String, Object> m =
                        CaptureBlock.recordToMap(r);
                String installed =
                        captureInstalledVersion(r.targetPackage);
                m.put("installedVersion", installed);
                m.put("staleNote", CaptureBlock.staleNote(r, installed));
                arr.add(m);
            }
            java.util.Map<String, Object> out =
                    new java.util.LinkedHashMap<String, Object>();
            out.put("records", arr);
            String imp = captureReadText(
                    new File(captureDir(), "import.json"));
            Object lastImport = null;
            if (imp != null) {
                try { lastImport = CaptureBlock.Json.parse(imp); }
                catch (RuntimeException e) {
                    out.put("lastImportError", "导入摘要损坏："
                            + e.getMessage());
                }
            }
            out.put("lastImport", lastImport);
            CaptureBlock.CaptureFileRef curRef = null;
            try { curRef = captureLoadCurrentRef(); }
            catch (RuntimeException e) {
                out.put("currentFileError", "当前抓包文件指针损坏："
                        + e.getMessage());
            }
            out.put("currentFile", curRef == null ? null
                    : CaptureBlock.fileRefToMap(curRef));
            return CaptureBlock.Json.write(out);
        } catch (Throwable e) {
            return "ERROR: 读屏蔽记录失败: " + e.getMessage();
        }
    }

    /** 一键撤销：按实际产物逐项清（P1-4），无产物标识不假撤销。 */
    @JavascriptInterface
    public String captureRevoke(String recordId) {
        try {
            java.util.List<CaptureBlock.Record> records =
                    captureLoadRecords();
            CaptureBlock.Record rec = null;
            for (CaptureBlock.Record r : records)
                if (r.id.equals(recordId)) rec = r;
            if (rec == null) return "ERROR: 找不到屏蔽记录 " + recordId;
            if ("revoked".equals(rec.status))
                return "OK 该记录已撤销，无需重复";
            String block = CaptureBlock.revokeBlockReason(rec);
            if (!block.isEmpty()) return "ERROR: " + block;
            String note = captureCleanArtifacts(rec, "");
            if (note.isEmpty())
                note = "影子记录已撤销（本就未真拦）；";
            rec.status = "revoked";
            captureSaveRecords(records);
            return "OK 已撤销 " + rec.host + "：" + note
                    + "若域名已导入广告拦截助手，还须在助手里删除该域名"
                    + "才完全恢复；插件删除重启目标后恢复";
        } catch (Throwable e) {
            return "ERROR: 撤销失败: " + e.getMessage();
        }
    }

    /** 一键清空导入摘要、当前指针与 captures/ 抓包文件（屏蔽记录保留）。 */
    @JavascriptInterface
    public String captureClearImport() {
        try {
            int deleted = 0;
            java.util.List<String> failed =
                    new ArrayList<String>();
            File[] files = capturesDir().listFiles();
            if (files != null) for (File f : files) {
                if (f.isFile() && f.getName().endsWith(".json")) {
                    if (f.delete()) deleted++;
                    else failed.add(f.getName());
                }
            }
            for (String name : new String[]{"import.json",
                    "current.json", "bundles.json"}) {
                File f = new File(captureDir(), name);
                if (f.isFile() && !f.delete()) failed.add(name);
            }
            File[] bundleFiles = new File(captureDir(), "bundles")
                    .listFiles();
            if (bundleFiles != null) for (File f : bundleFiles) {
                if (f.isFile() && f.getName().endsWith(".zip")) {
                    if (f.delete()) deleted++;
                    else failed.add("bundles/" + f.getName());
                }
            }
            captureLastImport = null;
            captureLastLocate = null;
            captureClearPending();
            if (!failed.isEmpty())
                return "ERROR: 清空未完全成功，已删抓包文件 " + deleted
                        + " 个，删除失败: " + failed
                        + "（屏蔽记录保留）";
            return "OK 导入摘要、抓包文件与本地资料包已清空（删文件 "
                    + deleted + " 个，屏蔽记录保留）";
        } catch (Throwable e) {
            return "ERROR: 清空失败: " + e.getMessage();
        }
    }

    // ---- 从服务器拉取抓包（v5.3.2 令牌可选，中转站通道）----
    // 地址/令牌用户在抓包页填，存本地 SharedPreferences（MODE_PRIVATE），
    // 令牌绝不硬编码进源码/APK、不回传给 JS 明文（只报是否已保存）。
    // 拉取在 callAsync 线程池跑，不阻塞 UI；失败分口径明示不假报。
    android.content.SharedPreferences captureServerPrefs() {
        return host.getSharedPreferences("capture_server", host.MODE_PRIVATE);
    }

    @JavascriptInterface
    public String captureServerGet() {
        try {
            android.content.SharedPreferences sp = captureServerPrefs();
            java.util.Map<String, Object> out =
                    new java.util.LinkedHashMap<String, Object>();
            out.put("baseUrl", sp.getString("base_url",
                    CaptureBlock.DEFAULT_SERVER_BASE)); // 默认空，未设置
            out.put("hasToken",
                    CaptureController.hasToken(sp.getString("token", "")));
            out.put("defaultBaseUrl", CaptureBlock.DEFAULT_SERVER_BASE);
            return CaptureBlock.Json.write(out);
        } catch (Throwable e) {
            return "ERROR: 读服务器设置失败: " + e.getMessage();
        }
    }

    /** token 留空=保留已存令牌；clearToken=true 清除令牌。 */
    @JavascriptInterface
    public String captureServerSave(String baseUrl, String token,
            boolean clearToken) {
        try {
            String base = CaptureBlock.normalizeServerBase(baseUrl);
            android.content.SharedPreferences sp = captureServerPrefs();
            android.content.SharedPreferences.Editor ed = sp.edit();
            ed.putString("base_url", base);
            if (clearToken) ed.remove("token");
            else if (token != null && !token.trim().isEmpty())
                ed.putString("token", token.trim());
            if (!ed.commit())
                return "ERROR: 服务器设置保存失败（本地存储写入未确认）";
            // 回读确认，不假报已保存
            String backBase = sp.getString("base_url", "");
            boolean hasToken =
                    CaptureController.hasToken(sp.getString("token", ""));
            if (!base.equals(backBase))
                return "ERROR: 服务器设置回读不一致，未确认保存";
            java.util.Map<String, Object> out =
                    new java.util.LinkedHashMap<String, Object>();
            out.put("baseUrl", backBase);
            out.put("hasToken", hasToken);
            out.put("note", CaptureController.serverSaveNote(
                    backBase, hasToken));
            return CaptureBlock.Json.write(out);
        } catch (IllegalArgumentException e) {
            return "ERROR: " + e.getMessage();
        } catch (Throwable e) {
            return "ERROR: 保存服务器设置失败: " + e.getMessage();
        }
    }


    /**
     * GET 限量读：超限抛错拒绝（不截断冒充完整）。
     * P0：令牌只走 X-Capture-Token header（列表/下载都带），
     * 不进 URL、不写日志；url 本身不含令牌。
     */
    HubHttpResult hubGet(String url, int maxBytes,
            String token) throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(15000);
            c.setReadTimeout(60000);
            c.setRequestProperty("Accept", "application/json");
            for (java.util.Map.Entry<String, String> h
                    : CaptureBlock.captureTokenHeaders(token)
                            .entrySet())
                c.setRequestProperty(h.getKey(), h.getValue());
            HubHttpResult r = new HubHttpResult();
            r.status = c.getResponseCode();
            InputStream in = r.status >= 200 && r.status < 300
                    ? c.getInputStream() : c.getErrorStream();
            if (in != null) {
                java.io.ByteArrayOutputStream bos =
                        new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (bos.size() + n > maxBytes)
                        throw new java.io.IOException("响应过大（>"
                                + (maxBytes / 1024 / 1024)
                                + "MB），已中止不截断");
                    bos.write(buf, 0, n);
                }
                in.close();
                r.body = bos.toByteArray();
            }
            return r;
        } finally { if (c != null) c.disconnect(); }
    }

    // 待确认拉取（预览阶段暂存，会话内内存，不落盘；确认/取消即清）

    void captureClearPending() {
        capturePendingText = null;
        capturePendingItem = null;
        capturePendingPreview = null;
        capturePendingById = false;
        capturePendingVer = "";
    }

    /**
     * 从服务器拉取抓包——第一阶段只预览，不导入（P0）。
     * itemId 空=按标记过滤取最新；非空=按 ID 兜底。列表/下载
     * 都带 X-Capture-Token header，URL 不含令牌。下载校验
     * sha256 后构建预览摘要（ID/作者/schema 包名/条数/大小/
     * 时间+警告）暂存待确认，用户在页面确认后走
     * capturePullConfirm(true) 才导入分析，取消不导入。
     * note 包名与 schema 不一致直接拒绝（不进待确认）。
     */
    @JavascriptInterface
    public String capturePull(String itemId, String mode, String pkg,
            String ver) {
        try {
            captureClearPending();
            android.content.SharedPreferences sp = captureServerPrefs();
            String base = CaptureBlock.normalizeServerBase(
                    sp.getString("base_url",
                            CaptureBlock.DEFAULT_SERVER_BASE));
            if (base.isEmpty())
                return "ERROR: 还没设置服务器地址（无默认地址）："
                        + "在抓包页填服务器地址并保存后再拉取，未导入";
            // v5.3.2 令牌可选：空令牌不拒绝直接拉取；填了才带
            // X-Capture-Token header，401/403 由 hubHttpError 明示
            String token = sp.getString("token", "").trim();
            // ① 列条目（填了令牌带 header，没填不带）
            HubHttpResult listRes;
            try {
                listRes = hubGet(CaptureBlock.hubItemsUrl(base),
                        CaptureBlock.MAX_ITEMS_BYTES, token);
            } catch (java.io.IOException e) {
                return "ERROR: 连不上服务器列条目（" + base + "）："
                        + e.getMessage() + "，检查网络与服务器地址，未导入";
            }
            if (listRes.status < 200 || listRes.status >= 300)
                return CaptureBlock.hubHttpError("列条目",
                        listRes.status, "");
            java.util.List<CaptureBlock.HubItem> items;
            try {
                items = CaptureBlock.parseHubItems(
                        new String(listRes.body, "UTF-8"));
            } catch (IllegalArgumentException e) {
                return "ERROR: " + e.getMessage() + "，未导入";
            }
            // ② 选条目：最新标记抓包 / 指定 ID
            boolean byId = itemId != null && !itemId.trim().isEmpty();
            CaptureBlock.HubItem it = byId
                    ? CaptureBlock.findHubItemById(items, itemId)
                    : CaptureBlock.pickLatestCapture(items);
            if (it == null)
                return byId
                        ? CaptureBlock.hubNoSuchIdError(itemId,
                                items.size())
                        : CaptureBlock.hubNoCaptureError(items.size());
            // ③ 下载（令牌走 header，URL 只带 ID）
            HubHttpResult dl;
            try {
                dl = hubGet(CaptureBlock.hubDownloadUrl(base, it.id),
                        CaptureBlock.MAX_DOWNLOAD_BYTES, token);
            } catch (java.io.IOException e) {
                return "ERROR: 下载抓包条目 " + it.id + " 失败（网络）："
                        + e.getMessage() + "，未导入";
            }
            if (dl.status < 200 || dl.status >= 300)
                return CaptureBlock.hubHttpError("下载条目 " + it.id,
                        dl.status, it.id);
            // ④ 校验大小+sha256 与条目一致，不一致拒绝
            String bad = CaptureBlock.verifyHubDownload(it, dl.body);
            if (bad != null) return "ERROR: " + bad;
            String text;
            try {
                text = java.nio.charset.Charset.forName("UTF-8")
                        .newDecoder()
                        .onMalformedInput(
                            java.nio.charset.CodingErrorAction.REPORT)
                        .onUnmappableCharacter(
                            java.nio.charset.CodingErrorAction.REPORT)
                        .decode(java.nio.ByteBuffer.wrap(dl.body))
                        .toString();
            } catch (Exception e) {
                return "ERROR: 条目 " + it.id
                        + " 内容不是合法 UTF-8 文本，已拒绝导入";
            }
            // ⑤ 预览+身份校验（作者认条目、包名认 schema，
            // note 不覆盖；不一致拒绝/警告），不导入
            CaptureBlock.PullPreview pv;
            try {
                pv = CaptureBlock.buildPullPreview(it, text, pkg, byId);
            } catch (IllegalArgumentException e) {
                return "ERROR: 已拉取条目 " + it.id
                        + "（sha256 已校验一致）但预览失败："
                        + e.getMessage() + "，未导入";
            }
            if (!pv.rejectReason.isEmpty())
                return "ERROR: " + pv.rejectReason + "（条目 "
                        + it.id + "，作者 " + pv.author + "）";
            capturePendingText = text;
            capturePendingItem = it;
            capturePendingPreview = pv;
            capturePendingById = byId;
            capturePendingVer = ver == null ? "" : ver;
            java.util.Map<String, Object> out =
                    new java.util.LinkedHashMap<String, Object>();
            out.put("preview", CaptureBlock.pullPreviewToMap(pv));
            out.put("needsConfirm", true);
            return CaptureBlock.Json.write(out);
        } catch (IllegalArgumentException e) {
            return "ERROR: " + e.getMessage() + "，未导入";
        } catch (Throwable e) {
            return "ERROR: 服务器拉取失败: "
                    + e.getClass().getSimpleName() + ": "
                    + e.getMessage() + "，未导入";
        }
    }

    /**
     * 拉取第二阶段：confirm=true 才把预览暂存的抓包走现有
     * captureImport 进分析（包名以 schema 为准：schema 有包名
     * 时不传页面覆盖值；schema 无包名才用预览时页面填写）；
     * confirm=false 取消并清暂存，不导入。无待确认返回 ERROR。
     */
    @JavascriptInterface
    public String capturePullConfirm(boolean confirm) {
        try {
            if (capturePendingText == null
                    || capturePendingItem == null
                    || capturePendingPreview == null)
                return "ERROR: 没有待确认的拉取预览（先拉取看摘要"
                        + "再确认），未导入";
            CaptureBlock.HubItem it = capturePendingItem;
            CaptureBlock.PullPreview pv = capturePendingPreview;
            String text = capturePendingText;
            boolean byId = capturePendingById;
            String ver = capturePendingVer;
            captureClearPending();
            if (!confirm) {
                java.util.Map<String, Object> cancelled =
                        new java.util.LinkedHashMap<String, Object>();
                cancelled.put("cancelled", true);
                cancelled.put("itemId", it.id);
                return CaptureBlock.Json.write(cancelled);
            }
            String effPkg = pv.schemaPackage.isEmpty()
                    ? pv.effectivePackage : "";
            String imported = captureImportInternal(text, effPkg, ver,
                    "服务器条目 " + it.id + " 作者 "
                            + (pv.author.isEmpty() ? "(空)" : pv.author));
            if (imported == null || imported.startsWith("ERROR"))
                return "ERROR: 已确认条目 " + it.id + "（" + it.name
                        + "，sha256 已校验一致）但导入失败："
                        + (imported == null ? "无返回"
                                : imported.substring(
                                        Math.min(7, imported.length())));
            return CaptureBlock.wrapPullResult(imported, it, byId);
        } catch (Throwable e) {
            captureClearPending();
            return "ERROR: 拉取确认导入失败: "
                    + e.getClass().getSimpleName() + ": "
                    + e.getMessage() + "，未导入";
        }
    }


    // ---- 资料包临时下载分析（v5.3.3，设计 b43245efc7d3 MVP）----
    // 本地优先：v5.3.2 本地文件工具是默认路径，本卡是可选增强，
    // 不替代本地分析。打包白名单 manifest+task+capture+摘要
    // (+notes)，上传现有 hub，回下载核大小+sha256 一致才生成
    // 链接+固定提示词；不一致重传一次，仍失败明示降级本地、
    // 不发坏链接。过期 24 小时：本地注册表记 ID+过期，下次打开
    // 抓包页标记过期提示手动删（hub 无删除接口不假报已删）。
    // 口径绑构建变体（个人完整/公开脱敏）；地址/令牌只存本地
    // 设置默认空，令牌可选走 X-Capture-Token header 不进链接。
}
