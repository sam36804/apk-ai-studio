package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** 长任务的状态迁移与恢复判定。纯逻辑，不依赖 Android。 */
final class TaskRules {
    /* 9.0.14 终态语义统一（与 JS v9014 同表）：VERIFIED 须证据 PASS；
     * PARTIAL/UNVERIFIED/NEEDS_RECOVERY 独立终态；SUCCEEDED 仅旧数据迁移识别，
     * 不再作为新终态（只许迁 UNVERIFIED）。 */
    enum Status { DRAFT, PLANNED, RUNNING, WAITING_MODEL, WAITING_TOOL, PAUSED,
        RECOVERING, VERIFYING, VERIFIED, PARTIAL, UNVERIFIED, NEEDS_RECOVERY,
        SUCCEEDED, FAILED, CANCELLED }

    /** 恢复时对一次工具调用的处理。 */
    enum Action { REUSE, RERUN, VERIFY }

    static final String ABSENT = "absent";
    private static final Map<Status, Set<Status>> NEXT =
            new EnumMap<Status, Set<Status>>(Status.class);

    static {
        Status[] stop = {Status.PAUSED, Status.FAILED, Status.CANCELLED};
        Status[] settle = {Status.VERIFYING, Status.PARTIAL, Status.UNVERIFIED,
                Status.NEEDS_RECOVERY};
        put(Status.DRAFT, stop, Status.PLANNED, Status.RUNNING, Status.NEEDS_RECOVERY);
        put(Status.PLANNED, stop, Status.RUNNING, Status.NEEDS_RECOVERY);
        put(Status.RUNNING, stop, Status.WAITING_MODEL, Status.WAITING_TOOL,
                Status.RECOVERING, settle);
        put(Status.WAITING_MODEL, stop, Status.RUNNING, Status.WAITING_TOOL,
                Status.RECOVERING, settle);
        put(Status.WAITING_TOOL, stop, Status.RUNNING, Status.WAITING_MODEL,
                Status.RECOVERING, settle);
        put(Status.PAUSED, new Status[]{Status.FAILED, Status.CANCELLED},
                Status.RECOVERING, Status.RUNNING, settle);
        put(Status.RECOVERING, stop, Status.RUNNING, Status.WAITING_MODEL,
                Status.WAITING_TOOL, settle);
        put(Status.VERIFYING, new Status[]{Status.PAUSED, Status.CANCELLED},
                Status.VERIFIED, Status.PARTIAL, Status.UNVERIFIED, Status.FAILED,
                Status.NEEDS_RECOVERY, Status.RUNNING);
        // PARTIAL/UNVERIFIED/FAILED/NEEDS_RECOVERY 只有用户主动继续才回恢复；
        // VERIFIED/CANCELLED 终态不可逆；旧 SUCCEEDED 只迁 UNVERIFIED
        put(Status.PARTIAL, new Status[0], Status.RECOVERING, Status.CANCELLED);
        put(Status.UNVERIFIED, new Status[0], Status.RECOVERING, Status.CANCELLED);
        put(Status.FAILED, new Status[0], Status.RECOVERING, Status.CANCELLED);
        put(Status.NEEDS_RECOVERY, new Status[0], Status.RECOVERING, Status.CANCELLED);
        put(Status.VERIFIED, new Status[0]);
        put(Status.CANCELLED, new Status[0]);
        put(Status.SUCCEEDED, new Status[0], Status.UNVERIFIED);
    }

    private TaskRules() {}

    private static void put(Status from, Status[] stop, Object... to) {
        Set<Status> s = EnumSet.noneOf(Status.class);
        s.addAll(Arrays.asList(stop));
        for (Object o : to) {
            if (o instanceof Status[]) s.addAll(Arrays.asList((Status[]) o));
            else s.add((Status) o);
        }
        NEXT.put(from, s);
    }

    static boolean canMove(Status from, Status to) {
        return from == to || NEXT.get(from).contains(to);
    }

