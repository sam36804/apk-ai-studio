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
public abstract class BridgeManifestDexEdit extends BridgeShellSandbox {
    BridgeManifestDexEdit(MainActivity host) { super(host); }
    @JavascriptInterface
    public String imageDataUrl(String path) {
        try {
            File f = new File(path);
            if (f.length() > 3 * 1024 * 1024) return "ERROR: 图片太大";
            byte[] data = java.nio.file.Files.readAllBytes(f.toPath());
            String mime = path.toLowerCase().endsWith(".png") ? "image/png"
                    : path.toLowerCase().endsWith(".webp") ? "image/webp" : "image/jpeg";
            return "data:" + mime + ";base64,"
                    + android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP);
        } catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }

    File wsManifest(String ws) { return new File(ws, "AndroidManifest.xml"); }

    /**
     * 真机系统解析：getPackageArchiveInfo 填 Verify.SystemManifest
     * （包名/versionName/versionCode/应用名/权限/各组件 exported）。
     * 解析不了返回 null，调用方按档位明示（打包=失败，改 Manifest=
     * 未验证），不拿自家 Axml 解析冒充系统解析。桌面无此路径，
     * 比对逻辑在 Verify.systemManifestProblems 桌面可测。
     */
    Verify.SystemManifest systemManifestOf(File apk) {
        try {
            PackageManager pm = host.getPackageManager();
            int flags = PackageManager.GET_PERMISSIONS
                    | PackageManager.GET_ACTIVITIES
                    | PackageManager.GET_SERVICES
                    | PackageManager.GET_RECEIVERS
                    | PackageManager.GET_PROVIDERS;
            PackageInfo pi = pm.getPackageArchiveInfo(
                    apk.getAbsolutePath(), flags);
            if (pi == null || pi.packageName == null) return null;
            Verify.SystemManifest sys = new Verify.SystemManifest();
            sys.sdkInt = android.os.Build.VERSION.SDK_INT;
            sys.pkg = pi.packageName;
            sys.versionName = pi.versionName;
            sys.versionCode = android.os.Build.VERSION.SDK_INT >= 28
                    ? pi.getLongVersionCode() : pi.versionCode;
            if (pi.applicationInfo != null) {
                // archive 解析的 label 需 sourceDir 指向产物才能解资源
                pi.applicationInfo.sourceDir = apk.getAbsolutePath();
                pi.applicationInfo.publicSourceDir = apk.getAbsolutePath();
                CharSequence lb = pi.applicationInfo.loadLabel(pm);
                sys.label = lb == null ? null : lb.toString();
            }
            if (pi.requestedPermissions != null)
                for (String p : pi.requestedPermissions)
                    sys.permissions.add(p);
            // 键含组件类型：同名不同类型组件不互相覆盖（activity-alias
            // 在 activities 里，Verify.componentKey 已归一）
            if (pi.activities != null)
                for (android.content.pm.ActivityInfo a : pi.activities)
                    sys.exported.put(Verify.componentKey("activity", a.name),
                            Boolean.valueOf(a.exported));
            if (pi.services != null)
                for (android.content.pm.ServiceInfo s : pi.services)
                    sys.exported.put(Verify.componentKey("service", s.name),
                            Boolean.valueOf(s.exported));
            if (pi.receivers != null)
                for (android.content.pm.ActivityInfo a : pi.receivers)
                    sys.exported.put(Verify.componentKey("receiver", a.name),
                            Boolean.valueOf(a.exported));
            if (pi.providers != null)
                for (android.content.pm.ProviderInfo p : pi.providers)
                    sys.exported.put(Verify.componentKey("provider", p.name),
                            Boolean.valueOf(p.exported));
            return sys;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 改 Manifest 后、落盘前的系统解析试探：把编辑后 Manifest
     * （+工作区 resources.arsc 供 label 解资源）打成临时 zip 交系统
     * 解析。系统解析不了（临时包不完整等）返回 null，调用方降
     * unverified 明示，不假装系统验过；解析出但与目标不一致由
     * 调用方报 failed 且不落盘。
     */
    Verify.SystemManifest systemParseManifestBytes(
            String ws, byte[] manifestBytes) {
        File tmp = null;
        try {
            tmp = File.createTempFile("mfverify", ".apk", host.getCacheDir());
            java.util.zip.ZipOutputStream zos =
                    new java.util.zip.ZipOutputStream(
                            new FileOutputStream(tmp));
            try {
                zos.putNextEntry(new ZipEntry("AndroidManifest.xml"));
                zos.write(manifestBytes);
                zos.closeEntry();
                File arsc = new File(ws, "resources.arsc");
                if (arsc.isFile()) {
                    zos.putNextEntry(new ZipEntry("resources.arsc"));
                    java.nio.file.Files.copy(arsc.toPath(), zos);
                    zos.closeEntry();
                }
            } finally { zos.close(); }
            return systemManifestOf(tmp);
        } catch (Exception e) {
            return null;
        } finally {
            if (tmp != null) tmp.delete();
        }
    }


    boolean isRefString(String s) { return WorkspaceController.isRefString(s); }
    // 依赖 Axml.Info.versionNameIsRef（另一人已新增）；@xxxxxxxx 格式作兜底
    boolean versionNameIsRef(Axml.Info in) { return WorkspaceController.versionNameIsRef(in); }
    @JavascriptInterface
    public String manifestInfo(String ws) {
        try {
            byte[] data = readGuardedFile(wsManifest(ws),
                    "AndroidManifest.xml");
            Axml.Info in = Axml.parse(data);
            JSONObject o = new JSONObject();
            o.put("pkg", in.pkg); o.put("versionName", in.versionName);
            o.put("versionNameIsRef", versionNameIsRef(in));
            o.put("versionCodeMajor", in.versionCodeMajor);
            o.put("versionCode", in.versionCode);
            o.put("label", in.label); o.put("labelIsRef", in.labelIsRef);
            o.put("applicationClass", in.applicationClass);
            o.put("debuggable", in.debuggable); o.put("allowBackup", in.allowBackup);
            o.put("entryActivity", in.entryActivity);
            JSONArray perms = new JSONArray();
            for (String p : in.permissions) perms.put(p);
            o.put("permissions", perms);
            JSONArray comps = new JSONArray();
            for (Axml.Comp c : in.components) {
                JSONObject co = new JSONObject();
                co.put("name", c.name); co.put("type", c.type);
                co.put("exported", c.exported == null ? JSONObject.NULL : c.exported);
                comps.put(co);
            }
            o.put("components", comps);
            return o.toString();
        } catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }


    @JavascriptInterface
    public String manifestEdit(String ws, String json) {
        java.util.concurrent.locks.ReentrantLock lock;
        try { lock = lockWs(ws); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Verify.failed("已取消（等待同工作区锁时取消，未修改）");
        }
        try { return manifestEditLocked(ws, json); }
        finally { lock.unlock(); }
    }
    String manifestEditLocked(String ws, String json) {
        try {
            host.checkInterrupted();
            // 严格类型校验：错类型明确报错未修改，绝不 optString/optBoolean
            // 把数字 versionName 转字符串、"yes" 转 false、非对象/数组静默忽略。
            JSONObject j = new JSONObject(json == null || json.trim().isEmpty()
                    ? "{}" : json);
            java.util.Set<String> allowed = new java.util.HashSet<String>(
                    java.util.Arrays.asList("versionName", "versionCode", "versionCodeMajor",
                            "label", "addPerms", "removePerms", "exported"));
            Iterator<String> allKeys = j.keys();
            while (allKeys.hasNext()) {
                String key = allKeys.next();
                if (!allowed.contains(key))
                    return Verify.failed("未知字段 " + key + "，未修改（可用字段: "
                            + "versionName/versionCode/versionCodeMajor/label/addPerms/"
                            + "removePerms/exported）");
            }
            File mf = wsManifest(ws);
            if (!mf.isFile()) return Verify.failed("工作区无 AndroidManifest.xml");
            byte[] orig = java.nio.file.Files.readAllBytes(mf.toPath());
            Axml.Info cur = Axml.parse(orig);
            Axml.Edit ed = new Axml.Edit();
            boolean anyEdit = false;
            if (j.has("versionName") && !j.isNull("versionName")) {
                Object v = j.get("versionName");
                if (!(v instanceof String))
                    return Verify.failed("versionName 必须是字符串（传了 "
                            + v.getClass().getSimpleName() + "），未修改");
                String vn = ((String) v).trim();
                if (vn.isEmpty()) return Verify.failed("versionName 不能为空，未修改");
                if (isRefString(vn)) {
                    if (!(versionNameIsRef(cur) && vn.equals(cur.versionName)))
                        return Verify.failed("versionName 是资源引用 " + vn
                                + "，不能直接保存为字面值，未修改");
                } else if (!vn.equals(cur.versionName)) {
                    ed.versionName = vn; anyEdit = true;
                }
            }
            if (j.has("versionCode") && !j.isNull("versionCode")) {
                Object vcObj = j.get("versionCode");
                if (!(vcObj instanceof Number))
                    return Verify.failed("versionCode 必须是整数（传了 "
                            + vcObj.getClass().getSimpleName() + "），未修改");
                double dv = ((Number) vcObj).doubleValue();
                long vc = ((Number) vcObj).longValue();
                if (dv != vc)
                    return Verify.failed("versionCode 必须是整数（传了 " + vcObj
                            + "），未修改");
                if (vc <= 0 || vc > Integer.MAX_VALUE)
                    return Verify.failed("versionCode 必须为正整数（当前传了 " + vc
                            + "，-1 表示未声明不能保存），未修改");
                if ((int) vc != cur.versionCode) {
                    ed.versionCode = Integer.valueOf((int) vc); anyEdit = true;
                }
            }
            if (j.has("label") && !j.isNull("label")) {
                Object v = j.get("label");
                if (!(v instanceof String))
                    return Verify.failed("label 必须是字符串（传了 "
                            + v.getClass().getSimpleName() + "），未修改");
                String lb = (String) v;
                if (isRefString(lb)) {
                    if (!(cur.labelIsRef && lb.equals(cur.label)))
                        return Verify.failed("label 是资源引用 " + lb
                                + "，不能直接保存为字面值，未修改");
                } else if (!lb.equals(cur.label)) {
                    ed.label = lb; anyEdit = true;
                }
            }
            for (String field : new String[]{"addPerms", "removePerms"}) {
                if (!j.has(field) || j.isNull(field)) continue;
                Object v = j.get(field);
                if (!(v instanceof JSONArray))
                    return Verify.failed("" + field + " 必须是字符串数组（传了 "
                            + v.getClass().getSimpleName() + "），未修改");
                JSONArray arr = (JSONArray) v;
                java.util.List<String> list = new ArrayList<String>();
                for (int i = 0; i < arr.length(); i++) {
                    Object e = arr.get(i);
                    if (!(e instanceof String) || ((String) e).trim().isEmpty())
                        return Verify.failed("" + field + "[" + i
                                + "] 必须是非空字符串，未修改");
                    String perm = ((String) e).trim();
                    boolean relevant = "addPerms".equals(field)
                            ? !cur.permissions.contains(perm)
                            : cur.permissions.contains(perm);
                    if (relevant && !list.contains(perm)) {
                        list.add(perm); anyEdit = true;
                    }
                }
                if ("addPerms".equals(field)) ed.addPerms = list;
                else ed.removePerms = list;
            }
            if (j.has("exported") && !j.isNull("exported")) {
                Object v = j.get("exported");
                if (!(v instanceof JSONObject))
                    return Verify.failed("exported 必须是对象 {组件名:true/false}（传了 "
                            + v.getClass().getSimpleName() + "），未修改");
                JSONObject exp = (JSONObject) v;
                if (exp.length() > 0) {
                    ed.exported = new java.util.HashMap<String, Boolean>();
                    Iterator<String> ks = exp.keys();
                    while (ks.hasNext()) {
                        String k = ks.next();
                        if (k.trim().isEmpty())
                            return Verify.failed("exported 组件名不能为空，未修改");
                        Object ev = exp.get(k);
                        if (!(ev instanceof Boolean))
                            return Verify.failed("exported." + k
                                    + " 必须是布尔 true/false（传了 "
                                    + ev + "），未修改");
                        ed.exported.put(k, (Boolean) ev);
                    }
                    anyEdit = true;
                }
            }
            if (j.has("versionCodeMajor") && !j.isNull("versionCodeMajor")) {
                Object v = j.get("versionCodeMajor");
                if (!(v instanceof Number) || ((Number) v).doubleValue() != ((Number) v).longValue())
                    return Verify.failed("versionCodeMajor 必须是整数，未修改");
                long major = ((Number) v).longValue();
                try { Axml.checkVersionCodeMajor(major); }
                catch (IllegalArgumentException e) { return Verify.failed("" + e.getMessage() + "，未修改"); }
                if ((int) major != cur.versionCodeMajor) {
                    ed.versionCodeMajor = Integer.valueOf((int) major); anyEdit = true;
                }
            }
            if (!anyEdit)
                return Verify.unverified("无实际变更，未写入",
                        Verify.list("目标值与当前 Manifest 相同，未写入、无需验证"));
            Axml.EditResult er = Axml.editWithReport(orig, ed);
            // 第4步：落盘前先验证编辑产物——逻辑复读比对目标值
            // （版本名/应用名/权限/exported），再交系统解析比对；
            // 任一不一致报 failed 且不落盘。系统解析不了（临时包
            // 不完整）降 unverified 明示，不冒充系统验过。
            Axml.Info edited = Axml.parse(er.data);
            java.util.List<String> problems =
                    Verify.manifestEditProblems(edited, ed);
            if (!problems.isEmpty())
                return Verify.failed("Manifest 编辑产物与目标不一致，未落盘："
                        + problems, problems);
            java.util.List<String> checks =
                    Verify.manifestEditChecks(edited, ed);
            checks.add(0, "编辑产物复读解析比对目标值一致（逻辑层）");
            Verify.SystemManifest sys =
                    systemParseManifestBytes(ws, er.data);
            boolean systemOk = false;
            if (sys == null) {
                checks.add("系统 getPackageArchiveInfo 解析临时产物无结果，系统解析未验证（打包时会对完整产物再验）");
            } else {
                java.util.List<String> sp = Verify
                        .systemManifestProblems(sys, edited, ed);
                if (!sp.isEmpty())
                    return Verify.failed("系统解析 Manifest 与目标不一致，未落盘："
                            + sp, sp);
                systemOk = true;
                checks.add("系统 getPackageArchiveInfo 解析比对目标值一致（版本名/应用名/权限/exported）");
            }
            captureCheckedStrict(ws, mf.getAbsolutePath());
            writeBytesAtomic(mf, er.data);
            // 落盘后复读磁盘文件再比对，确认写进去的就是验过的
            Axml.Info reread = Axml.parse(java.nio.file.Files
                    .readAllBytes(mf.toPath()));
            java.util.List<String> rp =
                    Verify.manifestEditProblems(reread, ed);
            if (!rp.isEmpty())
                return Verify.failed("Manifest 已落盘但复读与目标不一致："
                        + rp + "，请用快照回滚", rp);
            checks.add("落盘后复读磁盘 Manifest 与目标一致");
            return Verify.result(systemOk ? Verify.VERIFIED
                    : Verify.UNVERIFIED, "Manifest 已修改", checks,
                    er.warnings);
        } catch (InterruptedException e) {
            return Verify.failed("已取消（未落盘，原 Manifest 未动）");
        }
        catch (Exception e) { return Verify.failed("Manifest 修改失败: " + e.getMessage()); }
    }


    @JavascriptInterface
    public String arscStrings(String ws, String keyword, int limit) {
        return arscStrings(ws, keyword, limit, 0);
    }
    public String arscStrings(String ws, String keyword, int limit,
                              int offset) {
        try {
            host.checkInterrupted();
            File f = new File(ws, "resources.arsc");
            if (!f.exists()) return "ERROR: 工作区无 resources.arsc";
            byte[] data = readGuardedFile(f, "resources.arsc 字符串查询");
            int lim = limit <= 0 ? 300 : Math.min(1000, limit);
            int off = Math.max(0, offset);
            Arsc.StringSearch ss =
                    Arsc.searchStrings(data, keyword, off, lim);
            JSONArray arr = new JSONArray();
            for (Arsc.Entry h : ss.entries) {
                String v = h.value == null ? "" : h.value;
                if (v.length() > 1000) v = v.substring(0, 1000) + "…(共" + v.length() + "字)";
                arr.put(h.index + "\t" + v);
            }
            JSONObject o = new JSONObject();
            o.put("hits", arr);
            o.put("total", ss.total);
            o.put("offset", off);
            o.put("limit", lim);
            int next = off + arr.length();
            if (next < ss.total) o.put("nextOffset", next);
            else o.put("nextOffset", JSONObject.NULL);
            o.put("truncated", next < ss.total);
            return o.toString();
        } catch (InterruptedException e) { return "ERROR: 已取消"; }
        catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }


    @JavascriptInterface
    public String arscReplace(String ws, String oldS, String newS) {
        java.util.concurrent.locks.ReentrantLock lock;
        try { lock = lockWs(ws); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Verify.failed("已取消（等待同工作区锁时取消，未修改）");
        }
        try { return arscReplaceLocked(ws, oldS, newS); }
        finally { lock.unlock(); }
    }
    String arscReplaceLocked(String ws, String oldS, String newS) {
        boolean written = false;
        try {
            host.checkInterrupted();
            if (oldS != null && oldS.equals(newS))
                return Verify.unverified(
                        "old 与 new 相同，无实际变更，未写入", null);
            File f = new File(ws, "resources.arsc");
            if (!f.isFile()) return Verify.failed("工作区无 resources.arsc");
            byte[] data = readGuardedFile(f, "resources.arsc 替换");
            // 落盘复读基线：替换前整串精确计数（countStrings 是子串
            // 计数，不能用），复读后 old 应减 entries、new 应增 entries。
            int beforeOld = 0, beforeNew = 0;
            for (Arsc.Entry e : Arsc.listStrings(data, "",
                    Integer.MAX_VALUE)) {
                if (oldS != null && oldS.equals(e.value)) beforeOld++;
                if (newS != null && newS.equals(e.value)) beforeNew++;
            }
            // distinctOffsets 是实际写入处数，entries 是命中池条目数
            // （共享 offset 的多条 entry 只写一次），两个数分开报不混淆。
            Arsc.ReplaceResult rr = Arsc.replaceStringDetailed(data, oldS, newS);
            if (rr.entries <= 0)
                return Verify.failed("没找到该字符串（arsc 替换须整串精确匹配、等长），未修改。"
                        + rr.note
                        + (rr.substringEntries > 0
                            ? "。只有子串命中不能整串替换：先用 arsc_strings 搜出整条原文，再整串等长替换"
                            : ""));
            host.checkInterrupted();
            captureCheckedStrict(ws, f.getAbsolutePath());
            written = true;
            writeBytesAtomic(f, data);
            // 第4步：落盘后复读磁盘 resources.arsc，字节一致 +
            // 旧串消失/新串计数与替换条目数一致才报 verified
            byte[] reread = readGuardedFile(f, "resources.arsc 落盘复读");
            if (!java.util.Arrays.equals(reread, data))
                return Verify.failed("arsc 已落盘但复读字节不一致，"
                        + "请用快照回滚");
            int afterOld = 0, afterNew = 0;
            for (Arsc.Entry e : Arsc.listStrings(reread, "",
                    Integer.MAX_VALUE)) {
                if (oldS != null && oldS.equals(e.value)) afterOld++;
                if (newS != null && newS.equals(e.value)) afterNew++;
            }
            java.util.List<String> problems = Verify.arscRereadProblems(
                    beforeOld, beforeNew, afterOld, afterNew,
                    rr.entries, oldS, newS);
            String msg = "arsc 已替换：命中池条目 " + rr.entries
                    + " 条，实际写入 " + rr.distinctOffsets + " 处（"
                    + rr.note + "）";
            if (!problems.isEmpty())
                return Verify.failed(msg + "，但落盘复读不一致：" + problems
                        + "，请用快照回滚", problems);
            return Verify.verified(msg, Verify.list(
                    "落盘复读 resources.arsc：旧串整串 " + beforeOld + "->"
                            + afterOld + " 条、新串整串 " + beforeNew
                            + "->" + afterNew + " 条，与替换条目数一致"));
        } catch (InterruptedException e) {
            return Verify.failed(written
                    ? "已取消，但 arsc 可能已落盘，请用快照核对/回滚"
                    : "已取消（未落盘，resources.arsc 未动）");
        } catch (Exception e) {
            return Verify.failed("" + e.getMessage()
                    + (written ? "（arsc 可能已落盘，请用快照核对/回滚）"
                               : "（未落盘）"));
        }
    }
    java.util.List<File> wsDexFiles(String ws) { return WorkspaceController.wsDexFiles(ws); }

    int dexOrdinal(String name) { return WorkspaceController.dexOrdinal(name); }

    @JavascriptInterface
    public String dexReplace(String ws, String oldS, String newS) { return dexReplace(ws, oldS, newS, false); }
    @JavascriptInterface
    public String dexReplaceForce(String ws, String oldS, String newS) { return dexReplace(ws, oldS, newS, true); }
    public String dexReplace(String ws, String oldS, String newS, boolean force) {
        java.util.concurrent.locks.ReentrantLock lock;
        try { lock = lockWs(ws); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Verify.failed("已取消（等待同工作区锁时取消，未修改）");
        }
        try { return dexReplaceLocked(ws, oldS, newS, force); }
        finally { lock.unlock(); }
    }
    String dexReplaceLocked(String ws, String oldS, String newS, boolean force) {
        java.util.List<String> written = new ArrayList<String>();
        try {
            if (oldS != null && oldS.equals(newS))
                return Verify.unverified(
                        "old 与 new 相同，无实际变更，未写入任何 dex",
                        null);
            java.util.List<File> dexes = wsDexFiles(ws);
            if (dexes.isEmpty()) return Verify.failed("工作区没有 .dex 文件，未修改");
            // 多 dex 原子性：先对全部 dex 预检+在内存完成替换+校验，
            // 任一 dex 预检失败（不看命中数，畸形 dex 也拦）则一个都不写。
            java.util.List<Object[]> pending = new ArrayList<Object[]>();
            StringBuilder sb = new StringBuilder();
            java.util.List<String> checks = new ArrayList<String>();
            java.util.List<String> unmodifiedInvalid =
                    new ArrayList<String>();
            java.util.List<String> dexWarnings =
                    new ArrayList<String>();
            int total = 0;
            int substringTotal = 0;
            long dexTotal = 0;
            for (File f : dexes) dexTotal += f.length();
            if (!MemoryGuard.canHoldWhole(MemoryGuard.usedHeap(),
                    MemoryGuard.maxHeap(), dexTotal))
                return Verify.failed(MemoryGuard.refuseMessage(
                        "全部 dex 预检", dexTotal));
            for (File f : dexes) {
                host.checkInterrupted();
                byte[] data = java.nio.file.Files.readAllBytes(f.toPath());
                String before = TaskRules.sha256(data);
                String verrBefore = DexTools.validateError(data);
                DexTools.ReplaceCheck rc =
                        DexTools.replaceCheck(data, oldS, newS, force);
                substringTotal += rc.substringEntries;
                for (String w : rc.warnings)
                    dexWarnings.add(f.getName() + ": " + w);
                if (!rc.ok)
                    return Verify.failed("预检未通过，未写入任何 dex："
                            + f.getName() + ": " + rc.error
                            + (verrBefore != null
                                ? "（原 dex 已无效：" + verrBefore
                                    + "，先修复原 dex 再替换）" : ""));
                int n = DexTools.replaceString(data, oldS, newS, force);
                if (n > 0) {
                    // 第4步：改 dex 后 validate（结构/引用索引）。替换前已无效、
                    // 替换后仍无效同样不落盘报失败并提示原 dex 问题，
                    // 不再像旧版那样照常写入报 OK。
                    String verr = DexTools.validateError(data);
                    if (Verify.FAILED.equals(Verify.dexReplaceStatus(
                            verrBefore, verr)))
                        return Verify.failed(Verify.dexReplaceProblem(
                                f.getName(), verrBefore, verr)
                                + "，未写入任何 dex");
                    checks.add(f.getName() + " 替换后validate（结构/引用索引） 通过"
                            + (verrBefore != null
                                ? "（原 dex 无效：" + verrBefore
                                    + "，替换后已修复）" : ""));
                    pending.add(new Object[]{f, data, before});
                    total += n;
                    sb.append(f.getName()).append(" 替换 ").append(n)
                            .append(" 处\n");
                } else if (verrBefore != null) {
                    unmodifiedInvalid.add(f.getName()
                            + " 未命中但原 dex 已无效：" + verrBefore);
                }
            }
            if (pending.isEmpty())
                return Verify.failed("没替换到（dex 替换须整串精确匹配、等长），未修改任何 dex。"
                        + (substringTotal > 0
                            ? "整串精确匹配未命中；有 " + substringTotal
                                + " 条 string_ids 仅子串包含该串，只有子串命中不能整串替换："
                                + "先用 dex_search（strings）搜出整条原文，再整串等长替换"
                            : "整串与子串均未命中，该字符串不在 dex 字符串池"));
            for (Object[] w : pending)
                captureCheckedStrict(ws, ((File) w[0]).getAbsolutePath());
            java.util.List<FileTransaction.Change> changes =
                    new ArrayList<FileTransaction.Change>();
            for (Object[] w : pending)
                changes.add(new FileTransaction.Change(
                        (File) w[0], (byte[]) w[1], (String) w[2]));
            FileTransaction.apply(new File(ws), new File(host.getFilesDir(), "tx"),
                    changes, new FileTransaction.Check() {
                public String problem(File f, byte[] d) { return ""; }
            });
            for (Object[] w : pending) written.add(((File) w[0]).getName());
            // 落盘后复读每个已写 dex 再validate（结构/引用索引） 一遍
            for (Object[] w : pending) {
                File df = (File) w[0];
                String verr = DexTools.validateError(java.nio.file.Files
                        .readAllBytes(df.toPath()));
                if (verr != null)
                    return Verify.failed(df.getName()
                            + " 已落盘但复读validate（结构/引用索引） 失败：" + verr
                            + "，请用快照回滚", checks);
                checks.add(df.getName() + " 落盘复读validate（结构/引用索引） 通过");
            }
            String msg = "dex 字符串已替换共 " + total
                    + " 处（按不同 string_data 偏移计），checksum/SHA-1 已修复\n" + sb;
            if (!unmodifiedInvalid.isEmpty()) {
                checks.addAll(unmodifiedInvalid);
                return Verify.result(Verify.PARTIAL, msg
                        + "（未命中的 dex 原已无效，工作区 dex 集未全部有效）",
                        checks, dexWarnings);
            }
            if (!dexWarnings.isEmpty())
                return Verify.result(Verify.UNVERIFIED, msg
                        + "（含注解共用警告，注解语义未验证，见 warnings）",
                        checks, dexWarnings);
            return Verify.verified(msg, checks);
        } catch (InterruptedException e) {
            return written.isEmpty()
                    ? Verify.failed("已取消（未写入任何 dex）")
                    : Verify.partial("已取消：已写入 " + written
                            + "，其余 dex 未写，工作区处于部分替换状态", null);
        } catch (Exception e) {
            return written.isEmpty()
                    ? Verify.failed("" + e.getMessage() + "（未写入任何 dex）")
                    : Verify.partial("写入失败：" + e.getMessage() + "；已写入 "
                            + written + "，其余 dex 未写", null);
        }
    }


    /** 类上下文（v4.4.28 Sam P2）：进重型锁串行、dex 整份读入
     *  过 guarded 守卫、字段/方法列表各封顶 200 明示总数，
     *  巨类不再整表刷屏/与重型工具并行爆堆。 */
    @JavascriptInterface
    public String dexContext(final String ws, final String className) {
        return withHeavyLock("dex_context",
                new java.util.concurrent.Callable<String>() {
            public String call() { return dexContextLocked(ws, className); }
        });
    }
    String dexContextLocked(String ws, String className) {
        try {
            StringBuilder sb = new StringBuilder();
            for (File f : wsDexFiles(ws)) {
                host.checkInterrupted();
                byte[] data = readGuardedFile(f, "dex 类上下文查询");
                try {
                    DexTools.ClassInfo ci = DexTools.classInfoOrNull(data, className);
                    if (ci == null) continue;
                    sb.append(f.getName()).append(": ").append(ci.descriptor).append('\n');
                    if (ci.superclass != null)
                        sb.append("  父类: ").append(ci.superclass).append('\n');
                    if (ci.sourceFile != null)
                        sb.append("  源文件: ").append(ci.sourceFile).append('\n');
                    int fn = Math.min(ci.fields.size(), 200);
                    for (int i = 0; i < fn; i++)
                        sb.append("  字段 ").append(ci.fields.get(i)).append('\n');
                    if (ci.fields.size() > fn)
                        sb.append("  …字段共 ").append(ci.fields.size())
                          .append(" 个，只显示前 ").append(fn).append(" 个（封顶）\n");
                    int mn = Math.min(ci.methods.size(), 200);
                    for (int i = 0; i < mn; i++)
                        sb.append("  方法 ").append(ci.methods.get(i)).append('\n');
                    if (ci.methods.size() > mn)
                        sb.append("  …方法共 ").append(ci.methods.size())
                          .append(" 个，只显示前 ").append(mn)
                          .append(" 个（封顶，用 dex_search/method_detail 精确定位）\n");
                } catch (Exception e) {
                    sb.append(f.getName()).append(": ").append(e.getMessage()).append('\n');
                }
            }
            return sb.length() == 0 ? "未找到该类" : sb.toString();
        } catch (InterruptedException e) { return "ERROR: 已取消"; }
        catch (OutOfMemoryError e) { dexIndexCache.clear();
            return "ERROR: dex 类上下文内存不足（OOM），已释放 dex 索引缓存"; }
        catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }


    @JavascriptInterface
    public void pickImage() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        host.startActivityForResult(intent, 1003);
    }


    android.graphics.Bitmap centerCropSquare(android.graphics.Bitmap bmp) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w == h) return bmp;
        int side = Math.min(w, h);
        return android.graphics.Bitmap.createBitmap(
                bmp, (w - side) / 2, (h - side) / 2, side, side);
    }
    android.graphics.Bitmap iconBitmap(android.graphics.Bitmap square,
                                               int size, String kind) {
        if ("foreground".equals(kind)) {
            // 自适应前景 108 画布、安全区 72：图标缩到 66% 居中，留透明边
            android.graphics.Bitmap canvas = android.graphics.Bitmap.createBitmap(
                    size, size, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(canvas);
            int inner = Math.max(1, size * 72 / 108);
            android.graphics.Bitmap scaled = android.graphics.Bitmap
                    .createScaledBitmap(square, inner, inner, true);
            c.drawBitmap(scaled, (size - inner) / 2f, (size - inner) / 2f, null);
            return canvas;
        }
        android.graphics.Bitmap scaled = android.graphics.Bitmap
                .createScaledBitmap(square, size, size, true);
        if ("round".equals(kind)) {
            android.graphics.Bitmap canvas = android.graphics.Bitmap.createBitmap(
                    size, size, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(canvas);
            android.graphics.Path path = new android.graphics.Path();
            path.addCircle(size / 2f, size / 2f, size / 2f,
                    android.graphics.Path.Direction.CW);
            c.clipPath(path);
            c.drawBitmap(scaled, 0, 0, null);
            return canvas;
        }
        return scaled;
    }
    boolean writeIconFile(File t, android.graphics.Bitmap bmp) throws Exception {
        String ln = t.getName().toLowerCase();
        android.graphics.Bitmap.CompressFormat fmt =
                ln.endsWith(".webp") ? android.graphics.Bitmap.CompressFormat.WEBP
                : (ln.endsWith(".jpg") || ln.endsWith(".jpeg"))
                    ? android.graphics.Bitmap.CompressFormat.JPEG
                    : android.graphics.Bitmap.CompressFormat.PNG;
        // 先写同目录临时文件，成功才改名覆盖；压缩失败原图标完好，
        // 也不跟随符号链接写穿（改名替换链接本身）。
        File parent = t.getAbsoluteFile().getParentFile();
        if (parent != null) parent.mkdirs();
        File tmp = new File(parent, t.getName() + ".tmp-" + System.nanoTime());
        try {
            FileOutputStream fos = new FileOutputStream(tmp);
            boolean ok;
            try { ok = bmp.compress(fmt, 100, fos); }
            finally { fos.close(); }
            if (!ok || tmp.length() == 0) { tmp.delete(); return false; }
            host.checkInterrupted();
            Packer.renameReplace(tmp, t);
            return true;
        } catch (Exception e) {
            tmp.delete();
            throw e;
        }
    }
    int densitySize(String dirName) { return WorkspaceController.densitySize(dirName); }

    @JavascriptInterface
    public String replaceIcon(String ws, String imagePath) {
        java.util.concurrent.locks.ReentrantLock lock;
        try { lock = lockWs(ws); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: 已取消（等待同工作区锁时取消，未修改）";
        }
        try { return replaceIconLocked(ws, imagePath); }
        finally { lock.unlock(); }
    }
    String replaceIconLocked(String ws, String imagePath) {
        int done = 0;
        java.util.List<String> unhandled = new ArrayList<String>();
        java.util.List<String> iconNotes = new ArrayList<String>();
        StringBuilder failed = new StringBuilder();
        try {
            host.checkInterrupted();
            android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeFile(imagePath);
            if (bmp == null) return "ERROR: 图片打不开: " + imagePath;
            android.graphics.Bitmap square = centerCropSquare(bmp);
            // 只原地替换已存在的 ic_launcher* 光栅文件（png/webp/jpg），
            // 路径不变 arsc 引用才不坏。绝不删除 xml/webp/重复资源，
            // 绝不新建密度文件（新文件不在 arsc 里，换了也不生效还可能坏包）。
            java.util.List<Object[]> writes = new ArrayList<Object[]>(); // file,size,kind
            java.util.List<String> customCandidates = new ArrayList<String>();
            boolean sawAnydpiXml = false, sawLauncher = false;
            File res = new File(ws, "res");
            File[] rd = res.listFiles();
            if (rd != null) {
                java.util.Arrays.sort(rd);
                for (File dir : rd) {
                    if (!dir.isDirectory() || isSymlink(dir)) continue;
                    String dn = dir.getName();
                    if (!dn.startsWith("mipmap-") && !dn.startsWith("drawable-"))
                        continue;
                    int baseSize = densitySize(dn);
                    File[] fs = dir.listFiles();
                    if (fs == null) continue;
                    java.util.Arrays.sort(fs);
                    for (File f : fs) {
                        if (!f.isFile()) continue;
                        String n = f.getName();
                        String ln = n.toLowerCase();
                        if (!n.startsWith("ic_launcher")) {
                            // 疑似自定义图标名：只记录，不猜、不换
                            if ((ln.contains("icon") || ln.contains("logo")
                                    || ln.contains("launcher"))
                                    && (ln.endsWith(".png") || ln.endsWith(".webp")
                                        || ln.endsWith(".xml")))
                                customCandidates.add(dn + "/" + n);
                            continue;
                        }
                        sawLauncher = true;
                        int dot = n.lastIndexOf('.');
                        String base = dot > 0 ? n.substring(0, dot) : n;
                        String kind = base.contains("foreground") ? "foreground"
                                : base.contains("round") ? "round" : "normal";
                        if (ln.endsWith(".xml")) {
                            // adaptive-icon / vector / background xml：
                            // 删了 arsc 引用就坏；vector 也无法光栅化。
                            if (dn.contains("anydpi")) sawAnydpiXml = true;
                            if ("foreground".equals(kind))
                                unhandled.add(dn + "/" + n
                                        + "（vector 前景，无法替换，未删）");
                            else if (base.contains("background"))
                                iconNotes.add(dn + "/" + n
                                        + "（背景 xml/颜色保留不变）");
                            // adaptive-icon 本体 xml 引用前景/背景，保留是正确的，不算未换
                            continue;
                        }
                        if (base.contains("background")) {
                            // 背景不全图覆盖（前景叠上去会双层图），保留原背景
                            unhandled.add(dn + "/" + n
                                    + "（背景保留不变，未用全图覆盖）");
                            continue;
                        }
                        if (ln.endsWith(".9.png")) {
                            unhandled.add(dn + "/" + n
                                    + "（.9.png 点九图，写普通 png 会坏，未换）");
                            continue;
                        }
                        if (!(ln.endsWith(".png") || ln.endsWith(".webp")
                                || ln.endsWith(".jpg") || ln.endsWith(".jpeg"))) {
                            unhandled.add(dn + "/" + n + "（不支持的图标格式，未换）");
                            continue;
                        }
                        // 保留原图尺寸（anydpi/自定义尺寸不被密度表改掉）
                        int size = "foreground".equals(kind)
                                ? baseSize * 9 / 4 : baseSize;
                        android.graphics.BitmapFactory.Options opt =
                                new android.graphics.BitmapFactory.Options();
                        opt.inJustDecodeBounds = true;
                        android.graphics.BitmapFactory.decodeFile(
                                f.getAbsolutePath(), opt);
                        if (opt.outWidth > 0) size = opt.outWidth;
                        writes.add(new Object[]{f, Integer.valueOf(size), kind});
                    }
                }
            }
            if (writes.isEmpty()) {
                StringBuilder why = new StringBuilder(
                        "ERROR: 图标未替换：工作区没有可原地替换的 ic_launcher 光栅图标");
                if (sawAnydpiXml)
                    why.append("；只有 anydpi 自适应图标 xml（前景/背景为 "
                            + "vector 或自定义引用），本工具处理不了，未删 xml、未新建文件");
                if (!sawLauncher && !customCandidates.isEmpty())
                    why.append("；疑似自定义图标名 ").append(customCandidates)
                            .append("，本工具不猜自定义名，未换");
                if (!sawLauncher && customCandidates.isEmpty())
                    why.append("；未找到 ic_launcher，可能是自定义图标名或图标在 split 里，未换");
                if (!unhandled.isEmpty())
                    why.append("；未处理: ").append(unhandled);
                return why.toString();
            }
            for (Object[] w : writes) captureCheckedStrict(ws, ((File) w[0]).getAbsolutePath());
            for (Object[] w : writes) {
                host.checkInterrupted();
                File t = (File) w[0];
                android.graphics.Bitmap out = iconBitmap(square,
                        ((Integer) w[1]).intValue(), (String) w[2]);
                if (writeIconFile(t, out)) done++;
                else failed.append(t.getParentFile().getName())
                        .append('/').append(t.getName()).append(' ');
            }
            StringBuilder report = new StringBuilder();
            boolean partial = failed.length() > 0 || !unhandled.isEmpty();
            report.append(partial ? "PARTIAL" : "OK")
                    .append(" 图标已替换 ").append(done).append(" 个文件")
                    .append("（非方形已居中裁剪，round 已圆形裁剪，前景已留安全边，"
                            + "webp 按 webp 原地写入，未删除任何 xml/webp）");
            if (!unhandled.isEmpty())
                report.append("\n未换（保留原样）: ").append(unhandled);
            if (!iconNotes.isEmpty())
                report.append("\n保留: ").append(iconNotes);
            if (failed.length() > 0)
                report.append("\n写入失败: ").append(failed);
            if (sawAnydpiXml && unhandled.isEmpty())
                report.append("\n自适应图标 xml 保留，引用已替换的前景/背景。");
            return report.toString();
        } catch (InterruptedException e) {
            return done > 0
                    ? "PARTIAL 已取消：已替换 " + done + " 个图标文件，其余未换"
                    : "ERROR: 已取消（图标未替换）";
        } catch (Exception e) {
            return done > 0
                    ? "PARTIAL 图标替换中断：" + e.getMessage()
                            + "（已替换 " + done + " 个）"
                    : "ERROR: " + e.getMessage();
        }
    }


}
