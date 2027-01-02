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
public abstract class BridgeMcpHttp extends BridgeCore {
    BridgeMcpHttp(MainActivity host) { super(host); }
    android.content.SharedPreferences mcpRemotePrefs() {
        return host.getSharedPreferences("mcp_remote", host.MODE_PRIVATE);
    }

    @JavascriptInterface
    public void mcpRemoteJsReady() { mcpJsReady = true; }

    @JavascriptInterface
    public String mcpRemoteGet() {
        try {
            android.content.SharedPreferences sp = mcpRemotePrefs();
            McpRemoteRelay relay = mcpRelay;
            java.util.Map<String, Object> out =
                    new java.util.LinkedHashMap<String, Object>();
            out.put("baseUrl", sp.getString("base_url", ""));
            out.put("hasHubToken",
                    !sp.getString("hub_token", "").trim().isEmpty());
            out.put("hasMcpToken",
                    !sp.getString("mcp_token", "").trim().isEmpty());
            out.put("enabled", sp.getBoolean("enabled", false));
            out.put("running", relay != null && relay.isRunning());
            boolean en = sp.getBoolean("enabled", false);
            out.put("status", !en
                    ? "已关闭（总开关关：不轮询、不执行远程请求）"
                    : relay == null
                            ? "已启用但未运行（配置不完整或已停止）"
                            : relay.lastDetail);
            out.put("handled", relay == null ? 0L : (long) relay.handledCount);
            out.put("protocol", relay == null ? "自动识别中"
                    : relay.protocolLabel());
            return CaptureBlock.Json.write(out);
        } catch (Throwable e) {
            return "ERROR: 读远程接入设置失败: " + e.getMessage();
        }
    }

    /** 令牌留空=保留已存；clear*=true 清除。保存后按 enabled 启停。 */
    @JavascriptInterface
    public String mcpRemoteSave(String baseUrl, String hubToken,
            String mcpToken, boolean clearHub, boolean clearMcp,
            boolean enabled, int pollSeconds) {
        try {
            String base = baseUrl == null ? "" : baseUrl.trim();
            if (!base.isEmpty()) {
                String norm = McpRemote.normalizeServer(base);
                if (norm == null)
                    return "ERROR: 中转站地址不合法（须 http/https、"
                            + "无账号/query；公网必须 https），未保存";
                base = norm;
            }
            android.content.SharedPreferences sp = mcpRemotePrefs();
            String effMcp = clearMcp ? ""
                    : (mcpToken != null && !mcpToken.trim().isEmpty()
                            ? mcpToken.trim()
                            : sp.getString("mcp_token", "").trim());
            if (enabled && base.isEmpty())
                return "ERROR: 启用远程接入须先填中转站地址，未保存";
            if (enabled && effMcp.isEmpty())
                return "ERROR: 启用远程接入须先填 MCP 令牌"
                        + "（点生成令牌），未保存";
            android.content.SharedPreferences.Editor ed = sp.edit();
            ed.putString("base_url", base);
            ed.putBoolean("enabled", enabled);
            ed.putInt("poll_sec",
                    McpRemote.normalizePollSeconds(pollSeconds));
            if (clearHub) ed.remove("hub_token");
            else if (hubToken != null && !hubToken.trim().isEmpty())
                ed.putString("hub_token", hubToken.trim());
            if (clearMcp) ed.remove("mcp_token");
            else if (mcpToken != null && !mcpToken.trim().isEmpty())
                ed.putString("mcp_token", mcpToken.trim());
            if (!ed.commit())
                return "ERROR: 远程接入设置保存失败（本地存储写入未确认）";
            if (!base.equals(sp.getString("base_url", "")))
                return "ERROR: 远程接入设置回读不一致，未确认保存";
            mcpRemoteRestart();
            return mcpRemoteGet();
        } catch (Throwable e) {
            return "ERROR: 保存远程接入设置失败: " + e.getMessage();
        }
    }