    /** 进程消失时仍处于这些状态，说明任务被打断。 */
    static boolean isActive(Status s) {
        return s == Status.RUNNING || s == Status.WAITING_MODEL
                || s == Status.WAITING_TOOL || s == Status.RECOVERING
                || s == Status.VERIFYING;
    }

    static boolean isTerminal(Status s) {
        return s == Status.VERIFIED || s == Status.PARTIAL || s == Status.UNVERIFIED
                || s == Status.FAILED || s == Status.NEEDS_RECOVERY
                || s == Status.CANCELLED;
    }

    /** 旧/未知状态迁移：未知 -> NEEDS_RECOVERY，旧 SUCCEEDED -> UNVERIFIED，
     * 中间态重启 -> RECOVERING（由 interrupted 落库），绝不默认 VERIFIED。 */
    static Status migrate(String raw) {
        if (raw == null) return Status.NEEDS_RECOVERY;
        try {
            Status s = Status.valueOf(raw);
            if (s == Status.SUCCEEDED) return Status.UNVERIFIED;
            return s;
        } catch (IllegalArgumentException e) {
            if ("done".equals(raw)) return Status.UNVERIFIED;
            if ("failed".equals(raw)) return Status.FAILED;
            return Status.NEEDS_RECOVERY;
        }
    }

    static Status parseOrNull(String raw) {
        try { return Status.valueOf(raw); }
        catch (Exception e) { return null; }
    }

    /** 工具档位 -> 工具调用状态；布尔 true 不是证明，只降 UNVERIFIED。 */
    static String toolStateOf(String tier, boolean legacyOk, boolean hasTier) {
        if (!hasTier) return legacyOk ? "UNVERIFIED" : "FAILED";
        if ("verified".equals(tier)) return "VERIFIED";
        if ("partial".equals(tier)) return "PARTIAL";
        if ("unverified".equals(tier)) return "UNVERIFIED";
        if ("failed".equals(tier)) return "FAILED";
        return "UNVERIFIED";
    }

    /** 恢复判定按工具状态：partial/unverified/未知已结束调用不 REUSE，先 VERIFY；
     * verified/旧 SUCCEEDED 才走指纹 REUSE 逻辑；failed 预期清空。 */
    static Action decideByState(String toolStatus, boolean readOnly, String before,
                                String expected, String now) {
        if ("RUNNING".equals(toolStatus))
            return decide(false, readOnly, before, expected, now);
        if ("VERIFIED".equals(toolStatus) || "SUCCEEDED".equals(toolStatus))
            return decide(true, readOnly, before, expected, now);
        if ("FAILED".equals(toolStatus))
            return decide(true, readOnly, before, "", now);
        return Action.VERIFY;
    }

    /**
     * 判定中断的工具调用。before/expected/now 为目标文件指纹，未知传空串。
     * 只凭证据下结论：指纹等于预期才算已生效，等于执行前才算未执行。
     */
    static Action decide(boolean finished, boolean readOnly, String before,
                         String expected, String now) {
        if (finished)
            return expected.isEmpty() || expected.equals(now)
                    ? Action.REUSE : Action.VERIFY;
        if (readOnly) return Action.RERUN;
        if (now.isEmpty()) return Action.VERIFY;
        if (!expected.isEmpty() && expected.equals(now)) return Action.REUSE;
        if (!before.isEmpty() && before.equals(now)) return Action.RERUN;
        return Action.VERIFY;
    }

    static String sha256(byte[] data) {
        MessageDigest d = digest();
        d.update(data);
        return hex(d.digest());
    }

    /** 普通文件返回 SHA-256，不存在返回 absent，目录等返回空串（无法判定）。 */
    static String fingerprint(File f) throws IOException {
        if (!f.exists()) return ABSENT;
        if (!f.isFile()) return "";
        MessageDigest d = digest();
        InputStream in = new FileInputStream(f);
        try {
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) d.update(b, 0, n);
        } finally {
            in.close();
        }
        return hex(d.digest());
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(String.format("%02x", x & 0xff));
        return s.toString();
    }
}
