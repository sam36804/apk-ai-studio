package com.lvmancang.apkaistudio;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * MCP 经中转站远程接入纯逻辑（v6.9.0）：手机主动轮询中转站条目邮箱，
 * Eva 侧把 MCP JSON-RPC 请求作为条目上传，手机执行工坊工具后回传响应。
 * 信封 v2 HMAC 口径与 ProxyPin 一致（令牌只作密钥不进条目），但 tag 与
 * 签名域独立（mcp-ws-*），两边条目互不串扰。无 Android 依赖，桌面可测。
 * 地址/令牌只由用户设置填入，绝不硬编码；令牌不进条目名/note/日志。
 */
final class McpRemote {
    static final String REQ_TAG = "mcp-ws-req-v1";
    static final String RESP_TAG = "mcp-ws-resp-v1";
    static final String AUTHOR = "ApkAiStudio";
    static final long MAX_AGE_MS = 10L * 60L * 1000L;
    static final long MAX_FUTURE_SKEW_MS = 2L * 60L * 1000L;
    static final int MAX_REQ_BYTES = 1024 * 1024;
    static final int MAX_RESP_BYTES = 4 * 1024 * 1024;
    static final int MIN_POLL_SECONDS = 2;
    static final int DEFAULT_POLL_SECONDS = 3;
    static final int MAX_POLL_SECONDS = 60;
    /** 工具执行上限：pack/install 类工具规格 600s，中继等满。 */
    static final int HANDLER_TIMEOUT_SECONDS = 660;

    private McpRemote() {}

    static int normalizePollSeconds(Object v) {
        int n = DEFAULT_POLL_SECONDS;
        if (v instanceof Number) n = ((Number) v).intValue();
        else if (v != null) {
            try { n = Integer.parseInt(String.valueOf(v).trim()); }
            catch (NumberFormatException ignored) { n = DEFAULT_POLL_SECONDS; }
        }
        if (n < MIN_POLL_SECONDS) return MIN_POLL_SECONDS;
        if (n > MAX_POLL_SECONDS) return MAX_POLL_SECONDS;
        return n;
    }

