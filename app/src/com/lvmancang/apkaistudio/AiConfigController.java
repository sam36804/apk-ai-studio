package com.lvmancang.apkaistudio;

import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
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
    /** AI 请求头注入：headersJson 逐项 setRequestProperty（原 httpPost/
     *  httpPostStream 两处相同循环；含 Authorization 等配置头，原样透传）。 */
    static void applyHeaders(HttpURLConnection c, String headersJson)
            throws Exception {
        JSONObject h = new JSONObject(headersJson);
        Iterator<String> keys = h.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            c.setRequestProperty(k, h.getString(k));
        }
    }

    /** 响应头收集为小写键 JSON（每键取首值；异常返回 "{}"，原 httpPost 内联逻辑）。 */
    static String responseHeadersJson(HttpURLConnection c) {
        try {
            JSONObject hj = new JSONObject();
            for (java.util.Map.Entry<String, java.util.List<String>> e
                    : c.getHeaderFields().entrySet()) {
                if (e.getKey() != null && e.getValue() != null
                        && !e.getValue().isEmpty())
                    hj.put(e.getKey().toLowerCase(), e.getValue().get(0));
            }
            return hj.toString();
        } catch (Exception ignored) { return "{}"; }
    }

    /** 是否 SSE 流式响应（原 httpPostStream 内联判定）。 */
    static boolean isSse(boolean ok, String ctype) {
        return ok && ctype != null
                && ctype.toLowerCase().contains("text/event-stream");
    }
}
