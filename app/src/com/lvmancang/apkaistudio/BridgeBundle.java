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
public abstract class BridgeBundle extends BridgeCapture {
    BridgeBundle(MainActivity host) { super(host); }
    File bundlesDir() {
        File d = new File(captureDir(), "bundles");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }
    java.util.List<BundleBlock.BundleRecord>
            bundleLoadRecords() throws Exception {
        File f = new File(captureDir(), "bundles.json");
        String t = captureReadText(f);
        try { return BundleBlock.recordsFromJson(t); }
        catch (IllegalArgumentException e) {
            String backupNote = "";
            try {
                File bak = new File(captureDir(),
                        "bundles.json.corrupt-"
                        + System.currentTimeMillis());
                writeBytesAtomic(bak, (t == null ? "" : t)
                        .getBytes("UTF-8"));
                backupNote = "；原文件已备份到 "
                        + bak.getAbsolutePath();
            } catch (Exception be) {
                backupNote = "；备份失败：" + be.getMessage()
                        + "（原文件未动）";
            }
            throw new Exception(e.getMessage() + backupNote
                    + "。本次操作未执行、未覆盖注册表");
        }
    }
    void bundleSaveRecords(
            java.util.List<BundleBlock.BundleRecord> records)
            throws Exception {
        writeBytesAtomic(new File(captureDir(), "bundles.json"),
                BundleBlock.recordsToJson(records)
                        .getBytes("UTF-8"));
        String back = captureReadText(
                new File(captureDir(), "bundles.json"));
        /* 注册表上限 200（cappedRecords 先丢已删/最旧）：
         * 回读按封顶后条数比，满 200 后不再假报落盘失败
         * （旧版上传已成功却因回读条数对不上不给链接）。 */
        if (back == null || BundleBlock.recordsFromJson(back).size()
                != BundleBlock.cappedRecords(records).size())
            throw new Exception("资料包注册表落盘回读校验失败");
    }

