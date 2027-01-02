package com.lvmancang.apkaistudio;

import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.Iterator;

/** AI 请求桥辅助（请求头注入、响应头收集、SSE 判定、限长读流、
 * 流式回调 JS 拼装）。自 MainActivity 逐字抽出，行为不变；保留同名委托。 */
final class AiConfigController {
    private AiConfigController() {}

    static String readAll(InputStream in) throws Exception {
        return readAllLimited(in, 4000000);
    }

    static String readAllLimited(InputStream in, int maxChars) throws Exception {
        java.io.Reader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[8192];
        int n;
        boolean trunc = false;
        while ((n = r.read(buf)) > 0) {
            int room = maxChars - sb.length();
            if (room > 0) sb.append(buf, 0, Math.min(room, n));
            if (n > room) { trunc = true; break; }
        }
        // 截断必须报错：把截断响应报 done 是假成功（JSON 可能恰好可解析
        // 但内容不全）。不往响应体塞提示污染 JSON。
        if (trunc) throw new java.io.IOException(
                "响应过长已截断（上限 " + maxChars + " 字），不报完成");
        return sb.toString();
    }

    static String readLineLimited(BufferedReader r, int maxChars) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        boolean any = false, trunc = false;
        while ((c = r.read()) != -1) {
            any = true;
            if (c == '\n') break;
            if (sb.length() < maxChars) sb.append((char) c);
            else trunc = true;
        }
        if (!any) return null;
        if (trunc) throw new java.io.IOException(
                "SSE 单行过长已截断（上限 " + maxChars + " 字），不报完成");
        String s = sb.toString();
        if (s.endsWith("\r")) s = s.substring(0, s.length() - 1);
        return s;
    }

    static String aiStreamJs(String id, String type, int status,
                              String data) {
        return "window.__aiStream && window.__aiStream("
                + JSONObject.quote(id) + ",'" + type + "'," + status + ","
                + JSONObject.quote(data == null ? "" : data) + ")";
    }

    /** 传输元信息：阶段变化与最终结果。payload 须为合法 JS 字面量。 */
    static String aiMetaJs(String id, String type, String payload) {
        return "window.__aiMeta && window.__aiMeta(" + JSONObject.quote(id)
                + ",'" + type + "'," + payload + ")";
    }

    // 手工拼 JSON，不用 JSONObject：桌面 JVM 测试类路径上 android.jar 的
    // org.json 是 stub（构造即抛 Stub!），真机与桌面须同口径。字段/类型不变。
    static String resultMeta(AiHttpEngine.Result r) {
        StringBuilder o = new StringBuilder("{");
        o.append("\"status\":").append(r.status)
                .append(",\"category\":").append(jsonQuote(r.category))
                .append(",\"complete\":").append(r.complete)
                .append(",\"sse\":").append(r.sse)
                .append(",\"bytes\":").append(r.bytes)
                .append(",\"events\":").append(r.events)
                .append(",\"heartbeats\":").append(r.heartbeats)
                .append(",\"connectAtMs\":").append(r.connectAtMs)
                .append(",\"writeAtMs\":").append(r.writeAtMs)
                .append(",\"firstByteAtMs\":").append(r.firstByteAtMs)
                .append(",\"bodyAtMs\":").append(r.bodyAtMs)
                .append(",\"firstByteMs\":").append(r.firstByteMs)
                .append(",\"totalMs\":").append(r.totalMs)
                .append(",\"phase\":").append(jsonQuote(
                        r.failedPhase == null ? "" : r.failedPhase.name()));
        for (String h : new String[]{"retry-after", "cf-ray", "server",
                "x-request-id"})
            if (r.headers.containsKey(h))
                o.append(",").append(jsonQuote(h)).append(":")
                        .append(jsonQuote(r.headers.get(h)));
        return o.append("}").toString();
    }

    private static String jsonQuote(String s) {
        if (s == null) return "\"\"";
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                default:
                    if (c < 0x20)
                        b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }

    static java.util.Map<String, String> headerMap(String headersJson)
            throws Exception {
        java.util.Map<String, String> m =
                new java.util.LinkedHashMap<String, String>();
        JSONObject h = new JSONObject(headersJson);
        Iterator<String> keys = h.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            m.put(k, h.getString(k));
        }
        return m;
    }

    /** 未登记时沿用旧桥口径：流式读超时 180 秒，非流式 3600 秒（由 JS 控制总时长）。 */
    static AiHttpEngine.Options httpOptions(String json, boolean stream)
            throws Exception {
        AiHttpEngine.Options o = new AiHttpEngine.Options();
        if (!stream) o.firstByteMs = o.idleMs = 3600000;
        if (json == null) return o;
        JSONObject j = new JSONObject(json);
        o.connectMs = j.optLong("connectMs", o.connectMs);
        o.writeMs = j.optLong("writeMs", o.writeMs);
        o.firstByteMs = j.optLong("firstByteMs", o.firstByteMs);
        o.idleMs = j.optLong("idleMs", o.idleMs);
        o.deadlineMs = j.optLong("deadlineMs", o.deadlineMs);
        return o;
    }

    /** 是否 SSE 流式响应（原 httpPostStream 内联判定）。 */
    static boolean isSse(boolean ok, String ctype) {
        return ok && ctype != null
                && ctype.toLowerCase().contains("text/event-stream");
    }
}
