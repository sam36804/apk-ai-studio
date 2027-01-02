package com.lvmancang.apkaistudio;

import java.util.ArrayList;
import java.util.List;

/**
 * 9.1.0 全系统集成 Java 侧纯逻辑（与 app/web/v910.js 同口径）：
 * 路径归一化判界、跨模块一致性、发布门禁。缺真机/LIVE 证据时
 * 门禁如实 BLOCKED，不以桌面检查冒充正式发布。
 */
final class Integration {
    static final String VERSION = "10.0.0";

    private Integration() {}

    /** 归一化解析 ./ 与 ../（Eva 补修① Java 同口径）。 */
    static String normPath(String p) {
        if (p == null) p = "";
        p = p.replace('\\', '/');
        boolean abs = p.startsWith("/");
        List<String> out = new ArrayList<>();
        for (String seg : p.split("/")) {
            if (seg.isEmpty() || seg.equals(".")) continue;
            if (seg.equals("..")) {
                if (!out.isEmpty() && !out.get(out.size() - 1).equals("..")) {
                    out.remove(out.size() - 1);
                } else if (!abs) {
                    out.add("..");
                }
                continue;
            }
            out.add(seg);
        }
        String joined = String.join("/", out);
        if (abs) return "/" + joined;
        return joined.isEmpty() ? "." : joined;
    }

    static boolean inside(String root, String p) {
        String r = normPath(root), c = normPath(p);
        return c.equals(r) || c.startsWith(r + "/");
    }

    /** flavor release bundle 人工门（Eva 补修② Java 同口径）。 */
    static boolean humanTask(String bare) {
        return bare != null && (bare.equals("bundleRelease")
                || bare.equals("publishRelease") || bare.equals("signRelease")
                || bare.matches("^bundle[A-Z][A-Za-z0-9]*Release$")
                || bare.matches("^(publish|sign)[A-Z][A-Za-z0-9]*Release$"));
    }

    /** 括号配对取块体（Eva 补修③ Java 同口径），找不到返回 null。 */
    static String blockBody(String text, String keyword) {
        if (text == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\b" + keyword + "\\s*\\{").matcher(text);
        if (!m.find()) return null;
        int i = m.end(), depth = 1, start = i;
        char q = 0;
        for (; i < text.length(); i++) {
            char c = text.charAt(i);
            if (q != 0) {
                if (c == '\\') i++;
                else if (c == q) q = 0;
                continue;
            }
            if (c == '"' || c == '\'') { q = c; continue; }
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return text.substring(start, i);
        }
        return null;
    }

    static List<String> topLevelBlocks(String body) {
        List<String> names = new ArrayList<>();
        if (body == null) return names;
        int depth = 0, i = 0;
        char q = 0;
        java.util.regex.Pattern name = java.util.regex.Pattern
                .compile("^([A-Za-z_][\\w]*)\\s*\\{");
        while (i < body.length()) {
            char c = body.charAt(i);
            if (q != 0) {
                if (c == '\\') i++;
                else if (c == q) q = 0;
                i++;
                continue;
            }
            if (c == '"' || c == '\'') { q = c; i++; continue; }
            if (depth == 0) {
                java.util.regex.Matcher m = name.matcher(body.substring(i));
                if (m.find()) {
                    names.add(m.group(1));
                    depth++;
                    i += m.end();
                    continue;
                }
            }
            if (c == '{') depth++;
            else if (c == '}') depth--;
            i++;
        }
        return names;
    }

    static List<String> flavors(String gradle) {
        String body = blockBody(gradle, "productFlavors");
        return body == null ? new ArrayList<>() : topLevelBlocks(body);
    }

    /** 发布门禁：任一硬项非 PASS 即 BLOCKED 并列明。 */
    static String releaseGate(int p0, int p1, boolean p1RiskApproved,
                              String regression, String special,
                              String liveMagpie, String device, String e2e,
                              String buildable, String credentialScan) {
        List<String> blockers = new ArrayList<>();
        if (p0 > 0) blockers.add("P0 未解决 " + p0);
        if (p1 > 0 && !p1RiskApproved) blockers.add("P1 未解决且无批准风险说明 " + p1);
        if (!"PASS".equals(regression)) blockers.add("回归测试非 PASS：" + orNotRun(regression));
        if (!"PASS".equals(special)) blockers.add("专项测试非 PASS：" + orNotRun(special));
        if (!"PASS".equals(liveMagpie)) blockers.add("真实 Magpie 未通过：" + orNotRun(liveMagpie));
        if (!"PASS".equals(device)) blockers.add("真机构建安装启动未通过：" + orNotRun(device));
        if (!"PASS".equals(e2e)) blockers.add("端到端场景未全过：" + orNotRun(e2e));
        if (!"PASS".equals(buildable)) blockers.add("完整源码独立构建非 PASS：" + orNotRun(buildable));
        if (!"PASS".equals(credentialScan)) blockers.add("凭据扫描非 PASS：" + orNotRun(credentialScan));
        return blockers.isEmpty() ? "PASS" : "BLOCKED\t" + String.join("；", blockers);
    }

    private static String orNotRun(String s) {
        return s == null || s.isEmpty() ? "NOT_RUN" : s;
    }

    /** 跨模块一致性核心判定：VERIFIED 须证据 PASS，未知操作须待恢复。 */
    static String crossCheck(String taskState, String evidenceVerdict,
                             int unknownOps, String uiState,
                             String persistedState) {
        List<String> issues = new ArrayList<>();
        if ("VERIFIED".equals(taskState) && !"PASS".equals(evidenceVerdict)) {
            issues.add("任务 VERIFIED 但证据汇总非 PASS（假完成）");
        }
        if (unknownOps > 0 && !"NEEDS_RECOVERY".equals(taskState)
                && !"FAILED".equals(taskState)) {
            issues.add("存在未知非幂等操作但任务未转 NEEDS_RECOVERY");
        }
        if (uiState != null && persistedState != null
                && !uiState.equals(persistedState)) {
            issues.add("UI 状态与持久化状态不一致");
        }
        return issues.isEmpty() ? "PASS" : "FAIL\t" + String.join("；", issues);
    }
}