    /** 规范化中转站地址：非法返回 null（调用方明示不启动）。 */
    static String normalizeServer(String raw) {
        if (raw == null) return null;
        String base = raw.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        if (base.isEmpty()) return null;
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (c <= 0x20 || c == 0x7f) return null;
        }
        java.net.URI uri;
        try { uri = new java.net.URI(base); }
        catch (Exception e) { return null; }
        String scheme = uri.getScheme();
        if (!"http".equals(scheme) && !"https".equals(scheme)) return null;
        if (uri.getHost() == null || uri.getHost().isEmpty()) return null;
        if (uri.getUserInfo() != null) return null;
        if (uri.getQuery() != null || uri.getFragment() != null) return null;
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > 65535)) return null;
        // 明文 http 只许本机/局域网（响应含工作区内容）；公网必须 https
        if ("http".equals(scheme) && !isPrivateHost(uri.getHost())) return null;
        return base;
    }

    static boolean isPrivateHost(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(java.util.Locale.US);
        if (h.equals("localhost") || h.equals("::1")) return true;
        String[] parts = h.split("\\.", -1);
        if (parts.length != 4) return false;
        int[] nums = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            // 前导零八进制歧义（010.0.0.1）与客户端 ipaddress 口径一致拒绝
            if (p.length() > 1 && p.startsWith("0")) return false;
            if (p.isEmpty() || p.length() > 3) return false;
            for (int j = 0; j < p.length(); j++)
                if (!Character.isDigit(p.charAt(j))) return false;
            nums[i] = Integer.parseInt(p);
            if (nums[i] > 255) return false;
        }
        int a = nums[0], b = nums[1];
        return a == 127 || a == 10 || (a == 192 && b == 168)
                || (a == 172 && b >= 16 && b <= 31);
    }

    static boolean isValidReqId(String id) {
        if (id == null || id.length() < 8 || id.length() > 64) return false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    static String reqName(String reqId) { return "mcp-ws-req-" + reqId + ".json"; }
    static String respName(String reqId) { return "mcp-ws-resp-" + reqId + ".json"; }
    static String reqNote(String reqId) { return "tag=" + REQ_TAG + " req=" + reqId; }
    static String respNote(String reqId) { return "tag=" + RESP_TAG + " req=" + reqId; }

    /** 从条目 note 解析 tag 与 req；不是工坊远程 MCP 条目返回 null。 */
    static String[] parseNote(String note) {
        if (note == null) return null;
        String tag = null, req = null;
        for (String part : note.trim().split("\\s+")) {
            if (part.startsWith("tag=")) tag = part.substring(4);
            else if (part.startsWith("req=")) req = part.substring(4);
        }
        if (tag == null || req == null || !isValidReqId(req)) return null;
        if (!REQ_TAG.equals(tag) && !RESP_TAG.equals(tag)) return null;
        return new String[]{tag, req};
    }

    /**
     * 双中转站条目身份解析（v9.1.3 阶段4 追加 13 站适配）：
     * 旧 hub 条目带 note="tag=.. req=.."；13 站（分块上传协议）条目带
     * tags="mcp-ws-req-v1" + req 字段 + filename。两种形状都认，填哪个
     * 地址都能轮询；tags 与 filename 推导的 tag 不一致时拒绝（防串扰）。
     * 返回 [tag, reqId] 或 null。
     */
    static String[] parseItemIdentity(Map<String, Object> item) {
        if (item == null) return null;
        Object note = item.get("note");
        if (note != null) {
            String[] p = parseNote(String.valueOf(note));
            if (p != null) return p;
        }
        String tag = null;
        Object tags = item.get("tags");
        if (tags instanceof List) {
            for (Object t : (List<?>) tags) {
                String s = String.valueOf(t).trim();
                if (REQ_TAG.equals(s) || RESP_TAG.equals(s)) tag = s;
            }
        } else if (tags != null) {
            for (String s : String.valueOf(tags).split("[,\\s]+")) {
                if (REQ_TAG.equals(s) || RESP_TAG.equals(s)) tag = s;
            }
        }
        String req = item.get("req") == null ? ""
                : String.valueOf(item.get("req")).trim();
        String name = item.get("filename") != null
                ? String.valueOf(item.get("filename"))
                : item.get("name") == null ? ""
                        : String.valueOf(item.get("name"));
        String nameTag = null, nameReq = null;
        if (name.startsWith("mcp-ws-req-") && name.endsWith(".json")) {
            nameTag = REQ_TAG;
            nameReq = name.substring(11, name.length() - 5);
        } else if (name.startsWith("mcp-ws-resp-")
                && name.endsWith(".json")) {
            nameTag = RESP_TAG;
            nameReq = name.substring(12, name.length() - 5);
        }
        if (tag != null && nameTag != null && !tag.equals(nameTag))
            return null;
        if (!req.isEmpty() && nameReq != null && !req.equals(nameReq))
            return null;
        String effTag = tag != null ? tag : nameTag;
        String effReq = !req.isEmpty() ? req : nameReq;
        if (effTag == null || effReq == null || !isValidReqId(effReq))
            return null;
        return new String[]{effTag, effReq};
    }

    /** 条目时间（毫秒）：13 站 created_at_ms；旧 hub time（秒）。未知返回 0。 */
    static long itemTimeMs(Map<String, Object> item) {
        if (item == null) return 0;
        Object ms = item.get("created_at_ms");
        if (ms instanceof Number) return ((Number) ms).longValue();
        Object t = item.get("time");
        if (t instanceof Number) {
            long v = ((Number) t).longValue();
            return v > 100000000000L ? v : v * 1000L;
        }
        return 0;
    }

    static final class Envelope {
        final String reqId;
        final long tsMs;
        final String sig;
        final String messageJson;
        Envelope(String r, long t, String s, String m) {
            reqId = r; tsMs = t; sig = s; messageJson = m;
        }
    }

    static final class Parsed {
        final Envelope envelope;
        final String error;
        Parsed(Envelope e, String err) { envelope = e; error = err; }
    }

    /** 解析并校验信封。error 非空即拒绝执行，文案不含令牌。 */
    @SuppressWarnings("unchecked")
    static Parsed parseEnvelope(String body, String expectedReqId, long nowMs) {
        if (body == null) return new Parsed(null, "请求信封为空，已拒绝");
        if (body.getBytes(StandardCharsets.UTF_8).length > MAX_REQ_BYTES)
            return new Parsed(null, "请求信封超限（>" + MAX_REQ_BYTES + "B），已拒绝");
        Object decoded;
        try { decoded = CaptureBlock.Json.parse(body); }
        catch (Exception e) { return new Parsed(null, "请求信封不是合法 JSON，已拒绝"); }
        if (!(decoded instanceof Map))
            return new Parsed(null, "请求信封不是 JSON 对象，已拒绝");
        Map<String, Object> m = (Map<String, Object>) decoded;
        Object v = m.get("v");
        if (!(v instanceof Number) || ((Number) v).longValue() != 2L
                || ((Number) v).doubleValue() != 2.0)
            return new Parsed(null,
                    "请求信封版本不支持（旧版明文令牌信封已拒绝，请更新客户端），已拒绝");
        String reqId = String.valueOf(m.get("req") == null ? "" : m.get("req"));
        if (!isValidReqId(reqId) || !reqId.equals(expectedReqId))
            return new Parsed(null, "请求 ID 与条目标记不一致，已拒绝");
        Object ts = m.get("ts");
        if (!(ts instanceof Number) || ts instanceof Double
                && ((Double) ts) != Math.floor((Double) ts))
            return new Parsed(null, "请求信封缺时间戳，已拒绝");
        long tsMs = ((Number) ts).longValue();
        long ageMs = nowMs - tsMs;
        if (ageMs > MAX_AGE_MS)
            return new Parsed(null, "请求已过期（超过 10 分钟），未执行");
        if (ageMs < -MAX_FUTURE_SKEW_MS)
            return new Parsed(null, "请求时间戳超前过多（时钟偏差或伪造），未执行");
        Object messageJson = m.get("messageJson");
        if (!(messageJson instanceof String)
                || ((String) messageJson).isEmpty())
            return new Parsed(null, "请求信封缺 MCP messageJson，已拒绝");
        Object msg;
        try { msg = CaptureBlock.Json.parse((String) messageJson); }
        catch (Exception e) {
            return new Parsed(null, "MCP messageJson 不是合法 JSON，已拒绝");
        }
        if (!(msg instanceof Map))
            return new Parsed(null, "MCP message 不是 JSON 对象，已拒绝");
        Map<String, Object> message = (Map<String, Object>) msg;
        Object method = message.get("method");
        if (!(method instanceof String) || ((String) method).isEmpty()
                || ((String) method).length() > 128)
            return new Parsed(null, "MCP message 缺 method，已拒绝");
        Object params = message.get("params");
        if (params != null && !(params instanceof Map))
            return new Parsed(null, "MCP params 须为对象，已拒绝");
        String sig = m.get("sig") instanceof String ? (String) m.get("sig") : "";
        return new Parsed(new Envelope(reqId, tsMs, sig,
                (String) messageJson), null);
    }

    static String sign(String token, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(
                    token.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] out = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(out.length * 2);
            for (byte b : out) sb.append(String.format(
                    java.util.Locale.US, "%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("HMAC 计算失败", e);
        }
    }

    static String reqSignData(String reqId, long tsMs, String messageJson) {
        return "mcp-ws-req-v2\n" + reqId + "\n" + tsMs + "\n" + messageJson;
    }

    static String respSignData(String reqId, long tsMs, String payloadJson) {
        return "mcp-ws-resp-v2\n" + reqId + "\n" + tsMs + "\n" + payloadJson;
    }

    static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        byte[] x = a.getBytes(StandardCharsets.UTF_8);
        byte[] y = b.getBytes(StandardCharsets.UTF_8);
        int diff = x.length ^ y.length;
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int xv = i < x.length ? x[i] : 0;
            int yv = i < y.length ? y[i] : 0;
            diff |= xv ^ yv;
        }
        return diff == 0;
    }

    /** 工坊远程接入恒鉴权：令牌为空或签名不符一律拒绝。 */
    static boolean authorized(String configuredToken, Envelope envelope) {
        if (configuredToken == null || configuredToken.isEmpty()
                || envelope == null || envelope.sig.isEmpty()) return false;
        String expected = sign(configuredToken, reqSignData(
                envelope.reqId, envelope.tsMs, envelope.messageJson));
        return constantTimeEquals(expected,
                envelope.sig.toLowerCase(java.util.Locale.US));
    }

    /**
     * 组装响应信封。responseJson 为 JS 回传的 JSON-RPC 响应原文（可空=
     * 通知无响应）；error 非空为拒绝/失败。超封顶截断长文本并明示。
     */
    static String buildResponse(String reqId, long nowMs,
            String responseJson, String error, String signToken) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        if (error != null) payload.put("error", error);
        if (responseJson != null) {
            Object parsed = null;
            try { parsed = CaptureBlock.Json.parse(responseJson); }
            catch (Exception ignored) { parsed = null; }
            if (parsed instanceof Map) payload.put("response", parsed);
            else payload.put("error", "工坊内部响应不是合法 JSON，未回传正文");
        }
        if (error == null && responseJson == null)
            payload.put("notification", Boolean.TRUE);
        String text = wrap(reqId, nowMs, payload, signToken);
        if (text.getBytes(StandardCharsets.UTF_8).length <= MAX_RESP_BYTES)
            return text;
        @SuppressWarnings("unchecked")
        Map<String, Object> truncated = (Map<String, Object>)
                truncateLongStrings(payload, 64 * 1024);
        truncated.put("truncated", Boolean.TRUE);
        truncated.put("truncatedNote", "响应超过 " + MAX_RESP_BYTES
                + "B，已截断长文本；请缩小查询范围后重试");
        text = wrap(reqId, nowMs, truncated, signToken);
        if (text.getBytes(StandardCharsets.UTF_8).length <= MAX_RESP_BYTES)
            return text;
        Map<String, Object> fallback = new LinkedHashMap<String, Object>();
        fallback.put("error", "响应过大（>" + MAX_RESP_BYTES
                + "B）且截断后仍超限，未回传正文；请缩小查询范围后重试");
        fallback.put("truncated", Boolean.TRUE);
        return wrap(reqId, nowMs, fallback, signToken);
    }

    private static String wrap(String reqId, long tsMs,
            Map<String, Object> payload, String signToken) {
        String payloadJson = CaptureBlock.Json.write(payload);
        Map<String, Object> env = new LinkedHashMap<String, Object>();
        env.put("v", 2L);
        env.put("req", reqId);
        env.put("ts", tsMs);
        env.put("payload", payloadJson);
        if (signToken != null && !signToken.isEmpty())
            env.put("sig", sign(signToken,
                    respSignData(reqId, tsMs, payloadJson)));
        return CaptureBlock.Json.write(env);
    }

    private static Object truncateLongStrings(Object v, int maxChars) {
        if (v instanceof String) {
            String s = (String) v;
            if (s.length() <= maxChars) return s;
            int cut = maxChars;
            if (cut > 0 && cut < s.length()) {
                char c = s.charAt(cut - 1);
                if (c >= 0xD800 && c <= 0xDBFF) cut--;
            }
            return s.substring(0, cut) + "\n…[已截断，原 " + s.length() + " 字]";
        }
        if (v instanceof Map) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet())
                out.put(String.valueOf(e.getKey()),
                        truncateLongStrings(e.getValue(), maxChars));
            return out;
        }
        if (v instanceof List) {
            List<Object> out = new ArrayList<Object>();
            for (Object item : (List<?>) v)
                out.add(truncateLongStrings(item, maxChars));
            return out;
        }
        return v;
    }

    /** 已处理请求去重（带过期，防窗口内灌满挤掉已执行 ID 重放写工具）。 */
    static final class Seen {
        static final int MAX_ENTRIES = 5000;
        static final long WINDOW_MS = MAX_AGE_MS + MAX_FUTURE_SKEW_MS;
        private final List<String> order = new ArrayList<String>();
        private final Map<String, Long> expiry =
                new LinkedHashMap<String, Long>();

        Seen(List<String> initial, long nowMs) {
            if (initial != null) for (String entry : initial) {
                if (entry == null) continue;
                int at = entry.lastIndexOf('@');
                if (at > 0) {
                    String id = entry.substring(0, at);
                    try {
                        long exp = Long.parseLong(entry.substring(at + 1));
                        if (isValidReqId(id) && exp > nowMs) put(id, exp);
                        continue;
                    } catch (NumberFormatException ignored) { /* 落到纯 id */ }
                }
                if (isValidReqId(entry)) put(entry, nowMs + WINDOW_MS);
            }
            trim();
        }

        private void put(String id, long expiryMs) {
            order.remove(id);
            order.add(id);
            expiry.put(id, expiryMs);
        }

        private void trim() {
            while (order.size() > MAX_ENTRIES)
                expiry.remove(order.remove(0));
        }

        private void prune(long nowMs) {
            java.util.Iterator<String> it = order.iterator();
            while (it.hasNext()) {
                String id = it.next();
                Long exp = expiry.get(id);
                if (exp == null || exp <= nowMs) {
                    it.remove();
                    expiry.remove(id);
                }
            }
        }

        synchronized boolean contains(String reqId, long nowMs) {
            Long exp = expiry.get(reqId);
            return exp != null && exp > nowMs;
        }

        synchronized List<String> snapshot(long nowMs) {
            prune(nowMs);
            List<String> out = new ArrayList<String>();
            for (String id : order) out.add(id + "@" + expiry.get(id));
            return out;
        }

        synchronized boolean add(String reqId, long nowMs) {
            if (contains(reqId, nowMs)) return false;
            prune(nowMs);
            // fail-closed：窗口内满额绝不淘汰未过期 ID（淘汰=可重放写工具）；
            // 满额拒绝新请求，待窗口过期 prune 后恢复。
            if (order.size() >= MAX_ENTRIES) return false;
            put(reqId, nowMs + WINDOW_MS);
            return true;
        }
    }

    /** 未鉴权/坏信封错误响应预算：每轮封顶防回传风暴。 */
    static final class ErrorBudget {
        private final int limit;
        private int used;
        ErrorBudget() { this(3); }
        ErrorBudget(int limit) { this.limit = limit; }
        boolean tryConsume() {
            if (used >= limit) return false;
            used++;
            return true;
        }
    }

    /** 空闲降频：连续空轮询约 2 分钟后降到 3 倍间隔（封顶 10 秒，不低于
     *  用户设定），一有新请求立即回到设定间隔。用户 2026-12-30 定三项全保留。 */
    static int idlePollSeconds(int baseSeconds, int emptyPolls) {
        if ((long) emptyPolls * baseSeconds < 120L) return baseSeconds;
        return Math.max(baseSeconds, Math.min(baseSeconds * 3, 10));
    }

    static long backoffMs(int baseSeconds, int consecutiveFailures) {
        long seconds = baseSeconds;
        for (int i = 0; i < consecutiveFailures && seconds < 60; i++)
            seconds *= 2;
        if (seconds > 60) seconds = 60;
        return seconds * 1000L;
    }
}
