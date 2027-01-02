package com.lvmancang.apkaistudio;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 模型请求传输层：分阶段计时、取消、错误分类。不重试，重试由上层按任务决定。 */
final class AiHttpEngine {
    private AiHttpEngine() {}

    enum Phase { CONNECT, WRITE, FIRST_BYTE, BODY, DONE }

    /** 各阶段超时，毫秒；0 表示该阶段不限。 */
    static final class Options {
        long connectMs = 30000;
        long writeMs = 60000;
        long firstByteMs = 180000;
        long idleMs = 180000;
        long deadlineMs = 0;
        int maxBodyChars = 4000000;
        long maxStreamChars = 16000000L;
    }

    interface Sink {
        void phase(Phase p);
        /** SSE 原始行，含空行；空行是事件边界。 */
        void line(int status, String line);
    }

    static final class Result {
        int status;
        String body = "";
        String category = "";
        String error = "";
        boolean sse;
        boolean complete;
        Phase failedPhase;
        final Map<String, String> headers = new LinkedHashMap<String, String>();
        long bytes;
        long events;
        long heartbeats; // 9.1.8 SSE 注释心跳计数（不冒充模型内容）
        long firstByteMs = -1;
        long totalMs;
        // 9.1.8 各阶段进入时刻（相对开始 ms），-1 未进入
        long connectAtMs = -1, writeAtMs = -1, firstByteAtMs = -1, bodyAtMs = -1;

        boolean ok() {
            return complete && status >= 200 && status < 300;
        }
    }

    static final class Call {
        private final String url;
        private final Map<String, String> requestHeaders;
        private final byte[] body;
        private final Options opt;
        private final long start = System.nanoTime();
        private volatile HttpURLConnection conn;
        private volatile Phase phase = Phase.CONNECT;
        private volatile long phaseAt = start;
        private volatile boolean cancelled;
        private volatile String expired = "";
        private volatile long bytes;

        /** body 为 null 时发 GET。 */
        Call(String url, Map<String, String> requestHeaders, byte[] body,
             Options opt) {
            this.url = url;
            this.requestHeaders = requestHeaders;
            this.body = body;
            this.opt = opt;
        }

        void cancel() {
            cancelled = true;
            disconnect();
        }

        boolean isCancelled() { return cancelled; }

        private void disconnect() {
            HttpURLConnection c = conn;
            if (c != null) c.disconnect();
        }

        private Result resultRef;
        private void enter(Phase p, Sink sink) {
            phase = p;
            phaseAt = System.nanoTime();
            if (resultRef != null) { // 9.1.8 阶段时间戳
                long ms = elapsedMs();
                switch (p) {
                    case CONNECT: resultRef.connectAtMs = ms; break;
                    case WRITE: resultRef.writeAtMs = ms; break;
                    case FIRST_BYTE: resultRef.firstByteAtMs = ms; break;
                    case BODY: resultRef.bodyAtMs = ms; break;
                    default: break;
                }
            }
            if (sink != null) sink.phase(p);
        }

        private long limitOf(Phase p) {
            switch (p) {
                case WRITE: return opt.writeMs;
                case FIRST_BYTE: return opt.firstByteMs;
                case BODY: return opt.idleMs;
                default: return 0; // 连接阶段由 setConnectTimeout 负责
            }
        }

        /** 系统的 readTimeout 不区分首字节与空闲，写入更没有超时，所以另设看门狗。 */
        private Thread startWatchdog() {
            Thread t = new Thread(new Runnable() {
                public void run() {
                    try {
                        while (phase != Phase.DONE) {
                            Thread.sleep(50);
                            Phase p = phase;
                            long now = System.nanoTime();
                            long limit = limitOf(p);
                            if (opt.deadlineMs > 0
                                    && now - start > opt.deadlineMs * 1000000L)
                                expired = "REQUEST_DEADLINE";
                            else if (limit > 0
                                    && now - phaseAt > limit * 1000000L)
                                expired = timeoutCategory(p);
                            if (!expired.isEmpty()) {
                                disconnect();
                                return;
                            }
                        }
                    } catch (InterruptedException ignored) {}
                }
            }, "ai-http-watchdog");
            t.setDaemon(true);
            t.start();
            return t;
        }