    /** v7.5.0 MCP 总开关：一键开/关，立即生效并持久化。
     *  关：先落盘 enabled=false 再停中继（停轮询；排队未执行
     *  的请求由中继 generation 检查 + dispatch 守卫拦截，
     *  已在执行的工具副作用不可撤销）。开：配置不完整明示
     *  拒绝且不落盘 true，避免假开启。 */
    @JavascriptInterface
    public String mcpRemoteSetEnabled(boolean enabled) {
        try {
            android.content.SharedPreferences sp = mcpRemotePrefs();
            if (enabled) {
                String base = McpRemote.normalizeServer(
                        sp.getString("base_url", ""));
                if (base == null)
                    return "ERROR: 未开启：先填中转站地址并保存"
                            + "（总开关保持关闭，未轮询）";
                if (sp.getString("mcp_token", "").trim().isEmpty())
                    return "ERROR: 未开启：先生成/填 MCP 令牌并保存"
                            + "（总开关保持关闭，未轮询）";
            }
            if (!sp.edit().putBoolean("enabled", enabled).commit())
                return "ERROR: 总开关保存失败（本地存储写入未确认），"
                        + "状态未切换";
            if (sp.getBoolean("enabled", false) != enabled)
                return "ERROR: 总开关回读不一致，状态未确认切换";
            mcpRemoteRestart();
            host.flightLogSync("MCP_REMOTE",
                    enabled ? "总开关开启" : "总开关关闭");
            return mcpRemoteGet();
        } catch (Throwable e) {
            return "ERROR: 切换远程接入总开关失败: " + e.getMessage();
        }
    }

    void mcpRemoteAutoStart() {
        if (mcpRemotePrefs().getBoolean("enabled", false))
            mcpRemoteRestart();
    }

    synchronized void mcpRemoteRestart() {
        if (mcpRelay != null) {
            mcpRelay.stop();
            mcpRelay = null;
        }
        android.content.SharedPreferences sp = mcpRemotePrefs();
        if (!sp.getBoolean("enabled", false)) return;
        String base = McpRemote.normalizeServer(
                sp.getString("base_url", ""));
        String token = sp.getString("mcp_token", "").trim();
        if (base == null || token.isEmpty()) return;
        java.util.List<String> seenInit =
                new java.util.ArrayList<String>();
        String seenRaw = sp.getString("seen", "");
        if (seenRaw != null && !seenRaw.isEmpty())
            for (String s : seenRaw.split(",")) seenInit.add(s);
        McpRemote.Seen seen = new McpRemote.Seen(
                seenInit, System.currentTimeMillis());
        McpRemoteRelay relay = new McpRemoteRelay(base,
                sp.getString("hub_token", ""), token,
                sp.getInt("poll_sec", McpRemote.DEFAULT_POLL_SECONDS),
                new McpRemoteRelay.Handler() {
                    public String handle(String messageJson)
                            throws Exception {
                        return mcpRemoteDispatch(messageJson);
                    }
                }, seen, new McpRemoteRelay.Listener() {
                    public void onStatus(String detail) {}
                    public void onSeenChanged(
                            java.util.List<String> snapshot) {
                        StringBuilder sb = new StringBuilder();
                        for (String s : snapshot) {
                            if (sb.length() > 0) sb.append(',');
                            sb.append(s);
                        }
                        mcpRemotePrefs().edit()
                                .putString("seen", sb.toString())
                                .apply();
                    }
                });
        mcpRelay = relay;
        relay.start();
        host.flightLogSync("MCP_REMOTE", "中继已启动");
    }

    /** 中继线程调用：把请求交 JS 工具分发，等 mcpRemoteResult 回传。 */
    String mcpRemoteDispatch(String messageJson)
            throws Exception {
        if (!mcpRemotePrefs().getBoolean("enabled", false))
            throw new IllegalStateException(
                    "MCP 远程接入总开关已关闭，未执行");
        if (!mcpJsReady || !host.pageReady)
            throw new IllegalStateException(
                    "工坊页面未就绪（保持工坊打开在前台后重试），未执行");
        String reqKey = "r" + System.nanoTime();
        Object lock = new Object();
        mcpPendingLocks.put(reqKey, lock);
        try {
            String js = "window.__mcpRemoteCall&&window.__mcpRemoteCall("
                    + CaptureBlock.Json.write(reqKey) + ","
                    + CaptureBlock.Json.write(messageJson) + ")";
            host.queueJs(js);
            long deadline = System.currentTimeMillis()
                    + (McpRemote.HANDLER_TIMEOUT_SECONDS - 10L) * 1000L;
            synchronized (lock) {
                while (!mcpPending.containsKey(reqKey)) {
                    long wait = deadline - System.currentTimeMillis();
                    if (wait <= 0)
                        throw new IllegalStateException(
                                "工坊页面未回传结果（页面可能被系统冻结，"
                                + "保持前台后重试）；写工具请勿直接重试");
                    lock.wait(Math.min(wait, 5000L));
                }
            }
            String[] result = mcpPending.remove(reqKey);
            String resp = result == null ? "" : result[0];
            return resp == null || resp.isEmpty() ? null : resp;
        } finally {
            mcpPendingLocks.remove(reqKey);
            mcpPending.remove(reqKey);
        }
    }

