package com.lvmancang.apkaistudio;

import com.lvmancang.apkaistudio.TaskRules.Action;
import com.lvmancang.apkaistudio.TaskRules.Status;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** v7.8.0：任务状态迁移全表与中断工具调用的恢复判定。 */
public class V780TaskRulesTest {
    interface Body { void run() throws Exception; }
    static int pass, fail;

    static void test(String name, Body b) {
        try {
            b.run();
            pass++;
            System.out.println("PASS [v780-rules] " + name);
        } catch (Throwable e) {
            fail++;
            System.out.println("FAIL [v780-rules] " + name + " :: " + e);
        }
    }

    static void eq(Object want, Object got) {
        if (!want.equals(got)) throw new AssertionError("期望 " + want + "，实际 " + got);
    }

    public static void main(String[] a) throws Exception {
        final Map<Status, List<Status>> want = new HashMap<Status, List<Status>>();
        // 9.0.14 终态语义：VERIFYING 定稿 VERIFIED/PARTIAL/UNVERIFIED/NEEDS_RECOVERY，
        // SUCCEEDED 仅旧迁移，VERIFIED/CANCELLED 不可逆
        want.put(Status.DRAFT, Arrays.asList(Status.PLANNED, Status.RUNNING, Status.PAUSED, Status.FAILED, Status.CANCELLED, Status.NEEDS_RECOVERY));
        want.put(Status.PLANNED, Arrays.asList(Status.RUNNING, Status.PAUSED, Status.FAILED, Status.CANCELLED, Status.NEEDS_RECOVERY));
        want.put(Status.RUNNING, Arrays.asList(Status.WAITING_MODEL, Status.WAITING_TOOL, Status.RECOVERING, Status.VERIFYING, Status.PARTIAL, Status.UNVERIFIED, Status.NEEDS_RECOVERY, Status.PAUSED, Status.FAILED, Status.CANCELLED));
        want.put(Status.WAITING_MODEL, Arrays.asList(Status.RUNNING, Status.WAITING_TOOL, Status.RECOVERING, Status.VERIFYING, Status.PARTIAL, Status.UNVERIFIED, Status.NEEDS_RECOVERY, Status.PAUSED, Status.FAILED, Status.CANCELLED));
        want.put(Status.WAITING_TOOL, Arrays.asList(Status.RUNNING, Status.WAITING_MODEL, Status.RECOVERING, Status.VERIFYING, Status.PARTIAL, Status.UNVERIFIED, Status.NEEDS_RECOVERY, Status.PAUSED, Status.FAILED, Status.CANCELLED));
        want.put(Status.PAUSED, Arrays.asList(Status.RECOVERING, Status.RUNNING, Status.VERIFYING, Status.PARTIAL, Status.UNVERIFIED, Status.NEEDS_RECOVERY, Status.FAILED, Status.CANCELLED));
        want.put(Status.RECOVERING, Arrays.asList(Status.RUNNING, Status.WAITING_MODEL, Status.WAITING_TOOL, Status.VERIFYING, Status.PARTIAL, Status.UNVERIFIED, Status.NEEDS_RECOVERY, Status.PAUSED, Status.FAILED, Status.CANCELLED));
        want.put(Status.VERIFYING, Arrays.asList(Status.VERIFIED, Status.PARTIAL, Status.UNVERIFIED, Status.FAILED, Status.NEEDS_RECOVERY, Status.RUNNING, Status.PAUSED, Status.CANCELLED));
        want.put(Status.VERIFIED, Arrays.<Status>asList());
        want.put(Status.PARTIAL, Arrays.asList(Status.RECOVERING, Status.CANCELLED));
        want.put(Status.UNVERIFIED, Arrays.asList(Status.RECOVERING, Status.CANCELLED));
        want.put(Status.NEEDS_RECOVERY, Arrays.asList(Status.RECOVERING, Status.CANCELLED));
        want.put(Status.FAILED, Arrays.asList(Status.RECOVERING, Status.CANCELLED));
        want.put(Status.CANCELLED, Arrays.<Status>asList());
        want.put(Status.SUCCEEDED, Arrays.asList(Status.UNVERIFIED));
        test("状态迁移全表：每一对都与预期一致", () -> {
            for (Status f : Status.values())
                for (Status t : Status.values())
                    if (TaskRules.canMove(f, t) != (f == t || want.get(f).contains(t)))
                        throw new AssertionError(f + " -> " + t);
        });
        test("只有执行中的状态算被打断", () -> {
            for (Status s : Status.values())
                eq(Arrays.asList(Status.RUNNING, Status.WAITING_MODEL, Status.WAITING_TOOL, Status.RECOVERING, Status.VERIFYING).contains(s), TaskRules.isActive(s));
        });
        test("已完成：产物一致才复用，被改动过要核查", () -> {
            eq(Action.REUSE, TaskRules.decide(true, false, "a", "b", "b"));
            eq(Action.VERIFY, TaskRules.decide(true, false, "a", "b", "c"));
            eq(Action.REUSE, TaskRules.decide(true, false, "", "", ""));
        });
        test("中断的写操作：按文件指纹判定，没有证据就核查", () -> {
            eq(Action.REUSE, TaskRules.decide(false, false, "a", "b", "b"));
            eq(Action.RERUN, TaskRules.decide(false, false, "a", "b", "a"));
            eq(Action.VERIFY, TaskRules.decide(false, false, "a", "b", "c"));
            eq(Action.VERIFY, TaskRules.decide(false, false, "", "", ""));
        });
        test("中断的只读操作可以重跑", () -> eq(Action.RERUN, TaskRules.decide(false, true, "", "", "")));
        test("文件指纹：内容、不存在、目录三种情况分开", () -> {
            File d = Files.createTempDirectory("v780").toFile(), f = new File(d, "x");
            eq(TaskRules.ABSENT, TaskRules.fingerprint(f));
            Files.write(f.toPath(), "abc".getBytes("UTF-8"));
            eq("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", TaskRules.fingerprint(f));
            eq(TaskRules.sha256("abc".getBytes("UTF-8")), TaskRules.fingerprint(f));
            eq("", TaskRules.fingerprint(d));
            f.delete();
            d.delete();
        });
        System.out.println("V780RULES " + pass + " PASS " + fail + " FAIL");
        System.exit(fail == 0 ? 0 : 1);
    }
}
