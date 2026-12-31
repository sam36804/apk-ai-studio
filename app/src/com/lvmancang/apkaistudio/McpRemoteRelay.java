package com.lvmancang.apkaistudio;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * MCP 经中转站远程中继（v6.9.0）：手机主动轮询条目邮箱，执行 Eva 上传的
 * MCP 请求（经 JS 工具分发）并回传响应条目。服务端零改动，复用
 * /api/items + /api/download?id= + /api/upload。无 Android 依赖，
 * 桌面可用本地 HTTP 服务联调。令牌不进日志/状态文案。
 */
final class McpRemoteRelay {
    interface Handler {
        /** 返回 JSON-RPC 响应原文；通知返回 null。 */
        String handle(String messageJson) throws Exception;
    }

    /** 传输层（默认 HTTP；桌面测试注入内存假 hub，沙箱禁直连 TCP）。 */
    interface Transport {
        String get(String url, int maxBytes) throws Exception;
        void post(String url, String body) throws Exception;
    }

    interface Listener {
        void onStatus(String detail);
        void onSeenChanged(List<String> snapshot);
    }

    private final String server;
    private final String hubToken;
    private final String mcpToken;
    private final int pollSeconds;
    private final Handler handler;
    private final McpRemote.Seen seen;
    private final Listener listener;
    private final Transport transport;

    private volatile boolean running;
    private volatile int generation;
    private Thread thread;
    private Future<?> pendingHandler;
    /** 全进程唯一的执行线程：总开关停启会新建中继实例，执行池若跟着实例走，
     *  旧工具未结束时新实例就能并发执行写工具，且每次开关漏一个线程。
     *  空闲 30 秒自动回收。 */
    private static final ExecutorService HANDLER_EXEC = newHandlerExec();
    private static ExecutorService newHandlerExec() {
        java.util.concurrent.ThreadPoolExecutor p =
                new java.util.concurrent.ThreadPoolExecutor(1, 1, 30L,
                        TimeUnit.SECONDS,
                        new java.util.concurrent.LinkedBlockingQueue<Runnable>(),
                        r -> {
                            Thread t = new Thread(r, "mcp-remote-handler");
                            t.setDaemon(true);
                            return t;
                        });
        p.allowCoreThreadTimeOut(true);
        return p;
    }
    private int emptyPolls;
    volatile int handledCount;
    volatile String lastDetail = "已停止";

    McpRemoteRelay(String server, String hubToken, String mcpToken,
            int pollSeconds, Handler handler, McpRemote.Seen seen,
            Listener listener) {
        this(server, hubToken, mcpToken, pollSeconds, handler, seen,
                listener, null);
    }

    McpRemoteRelay(String server, String hubToken, String mcpToken,
            int pollSeconds, Handler handler, McpRemote.Seen seen,
            Listener listener, Transport transport) {
        this.server = server;
        this.hubToken = hubToken == null ? "" : hubToken.trim();
        this.mcpToken = mcpToken == null ? "" : mcpToken.trim();
        this.pollSeconds = McpRemote.normalizePollSeconds(pollSeconds);
        this.handler = handler;
        this.seen = seen;
        this.listener = listener;
        this.transport = transport;
    }

    boolean isRunning() { return running; }

    private void status(String detail) {
        lastDetail = detail;
        if (listener != null) listener.onStatus(detail);
    }

    synchronized void start() {
        if (running) return;
        running = true;
        final int gen = ++generation;
        status("远程中继轮询中（每 " + pollSeconds + " 秒）");
        thread = new Thread(() -> loop(gen), "mcp-remote-relay");
        thread.setDaemon(true);
        thread.start();
    }

    synchronized void stop() {
        running = false;
        generation++;
        if (thread != null) thread.interrupt();
        thread = null;
        // 不停 HANDLER_EXEC：正在执行的工具副作用不可撤销，排队请求由
        // submit 内的 generation 检查拒绝。
        status("已停止");
    }

