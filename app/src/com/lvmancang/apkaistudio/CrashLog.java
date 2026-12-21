package com.lvmancang.apkaistudio;
/** v4.0：崩溃日志/启动判定拆出，行为不变。 */
final class CrashLog {
    static String sanitizeStopMarker(String result) {
        if (result == null) return null;
        return result.replace("[[UNCONFIRMED_STOP]]",
                "[[UNCONFIRMED_STOP_原文]]");
    }
    /**
     * 启动存活判定（纯逻辑，桌面可测）：启动前就存在的旧 pid 不算本次
     * 启动存活证据；进程未检出降 PARTIAL，不报 OK 假成功。
     */
    static String launchVerdict(String pkg, String pidBefore,
                                String pidAfter, String crash) {
        // crash=null：logcat 取不到/不可靠，没取到不当无崩溃（降 PARTIAL）
        boolean crashUnknown = crash == null;
        boolean hasCrash = !crashUnknown && !crash.isEmpty();
        boolean newAlive = pidAfter != null && !pidAfter.isEmpty()
                && !pidAfter.equals(pidBefore);
        if (crashUnknown && newAlive)
            return "PARTIAL 已启动 " + pkg + "，新进程存活 pid=" + pidAfter
                    + "，但 logcat 取不到/不可靠，未能确认启动后无崩溃"
                    + "；不能当已验证启动成功，请抓日志确认";
        if (hasCrash && !newAlive)
            return "ERROR: 启动后崩溃 " + pkg + crash;
        if (newAlive && hasCrash)
            return "PARTIAL 已启动 " + pkg + "，新进程存活 pid=" + pidAfter
                    + "，但启动后有崩溃段（可能是旧进程崩溃后重启）" + crash;
        if (newAlive)
            return "OK 已启动 " + pkg + "，新进程存活 pid=" + pidAfter;
        if (pidAfter != null && !pidAfter.isEmpty())
            return "PARTIAL 已发出启动 " + pkg + "，但进程 pid=" + pidAfter
                    + " 与启动前相同（启动前已在运行），无法确认本次启动的新进程存活"
                    + "；如需确认先 force_stop 再 launch_app";
        return "PARTIAL 已发出启动 " + pkg
                + "，但进程未检出（可能已崩溃、退出或启动慢，"
                + (crashUnknown ? "且 logcat 取不到/不可靠、崩溃情况未知）"
                                : "未见本次 FATAL 段）")
                + "；不能当启动成功，请抓日志或重试确认";
    }

    /** 文本中是否含包名完整 token（com.example 不匹配 com.example2）。 */
    static boolean containsPkgToken(String text, String pkg) {
        if (text == null || pkg == null || pkg.isEmpty()) return false;
        return java.util.regex.Pattern.compile(
                "(?<![A-Za-z0-9_.])" + java.util.regex.Pattern.quote(pkg)
                        + "(?![A-Za-z0-9_.])").matcher(text).find();
    }
    /** 在 logcat 文本里找 sinceMs 后目标包的 FATAL 段，无则 null（纯逻辑）。 */
    static String findCrashSegment(String out, String pkg, long sinceMs) {
        if (out == null) return null;
        String[] lines = out.split("\n");
        double sinceSec = sinceMs / 1000.0;
        for (int i = lines.length - 1; i >= 0; i--) {
            if (!lines[i].contains("FATAL EXCEPTION")) continue;
            double ts = -1;
            // logcat -v epoch 行首有空格：^\\s* 容忍，否则时间戳永远解析不到
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("^\\s*(\\d+\\.\\d+)\\s").matcher(lines[i]);
            if (m.find()) ts = Double.parseDouble(m.group(1));
            // 时间戳缺失或早于启动时刻：旧崩溃不冒充本次崩溃
            if (ts < 0 || ts < sinceSec) continue;
            int end = Math.min(lines.length, i + 80);
            for (int k = i + 1; k < end; k++) {
                if (lines[k].contains("FATAL EXCEPTION")) { end = k; break; }
            }
            // 包名精确匹配且只看段头几行（Process: 行），
            // 不拿段内后面别的应用/子串包名冒充
            boolean pkgMatch = pkg == null || pkg.isEmpty();
            for (int k = i; k < Math.min(end, i + 6) && !pkgMatch; k++)
                if (containsPkgToken(lines[k], pkg)) pkgMatch = true;
            if (!pkgMatch) continue;
            StringBuilder sb = new StringBuilder("\n--- 崩溃段（启动后）---\n");
            for (int k = i; k < end; k++)
                sb.append(lines[k]).append('\n');
            return sb.toString();
        }
        return null;
    }
    /**
     * logcat -t limit 窗口是否覆盖 sinceMs 之后时段（纯逻辑，桌面可测）：
     * 行数未满窗口 => 覆盖；窗口满且最早一行 epoch 时间戳晚于 since
     * => 崩溃段可能已被刷出窗口，不覆盖（没找到不当无崩溃）；
     * 时间戳解析不到时保守判不覆盖。
     */
    static boolean logcatWindowCovers(String out, long sinceMs, int limit) {
        if (out == null || out.isEmpty()) return false;
        int lines = 0;
        for (int i = 0; i < out.length(); i++)
            if (out.charAt(i) == '\n') lines++;
        if (lines < limit) return true;
        // 同上行首空格；MULTILINE 让 ^ 对每行生效（首行可能是分隔行）
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^\\s*(\\d+\\.\\d+)\\s",
                        java.util.regex.Pattern.MULTILINE).matcher(out);
        if (!m.find()) return false;
        double firstSec = Double.parseDouble(m.group(1));
        return firstSec * 1000.0 <= sinceMs;
    }
}
