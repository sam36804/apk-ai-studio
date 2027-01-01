package com.lvmancang.apkaistudio;

import com.lvmancang.apkaistudio.TaskRules.Action;
import com.lvmancang.apkaistudio.TaskRules.Status;

/** v9.0.14 状态语义：终态、迁移、旧数据迁移、工具档位、事务台账孤儿。 */
public class V9014StateTest {
    static int pass;
    static void ok(boolean c, String m) {
        if (!c) throw new AssertionError(m);
        pass++;
        System.out.println("PASS [v9014] " + m);
    }
    public static void main(String[] a) {
        // SUCCEEDED 不再是任何状态的迁移目标
        for (Status f : Status.values())
            if (f != Status.SUCCEEDED)
                ok(!TaskRules.canMove(f, Status.SUCCEEDED) || f == Status.SUCCEEDED,
                        f + " 不迁 SUCCEEDED");
        ok(TaskRules.canMove(Status.RUNNING, Status.VERIFYING), "RUNNING->VERIFYING");
        ok(TaskRules.canMove(Status.VERIFYING, Status.VERIFIED), "VERIFYING->VERIFIED");
        ok(!TaskRules.canMove(Status.RUNNING, Status.VERIFIED), "RUNNING 不直达 VERIFIED");
        ok(!TaskRules.canMove(Status.PARTIAL, Status.VERIFIED), "PARTIAL 不直达 VERIFIED");
        ok(TaskRules.canMove(Status.PARTIAL, Status.RECOVERING), "PARTIAL 用户继续");
        ok(TaskRules.canMove(Status.NEEDS_RECOVERY, Status.RECOVERING), "NEEDS_RECOVERY 用户继续");
        ok(!TaskRules.canMove(Status.VERIFIED, Status.RECOVERING), "VERIFIED 不可逆");
        ok(!TaskRules.canMove(Status.CANCELLED, Status.RECOVERING), "CANCELLED 不可逆");
        ok(TaskRules.canMove(Status.SUCCEEDED, Status.UNVERIFIED), "旧 SUCCEEDED 只迁 UNVERIFIED");
        ok(TaskRules.isActive(Status.VERIFYING), "VERIFYING 算被打断");
        ok(TaskRules.isTerminal(Status.PARTIAL) && TaskRules.isTerminal(Status.UNVERIFIED)
                && TaskRules.isTerminal(Status.NEEDS_RECOVERY)
                && !TaskRules.isTerminal(Status.VERIFYING), "终态集");
        // 旧/未知迁移
        ok(TaskRules.migrate("SUCCEEDED") == Status.UNVERIFIED, "migrate SUCCEEDED");
        ok(TaskRules.migrate("done") == Status.UNVERIFIED, "migrate done");
        ok(TaskRules.migrate("BOGUS") == Status.NEEDS_RECOVERY, "migrate 未知");
        ok(TaskRules.migrate(null) == Status.NEEDS_RECOVERY, "migrate null");
        ok(TaskRules.migrate("VERIFIED") == Status.VERIFIED, "migrate VERIFIED");
        // 工具档位
        ok("VERIFIED".equals(TaskRules.toolStateOf("verified", false, true)), "tier verified");
        ok("PARTIAL".equals(TaskRules.toolStateOf("partial", true, true)), "tier partial");
        ok("UNVERIFIED".equals(TaskRules.toolStateOf("", true, false)), "布尔 true 只降 UNVERIFIED");
        ok("FAILED".equals(TaskRules.toolStateOf("", false, false)), "布尔 false FAILED");
        ok("UNVERIFIED".equals(TaskRules.toolStateOf("bogus", true, true)), "未知档位 UNVERIFIED");
        // 恢复判定按工具状态
        ok(TaskRules.decideByState("PARTIAL", false, "a", "b", "b") == Action.VERIFY,
                "partial 不 REUSE");
        ok(TaskRules.decideByState("UNVERIFIED", false, "a", "b", "b") == Action.VERIFY,
                "unverified 不 REUSE");
        ok(TaskRules.decideByState("BOGUS", false, "a", "b", "b") == Action.VERIFY,
                "未知工具状态不 REUSE");
        ok(TaskRules.decideByState("VERIFIED", false, "a", "b", "b") == Action.REUSE,
                "verified 指纹一致 REUSE");
        ok(TaskRules.decideByState("VERIFIED", false, "a", "b", "c") == Action.VERIFY,
                "verified 指纹不一致 VERIFY");
        // 事务层
        ok(WorkspaceMutation.canTxMove("PREPARED", "NEEDS_RECOVERY"), "tx PREPARED->NEEDS_RECOVERY");
        ok(WorkspaceMutation.canTxMove("NEEDS_RECOVERY", "ROLLED_BACK"), "tx NEEDS_RECOVERY->ROLLED_BACK");
        ok(!WorkspaceMutation.canTxMove("FAILED", "COMMITTED"), "tx FAILED 终态");
        ok(!WorkspaceMutation.canTxMove("BOGUS", "COMMITTED"), "tx 未知拒绝");
        String ledger =
                WorkspaceMutation.ledgerLine("tx1", "o", "/ws", "write_file", "/ws/a", "h0", "", 1, "PREPARED", "")
              + WorkspaceMutation.ledgerLine("tx1", "o", "/ws", "write_file", "/ws/a", "h0", "h1", 2, "COMMITTED", "")
              + WorkspaceMutation.ledgerLine("tx2", "o", "/ws", "write_file", "/ws/b", "h0", "", 3, "PREPARED", "")
              + "截断尾行\t只有两列\n"
              + WorkspaceMutation.ledgerLine("tx3", "o", "/ws", "delete", "/ws/c", "h0", "", 4, "PREPARED", "")
              + WorkspaceMutation.ledgerLine("tx3", "o", "/ws", "delete", "/ws/c", "h0", "", 5, "NEEDS_RECOVERY", "x");
        java.util.List<String[]> orphans = WorkspaceMutation.orphanPrepared(ledger);
        ok(orphans.size() == 1 && "/ws/b".equals(orphans.get(0)[4]), "孤儿 PREPARED 识别+截断容忍");
        ok(WorkspaceMutation.orphanPrepared("").isEmpty(), "空台账无孤儿");
        ok(WorkspaceMutation.ledgerLine("t", "o", "/ws", "op", "/p", "", "", 1, "BOGUS", "")
                .contains("\tNEEDS_RECOVERY\t"), "未知事务状态落 NEEDS_RECOVERY");
        System.out.println("V9014_JAVA_PASS " + pass);
    }
}
