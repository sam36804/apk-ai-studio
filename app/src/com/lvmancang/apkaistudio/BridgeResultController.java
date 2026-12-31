package com.lvmancang.apkaistudio;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Iterator;

/** 桥结果裁剪与飞行记录参数摘要（JSON 结构化截断、限长）。
 * 自 MainActivity.Bridge 逐字抽出，行为不变；Bridge 保留同名委托。 */
final class BridgeResultController {
    private BridgeResultController() {}

    static String flightArgsSummary(JSONArray a) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length() && sb.length() < 600; i++) {
            if (i > 0) sb.append(" | ");
            String v = a.optString(i);
            if (v.length() > 160)
                v = v.substring(0, 160) + "…(长" + v.length() + ")";
            sb.append(v.replace('\n', ' '));
        }
        return sb.toString();
    }

    static String trimBridgeResult(String result) {
        if (result.length() <= MemoryGuard.WEBVIEW_MAX_CHARS) return result;
        String t = result.trim();
        try {
            if (t.startsWith("{")) {
                JSONObject o = new JSONObject(t);
                trimJsonValue(o, 0);
                o.put("truncated", true);
                o.put("_truncatedForWebView", true);
                String out = o.toString();
                if (out.length() <= MemoryGuard.WEBVIEW_MAX_CHARS) return out;
                // 仍超限：只留可解析的明示错误结构，不切 JSON
                JSONObject e = new JSONObject();
                e.put("error", "结果过大（" + result.length()
                        + " 字）已按条目截断仍超限，请缩小范围/分块读取");
                e.put("hits", new JSONArray());
                e.put("truncated", true);
                e.put("_truncatedForWebView", true);
                return e.toString();
            }
            if (t.startsWith("[")) {
                JSONArray a = new JSONArray(t);
                int omitted = trimJsonArray(a);
                JSONObject sentinel = new JSONObject();
                sentinel.put("_truncatedForWebView", true);
                sentinel.put("_omitted", omitted);
                a.put(sentinel);
                String out = a.toString();
                if (out.length() <= MemoryGuard.WEBVIEW_MAX_CHARS) return out;
                JSONArray e = new JSONArray();
                e.put(sentinel);
                return e.toString();
            }
        } catch (Exception ignored) {
            // 形似 JSON 但解析失败：返回可解析明示结构，不把切坏串给前端
            if (t.startsWith("{") || t.startsWith("["))
                return "{\"error\":\"结果过大且结构解析失败，已截断，请缩小范围/分块读取\","
                        + "\"hits\":[],\"truncated\":true,\"_truncatedForWebView\":true}";
        }
        return MemoryGuard.truncateForWebView(result);
    }

    static int trimJsonArray(JSONArray a) throws Exception {
        int omitted = 0;
        // 先逐条截长字符串/嵌套，再从尾部按条目删减至限内（留哨兵余量）
        for (int i = 0; i < a.length(); i++) {
            Object el = a.opt(i);
            if (el instanceof String && ((String) el).length() > 8000) {
                String es = (String) el;
                a.put(i, es.substring(0, 8000) + "…(条目共 " + es.length() + " 字，已截断)");
            } else trimJsonValue(el, 1);
        }
        while (a.length() > 0
                && a.toString().length() > MemoryGuard.WEBVIEW_MAX_CHARS - 512) {
            int drop = Math.max(1, a.length() / 4);
            for (int i = 0; i < drop && a.length() > 0; i++) {
                a.remove(a.length() - 1); omitted++;
            }
        }
        return omitted;
    }

    static void trimJsonValue(Object v, int depth) throws Exception {
        if (depth > 6) return;
        if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            Iterator<String> keys = o.keys();
            java.util.List<String> ks = new ArrayList<>();
            while (keys.hasNext()) ks.add(keys.next());
            for (String k : ks) {
                Object child = o.opt(k);
                if (child instanceof String
                        && ((String) child).length() > 8000
                        && !"content".equals(k)) {
                    String cs = (String) child;
                    o.put(k, cs.substring(0, 8000)
                            + "…(字段共 " + cs.length() + " 字，已截断)");
                } else if (child instanceof JSONArray) {
                    trimJsonArray((JSONArray) child);
                } else {
                    trimJsonValue(child, depth + 1);
                }
            }
        } else if (v instanceof JSONArray) {
            trimJsonArray((JSONArray) v);
        }
    }}
