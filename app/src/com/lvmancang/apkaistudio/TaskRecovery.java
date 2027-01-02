package com.lvmancang.apkaistudio;

/** 9.1.8 恢复三分类与检查点/日志上限。纯逻辑，TaskStore 生产调用；
 * 与 JS v916RecoveryClass 同口径。未知副作用绝不默认安全恢复。 */
final class TaskRecovery {
    static final String VERSION = "10.0.0";
    static final int CHECKPOINT_SCHEMA = 3;
    static final int CHECKPOINT_MAX_BYTES = 8 * 1024 * 1024;
    static final int JOURNAL_MAX_ROWS = 2000;

    enum Classification { SAFE_RESUME, NEEDS_CONFIRMATION, UNRECOVERABLE }

    static final class Decision {
        final Classification classification;
        final boolean resumable;
        final String reason;
        Decision(Classification c, boolean r, String reason) {
            classification = c; resumable = r; this.reason = reason;
        }
    }

    private TaskRecovery() {}

    static Decision classify(String status, int unknownOps,
                             boolean workspaceExists, boolean checkpointValid) {
        if ("CANCELLED".equals(status))
            return new Decision(Classification.UNRECOVERABLE, false,
                    "任务已取消，不能恢复");
        if ("VERIFIED".equals(status))
            return new Decision(Classification.UNRECOVERABLE, false,
                    "任务已验证完成，无需恢复");
        if (!checkpointValid)
            return new Decision(Classification.UNRECOVERABLE, false,
                    "检查点损坏或版本不兼容，不能按旧口径恢复");
        if (!workspaceExists)
            return new Decision(Classification.NEEDS_CONFIRMATION, true,
                    "原工作区不存在或不可用，先确认/切回工作区");
        if (unknownOps > 0)
            return new Decision(Classification.NEEDS_CONFIRMATION, true,
                    "有 " + unknownOps + " 个非幂等操作结果未知，先核查实际状态，不直接重放");
        return new Decision(Classification.SAFE_RESUME, true,
                "无未知副作用，可从检查点安全恢复");
    }

    static boolean checkpointSchemaOk(int schema) {
        return schema >= 1 && schema <= CHECKPOINT_SCHEMA;
    }

    static boolean checkpointSizeOk(int bytes) {
        return bytes > 0 && bytes <= CHECKPOINT_MAX_BYTES;
    }

    static String stepId(String taskId, int step) {
        return (taskId == null || taskId.isEmpty() ? "task" : taskId)
                + ":step-" + Math.max(0, step);
    }
}