    /** POST 原始文件体（上传资料包）：令牌可选走 header 不进 URL。 */
    HubHttpResult hubPostBytes(String url, byte[] body,
            String token) throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(15000);
            c.setReadTimeout(120000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/zip");
            c.setRequestProperty("Accept", "application/json");
            for (java.util.Map.Entry<String, String> h
                    : CaptureBlock.captureTokenHeaders(token)
                            .entrySet())
                c.setRequestProperty(h.getKey(), h.getValue());
            java.io.OutputStream os = c.getOutputStream();
            os.write(body);
            os.flush();
            os.close();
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
                    if (bos.size() + n
                            > CaptureBlock.MAX_ITEMS_BYTES)
                        throw new java.io.IOException(
                                "上传响应过大，已中止");
                    bos.write(buf, 0, n);
                }
                in.close();
                r.body = bos.toByteArray();
            }
            return r;
        } finally { if (c != null) c.disconnect(); }
    }

    @JavascriptInterface
    public String captureBundleTemplateGet() {
        try {
            String t = captureServerPrefs().getString(
                    "bundle_prompt_template", "");
            java.util.Map<String, Object> out =
                    new java.util.LinkedHashMap<String, Object>();
            out.put("template", t.trim().isEmpty()
                    ? BundleBlock.DEFAULT_PROMPT_TEMPLATE : t);
            out.put("isDefault", t.trim().isEmpty());
            out.put("defaultTemplate",
                    BundleBlock.DEFAULT_PROMPT_TEMPLATE);
            return CaptureBlock.Json.write(out);
        } catch (Throwable e) {
            return "ERROR: 读提示词模板失败: " + e.getMessage();
        }
    }

    /** reset=true 恢复默认；保存时校验占位，改坏拒绝不落盘。 */
    @JavascriptInterface
    public String captureBundleTemplateSave(String template,
            boolean reset) {
        try {
            android.content.SharedPreferences sp =
                    captureServerPrefs();
            android.content.SharedPreferences.Editor ed = sp.edit();
            if (reset) ed.remove("bundle_prompt_template");
            else {
                BundleBlock.validatePromptTemplate(template);
                ed.putString("bundle_prompt_template", template);
            }
            if (!ed.commit())
                return "ERROR: 提示词模板保存失败（本地存储写入未确认）";
            return captureBundleTemplateGet();
        } catch (IllegalArgumentException e) {
            return "ERROR: " + e.getMessage();
        } catch (Throwable e) {
            return "ERROR: 保存提示词模板失败: " + e.getMessage();
        }
    }

    /**
     * 生成资料包并上传：当前抓包文件（sha 回核）→ 白名单打包
     * → 本地 bundles/ 落盘 → 上传 hub → 回下载核大小+sha256
     * → 一致才登记注册表并生成链接+提示词。不一致重传一次；
     * 仍失败 ERROR 明示降级本地文件工具分析，不生成链接。
     */
    @JavascriptInterface
    public String captureBundleCreate(String taskType,
            String taskText, String notes) {
        String localPath = "";
        String successItemId = "";
        java.util.List<String> badItemIds =
                new java.util.ArrayList<String>();
        try {
            CaptureBlock.CaptureFileRef ref =
                    captureLoadCurrentRef();
            if (ref == null)
                return "ERROR: 还没有当前抓包文件，先导入抓包"
                        + "（本地优先），再生成资料包";
            if (!ref.name.matches(
                    "capture-[A-Za-z0-9_.-]+\\.json")
                    || ref.name.contains(".."))
                return "ERROR: 当前抓包文件指针不合法（" + ref.name
                        + "），请重新导入，未打包";
            File file = new File(capturesDir(), ref.name);
            if (!file.isFile())
                return "ERROR: 当前抓包文件丢失: " + ref.relPath
                        + "，请重新导入，未打包";
            byte[] capBytes = java.nio.file.Files.readAllBytes(
                    file.toPath());
            if (!ref.sha256.isEmpty() && !ref.sha256
                    .equalsIgnoreCase(CaptureBlock
                            .sha256HexBytes(capBytes)))
                return "ERROR: 当前抓包文件 sha256 与导入记录不一致"
                        + "（文件被改动或损坏），请重新导入，未打包";
            String capText = new String(capBytes, "UTF-8");
            CaptureBlock.ImportResult r =
                    CaptureBlock.importCaptureForQuery(capText,
                            personalBuild(), ref.targetPackage, "");
            android.content.SharedPreferences sp0 =
                    captureServerPrefs();
            String base0 = CaptureBlock.normalizeServerBase(
                    sp0.getString("base_url",
                            CaptureBlock.DEFAULT_SERVER_BASE));
            java.util.List<String> privateHosts =
                    new java.util.ArrayList<String>();
            try {
                String h = new java.net.URI(base0).getHost();
                if (h != null && !h.isEmpty()) privateHosts.add(h);
            } catch (Exception ignore) {}
            BundleBlock.BundleResult b = BundleBlock.buildBundle(
                    r, ref, capText, taskType, taskText, notes,
                    personalBuild(), System.currentTimeMillis(),
                    privateHosts);
            // 本地先落盘回核：上传失败也能降级本地分析/手动传
            File local = new File(bundlesDir(), b.fileName);
            writeBytesAtomic(local, b.zipBytes);
            byte[] back = java.nio.file.Files.readAllBytes(
                    local.toPath());
            if (!b.sha256.equals(
                    CaptureBlock.sha256HexBytes(back)))
                return "ERROR: 资料包本地落盘回读 sha256 不一致，"
                        + "未上传";
            localPath = local.getAbsolutePath();
            android.content.SharedPreferences sp =
                    captureServerPrefs();
            String base = CaptureBlock.normalizeServerBase(
                    sp.getString("base_url",
                            CaptureBlock.DEFAULT_SERVER_BASE));
            if (base.isEmpty())
                return "ERROR: 还没设置服务器地址（无默认地址）："
                        + "资料包已本地打包到 " + localPath
                        + "（sha256 " + b.sha256.substring(0, 16)
                        + "…），在抓包页填服务器地址保存后重试上传；"
                        + "本地分析可用 capture_stats/search/get，"
                        + "不受影响";
            String token = sp.getString("token", "").trim();
            String template = sp.getString(
                    "bundle_prompt_template", "");
            String lastFail = "";
            for (int attempt = 1; attempt <= 2; attempt++) {
                HubHttpResult up;
                try {
                    up = hubPostBytes(BundleBlock.hubUploadUrl(
                            base, b.hubName, b.title,
                            BundleBlock.BUNDLE_AUTHOR, "", b.note),
                            b.zipBytes, token);
                } catch (java.io.IOException e) {
                    lastFail = "上传网络失败：" + e.getMessage();
                    continue;
                }
                if (up.status < 200 || up.status >= 300) {
                    lastFail = CaptureBlock.hubHttpError(
                            "上传资料包", up.status, "");
                    if (up.status == 401 || up.status == 403)
                        break; // 令牌问题重传无意义
                    continue;
                }
                CaptureBlock.HubItem it;
                try {
                    it = BundleBlock.parseUploadResponse(
                            new String(up.body, "UTF-8"));
                } catch (IllegalArgumentException e) {
                    lastFail = e.getMessage();
                    continue;
                }
                if ((it.size > 0 && it.size != b.zipBytes.length)
                        || (!it.sha256.isEmpty()
                            && !it.sha256.equals(b.sha256))) {
                    badItemIds.add(it.id);
                    lastFail = "上传响应大小/sha256 与本地包不一致"
                            + "（条目 " + it.id + "，可能截断）";
                    continue;
                }
                // 回下载核：一致才生成链接（设计 §4）
                HubHttpResult dl;
                try {
                    dl = hubGet(CaptureBlock.hubDownloadUrl(
                            base, it.id),
                            BundleBlock.MAX_BUNDLE_BYTES
                                    + 1024 * 1024, token);
                } catch (java.io.IOException e) {
                    badItemIds.add(it.id);
                    lastFail = "回下载校验网络失败（条目 " + it.id
                            + "）：" + e.getMessage();
                    continue;
                }
                if (dl.status < 200 || dl.status >= 300) {
                    badItemIds.add(it.id);
                    lastFail = CaptureBlock.hubHttpError(
                            "回下载校验条目 " + it.id,
                            dl.status, it.id);
                    continue;
                }
                CaptureBlock.HubItem expect =
                        new CaptureBlock.HubItem();
                expect.id = it.id;
                expect.size = b.zipBytes.length;
                expect.sha256 = b.sha256;
                String bad = CaptureBlock.verifyHubDownload(
                        expect, dl.body);
                if (bad != null) {
                    badItemIds.add(it.id);
                    lastFail = "回下载校验不一致：" + bad;
                    continue;
                }
                try {
                    BundleBlock.verifyBundle(dl.body, b.sha256);
                } catch (Exception e) {
                    badItemIds.add(it.id);
                    lastFail = "回下载验包失败：" + e.getMessage();
                    continue;
                }
                // 成功：登记注册表（24h 过期）后才生成链接
                successItemId = it.id;
                BundleBlock.BundleRecord rec =
                        new BundleBlock.BundleRecord();
                rec.itemId = it.id;
                rec.url = CaptureBlock.hubDownloadUrl(base, it.id);
                rec.hubName = b.hubName;
                rec.title = b.title;
                rec.taskType = b.taskType;
                rec.targetPackage = b.targetPackage;
                rec.mode = b.mode;
                rec.sha256 = b.sha256;
                rec.size = b.zipBytes.length;
                rec.createdAtMillis = b.createdAtMillis;
                rec.expiresAtMillis = b.expiresAtMillis;
                rec.status = "active";
                java.util.List<BundleBlock.BundleRecord> records =
                        bundleLoadRecords();
                records.add(rec);
                bundleSaveRecords(records);
                String url = CaptureBlock.hubDownloadUrl(
                        base, it.id);
                String prompt = BundleBlock.renderPrompt(
                        template, url, b.sha256, b.taskType,
                        b.targetPackage);
                String conversation =
                        BundleBlock.buildConversationText(
                                prompt, b.summaryMd);
                java.util.Map<String, Object> out =
                        new java.util.LinkedHashMap<String, Object>();
                out.put("itemId", it.id);
                out.put("downloadUrl", url);
                out.put("sha256", b.sha256);
                out.put("size", b.zipBytes.length);
                out.put("fileName", b.fileName);
                out.put("hubName", b.hubName);
                out.put("localPath", localPath);
                out.put("mode", b.mode);
                out.put("taskType", b.taskType);
                out.put("targetPackage", b.targetPackage);
                out.put("createdAt", b.createdAt);
                out.put("expiresAt", b.expiresAt);
                out.put("attempts", attempt);
                out.put("prompt", prompt);
                out.put("conversationText", conversation);
                out.put("conversationChars", conversation.length());
                out.put("summaryMd", b.summaryMd);
                out.put("warnings", b.warnings);
                out.put("note", "上传后已回下载核大小+sha256 一致"
                        + "才生成链接；链接 24 小时过期（"
                        + b.expiresAt + "），到期工坊标记提示手动删"
                        + "（hub 无删除接口不自动删）；链接只发本次"
                        + " Agent 对话，不进公开渠道");
                return CaptureBlock.Json.write(out);
            }
            return "ERROR: 资料包上传/回核失败（已重传一次）："
                    + lastFail + "。未生成链接（不发坏链接）；"
                    + "降级：本地资料包在 " + localPath
                    + "，或用本地文件工具 capture_stats/search/get"
                    + " 分析"
                    + (badItemIds.isEmpty() ? ""
                        : "；服务器上可能留有坏条目 " + badItemIds
                            + "，请手动删除");
        } catch (IllegalArgumentException e) {
            return "ERROR: " + e.getMessage()
                    + (localPath.isEmpty() ? ""
                        : "（本地包 " + localPath + "）")
                    + (successItemId.isEmpty() ? ""
                        : "（已上传条目 " + successItemId
                            + "，请手动核对/删除）");
        } catch (Throwable e) {
            return "ERROR: 生成资料包失败: "
                    + e.getClass().getSimpleName() + ": "
                    + e.getMessage() + "，未生成链接；降级本地"
                    + "文件工具分析"
                    + (successItemId.isEmpty() ? ""
                        : "（已上传条目 " + successItemId
                            + "，请手动核对/删除）");
        }
    }

    /**
     * 资料包记录+过期标记：打开抓包页即调（设计 §5 MVP 下次
     * 打开工坊清理）；到期标记 expired-pending-manual-delete
     * 并明示手动删，不假报已删。
     */
    @JavascriptInterface
    public String captureBundleList() {
        try {
            java.util.List<BundleBlock.BundleRecord> records =
                    bundleLoadRecords();
            long now = System.currentTimeMillis();
            java.util.List<BundleBlock.BundleRecord> newly =
                    BundleBlock.markExpired(records, now);
            if (!newly.isEmpty()) bundleSaveRecords(records);
            java.util.List<Object> arr =
                    new java.util.ArrayList<Object>();
            int pending = 0;
            for (BundleBlock.BundleRecord rec : records) {
                arr.add(BundleBlock.recordToMap(rec, now));
                if ("expired-pending-manual-delete"
                        .equals(rec.status)) pending++;
            }
            java.util.Map<String, Object> out =
                    new java.util.LinkedHashMap<String, Object>();
            out.put("records", arr);
            out.put("newlyExpired", newly.size());
            out.put("pendingManualDelete", pending);
            out.put("note", pending > 0
                    ? "有 " + pending + " 个资料包已过期（24 小时），"
                        + "工坊已标记；hub 无删除接口，请在服务器"
                        + "手动删除对应条目后点「标记已手动删除」，"
                        + "旧链接在删除前仍可下载"
                    : "无过期未删资料包（24 小时过期，工坊标记、"
                        + "手动删）");
            return CaptureBlock.Json.write(out);
        } catch (Throwable e) {
            return "ERROR: 读资料包记录失败: " + e.getMessage();
        }
    }

    /** 用户已在服务器手动删条目后标记（提前删/过期删共用）。 */
    @JavascriptInterface
    public String captureBundleMarkDeleted(String itemId) {
        try {
            String id = itemId == null ? "" : itemId.trim();
            if (id.isEmpty()) return "ERROR: 缺条目 ID，未标记";
            java.util.List<BundleBlock.BundleRecord> records =
                    bundleLoadRecords();
            boolean found = false;
            for (BundleBlock.BundleRecord rec : records)
                if (id.equals(rec.itemId)) {
                    rec.status = "deleted-manual";
                    found = true;
                }
            if (!found)
                return "ERROR: 注册表里没有条目 " + id + "，未标记";
            bundleSaveRecords(records);
            return "OK 条目 " + id + " 已标记为手动删除"
                    + "（工坊未调用删除接口，删除以服务器实际为准）";
        } catch (Throwable e) {
            return "ERROR: 标记失败: " + e.getMessage();
        }
    }

    // ---- v2.6 新增桥方法 ----

}
