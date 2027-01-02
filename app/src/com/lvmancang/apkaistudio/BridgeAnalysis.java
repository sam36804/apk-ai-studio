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
public abstract class BridgeAnalysis extends BridgeDexTools {
    BridgeAnalysis(MainActivity host) { super(host); }
    @JavascriptInterface
    public String compareApk(final String a, final String b) {
        return withHeavyLock("compare_apk", new java.util.concurrent.Callable<String>() {
            public String call() {
                try { host.checkInterrupted();
                    File fa = new File(a == null ? "" : a);
                    File fb = new File(b == null ? "" : b);
                    return ProjectOps.compareApk(fa, fb).toText()
                            + DeepAnalysis.apkDiffExtra(fa, fb);
                } catch (InterruptedException e) { return "ERROR: 已取消"; }
                catch (Exception e) { return "ERROR: APK 对比失败: " + e.getMessage(); }
            }
        });
    }
    void toolProgress(String text) {
        jsCallback("window.__toolProgress(" + JSONObject.quote(text) + ")");
    }

    String stagedAnalysis(final String ws) throws Exception {
        File opened = new File(ws, ".opened");
        String apk = opened.isFile() ? new String(java.nio.file.Files.readAllBytes(
                opened.toPath()), "UTF-8").split("\n")[0] : "";
        final java.util.List<DexIndexCache<DexIndex>.Lease> held =
                new ArrayList<DexIndexCache<DexIndex>.Lease>();
        try {
            return StagedAnalysis.run(new File(ws), new File(apk),
                    new File(host.getCacheDir(), "analysis"), new StagedAnalysis.IndexSource() {
                public DexIndex get() throws Throwable {
                    if (held.isEmpty()) held.add(dexIndexFor(ws));
                    return held.get(0) == null ? null : held.get(0).get();
                }
            }, new StagedAnalysis.Progress() {
                public void stage(int no, int total, String name) {
                    toolProgress("分阶段分析 " + no + "/" + total + "：" + name);
                }
            });
        } finally {
            for (DexIndexCache<DexIndex>.Lease l : held) if (l != null) l.close();
        }
    }

