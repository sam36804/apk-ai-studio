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
    enum Status { DRAFT, PLANNED, RUNNING, WAITING_MODEL, WAITING_TOOL, PAUSED,
        RECOVERING, SUCCEEDED, FAILED, CANCELLED }

    /** 恢复时对一次工具调用的处理。 */
    enum Action { REUSE, RERUN, VERIFY }

    static final String ABSENT = "absent";
    private static final Map<Status, Set<Status>> NEXT =
            new EnumMap<Status, Set<Status>>(Status.class);

    static {
        Status[] stop = {Status.PAUSED, Status.FAILED, Status.CANCELLED};
        put(Status.DRAFT, stop, Status.PLANNED, Status.RUNNING);
        put(Status.PLANNED, stop, Status.RUNNING);
        put(Status.RUNNING, stop, Status.WAITING_MODEL, Status.WAITING_TOOL,
                Status.RECOVERING, Status.SUCCEEDED);
        put(Status.WAITING_MODEL, stop, Status.RUNNING, Status.WAITING_TOOL,
                Status.RECOVERING, Status.SUCCEEDED);
        put(Status.WAITING_TOOL, stop, Status.RUNNING, Status.WAITING_MODEL,
                Status.RECOVERING);
        put(Status.PAUSED, new Status[]{Status.FAILED, Status.CANCELLED},
                Status.RECOVERING, Status.RUNNING);
        put(Status.RECOVERING, stop, Status.RUNNING, Status.WAITING_MODEL,
                Status.WAITING_TOOL);
        // 失败或取消后只有用户主动继续才会回到恢复
        put(Status.FAILED, new Status[0], Status.RECOVERING);
        put(Status.CANCELLED, new Status[0], Status.RECOVERING);
        put(Status.SUCCEEDED, new Status[0]);
    }

    private TaskRules() {}

    private static void put(Status from, Status[] stop, Status... to) {
        Set<Status> s = EnumSet.noneOf(Status.class);
        s.addAll(Arrays.asList(stop));
        s.addAll(Arrays.asList(to));
        NEXT.put(from, s);
    }

    static boolean canMove(Status from, Status to) {
        return from == to || NEXT.get(from).contains(to);
    }

    /** 进程消失时仍处于这些状态，说明任务被打断。 */
    static boolean isActive(Status s) {
        return s == Status.RUNNING || s == Status.WAITING_MODEL
                || s == Status.WAITING_TOOL || s == Status.RECOVERING;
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