    @JavascriptInterface
    public void mcpRemoteResult(String reqKey, String responseJson) {
        if (reqKey == null) return;
        mcpPending.put(reqKey, new String[]{
                responseJson == null ? "" : responseJson});
        Object lock = mcpPendingLocks.get(reqKey);
        if (lock != null) synchronized (lock) { lock.notifyAll(); }
    }

    void shutdown() {
        try { if (mcpRelay != null) mcpRelay.stop(); }
        catch (Exception ignored) {}
        synchronized (dupCallLock) { dupCalls.clear(); }
        synchronized (dupHttpLock) { dupHttp.clear(); }
        try { stopLogTail(); } catch (Exception ignored) {}
        for (String id : host.callGate.allIds()) cancelCall(id);
        for (AiHttpEngine.Call c : httpCalls.values()) c.cancel();
        httpCalls.clear();
        httpGate.clear();
        // 关闭：先礼貌停收新任务，短超时等收尾；未终止再强制中断
        // 并短等确认，不无限阻塞销毁流程、也不假装已释放。
        executor.shutdown();
        try {
            if (!executor.awaitTermination(300, TimeUnit.MILLISECONDS)) {
                executor.shutdownNow();
                executor.awaitTermination(300, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /** 闪退记录包装：每个桥操作开始/结束/异常都落盘，
     *  闪退后看最后一条 OP_START 无 OP_END 即卡死/崩溃点。 */
    @JavascriptInterface
    public void httpCancel(String id) {
        if (id == null || !httpGate.cancel(id)) return;
        AiHttpEngine.Call c = httpCalls.get(id);
        if (c != null) c.cancel();
    }

    /** 登记 id 对应下一次请求的分层超时；不调用则用各桥的默认值。 */
    @JavascriptInterface
    public void httpOptions(String id, String optionsJson) {
        httpOpts.put(id, optionsJson);
    }

    @JavascriptInterface
    public void httpGet(String url, String headersJson, String id) {
        startHttp(url, headersJson, null, id, false);
    }

    @JavascriptInterface
    public String secretPut(String name, String value) {
        try {
            if (value == null || value.isEmpty()) secrets().remove(name);
            else secrets().put(name, value);
            return "OK";
        } catch (Exception e) {
            return "ERROR: 凭证保存失败：" + e.getMessage();
        }
    }

    @JavascriptInterface
    public String secretGet(String name) {
        try {
            return "OK:" + secrets().get(name);
        } catch (Exception e) {
            return "ERROR: 凭证读取失败：" + e.getMessage();
        }
    }


    @JavascriptInterface
    public String taskExport(String id) {
        try {
            JSONObject r = new JSONObject(taskOp("export",
                    new JSONObject().put("id", id).toString()));
            if (!r.getBoolean("ok"))
                return "ERROR: " + r.getString("error");
            String text = FlightRecorder.redact(
                    new JSONObject(r.getString("data")).toString(2));
            String name = "任务报告_" + id + ".txt";
            File dir = new File(host.storageRoot(), "tasks");
            dir.mkdirs();
            File out = new File(dir, name);
            writeBytesAtomic(out, text.getBytes("UTF-8"));
            shareFlightFile(out, name, text);
            return "OK 已导出 " + out.getAbsolutePath();
        } catch (Exception e) {
            return "ERROR: 导出失败：" + e.getMessage();
        }
    }

    /** 长任务数据库入口，返回 {ok,data} 或 {ok:false,error}。 */
    @JavascriptInterface
    public String taskOp(String op, String argsJson) throws Exception {
        JSONObject r = new JSONObject();
        try {
            synchronized (this) {
                if (taskStore == null)
                    taskStore = new TaskStore(
                            host.getApplicationContext(), "tasks.db");
            }
            return r.put("ok", true).put("data", taskStore.call(
                    op, new JSONObject(argsJson))).toString();
        } catch (Exception e) {
            return r.put("ok", false).put("error",
                    String.valueOf(e.getMessage())).toString();
        }
    }

    SecretStore secrets() {
        return new SecretStore(host);
    }

    // 流式 POST：逐行回调 window.__aiStream(id, type, status, data)
    // type=chunk（原始行）/ done（完整响应体，非流式时）/ error / cancelled
    // 终结只发一次；重复 id 拒绝第二个，不覆盖第一个登记。
    @JavascriptInterface
    public void httpPostStream(String url, String headersJson,
                               String body, String id) {
        startHttp(url, headersJson, body, id, true);
    }

    /** 登记失败=同 id 已在途：排队，不立即回调（会串话成前一个的终结）。 */
    void startHttp(final String url, final String headersJson,
                           final String body, final String id,
                           final boolean stream) {
        final Object token;
        synchronized (dupHttpLock) {
            token = httpGate.register(id);
            if (token == null) {
                java.util.ArrayDeque<Runnable> q = dupHttp.get(id);
                if (q == null) {
                    q = new java.util.ArrayDeque<Runnable>();
                    dupHttp.put(id, q);
                }
                if (q.size() >= 8) {
                    jsCallback("window.__toast && window.__toast("
                            + JSONObject.quote("重复请求 id 排队已满，"
                                    + "丢弃一个: " + id) + ")");
                    return;
                }
                q.add(new Runnable() {
                    public void run() {
                        startHttp(url, headersJson, body, id, stream);
                    }
                });
                return;
            }
        }
        host.flightLog("HTTP_START", (body == null ? "GET " : "POST ")
                + String.valueOf(url).split("\\?")[0]
                + " 请求体长" + (body == null ? 0 : body.length()));
        new Thread(new Runnable() {
            public void run() {
                runHttp(url, headersJson, body, id, token, stream);
            }
        }).start();
    }

    void runHttp(String url, String headersJson, String body,
                         final String id, final Object token,
                         final boolean stream) {
        AiHttpEngine.Result r = new AiHttpEngine.Result();
        try {
            AiHttpEngine.Options opt = AiConfigController.httpOptions(
                    httpOpts.remove(id), stream);
            AiHttpEngine.Call call = new AiHttpEngine.Call(url,
                    AiConfigController.headerMap(headersJson),
                    body == null ? null : body.getBytes("UTF-8"), opt);
            httpCalls.put(id, call);
            if (httpGate.isCancelled(token)) call.cancel();
            r = call.execute(new AiHttpEngine.Sink() {
                public void phase(AiHttpEngine.Phase p) {
                    jsCallback(AiConfigController.aiMetaJs(
                            id, "phase", JSONObject.quote(p.name())));
                }
                public void line(int status, String line) {
                    if (stream && httpGate.isCurrent(id, token))
                        jsCallback(aiStreamJs(id, "chunk", status, line));
                }
            });
        } catch (Throwable e) {
            r.category = "UNKNOWN";
            r.error = String.valueOf(e.getMessage());
        } finally {
            httpCalls.remove(id);
        }
        host.flightLog("HTTP_END", "status=" + r.status + " category="
                + r.category + " complete=" + r.complete + " bytes="
                + r.bytes + " events=" + r.events + " ttfb="
                + r.firstByteMs + "ms total=" + r.totalMs + "ms");
        jsCallback(AiConfigController.aiMetaJs(id, "end",
                AiConfigController.resultMeta(r)));
        boolean cancelled = "USER_CANCELLED".equals(r.category);
        if (stream) {
            String type = cancelled ? "cancelled"
                    : r.complete ? "done" : "error";
            emitHttpTerminal(id, token, aiStreamJs(id, type, r.status,
                    r.complete ? r.body : r.error));
        } else {
            emitHttpTerminal(id, token,
                    "window.__aiCallback && window.__aiCallback("
                    + JSONObject.quote(id) + "," + r.ok() + ","
                    + r.status + ","
                    + JSONObject.quote(cancelled ? "已取消"
                            : r.complete ? r.body : r.error) + ","
                    + JSONObject.quote(new JSONObject(r.headers)
                            .toString()) + ")");
        }
    }

}