    private void loop(int gen) {
        int failures = 0;
        while (running && gen == generation) {
            try {
                if (pendingHandler != null && !pendingHandler.isDone()) {
                    status("上一工具执行超时未结束，暂停轮询防并发（已处理 "
                            + handledCount + " 个请求）");
                } else {
                    pendingHandler = null;
                    pollOnce(gen);
                    failures = 0;
                    if (running && gen == generation)
                        status("远程中继轮询中（每 "
                                + McpRemote.idlePollSeconds(pollSeconds, emptyPolls)
                                + " 秒，已处理 " + handledCount + " 个请求）");
                }
            } catch (InterruptedException e) {
                break;
            } catch (Exception e) {
                failures++;
                status("轮询失败（连续 " + failures + " 次）："
                        + safeError(e));
            }
            if (!running || gen != generation) break;
            try {
                Thread.sleep(McpRemote.backoffMs(
                        failures > 0 ? pollSeconds
                                : McpRemote.idlePollSeconds(pollSeconds,
                                        emptyPolls), failures));
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private String safeError(Throwable e) {
        String s = e == null ? "未知错误" : String.valueOf(e.getMessage());
        if (s.equals("null") || s.isEmpty())
            s = e == null ? s : e.getClass().getSimpleName();
        if (!hubToken.isEmpty()) s = s.replace(hubToken, "***");
        if (!mcpToken.isEmpty()) s = s.replace(mcpToken, "***");
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }

    private HttpURLConnection open(String url) throws Exception {
        URL u = new URL(url);
        // 局域网/本机中转站直连，不走系统代理（代理会把内网地址打坏）
        HttpURLConnection c = (HttpURLConnection) (McpRemote
                .isPrivateHost(u.getHost())
                ? u.openConnection(java.net.Proxy.NO_PROXY)
                : u.openConnection());
        c.setConnectTimeout(10000);
        c.setReadTimeout(30000);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("Accept-Encoding", "gzip");
        // 中转站经 Cloudflare 隧道，带浏览器 UA 防拦截
        c.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
        if (!hubToken.isEmpty()) c.setRequestProperty("X-Token", hubToken);
        return c;
    }

    private String getText(String url, int maxBytes) throws Exception {
        // CF 隧道截断/拦截重试：同 URL 只读请求重试 3 次退避
        Exception last = null;
        for (int i = 0; i < 3; i++) {
            try { return getTextOnce(url, maxBytes); }
            catch (Exception e) {
                last = e;
                if (i < 2) Thread.sleep(1000L * (i + 1));
            }
        }
        throw last;
    }

    private String getTextOnce(String url, int maxBytes) throws Exception {
        if (transport != null) return transport.get(url, maxBytes);
        HttpURLConnection c = open(url);
        try {
            c.setRequestMethod("GET");
            int status = c.getResponseCode();
            if (status < 200 || status >= 300) {
                drainQuiet(c);
                throw new IllegalStateException(
                        "中转站返回 HTTP " + status);
            }
            java.io.InputStream in = c.getInputStream();
            if ("gzip".equalsIgnoreCase(c.getContentEncoding()))
                in = new java.util.zip.GZIPInputStream(in);
            return new String(readCapped(in, maxBytes),
                    StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }

    private static byte[] readCapped(InputStream in, int maxBytes)
            throws Exception {
        if (in == null) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        long deadline = System.currentTimeMillis() + 30000L;
        int n;
        while ((n = in.read(buf)) > 0) {
            if (System.currentTimeMillis() > deadline)
                throw new IllegalStateException("中转站响应超时（总时长>30秒）");
            if (bos.size() + n > maxBytes)
                throw new IllegalStateException(
                        "中转站响应超限（>" + maxBytes + "B）");
            bos.write(buf, 0, n);
        }
        in.close();
        return bos.toByteArray();
    }

    private static void drainQuiet(HttpURLConnection c) {
        try {
            InputStream in = c.getErrorStream();
            if (in != null) {
                byte[] buf = new byte[8192];
                int total = 0, n;
                while ((n = in.read(buf)) > 0 && total < 65536) total += n;
                in.close();
            }
        } catch (Exception ignored) {}
    }

    @SuppressWarnings("unchecked")
    private void pollOnce(int gen) throws Exception {
        String text = getText(server + "/api/items?tag=" + McpRemote.REQ_TAG
                + "&limit=50&slim=1", 1024 * 1024);
        Object decoded = CaptureBlock.Json.parse(text);
        Object itemsObj = decoded instanceof Map
                ? ((Map<String, Object>) decoded).get("items") : null;
        if (!(itemsObj instanceof List))
            throw new IllegalStateException("中转站条目列表格式异常");
        List<Object> items = (List<Object>) itemsObj;
        int processed = 0;
        emptyPolls++;
        McpRemote.ErrorBudget errBudget = new McpRemote.ErrorBudget();
        boolean seenDirty = false;
        try {
            // 条目倒序返回，倒着处理先来先执行；每轮最多 20 个新请求
            for (int i = items.size() - 1; i >= 0; i--) {
                if (!running || gen != generation) return;
                if (!(items.get(i) instanceof Map)) continue;
                Map<String, Object> item =
                        (Map<String, Object>) items.get(i);
                String[] parsed = McpRemote.parseNote(
                        String.valueOf(item.get("note") == null
                                ? "" : item.get("note")));
                if (parsed == null || !McpRemote.REQ_TAG.equals(parsed[0]))
                    continue;
                String reqId = parsed[1];
                long now = System.currentTimeMillis();
                if (seen.contains(reqId, now)) continue;
                Object itemTime = item.get("time");
                if (itemTime instanceof Number
                        && now - ((Number) itemTime).longValue() * 1000L
                                > McpRemote.MAX_AGE_MS
                                        + McpRemote.MAX_FUTURE_SKEW_MS) {
                    // 过期条目记 seen 防每轮重复扫；Seen 满额 fail-closed
                    // 不淘汰未过期 ID，不会挤掉已执行 ID 致重放。
                    seen.add(reqId, now);
                    seenDirty = true;
                    continue;
                }
                String itemId = String.valueOf(
                        item.get("id") == null ? "" : item.get("id"));
                if (itemId.isEmpty()) continue;
                if (processed >= 20) break;
                processed++;
                emptyPolls = 0;
                Object size = item.get("size");
                if (size instanceof Number
                        && ((Number) size).longValue()
                                > McpRemote.MAX_REQ_BYTES) {
                    if (!seen.add(reqId, now)) continue;
                    seenDirty = true;
                    if (errBudget.tryConsume())
                        uploadErrorSafe(gen, reqId, "请求信封超限（>"
                                + McpRemote.MAX_REQ_BYTES + "B），已拒绝");
                    continue;
                }
                handleRequest(gen, itemId, reqId, errBudget);
            }
        } finally {
            if (seenDirty && listener != null)
                listener.onSeenChanged(
                        seen.snapshot(System.currentTimeMillis()));
        }
    }

    private void handleRequest(int gen, String itemId, String reqId,
            McpRemote.ErrorBudget errBudget) {
        // 先标记再执行：中途被杀/回传失败也不重复执行写工具；
        // add 返回 false=已被处理/竞态重复，绝不再次执行。
        if (!seen.add(reqId, System.currentTimeMillis())) {
            if (!seen.contains(reqId, System.currentTimeMillis())
                    && errBudget.tryConsume())
                uploadErrorSafe(gen, reqId,
                        "去重窗口已满，拒绝执行防重放，请稍后用新请求重试");
            return;
        }
        if (listener != null)
            listener.onSeenChanged(seen.snapshot(System.currentTimeMillis()));
        String body;
        try {
            body = getText(server + "/api/download?id="
                    + URLEncoder.encode(itemId, "UTF-8"),
                    McpRemote.MAX_REQ_BYTES + 64 * 1024);
        } catch (Exception e) {
            if (gen == generation && errBudget.tryConsume())
                uploadErrorSafe(gen, reqId,
                        "下载请求信封失败：" + safeError(e));
            return;
        }
        McpRemote.Parsed parsed = McpRemote.parseEnvelope(
                body, reqId, System.currentTimeMillis());
        if (parsed.error != null || parsed.envelope == null) {
            if (errBudget.tryConsume())
                uploadErrorSafe(gen, reqId, parsed.error == null
                        ? "请求信封不合法，已拒绝" : parsed.error);
            return;
        }
        if (!McpRemote.authorized(mcpToken, parsed.envelope)) {
            if (errBudget.tryConsume())
                uploadErrorSafe(gen, reqId,
                        "鉴权失败：MCP 访问令牌不正确，未执行");
            return;
        }
        if (!running || gen != generation) return;
        final String messageJson = parsed.envelope.messageJson;
        final int submitGen = gen;
        Future<String> future = HANDLER_EXEC.submit(new Callable<String>() {
            public String call() throws Exception {
                // v7.5.0 总开关关后排队请求不执行：提交时已排队、
                // 轮到执行前被关停（generation 变化）直接拒绝，
                // 不调 handler（已开始执行的不可撤销）。
                if (!running || submitGen != generation)
                    throw new IllegalStateException(
                            "MCP 远程接入已关闭，排队请求未执行");
                return handler.handle(messageJson);
            }
        });
        String response;
        try {
            response = future.get(
                    McpRemote.HANDLER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            pendingHandler = future;
            uploadErrorSafe(gen, reqId, "工具执行超时（"
                    + McpRemote.HANDLER_TIMEOUT_SECONDS
                    + " 秒），底层可能仍在完成；写工具请勿直接重试，先查状态");
            return;
        } catch (Exception e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            uploadErrorSafe(gen, reqId, "执行失败：" + safeError(cause));
            return;
        }
        // 执行已完成与回传确认分离：回传失败绝不能报成「执行失败」
        // （旧版同一 try 捕获上传异常后回传错误响应，客户端误判
        // 工具未执行、可能重试写工具，且真响应被错误条目遮住）。
        if (uploadResponseConfirmed(gen, reqId, response, null)) {
            handledCount++;
        } else {
            status("工具已执行但响应回传未确认（已重试并核对中转站"
                    + "落盘，仍未确认；写工具请勿直接重试，先查状态）");
            uploadErrorSafe(gen, reqId,
                    "工具已执行，但响应回传未确认（中转站/CF 通道异常，"
                    + "已重试并核对落盘）；结果正文未确认送达，"
                    + "写工具请勿直接重试，先查状态");
        }
    }

    private void uploadErrorSafe(int gen, String reqId, String error) {
        // 错误回传同样重试+落盘核对；最终失败不杀轮询，请求已标记 seen
        uploadResponseConfirmed(gen, reqId, null, error);
    }

    /**
     * 回传响应并确认落盘（v7.3.0）：CF 隧道下上传回执易丢/截断，
     * 旧版单次上传、回执无条目 ID 即抛「回传响应未确认」，真响应
     * 可能已落盘却被后续错误条目遮住，或根本没送达且不重试。
     * 本版同一信封文本重试 4 次；每次失败后先按 tag+req 查中转站
     * 条目并核 size+sha256，确认已落盘即成功不重复上传。
     */
    private boolean uploadResponseConfirmed(int gen, String reqId,
            String responseJson, String error) {
        if (!running || gen != generation) return false;
        String text = McpRemote.buildResponse(reqId,
                System.currentTimeMillis(), responseJson, error, mcpToken);
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        String sha = sha256Hex(bytes);
        for (int attempt = 0; attempt < 4; attempt++) {
            if (!running || gen != generation) return false;
            try {
                uploadOnce(reqId, text, bytes);
                return true;
            } catch (Exception e) {
                if (responseLanded(reqId, bytes.length, sha)) return true;
                if (attempt < 3) {
                    try { Thread.sleep(1000L * (attempt + 1)); }
                    catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return responseLanded(reqId, bytes.length, sha);
                    }
                }
            }
        }
        return responseLanded(reqId, bytes.length, sha);
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(bytes);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format(
                    java.util.Locale.US, "%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** 查中转站是否已有本 req 的响应条目且 size+sha256 与待传一致。 */
    @SuppressWarnings("unchecked")
    private boolean responseLanded(String reqId, int size, String sha) {
        try {
            String text = getText(server + "/api/items?tag="
                    + McpRemote.RESP_TAG + "&req="
                    + URLEncoder.encode(reqId, "UTF-8")
                    + "&limit=10&slim=1", 256 * 1024);
            Object decoded = CaptureBlock.Json.parse(text);
            Object itemsObj = decoded instanceof Map
                    ? ((Map<String, Object>) decoded).get("items") : null;
            if (!(itemsObj instanceof List)) return false;
            for (Object o : (List<Object>) itemsObj) {
                if (!(o instanceof Map)) continue;
                Map<String, Object> item = (Map<String, Object>) o;
                String[] parsed = McpRemote.parseNote(String.valueOf(
                        item.get("note") == null ? "" : item.get("note")));
                if (parsed == null
                        || !McpRemote.RESP_TAG.equals(parsed[0])
                        || !reqId.equals(parsed[1])) continue;
                Object sz = item.get("size");
                Object sh = item.get("sha256");
                if (sz instanceof Number
                        && ((Number) sz).longValue() == size
                        && sha.equals(String.valueOf(sh))) return true;
            }
        } catch (Exception ignored) {
            // 核对失败按未落盘处理，靠重试上传兜底
        }
        return false;
    }

    private void uploadOnce(String reqId, String text, byte[] bytes)
            throws Exception {
        if (transport != null) {
            String url0 = server + "/api/upload?name="
                    + URLEncoder.encode(McpRemote.respName(reqId), "UTF-8")
                    + "&title=" + URLEncoder.encode(
                            "[mcp-ws] response " + reqId, "UTF-8")
                    + "&author=" + URLEncoder.encode(McpRemote.AUTHOR, "UTF-8")
                    + "&note=" + URLEncoder.encode(
                            McpRemote.respNote(reqId), "UTF-8");
            transport.post(url0, text);
            return;
        }
        String url = server + "/api/upload?name="
                + URLEncoder.encode(McpRemote.respName(reqId), "UTF-8")
                + "&title=" + URLEncoder.encode(
                        "[mcp-ws] response " + reqId, "UTF-8")
                + "&author=" + URLEncoder.encode(McpRemote.AUTHOR, "UTF-8")
                + "&note=" + URLEncoder.encode(
                        McpRemote.respNote(reqId), "UTF-8");
        HttpURLConnection c = open(url);
        try {
            // 大响应经 CF 隧道上传慢（实测 1MB 需 30-60 秒），
            // 回执等待按体积放宽，避免已落盘却超时误判未确认
            c.setReadTimeout(bytes.length > 256 * 1024 ? 180000 : 60000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setFixedLengthStreamingMode(bytes.length);
            OutputStream out = c.getOutputStream();
            out.write(bytes);
            out.close();
            int status = c.getResponseCode();
            if (status < 200 || status >= 300) {
                drainQuiet(c);
                throw new IllegalStateException(
                        "回传响应失败：中转站返回 HTTP " + status);
            }
            java.io.InputStream rin = c.getInputStream();
            if ("gzip".equalsIgnoreCase(c.getContentEncoding()))
                rin = new java.util.zip.GZIPInputStream(rin);
            String receipt = new String(
                    readCapped(rin, 64 * 1024), StandardCharsets.UTF_8);
            boolean idOk = false;
            try {
                Object d = CaptureBlock.Json.parse(receipt);
                if (d instanceof Map) {
                    Object id = ((Map<?, ?>) d).get("id");
                    idOk = id != null && !String.valueOf(id).isEmpty();
                }
            } catch (Exception ignored) {}
            if (!idOk)
                throw new IllegalStateException(
                        "回传响应未确认（中转站响应未带条目 ID）");
        } finally {
            c.disconnect();
        }
    }
}