    /** v5.6.0 深度分析只读工具：overview/duplicates/inheritance/
     * call_path/candidates。重型锁+索引缓存，证据带 dex/pc。 */
    public String deepAnalysis(final String ws, final String mode,
                               final String query, final String query2,
                               final int limit) {
        return withHeavyLock("apk_deep_analysis", new java.util.concurrent.Callable<String>() {
            public String call() {
                try {
                    if ("staged".equals(mode)) return stagedAnalysis(ws);
                    if ("locate".equals(mode))
                        return DexCatalog.locate(wsDexFiles(ws),
                                new File(host.getCacheDir(), "dexcat"), query, limit,
                                new DexCatalog.Progress() {
                            public void dex(int no, int total, String name) {
                                toolProgress("目录检索 " + no + "/" + total + "：" + name);
                            }
                        });
                    DexIndexCache<DexIndex>.Lease lease = dexIndexFor(ws);
                    if (lease == null) return "ERROR: 工作区无 classes*.dex";
                    try {
                        DexIndex idx = lease.get();
                        String m = mode == null ? "overview" : mode.trim();
                        if ("overview".equals(m)) return DeepAnalysis.overview(idx);
                        if ("duplicates".equals(m)) return DeepAnalysis.duplicates(idx, limit);
                        if ("inheritance".equals(m)) return DeepAnalysis.inheritance(idx, query, limit);
                        if ("call_path".equals(m)) return DeepAnalysis.callPath(idx, query, query2, limit);
                        if ("candidates".equals(m)) return DeepAnalysis.candidates(idx, query, limit);
                        return "ERROR: mode 须为 staged/locate/overview/duplicates/inheritance/call_path/candidates";
                    } finally { lease.close(); }
                } catch (Throwable e) { return dexError("深度分析", e); }
            }
        });
    }
    @JavascriptInterface
    public String workspaceStats(String ws) {
        try { host.checkInterrupted();
            if (ws == null || ws.isEmpty()) return "ERROR: 未选择工作区";
            return ProjectOps.workspaceStats(new File(ws)).toText();
        } catch (InterruptedException e) { return "ERROR: 已取消"; }
        catch (Exception e) { return "ERROR: 工作区统计失败: " + e.getMessage(); }
    }
    @JavascriptInterface
    public String buildHistory(String ws) {
        try {
            if (ws == null || ws.isEmpty()) return "ERROR: 未选择工作区";
            File f = new File(ws, ".ai/build_history.json");
            if (!f.exists() || f.length() == 0) {
                // v7.4.0 无记录时列 out/*.apk 现存产物（明示未记录）
                StringBuilder sb = new StringBuilder(
                        "（暂无构建历史记录 .ai/build_history.json；"
                        + "以下为 out/ 现存产物，未记录构建历史、"
                        + "仅现存文件，不代表构建成功/签名状态）\n");
                File outDir = new File(ws, "out");
                File[] apks = outDir.listFiles();
                java.util.List<File> list =
                        new java.util.ArrayList<File>();
                if (apks != null) for (File a : apks)
                    if (a.isFile() && a.getName().toLowerCase()
                            .endsWith(".apk")) list.add(a);
                java.util.Collections.sort(list,
                        new java.util.Comparator<File>() {
                    public int compare(File a, File b) {
                        int d = Long.compare(b.lastModified(),
                                a.lastModified());
                        return d != 0 ? d
                                : a.getName().compareTo(b.getName());
                    }
                });
                if (list.isEmpty())
                    sb.append("out/ 无现存 APK\n");
                for (File a : list)
                    sb.append("- out/").append(a.getName())
                      .append(" ").append(a.length()).append("B mtime=")
                      .append(new java.text.SimpleDateFormat(
                              "yyyy-MM-dd HH:mm:ss",
                              java.util.Locale.US).format(
                              new java.util.Date(a.lastModified())))
                      .append("\n");
                return sb.toString();
            }
            if (f.length() > 4L * 1024 * 1024)
                return "ERROR: 构建历史文件过大（" + f.length()
                        + "B），拒绝整读";
            return new String(java.nio.file.Files.readAllBytes(f.toPath()),
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) { return "ERROR: 构建历史读取失败: " + e.getMessage(); }
    }
    @JavascriptInterface
    public String workbenchReport(String ws) {
        try { host.checkInterrupted();
            if (ws == null || ws.isEmpty()) return "ERROR: 未选择工作区";
            String mutWb = mutationGuard("workbench_migrate",
                    new File(ws, ".ai/project.json").getAbsolutePath());
            String mig = Workbench.migrateProjectManifest(new File(ws));
            mutationDone(mutWb);
            String rep = Workbench.report(new File(ws));
            return mig.isEmpty() ? rep : mig + "\n" + rep;
        } catch (InterruptedException e) { return "ERROR: 已取消"; }
        catch (Exception e) { return "ERROR: 工作台盘点失败: " + e.getMessage(); }
    }
    @JavascriptInterface
    public String finalAcceptance(String ws) {
        try { host.checkInterrupted();
            if (ws == null || ws.isEmpty()) return "ERROR: 未选择工作区";
            return FinalAcceptance.report(new File(ws));
        } catch (InterruptedException e) { return "ERROR: 已取消"; }
        catch (Exception e) { return "ERROR: 最终验收清单失败: " + e.getMessage(); }
    }
    boolean heavyAlive() {
        java.util.List<android.app.ActivityManager.RunningAppProcessInfo> l =
                ((android.app.ActivityManager) host.getSystemService(host.ACTIVITY_SERVICE))
                        .getRunningAppProcesses();
        if (l == null) return true;
        for (android.app.ActivityManager.RunningAppProcessInfo p : l)
            if (p.processName.endsWith(HeavyIsolation.HEAVY_PROCESS)) return true;
        return false;
    }

    @JavascriptInterface
    public String heavyIsolation(String ws, String argsJson) {
        try { host.checkInterrupted();
            org.json.JSONObject args = new org.json.JSONObject(
                    argsJson == null || argsJson.isEmpty() ? "{}" : argsJson);
            for (String k : new String[]{"taskType","tool","process","action","taskId"})
                if (args.has(k) && !(args.opt(k) instanceof String))
                    return "ERROR: heavy_isolation 参数 " + k + " 须为字符串，未执行";
            if (args.has("timeoutMs") && !(args.opt("timeoutMs") instanceof Number))
                return "ERROR: heavy_isolation timeoutMs 须为数字，未执行";
            if (args.has("memoryMb") && !(args.opt("memoryMb") instanceof Number))
                return "ERROR: heavy_isolation memoryMb 须为数字，未执行";
            String type = args.optString("taskType", "");
            if (type.isEmpty()) type = args.optString("tool", "");
            String action = args.optString("action", "query");
            if (!"query".equals(action) && !heavyAlive())
                HeavyJob.reapLost(new File(host.getFilesDir(), "heavy"),
                        System.currentTimeMillis() - 10000L);
            if ("cancel".equals(action)) {
                String taskId = args.optString("taskId", "");
                String now = HeavyJob.status(new File(host.getFilesDir(), "heavy"), taskId);
                if (!now.startsWith("PENDING")) return "没有取消，任务不在执行中：" + now;
                if (HeavyJob.pendingGen(new File(host.getFilesDir(), "heavy"), taskId) == null)
                    return "没有提交过任务 " + taskId;
                host.startService(new Intent(host, HeavyWorkerService.class)
                        .putExtra(HeavyWorkerService.EXTRA_CANCEL, true)
                        .putExtra(HeavyWorkerService.EXTRA_TASK_ID, taskId));
                return "已请求取消 " + taskId + "，用 action=status 确认结果为 CANCELLED";
            }
            if ("status".equals(action)) {
                String taskId = args.optString("taskId", "");
                File hd = new File(host.getFilesDir(), "heavy");
                if (taskId.isEmpty())
                    return HeavyJob.listRecent(hd);
                return HeavyJob.status(hd, taskId);
            }
            if ("submit".equals(action)) {
                String taskId = args.optString("taskId", "");
                try { HeavyIsolation.resultFileName(taskId); }
                catch (Exception e) { return "ERROR: heavy_isolation submit taskId 非法，未提交"; }
                HeavyIsolation.Plan sp = HeavyIsolation.classify(type);
                long tmo = args.has("timeoutMs") ? args.optLong("timeoutMs") : sp.timeoutMs;
                int mem = args.has("memoryMb") ? args.optInt("memoryMb") : sp.memoryMb;
                String v = HeavyIsolation.validateRequest(type,
                        HeavyIsolation.HEAVY_PROCESS, tmo, mem);
                if (!v.startsWith("OK:")) return v + "，未提交";
                if (!HeavyIsolation.executorSupported(type))
                    return "ERROR: 执行器只接入 jadx/dexkit/search/dex_index/smali/pack，类型「" + type + "」未提交（不假 PENDING）";
                if (("pack".equals(type) || "smali".equals(type))
                        && ws != null && !ws.isEmpty())
                    mutationGuard("heavy_" + type, ws);
                java.util.List<File> dexes = wsDexFiles(ws);
                if (dexes.isEmpty()) return "ERROR: 工作区无 classes*.dex，未提交重型任务";
                java.util.ArrayList<String> paths = new java.util.ArrayList<String>();
                for (File f : dexes) paths.add(f.getAbsolutePath());
                android.os.Bundle params = new android.os.Bundle();
                if (ws != null && !ws.isEmpty()) params.putString("workspace", ws);
                java.util.Iterator<String> keys = args.keys();
                while (keys.hasNext()) { String k = keys.next();
                    if (k.equals("action") || k.equals("taskId") || k.equals("tool")
                        || k.equals("taskType") || k.equals("timeoutMs") || k.equals("memoryMb")) continue;
                    Object val = args.opt(k);
                    if (val == null || val == org.json.JSONObject.NULL) continue;
                    if (!(val instanceof String || val instanceof Number || val instanceof Boolean))
                        return "ERROR: heavy_isolation 参数 " + k + " 须为标量，未提交";
                    params.putString(k, String.valueOf(val)); }
                Intent i = new Intent(host, HeavyWorkerService.class);
                i.putExtra(HeavyWorkerService.EXTRA_TASK_ID, taskId);
                i.putExtra(HeavyWorkerService.EXTRA_TASK_TYPE, type);
                i.putExtra(HeavyWorkerService.EXTRA_TIMEOUT_MS, tmo);
                i.putExtra(HeavyWorkerService.EXTRA_MEMORY_MB, mem);
                i.putStringArrayListExtra(HeavyWorkerService.EXTRA_DEX_PATHS, paths);
                i.putExtra(HeavyWorkerService.EXTRA_PARAMS, params);
                // 清旧结果+写 pending gen，防 status 读到上一轮同 taskId 假完成
                File hd = new File(host.getFilesDir(), "heavy"); hd.mkdirs();
                HeavyJob.cleanOld(hd, System.currentTimeMillis() - 7 * 86400000L);
                new File(hd, taskId + ".result").delete();
                new File(hd, taskId + ".out").delete();
                byte[] gb = new byte[12]; new java.security.SecureRandom().nextBytes(gb); StringBuilder gsb = new StringBuilder("g"); for (byte x : gb) gsb.append(String.format(java.util.Locale.ROOT, "%02x", x & 0xff)); String gen = gsb.toString();
                HeavyJob.writePending(hd, taskId, gen, type);
                i.putExtra(HeavyWorkerService.EXTRA_GEN, gen);
                android.content.ComponentName cn = host.startService(i);
                if (cn == null) {
                    new File(hd, taskId + ".pending").delete();
                    return "ERROR: startService 返回空，重型任务未提交（不得报 SUBMITTED）";
                }
                return "SUBMITTED: 重型任务 " + taskId + "（" + type
                    + "）已提交 :heavy 隔离进程 gen=" + gen + "；完成以 action=status 读结果文件+产物哈希+gen 一致为准，未落盘前不得报完成";
            }
            if (!"query".equals(action))
                return "ERROR: heavy_isolation action 须为 query/submit/status/cancel，未执行";
            HeavyIsolation.Plan plan = HeavyIsolation.classify(type);
            StringBuilder sb = new StringBuilder(plan.report());
            if (args.has("timeoutMs") || args.has("memoryMb") || args.has("process")) {
                String v = HeavyIsolation.validateRequest(type,
                        args.optString("process", HeavyIsolation.HEAVY_PROCESS),
                        args.optLong("timeoutMs", plan.timeoutMs),
                        args.optInt("memoryMb", plan.memoryMb));
                sb.append("\n请求校验=").append(v);
                if (!v.startsWith("OK:")) return v;
            }
            return sb.toString() + "\n隔离进程=" + HeavyIsolation.HEAVY_PROCESS
                + "（HeavyWorkerService 已声明 :heavy 且执行器已接入 jadx/dexkit/search/dex_index/smali/pack；真机未验，完成以结果文件为准）";
        } catch (InterruptedException e) { return "ERROR: 已取消"; }
        catch (Exception e) { return "ERROR: 重型隔离判定失败: " + e.getMessage(); }
    }
    void recordBuildHistory(String ws, String apkPath, String status,
                            String signingMode) {
        try {
            File dir = new File(ws, ".ai");
            String mutAi = mutationGuard("ai_memory_rebuild", dir.getAbsolutePath());
            dir.mkdirs();
            // 签名方式记实测 mode，不硬编码占位
            ProjectOps.BuildRecord rec = ProjectOps.BuildRecord.ofArtifact(
                    new File(apkPath), "",
                    signingMode == null || signingMode.isEmpty()
                            ? "unknown" : signingMode, status, "");
            ProjectOps.appendBuildRecord(
                    new File(dir, "build_history.json"), rec);
        } catch (Exception ignored) { }
    }
    @JavascriptInterface
    public String screenshot(String ws) {
        try { host.checkInterrupted();
            String base = (ws == null || ws.isEmpty())
                    ? host.getCacheDir().getAbsolutePath() : ws;
            File dir = new File(base, "tests");
            String mutShot = mutationGuard("screenshot", dir.getAbsolutePath());
            dir.mkdirs();
            File out = new File(dir, "shot-" + System.currentTimeMillis() + ".png");
            MainActivity.CmdResult r = host.runSu("screencap -p " + out.getAbsolutePath(), 30000);
            if (out.exists() && out.length() > 0)
                return "[状态: verified] 截图已保存: " + out.getAbsolutePath()
                        + " (" + out.length() + " 字节)" + mutationDone(mutShot);
            return "ERROR: 截屏失败（需 root）: " + (r.out + r.err).trim();
        } catch (InterruptedException e) { return "ERROR: 已取消"; }
        catch (Exception e) { return "ERROR: 截屏失败: " + e.getMessage(); }
    }
    @JavascriptInterface
    public String testScript(String ws, String script) {
        try { host.checkInterrupted();
            ProjectOps.ParseResult pr = ProjectOps.parseScript(
                    script == null ? "" : script);
            if (!pr.ok()) return "ERROR: 测试脚本解析失败:\n"
                    + String.join("\n", pr.errors);
            java.util.List<String> problems =
                    ProjectOps.validateSteps(pr.steps);
            if (!problems.isEmpty()) return "ERROR: 测试脚本校验失败:\n"
                    + String.join("\n", problems);
            if (ws != null && !ws.isEmpty())
                mutationGuard("test_script", ws);
            ProjectOps.TestReport report = new ProjectOps.TestReport(
                    "test_script", System.currentTimeMillis(), null);
            int idx = 0;
            for (ProjectOps.Step step : pr.steps) {
                host.checkInterrupted();
                String cmd = ProjectOps.toShellCommand(step);
                long t0 = System.currentTimeMillis();
                int exit = 0; String out = "";
                if (cmd == null || cmd.isEmpty()) {
                    out = "(无 shell 命令步骤)";
                } else {
                    MainActivity.CmdResult r = host.runSu(cmd, 60000);
                    exit = r.exit;
                    out = (r.out + r.err).trim()
                            + (r.timeout ? "\n[超时]" : "")
                            + (r.cancelled ? "\n[已取消]" : "");
                    if (r.timeout || r.cancelled) exit = -1;
                }
                report.results.add(new ProjectOps.StepResult(++idx, step,
                        cmd == null ? "" : cmd, exit, out,
                        System.currentTimeMillis() - t0));
            }
            String head = pr.warnings.isEmpty() ? ""
                    : "警告: " + String.join("; ", pr.warnings) + "\n";
            return head + report.toText()
                    + (report.allPassed() ? "[状态: verified] 测试脚本全过"
                       : "[状态: failed] 测试脚本有失败步骤，见上");
        } catch (InterruptedException e) { return "ERROR: 已取消"; }
        catch (Exception e) { return "ERROR: 测试脚本失败: " + e.getMessage(); }
    }
    @JavascriptInterface
    public String crashAnalyze(String pkg) {
        try { host.checkInterrupted();
            String log = logcat(pkg == null ? "" : pkg, 4000);
            if (log.startsWith("ERROR")) return log;
            return ProjectOps.analyzeLogcat(log, pkg == null ? "" : pkg).toText();
        } catch (InterruptedException e) { return "ERROR: 已取消"; }
        catch (Exception e) { return "ERROR: 崩溃分析失败: " + e.getMessage(); }
    }
    @JavascriptInterface
    public String resourceLookup(String ws, String query) {
        try { host.checkInterrupted();
            String q = query == null ? "" : query.trim();
            if (q.isEmpty()) return "ERROR: 查询为空";
            StringBuilder sb = new StringBuilder();
            File arsc = new File(ws, "resources.arsc");
            if (arsc.exists()) {
                byte[] data = readGuardedFile(arsc, "resources.arsc 资源查找");
                // v7.4.0 条目表两路：条目名 type/key 与字符串值
                // （searchEntries 命中 key/type/value/resId 任一）
                Arsc.EntrySearch es = Arsc.searchEntries(data, q, 100);
                sb.append("arsc 条目命中 ").append(es.entries.size())
                  .append("（总数 ").append(es.total)
                  .append("，按条目名 type/key 与值两路匹配）\n");
                for (Arsc.StringEntry e : es.entries) {
                    String v = e.value == null ? "" : e.value;
                    if (v.length() > 500)
                        v = v.substring(0, 500) + "…(共" + v.length() + "字)";
                    sb.append(e.resIdText()).append(' ')
                      .append(e.packageName).append(':')
                      .append(e.typeName).append('/').append(e.key)
                      .append(" cfg").append(e.configIndex)
                      .append(" = \"").append(v).append("\"\n");
                }
                if (es.orphanTotal > 0) {
                    sb.append("全局池孤儿字符串命中 ")
                      .append(es.orphans.size()).append("（总数 ")
                      .append(es.orphanTotal).append("，无条目引用）\n");
                    for (Arsc.Entry h : es.orphans)
                        sb.append('#').append(h.index).append('\t')
                          .append(h.value == null ? "" : h.value)
                          .append('\n');
                }
                if (es.total == 0 && es.orphanTotal == 0)
                    sb.append("未命中：已覆盖 arsc 全部资源条目"
                            + "（type/key/value/resId）与全局字符串池；"
                            + "Manifest label 等 @resId 引用请按 "
                            + "0x7fxxxxxx 查，或换关键词\n");
            } else sb.append("工作区无 resources.arsc\n");
            String mf = manifestInfo(ws);
            if (mf != null && mf.contains(q))
                sb.append("Manifest 中出现该字符串（见 manifest_info 全文）\n");
            sb.append("注：覆盖 arsc 条目表（resId/type/key/config/value）"
                    + "+全局池孤儿+Manifest 子串；res/ 文件内容与"
                    + "运行时 overlay 未覆盖。");
            return sb.toString();
        } catch (InterruptedException e) { return "ERROR: 已取消"; }
        catch (Exception e) { return "ERROR: 资源查找失败: " + e.getMessage(); }
    }
    @JavascriptInterface
    public String validateChanges(String ws) {
        StringBuilder sb = new StringBuilder();
        boolean allOk = true;
        try { host.checkInterrupted();
            String mf = manifestInfo(ws);
            boolean mfOk = mf != null && !mf.startsWith("ERROR");
            sb.append(mfOk ? "✓ Manifest 可解析\n" : "✗ Manifest 解析失败: " + mf + "\n");
            allOk &= mfOk;
            java.util.List<File> dexes = wsDexFiles(ws);
            if (dexes.isEmpty()) { sb.append("✗ 无 dex\n"); allOk = false; }
            // dex 先汇总总量过内存守卫，再逐个整份读入校验
            long dexTotal = 0;
            for (File d : dexes) dexTotal += d.length();
            if (!dexes.isEmpty() && !MemoryGuard.canHoldWhole(
                    MemoryGuard.usedHeap(), MemoryGuard.maxHeap(),
                    dexTotal)) {
                sb.append("✗ ").append(MemoryGuard.refuseMessage(
                        "全部 dex 校验", dexTotal)).append('\n');
                allOk = false;
            } else for (File d : dexes) {
                byte[] data = readGuardedFile(d, "dex 校验");
                boolean ok = DexTools.validate(data);
                String v = ok ? "" : DexTools.validateError(data);
                sb.append(ok ? "✓ " : "✗ ").append(d.getName())
                  .append(" 结构校验").append(ok ? "通过" : ": " + v).append('\n');
                allOk &= ok;
            }
            File arsc = new File(ws, "resources.arsc");
            if (arsc.exists()) {
                byte[] data = readGuardedFile(arsc, "resources.arsc 校验");
                Arsc.Info info = Arsc.info(data);
                boolean ok = info != null;
                sb.append(ok ? "✓ resources.arsc 可复读\n" : "✗ resources.arsc 复读失败\n");
                allOk &= ok;
            } else sb.append("- 无 resources.arsc（未验证）\n");
            sb.append(allOk ? "[状态: verified] 静态校验全过（运行验证仍需安装启动）"
                    : "[状态: failed] 静态校验有失败项，见上");
            return sb.toString();
        } catch (InterruptedException e) { return "ERROR: 已取消"; }
        catch (Exception e) { return "ERROR: 校验失败: " + e.getMessage(); }
    }
    @JavascriptInterface
    public String aiMemoryRebuild(String ws) {
        try { host.checkInterrupted();
            if (ws == null || ws.isEmpty()) return "ERROR: 未选择工作区";
            File dir = new File(ws, ".ai"); dir.mkdirs();
            String report = analyzeWorkspace(ws);
            String mf = manifestInfo(ws);
            String dexIdx = "";
            try { dexIdx = dexIndex(ws); } catch (Exception ignored) { }
            long now = System.currentTimeMillis();
            String ts = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                    java.util.Locale.CHINA).format(new java.util.Date(now));
            writeText(new File(dir, "project.json"),
                    "{\"schemaVersion\":1,\"name\":\""
                    + new File(ws).getName().replace("\\", "\\\\")
                            .replace("\"", "\\\"")
                    + "\",\"workspace\":\"" + ws.replace("\\", "\\\\")
                    .replace("\"", "\\\"") + "\",\"generatedAt\":\"" + ts
                    + "\",\"source\":\"analyzeWorkspace+manifestInfo+dexIndex\"}");
            writeText(new File(dir, "architecture.md"),
                    "# 架构（生成于 " + ts + "，来源：真实分析报告）\n\n"
                    + "## 分析报告\n```\n" + truncStr(report, 12000) + "\n```\n"
                    + "## Manifest\n```\n" + truncStr(mf, 6000) + "\n```\n");
            writeText(new File(dir, "file_index.json"),
                    fileIndexJson(new File(ws)));
            writeText(new File(dir, "symbol_index.json"),
                    "{\"generatedAt\":\"" + ts + "\",\"dexIndex\":"
                    + jsonString(dexIdx) + "}");
            File th = new File(dir, "task_history.json");
            if (!th.exists()) writeText(th, "[]");
            File dec = new File(dir, "decisions.md");
            if (!dec.exists()) writeText(dec, "# 决策记录\n（Agent 追加，勿覆盖）\n");
            File ki = new File(dir, "known_issues.md");
            if (!ki.exists()) writeText(ki, "# 已知问题\n（Agent 追加）\n");
            return "[状态: verified] .ai/ 项目记忆已重建（" + ts
                    + "）：project.json/architecture.md/file_index.json/"
                    + "symbol_index.json/task_history.json/decisions.md/known_issues.md";
        } catch (InterruptedException e) { return "ERROR: 已取消"; }
        catch (Exception e) { return "ERROR: .ai 记忆重建失败: " + e.getMessage(); }
    }
    String fileIndexJson(File root) {
        StringBuilder sb = new StringBuilder("{\"generatedAt\":\"")
                .append(new java.text.SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA)
                        .format(new java.util.Date()))
                .append("\",\"files\":[");
        java.util.List<File> all = new java.util.ArrayList<>();
        collectFiles(root, all, 2000);
        boolean first = true;
        for (File f : all) {
            String rel = root.toPath().relativize(f.toPath()).toString();
            if (rel.startsWith(".ai") || rel.startsWith(".snapshots"))
                continue;
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"path\":").append(jsonString(rel))
              .append(",\"size\":").append(f.length()).append('}');
        }
        return sb.append("]}").toString();
    }
    void collectFiles(File d, java.util.List<File> out, int cap) {
        if (out.size() >= cap) return;
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (out.size() >= cap) return;
            if (f.isDirectory()) collectFiles(f, out, cap);
            else out.add(f);
        }
    }
    String truncStr(String s, int max) { return WorkspaceController.truncStr(s, max); }
    String jsonString(String s) { return WorkspaceController.jsonString(s); }

    @JavascriptInterface
    public String mergeSplits(String ws) {
        java.util.concurrent.locks.ReentrantLock lock;
        try { lock = lockWs(ws); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: 已取消（等待同工作区锁时取消，未合并）";
        }
        try { return mergeSplitsLocked(ws); }
        finally { lock.unlock(); }
    }
    String mergeSplitsLocked(String ws) {
        // 合并计数/明细在 SplitMerge.Result（dex 重编号、arsc/lib
        // 冲突策略、链接/签名跳过都在 SplitMerge 明示不静默丢）
        SplitMerge.Result mr = new SplitMerge.Result();
        try {
            host.checkInterrupted();
            File splits = new File(ws, "_splits");
            if (!splits.isDirectory()) return "ERROR: 无 _splits 目录（不是 split 应用或未分目录解包）。"
                    + "合法途径：从应用列表或文件重新打开该应用（文件打开路径会把 split 解包到 _splits）后再合并；"
                    + "若 Manifest 声明 split 但拿不到 split 文件，只能 base 与 split 一起安装。";
            if (new File(splits, ".merged").exists()) {
                // 复核不假 OK：逐文件核对 + Manifest split 属性
                java.util.List<String> problems =
                        host.verifyMergedSplits(new File(ws));
                if (problems.isEmpty())
                    return "OK 已合并过且复核通过（split 文件与工作区一致、"
                            + "Manifest 未检出 split 属性），未重复合并。"
                            + "如需重合并先删 _splits/.merged 标记（已合并的相同文件不会冲突）。";
                captureCheckedStrict(ws, new File(ws).getAbsolutePath());
                boolean markerRemoved =
                        new File(splits, ".merged").delete();
                StringBuilder pb = new StringBuilder();
                for (String pr : problems) pb.append("\n- ").append(pr);
                return "PARTIAL _splits/.merged 标记存在但复核未通过，未当已合并："
                        + pb
                        + "\n已" + (markerRemoved ? "移除失效的 .merged 标记"
                                : "尝试移除 .merged 标记但删除失败，请手工删 _splits/.merged")
                        + "，打包会重新提示未合并。"
                        + "\n合法消解途径：缺失文件直接再点合并即可补齐；"
                        + "不一致文件先决定保留哪版——保留 split 版就删/改名工作区冲突文件后重合并，"
                        + "保留工作区版就接受 PARTIAL（不要手写 .merged 冒充已合并）；"
                        + "Manifest split 属性自动清除未生效时，只能 base 与 split 一起安装或接受单 base 警告。";
            }
            File[] dirs = splits.listFiles();
            if (dirs == null) return "ERROR: 无法列出 _splits 目录，未合并";
            java.util.List<File> splitDirs = new ArrayList<File>();
            for (File d : dirs)
                if (d.isDirectory() && !isSymlink(d)) splitDirs.add(d);
            if (splitDirs.isEmpty())
                return "ERROR: _splits 里没有 split 子目录，空转未合并（未写 .merged 标记）。"
                        + "合法途径：从应用列表或文件重新打开该应用让 split 重新解包到 _splits 后再合并。";
            // split 与 base 包名/有效版本须一致，混装不同版本 split
            // 合并出的包必坏，先校验不合并
            String versionProblem = splitVersionProblem(ws, splitDirs);
            if (versionProblem != null)
                return "ERROR: split 与 base 不匹配，未合并：" + versionProblem;
            // 合并前整区捕获一次，冲突覆盖/新增都可回滚；失败不合并
            captureCheckedStrict(ws, new File(ws).getAbsolutePath());
            java.util.Collections.sort(splitDirs);
            mr = SplitMerge.merge(new File(ws), splitDirs);
            if (mr.copied == 0 && mr.identical == 0 && mr.conflicts == 0
                    && mr.skippedSignatures.isEmpty())
                return "ERROR: split 子目录里没有可合并文件，空转未合并（未写 .merged 标记）";
            // 清 Manifest split 属性：Axml.Edit 若提供 clear/remove split 字段则用，
            // 否则若 Manifest 确有 split 属性，如实 PARTIAL 且不写 .merged。
            String splitAttrNote;
            boolean splitAttrLeft = false;
            File mf = new File(ws, "AndroidManifest.xml");
            boolean cleared = false;
            try {
                Axml.Edit ed = new Axml.Edit();
                for (java.lang.reflect.Field fld : ed.getClass().getFields()) {
                    String fn = fld.getName().toLowerCase();
                    if (fn.contains("split")
                            && (fn.contains("clear") || fn.contains("remove"))) {
                        if (fld.getType() == boolean.class) { fld.setBoolean(ed, true); cleared = true; }
                        else if (fld.getType() == Boolean.class) { fld.set(ed, Boolean.TRUE); cleared = true; }
                    }
                }
                if (cleared) {
                    Axml.EditResult er = Axml.editWithReport(
                            java.nio.file.Files.readAllBytes(mf.toPath()), ed);
                    captureCheckedStrict(ws, mf.getAbsolutePath());
                    writeBytesAtomic(mf, er.data);
                }
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                cleared = false;
                splitAttrLeft = true;
                splitAttrNote = "Manifest split 属性清理失败: " + e.getMessage();
                return finishMerge(ws, splits, mr, splitAttrNote, true);
            }
            if (cleared && !manifestIndicatesSplit(mf)) {
                splitAttrNote = "Manifest split 属性已自动清除"
                        + "（splitName/isSplitRequired/requiredSplitTypes"
                        + "/splitTypes/configForSplit，落盘后结构化复核无残留）。";
            } else if (cleared) {
                splitAttrLeft = true;
                splitAttrNote = "Manifest split 属性清除后复核仍有残留"
                        + "，未写 .merged 标记，可重合并。";
            } else if (manifestIndicatesSplit(mf)) {
                splitAttrLeft = true;
                splitAttrNote = "Manifest 的 split 相关属性未自动清除"
                        + "（清除未生效），合并包安装可能报 "
                        + "INSTALL_FAILED_MISSING_SPLIT（缺少 split 分包）；"
                        + "此为实验性合并，未写 .merged 标记，可重合并。";
            } else {
                splitAttrNote = "Manifest 未检出 split 属性。";
            }
            return finishMerge(ws, splits, mr, splitAttrNote, splitAttrLeft);
        } catch (InterruptedException e) {
            return "PARTIAL 已取消：已合并文件 " + mr.copied
                    + " 个（lib 覆盖 " + mr.libOverwritten + "，冲突跳过 "
                    + mr.conflicts + "），未写 .merged 标记，可重新合并";
        }
        catch (Exception e) {
            return mr.copied > 0
                    ? "PARTIAL 合并中断：" + e.getMessage() + "（已合并 "
                            + mr.copied + " 个文件，未写 .merged 标记，可重新合并）"
                    : "ERROR: " + e.getMessage();
        }
    }
    /** split Manifest 包名/有效 versionCode 与 base 比对，问题返回说明。 */
    String splitVersionProblem(String ws,
            java.util.List<File> splitDirs) {
        try {
            File baseMf = new File(ws, "AndroidManifest.xml");
            if (!baseMf.isFile()) return null;
            Axml.Info base = Axml.parse(
                    java.nio.file.Files.readAllBytes(baseMf.toPath()));
            long baseEff = Axml.effectiveVersionCode(base);
            for (File d : splitDirs) {
                File mf = new File(d, "AndroidManifest.xml");
                if (!mf.isFile()) continue;
                Axml.Info sp = Axml.parse(
                        java.nio.file.Files.readAllBytes(mf.toPath()));
                if (base.pkg != null && sp.pkg != null
                        && !base.pkg.equals(sp.pkg))
                    return d.getName() + " 包名 " + sp.pkg
                            + " 与 base " + base.pkg + " 不同";
                long spEff = Axml.effectiveVersionCode(sp);
                if (baseEff > 0 && spEff > 0 && baseEff != spEff)
                    return d.getName() + " 有效 versionCode " + spEff
                            + " 与 base " + baseEff + " 不同（混装版本）";
            }
        } catch (Exception e) {
            return "split Manifest 解析失败: " + e.getMessage();
        }
        return null;
    }

    String finishMerge(String ws, File splits,
                               SplitMerge.Result mr,
                               String splitAttrNote, boolean splitAttrLeft) {
        boolean partial = mr.conflicts > 0 || splitAttrLeft;
        StringBuilder report = new StringBuilder();
        report.append(partial ? "PARTIAL" : "OK")
                .append(" 已合并 split 文件 ").append(mr.copied)
                .append(" 个到工作区（lib 覆盖 ").append(mr.libOverwritten)
                .append(" 个，冲突跳过 ").append(mr.conflicts)
                .append(" 个，已相同跳过 ").append(mr.identical).append(" 个）。\n")
                .append(splitAttrNote);
        if (!mr.renamedDex.isEmpty()) {
            report.append("\ndex 重编号并入（split dex 与工作区同名不同"
                    + "内容，不丢 dex；序号连续性打包前再校验）：");
            for (String line : mr.renamedDex)
                report.append("\n  ").append(line);
        }
        if (!mr.mergedArsc.isEmpty()) {
            report.append("\nresources.arsc 真合并（新 config 并入、"
                    + "同 config 补缺失条目；冲突条目在下方冲突清单）：");
            for (String line : mr.mergedArsc)
                report.append("\n  ").append(line);
        }
        if (!mr.libWinner.isEmpty()) {
            report.append("\nlib 覆盖胜者（同名 .so 以声明该 ABI 的"
                    + " split 为准，未声明者不覆盖已有 split 版）：");
            int shown = 0;
            for (java.util.Map.Entry<String, String> e
                    : mr.libWinner.entrySet()) {
                if (++shown > 50) {
                    report.append("\n  …共 ").append(mr.libWinner.size())
                            .append(" 个");
                    break;
                }
                report.append("\n  ").append(e.getKey())
                        .append(" <- ").append(e.getValue());
            }
        }
        if (!mr.skippedSignatures.isEmpty()) {
            report.append("\n跳过 split 旧签名文件 ")
                    .append(mr.skippedSignatures.size())
                    .append(" 个（重签名时本就去除，不进工作区）：");
            for (int i = 0; i < Math.min(10, mr.skippedSignatures.size()); i++)
                report.append("\n  ").append(mr.skippedSignatures.get(i));
        }
        if (mr.conflicts > 0)
            report.append("\n冲突（保留工作区版本，dex 已重编号不算冲突；"
                    + "arsc/res 冲突可能导致资源 id 不一致）：\n")
                    .append(mr.conflictList);
        else report.append("\n无文件冲突。");
        if (!partial) {
            // 写 .merged 前真复核：合并计数好看但文件缺失/不一致
            // （含 Manifest split 属性残留）不写标记冒充已合并。
            java.util.List<String> problems =
                    host.verifyMergedSplits(new File(ws));
            if (!problems.isEmpty()) {
                StringBuilder pb = new StringBuilder();
                for (String pr : problems) pb.append("\n- ").append(pr);
                return "PARTIAL 合并后复核未通过，未写 .merged 标记："
                        + pb + "\n" + report.substring(3)
                        + "\n合法消解途径：缺失文件再点合并补齐；"
                        + "不一致文件先决定保留哪版（保留 split 版删/改名"
                        + "工作区冲突文件后重合并，保留工作区版接受 PARTIAL）；"
                        + "不要手写 .merged 冒充已合并。";
            }
        }
        if (partial) {
            report.append("\n未写 _splits/.merged 标记（未完全合并），可重新合并。");
            report.append("\n合法消解途径：");
            if (mr.conflicts > 0)
                report.append("冲突文件先决定保留哪版——保留 split 版就删/改名工作区冲突文件后"
                        + "再点合并（已相同文件不会冲突，dex 冲突已自动重编号，"
                        + "resources.arsc 已自动真合并、冲突时保留 base 并明示），"
                        + "保留工作区版就接受 PARTIAL；");
            if (splitAttrLeft)
                report.append("Manifest split 属性自动清除未生效，只能 base 与 split "
                        + "一起安装，或接受单 base 包的安装警告；");
            report.append("不要手写 _splits/.merged 标记冒充已合并，复核会抓出来。");
            return report.toString();
        }
        try {
            writeBytesAtomic(new File(splits, ".merged"),
                    report.toString().getBytes("UTF-8"));
            report.append("\n已写 _splits/.merged 标记，打包不再提示未合并；_splits 保留备查（不打入包）。");
        } catch (Exception e) {
            report.append("\n警告：.merged 标记写入失败: ").append(e.getMessage())
                    .append("（文件已合并且复核通过，可重新合并，相同文件不会冲突）");
            return "PARTIAL " + report.substring(3);
        }
        return report.toString();
    }


    @JavascriptInterface
    public String searchWorkspaceEx(final String ws,
                                    final String keyword,
                                    final boolean regex,
                                    final String exts) {
        return withHeavyLock("search_workspace", new java.util.concurrent.Callable<String>() {
            public String call() {
                return searchWorkspaceExLocked(ws, keyword, regex, exts);
            }
        });
    }
    String searchWorkspaceExLocked(String ws, String keyword,
                                    boolean regex, String exts) {
        try {
            JSONArray hits = new JSONArray();
            java.util.regex.Pattern pat = null;
            if (regex) {
                try { pat = java.util.regex.Pattern.compile(keyword,
                        java.util.regex.Pattern.CASE_INSENSITIVE); }
                catch (Exception e) { return "ERROR: 正则不合法: " + e.getMessage(); }
            }
            java.util.Set<String> extSet = new java.util.HashSet<String>();
            if (exts != null) for (String x : exts.split(","))
                if (!x.trim().isEmpty()) extSet.add(x.trim().toLowerCase());
            int[] binarySkipped = new int[2]; // [二进制跳过, 超大小跳过]
            searchDirEx(new File(ws), keyword.toLowerCase(), pat, extSet, hits, binarySkipped);
            JSONObject o = new JSONObject();
            o.put("hits", hits);
            o.put("binarySkipped", binarySkipped[0]);
            o.put("largeSkipped", binarySkipped[1]);
            o.put("truncated", hits.length() >= 200);
            return o.toString();
        } catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }
    void searchDirEx(File dir, String kw, java.util.regex.Pattern pat,
                             java.util.Set<String> extSet, JSONArray hits,
                             int[] binarySkipped) throws Exception {
        host.checkInterrupted();
        if (hits.length() >= 200 || dir == null) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (hits.length() >= 200) return;
            String n = f.getName();
            if (n.equals(".snapshots") || n.equals("out") || n.equals(".sandbox") || n.equals("_splits")) continue;
            if (isSymlink(f)) continue;
            if (f.isDirectory()) { searchDirEx(f, kw, pat, extSet, hits, binarySkipped); continue; }
            String ln = n.toLowerCase();
            int dot = ln.lastIndexOf('.');
            String ext = dot >= 0 ? ln.substring(dot + 1) : "";
            if (!extSet.isEmpty() && !extSet.contains(ext)) continue;
            if (extSet.isEmpty() && !(ln.endsWith(".xml") || ln.endsWith(".json")
                    || ln.endsWith(".txt") || ln.endsWith(".html") || ln.endsWith(".js")
                    || ln.endsWith(".java") || ln.endsWith(".smali")
                    || ln.endsWith(".properties") || ln.endsWith(".md")
                    || ln.endsWith(".kt") || ln.endsWith(".py") || ln.endsWith(".sh"))) continue;
            if (f.length() > 2 * 1024 * 1024) { binarySkipped[1]++; continue; }
            byte[] raw = java.nio.file.Files.readAllBytes(f.toPath());
            if (bytesContainNul(raw)) { binarySkipped[0]++; continue; }
            String[] lines = new String(raw, "UTF-8").split("\n");
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].indexOf(0) >= 0) continue;
                boolean hit = pat != null ? pat.matcher(lines[i]).find()
                        : lines[i].toLowerCase().contains(kw);
                if (hit) {
                    hits.put(f.getAbsolutePath() + ":" + (i + 1) + "  "
                            + cleanSearchLine(lines[i]));
                    if (hits.length() >= 200) return;
                }
            }
        }
    }

    // logcat 实时 tail：同步启停、代次防旧线程串话、定时 flush、每次
    // （重）连 -T 只看新日志、pid 变化自动重连、stderr 排空、无 root
    // 不探测阻塞、onDestroy 清理（shutdown）。

    /** 只刷本代次的批次：旧线程不能把旧行串进新一轮，也不能刷走新批次。 */
    void flushLogBatch(int gen) {
        String text;
        synchronized (logTailLock) {
            if (gen != logTailGen || logTailBatch.length() == 0) return;
            text = logTailBatch.toString();
            logTailBatch.setLength(0);
        }
        jsCallback("window.__logLine && window.__logLine("
                + JSONObject.quote(text) + ")");
    }
    void appendLogLine(int gen, String line) {
        synchronized (logTailLock) {
            if (gen != logTailGen) return;
            logTailBatch.append(line).append('\n');
            if (logTailBatch.length() > 200000)
                logTailBatch.delete(0, logTailBatch.length() - 200000);
        }
    }

    @JavascriptInterface
    public void startLogTail(final String pkg) {
        final int myGen;
        synchronized (logTailLock) {
            logTailGen++;
            myGen = logTailGen;
            if (logTailProc != null) {
                host.killProcessTree(logTailProc);
                logTailProc = null;
            }
            logTailBatch.setLength(0);
        }
        new Thread(new Runnable() {
            public void run() {
                String curPid = "";
                int shortExits = 0;
                boolean notedNoRoot = false;
                while (true) {
                    synchronized (logTailLock) {
                        if (logTailGen != myGen) return;
                    }
                    Process proc = null;
                    try {
                        // 轮询/重连不探测 su：无 root 时不阻塞逐路径探测，
                        // 只用已确认的 su，否则普通 sh（仅本应用日志）。
                        String pid = pidOf(pkg == null ? "" : pkg, false);
                        curPid = pid;
                        // 每次（重）连都用 -T 当前时间，只看新日志；
                        // 不用 -t 200 回放旧日志造成重复/串话。
                        String ts = new java.text.SimpleDateFormat(
                                "yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US)
                                .format(new java.util.Date(
                                        System.currentTimeMillis() - 1000));
                        String cmd = "logcat -v time -T '" + ts + "'"
                                + (pid.isEmpty() ? "" : " --pid=" + pid);
                        String su = host.peekSu();
                        if (su == null && !notedNoRoot
                                && pkg != null && !pkg.isEmpty()
                                && !pkg.equals(host.getPackageName())) {
                            notedNoRoot = true;
                            appendLogLine(myGen, "[logcat] 未确认 root，"
                                    + "先以普通权限抓取（可能只有本应用日志）；"
                                    + "全量日志先在首页检测 root");
                            flushLogBatch(myGen);
                        }
                        proc = Runtime.getRuntime().exec(host.wrapSetsid(su != null
                                ? new String[]{su, "-c", cmd}
                                : new String[]{"sh", "-c", cmd}));
                        synchronized (logTailLock) {
                            if (logTailGen != myGen) {
                                host.killProcessTree(proc);
                                return;
                            }
                            logTailProc = proc;
                        }
                        // stderr 排空线程：不排空管道满会堵死 logcat，
                        // su/logcat 的错误也如实显示而不是无声消失。
                        final Process procF = proc;
                        Thread errThread = new Thread(new Runnable() {
                            public void run() {
                                try {
                                    BufferedReader br = new BufferedReader(
                                            new InputStreamReader(
                                                    procF.getErrorStream(),
                                                    "UTF-8"));
                                    String line;
                                    while ((line = br.readLine()) != null) {
                                        if (!line.trim().isEmpty())
                                            appendLogLine(myGen,
                                                    "[logcat stderr] " + line);
                                    }
                                } catch (Exception ignored) {}
                            }
                        });
                        errThread.setDaemon(true);
                        errThread.start();
                        long procStart = System.currentTimeMillis();
                        long lastFlush = System.currentTimeMillis();
                        long lastPidCheck = System.currentTimeMillis();
                        InputStream in = proc.getInputStream();
                        java.io.ByteArrayOutputStream lineBuf =
                                new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        boolean reconnect = false;
                        while (true) {
                            synchronized (logTailLock) {
                                if (logTailGen != myGen) break;
                            }
                            int avail = 0;
                            try { avail = in.available(); } catch (Exception e) { break; }
                            if (avail > 0) {
                                int n = in.read(buf, 0, Math.min(buf.length, avail));
                                if (n < 0) break;
                                for (int k = 0; k < n; k++) {
                                    if (buf[k] == '\n') {
                                        String line = new String(
                                                lineBuf.toByteArray(), "UTF-8");
                                        lineBuf.reset();
                                        if (pkg == null || pkg.isEmpty()
                                                || containsPkgToken(line, pkg)
                                                || line.contains("FATAL")
                                                || line.contains("AndroidRuntime")) {
                                            appendLogLine(myGen, line);
                                        }
                                    } else if (lineBuf.size() < 65536) {
                                        lineBuf.write(buf[k]);
                                    }
                                }
                            } else {
                                if (!proc.isAlive()) break;
                                Thread.sleep(100);
                            }
                            long now = System.currentTimeMillis();
                            if (now - lastFlush > 800) {
                                flushLogBatch(myGen);
                                lastFlush = now;
                            }
                            if (pkg != null && !pkg.isEmpty()
                                    && now - lastPidCheck > 3000) {
                                lastPidCheck = now;
                                String newPid = pidOf(pkg, false);
                                if (!newPid.isEmpty() && !newPid.equals(curPid)) {
                                    appendLogLine(myGen, "[logcat] pid 变化 "
                                            + curPid + " -> " + newPid + "，重连");
                                    flushLogBatch(myGen);
                                    reconnect = true;
                                    break;
                                }
                            }
                        }
                        flushLogBatch(myGen);
                        synchronized (logTailLock) {
                            if (logTailProc == proc) logTailProc = null;
                            if (logTailGen != myGen) { host.killProcessTree(proc); return; }
                        }
                        host.killProcessTree(proc);
                        if (reconnect) { shortExits = 0; continue; }
                        // 进程自然退出：短命退出有限重试（仍用 -T），防死循环
                        if (System.currentTimeMillis() - procStart < 2000) {
                            if (++shortExits >= 3) {
                                appendLogLine(myGen,
                                        "[logcat] 进程反复退出，已停止（见 stderr）");
                                flushLogBatch(myGen);
                                return;
                            }
                            Thread.sleep(1000);
                            continue;
                        }
                        appendLogLine(myGen, "[logcat] 进程已退出");
                        flushLogBatch(myGen);
                        return;
                    } catch (Exception e) {
                        if (proc != null) host.killProcessTree(proc);
                        synchronized (logTailLock) {
                            if (logTailProc == proc) logTailProc = null;
                            if (logTailGen != myGen) return;
                        }
                        appendLogLine(myGen, "[logcat] 启动失败: "
                                + e.getMessage());
                        flushLogBatch(myGen);
                        return;
                    }
                }
            }
        }).start();
    }
    @JavascriptInterface
    public void stopLogTail() {
        String text;
        synchronized (logTailLock) {
            logTailGen++;
            if (logTailProc != null) {
                host.killProcessTree(logTailProc);
                logTailProc = null;
            }
            text = logTailBatch.toString();
            logTailBatch.setLength(0);
        }
        if (!text.isEmpty())
            jsCallback("window.__logLine && window.__logLine("
                    + JSONObject.quote(text) + ")");
    }

    @JavascriptInterface
    public String renameProject(String path, String newName) {
        java.util.concurrent.locks.ReentrantLock lock;
        try { lock = lockWs(path); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: 已取消（等待同工作区锁时取消，未改名）";
        }
        try { return renameProjectLocked(path, newName); }
        finally { lock.unlock(); }
    }
    String renameProjectLocked(String path, String newName) {
        try {
            String safe = newName.replaceAll("[^A-Za-z0-9_.-]", "_");
            if (safe.isEmpty() || safe.contains("..")) return "ERROR: 名称不合法";
            File src = new File(path);
            if (!lexists(src)) return "ERROR: 工作区不存在";
            File dst = new File(src.getParentFile(), safe);
            if (lexists(dst)) return "ERROR: 已存在同名工作区";
            String mut = mutationGuard("rename_project", src.getAbsolutePath());
            if (!src.renameTo(dst)) return "ERROR: 重命名失败（原工作区未动）";
            activeSnap.renameWs(src.getAbsolutePath(),
                    dst.getAbsolutePath());
            return "OK " + dst.getAbsolutePath();
        } catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }
    @JavascriptInterface
    public String deleteProject(String path) {
        java.util.concurrent.locks.ReentrantLock lock;
        try { lock = lockWs(path); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: 已取消（等待同工作区锁时取消，未删除）";
        }
        try { return deleteProjectLocked(path); }
        finally { lock.unlock(); }
    }
    String deleteProjectLocked(String path) {
        try {
            File f = new File(path);
            if (!f.getParentFile().equals(workspaceRoot()))
                return "ERROR: 只能删工作区目录";
            // v9.0.12：删工作区先移入 .trash-<名>-<时间> 可恢复，
            // 不直接递归删除（整区不可回滚）；移动失败不删。
            File trash = new File(workspaceRoot(),
                    ".trash-" + f.getName() + "-" + System.currentTimeMillis());
            boolean ok = lexists(f) && f.renameTo(trash);
            if (ok) activeSnap.clearIfWs(f.getAbsolutePath());
            return ok ? "OK 已移入回收站 " + trash.getAbsolutePath()
                    + "（可手动移回恢复）"
                    : "ERROR: 移入回收站失败，原工作区未删";
        } catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }

}