        Result execute(Sink sink) {
            Result r = new Result();
            resultRef = r;
            Thread watchdog = startWatchdog();
            try {
                enter(Phase.CONNECT, sink);
                HttpURLConnection c =
                        (HttpURLConnection) new URL(url).openConnection();
                conn = c;
                if (cancelled) throw new IOException("已取消");
                c.setRequestMethod(body == null ? "GET" : "POST");
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout((int) opt.connectMs);
                c.setReadTimeout((int) opt.firstByteMs);
                // 固定长度发送：默认的缓冲模式下，底层连接失败会静默重发 POST
                if (body != null) {
                    c.setDoOutput(true);
                    c.setFixedLengthStreamingMode(body.length);
                }
                for (Map.Entry<String, String> h : requestHeaders.entrySet())
                    c.setRequestProperty(h.getKey(), h.getValue());
                c.connect();
                if (cancelled) throw new IOException("已取消");
                if (body != null) {
                    enter(Phase.WRITE, sink);
                    OutputStream os = c.getOutputStream();
                    os.write(body);
                    os.close();
                }
                enter(Phase.FIRST_BYTE, sink);
                r.status = c.getResponseCode();
                r.firstByteMs = elapsedMs();
                collectHeaders(c, r);
                c.setReadTimeout((int) opt.idleMs);
                enter(Phase.BODY, sink);
                readBody(c, r, sink);
                checkLength(r);
                r.complete = true;
            } catch (Exception e) {
                r.failedPhase = phase;
                r.error = String.valueOf(e.getMessage());
                r.category = cancelled ? "USER_CANCELLED"
                        : !expired.isEmpty() ? expired
                        : categoryOf(e, phase);
            } finally {
                phase = Phase.DONE;
                watchdog.interrupt();
                HttpURLConnection c = conn;
                if (c != null && !r.complete) c.disconnect();
            }
            if (cancelled) {
                r.complete = false;
                r.category = "USER_CANCELLED";
            } else if (r.complete) {
                r.category = categoryOfStatus(r.status);
            }
            r.bytes = bytes;
            r.totalMs = elapsedMs();
            return r;
        }

        /** 声明了长度却提前结束时，部分平台只返回 EOF 不抛错。 */
        private void checkLength(Result r) throws IOException {
            String len = r.headers.get("content-length");
            if (len == null || r.headers.containsKey("content-encoding"))
                return;
            if (bytes > 0 && bytes < Long.parseLong(len.trim())) {
                r.body = "";
                throw new IOException("响应不完整：声明 " + len + " 字节，实收 "
                        + bytes);
            }
        }

        private long elapsedMs() {
            return (System.nanoTime() - start) / 1000000L;
        }

        private void collectHeaders(HttpURLConnection c, Result r) {
            for (Map.Entry<String, List<String>> e
                    : c.getHeaderFields().entrySet())
                if (e.getKey() != null && !e.getValue().isEmpty())
                    r.headers.put(e.getKey().toLowerCase(java.util.Locale.ROOT),
                            e.getValue().get(0));
        }

        private void readBody(HttpURLConnection c, Result r, Sink sink)
                throws Exception {
            boolean ok = r.status >= 200 && r.status < 300;
            InputStream raw = ok ? c.getInputStream() : c.getErrorStream();
            if (raw == null) raw = new ByteArrayInputStream(new byte[0]);
            InputStream in = new FilterInputStream(raw) {
                @Override public int read(byte[] b, int off, int len)
                        throws IOException {
                    int n = super.read(b, off, len);
                    if (n > 0) {
                        bytes += n;
                        phaseAt = System.nanoTime();
                    }
                    return n;
                }
            };
            try {
                r.sse = AiConfigController.isSse(ok, c.getContentType());
                if (!r.sse) {
                    r.body = AiConfigController.readAllLimited(
                            in, opt.maxBodyChars);
                    return;
                }
                BufferedReader br = new BufferedReader(
                        new InputStreamReader(in, "UTF-8"));
                long total = 0;
                boolean hasData = false;
                String line;
                while ((line = AiConfigController.readLineLimited(
                        br, 1000000)) != null) {
                    if (cancelled) throw new IOException("已取消");
                    total += line.length();
                    if (total > opt.maxStreamChars)
                        throw new ResponseTooLargeException();
                    if (line.startsWith(":")) r.heartbeats++;
                    else if (line.startsWith("data:")) hasData = true;
                    else if (line.isEmpty() && hasData) {
                        r.events++;
                        hasData = false;
                    }
                    if (sink != null) sink.line(r.status, line);
                }
                if (hasData) r.events++;
            } finally {
                in.close();
            }
        }
    }

    static final class ResponseTooLargeException extends IOException {
        ResponseTooLargeException() { super("响应过长，已中断"); }
    }

    static String timeoutCategory(Phase p) {
        switch (p) {
            case CONNECT: return "CONNECT_TIMEOUT";
            case WRITE: return "NETWORK_WRITE";
            case FIRST_BYTE: return "FIRST_BYTE_TIMEOUT";
            default: return "STREAM_IDLE";
        }
    }

    static String categoryOf(Throwable e, Phase p) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof UnknownHostException) return "NETWORK_DNS";
            if (t instanceof javax.net.ssl.SSLException) return "NETWORK_TLS";
            if (t instanceof SocketTimeoutException) return timeoutCategory(p);
            if (t instanceof ResponseTooLargeException)
                return "INVALID_RESPONSE";
        }
        switch (p) {
            case CONNECT: return "NETWORK_CONNECT";
            case WRITE: return "NETWORK_WRITE";
            default: return "NETWORK_READ";
        }
    }

    static String categoryOfStatus(int s) {
        if (s >= 200 && s < 300) return "";
        if (s >= 520 && s <= 530) return "CF_52X";
        if (s >= 500) return "HTTP_5XX";
        return "HTTP_" + s;
    }
}
