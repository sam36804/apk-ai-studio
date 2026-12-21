package com.lvmancang.apkaistudio;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * v2.7.2 第2步桌面测试：直接测生产纯逻辑类
 * （MainActivity.CallGate/WsLocks/UnconfirmedKills、Snapshot.ActiveRegistry
 * 与 Snapshot.clean/cleanLimits 多 protect），不是复制一份逻辑。
 * Android 专有部分（su 杀树、WebView 回调）桌面验不了，见 V272_PROGRESS.md。
 */
public class Step2JavaTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body b) {
        try { b.run(); pass++; System.out.println("PASS [step2-java] " + name); }
        catch (Throwable e) {
            fail++;
            System.out.println("FAIL [step2-java] " + name + " :: " + e);
        }
    }
    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }
    static FutureTask<Void> dummyTask() {
        return new FutureTask<Void>(new Runnable() { public void run() {} }, null);
    }

    public static void main(String[] args) throws Exception {
        test("cancelCall 排队窗口：取消认领后任务不复活（确定性）", () -> {
            MainActivity.CallGate g = new MainActivity.CallGate();
            assertTrue(g.register("a", "agent", dummyTask()), "register");
            MainActivity.CallGate.CancelResult cr = g.cancel("a");
            assertTrue(cr.outcome == MainActivity.CallGate.CANCEL_QUEUED_CLAIMED,
                    "应排队认领, outcome=" + cr.outcome);
            assertTrue(!g.tryStart("a"), "取消后 tryStart 必须失败（不复活）");
            assertTrue(!g.claimFinish("a"), "已认领终结不能再回调一次");
            assertTrue(g.size() == 0, "状态泄漏 size=" + g.size());
            assertTrue(g.cancel("a").outcome
                    == MainActivity.CallGate.CANCEL_NOT_FOUND, "重复取消应 NOT_FOUND");
        });
        test("cancelCall 运行中：标记 cancelled，Runnable 自己终结只回调一次", () -> {
            MainActivity.CallGate g = new MainActivity.CallGate();
            g.register("a", "agent", dummyTask());
            assertTrue(g.tryStart("a"), "tryStart");
            MainActivity.CallGate.CancelResult cr = g.cancel("a");
            assertTrue(cr.outcome == MainActivity.CallGate.CANCEL_RUNNING, "应 RUNNING");
            assertTrue(g.isCancelled("a"), "cancelled 标记缺失");
            assertTrue(g.claimFinish("a"), "Runnable 终结应成功");
            assertTrue(!g.claimFinish("a"), "二次终结必须失败");
            assertTrue(g.size() == 0 && !g.isCancelled("a"), "泄漏");
        });
        test("压力：cancel 与启动竞态 200 次，执行与取消认领恰一、无泄漏", () -> {
            for (int i = 0; i < 200; i++) {
                final MainActivity.CallGate g = new MainActivity.CallGate();
                final String id = "c" + i;
                g.register(id, "agent", dummyTask());
                final AtomicBoolean executed = new AtomicBoolean(false);
                final AtomicInteger outcome = new AtomicInteger(-1);
                Thread starter = new Thread(() -> {
                    if (g.tryStart(id)) {
                        executed.set(true);
                        g.claimFinish(id);
                    }
                });
                Thread canceller = new Thread(() -> outcome.set(g.cancel(id).outcome));
                if (i % 2 == 0) { starter.start(); canceller.start(); }
                else { canceller.start(); starter.start(); }
                starter.join(); canceller.join();
                boolean claimed = outcome.get()
                        == MainActivity.CallGate.CANCEL_QUEUED_CLAIMED;
                assertTrue(executed.get() != claimed,
                        "第" + i + "次 executed=" + executed.get()
                                + " claimed=" + claimed + "（双并发或双终结）");
                assertTrue(g.size() == 0, "第" + i + "次泄漏 size=" + g.size());
            }
        });
        test("active owner/代次：旧不覆盖新、收尾按 id+owner 清不误清", () -> {
            Snapshot.ActiveRegistry r = new Snapshot.ActiveRegistry();
            long t1 = r.beginTicket();
            assertTrue(r.set("/ws/a", "snap1", "r1_100", t1), "set r1");
            long gen1 = r.current().gen;
            assertTrue(!r.clearIf("/ws/a", "snap1", "r9_999"), "错 owner 不应清");
            assertTrue(!r.clearIf("/ws/a", "snapX", "r1_100"), "错 id 不应清");
            assertTrue(!r.clearIf("/ws/b", "snap1", "r1_100"), "错 ws 不应清");
            long t2 = r.beginTicket();
            assertTrue(r.set("/ws/a", "snap2", "r2_200", t2), "set r2");
            assertTrue(r.current().gen > gen1, "代次应递增");
            assertTrue(!r.set("/ws/a", "snap1", "r1_100", t1),
                    "迟到旧 begin（票据更小）不得覆盖新 active");
            assertTrue("snap2".equals(r.current().id), "active 被旧任务污染");
            assertTrue(!r.clearIf("/ws/a", "snap1", "r1_100"), "旧收尾不误清新 active");
            assertTrue(!r.clearIfTicketNotNewer(t1), "旧 begin 失败不误清新 active");
            assertTrue(r.clearIf("/ws/a", "snap2", "r2_200"), "按 id+owner 清应成功");
            assertTrue(r.current().isEmpty(), "active 泄漏");
            // shell 捕获代次
            r.set("/ws/a", "snap3", "r3_300");
            long gen3 = r.current().gen;
            assertTrue(r.markShellCaptured(gen3), "markShell");
            assertTrue(r.isShellCaptured(gen3), "isShell");
            r.set("/ws/a", "snap4", "r4_400");
            assertTrue(!r.isShellCaptured(gen3), "换代后旧 shell 捕获不应算数");
            assertTrue(!r.markShellCaptured(gen3), "旧代次登记应拒绝");
            // 改名/删工作区
            assertTrue(r.renameWs("/ws/a", "/ws/a2"), "renameWs");
            assertTrue("/ws/a2".equals(r.current().ws)
                    && "snap4".equals(r.current().id), "改名后 id 应保留");
            assertTrue(r.clearIfWs("/ws/a2"), "clearIfWs");
            assertTrue(r.current().isEmpty(), "active 泄漏2");
        });
        test("压力50次：快照登记→停止清→新登记，active 无泄漏代次单调", () -> {
            Snapshot.ActiveRegistry r = new Snapshot.ActiveRegistry();
            long lastGen = 0;
            for (int i = 1; i <= 50; i++) {
                String owner = "r" + i + "_" + (1000 + i);
                long ticket = r.beginTicket();
                assertTrue(r.set("/ws/a", "snap" + i, owner, ticket), "set " + i);
                assertTrue(r.current().gen > lastGen, "代次不单调 " + i);
                lastGen = r.current().gen;
                // 旧 owner 迟到覆盖/清除都应失败
                if (i > 1) {
                    assertTrue(!r.set("/ws/a", "snap" + (i - 1),
                            "r" + (i - 1) + "_x", ticket - 1), "旧覆盖 " + i);
                    assertTrue(!r.clearIf("/ws/a", "snap" + (i - 1),
                            "r" + (i - 1) + "_x"), "旧误清 " + i);
                }
                assertTrue(r.clearIf("/ws/a", "snap" + i, owner), "clear " + i);
                assertTrue(r.current().isEmpty(), "泄漏 " + i);
            }
        });
        test("并发解包锁：旧解包取消退出后新解包才落盘，最终=最后选择", () -> {
            final MainActivity.WsLocks locks = new MainActivity.WsLocks();
            final List<String> landed = new ArrayList<String>();
            final AtomicBoolean aExited = new AtomicBoolean(false);
            Thread a = new Thread(() -> {
                java.util.concurrent.locks.ReentrantLock lock =
                        locks.lockFor("/ws/pkg");
                lock.lock();
                try {
                    for (int i = 0; i < 100; i++) {
                        if (Thread.currentThread().isInterrupted()) break;
                        synchronized (landed) { landed.add("A" + i); }
                        Thread.sleep(5);
                    }
                } catch (InterruptedException e) { /* 取消 */ }
                finally { aExited.set(true); lock.unlock(); }
            });
            a.start();
            Thread.sleep(30);
            final AtomicBoolean bSawAExited = new AtomicBoolean(false);
            Thread b = new Thread(() -> {
                java.util.concurrent.locks.ReentrantLock lock =
                        locks.lockFor("/ws/pkg");
                try {
                    lock.lockInterruptibly();
                    try {
                        bSawAExited.set(aExited.get());
                        synchronized (landed) {
                            landed.clear(); landed.add("B-final");
                        }
                    } finally { lock.unlock(); }
                } catch (InterruptedException e) { /* 等待中取消 */ }
            });
            b.start();
            Thread.sleep(30);
            a.interrupt(); // 取消旧解包
            a.join(3000); b.join(3000);
            assertTrue(bSawAExited.get(), "新解包在旧解包退出前就进场");
            synchronized (landed) {
                assertTrue(landed.equals(Arrays.asList("B-final")),
                        "最终内容不是最后选择: " + landed);
            }
            // 等待锁中被取消：不落盘
            java.util.concurrent.locks.ReentrantLock lock =
                    locks.lockFor("/ws/pkg2");
            lock.lock();
            final AtomicBoolean waiterLanded = new AtomicBoolean(false);
            Thread w = new Thread(() -> {
                try {
                    locks.lockFor("/ws/pkg2").lockInterruptibly();
                    waiterLanded.set(true);
                    locks.lockFor("/ws/pkg2").unlock();
                } catch (InterruptedException e) { /* 取消 */ }
            });
            w.start(); Thread.sleep(30); w.interrupt(); w.join(3000);
            lock.unlock();
            assertTrue(!waiterLanded.get(), "等待中取消的解包不应落盘");
        });
        test("未确认杀登记：pid 复用 token 不符按已死剔除，存活保留", () -> {
            MainActivity.UnconfirmedKills u = new MainActivity.UnconfirmedKills();
            Map<Integer, Long> m = new HashMap<Integer, Long>();
            m.put(111, 1000L); m.put(222, 2000L); m.put(333, 3000L);
            u.addAll(m);
            List<Integer> alive = u.pruneAndList((pid, token) ->
                    pid == 111 || (pid == 222 && token == 9999L));
            assertTrue(alive.equals(Arrays.asList(111)),
                    "应只剩 111（222 token 不符=pid 复用，333 已死）: " + alive);
            assertTrue(u.size() == 1, "登记表未剔除");
            List<Integer> none = u.pruneAndList((pid, token) -> false);
            assertTrue(none.isEmpty() && u.size() == 0, "全灭后应为空");
        });
        test("Snapshot clean/cleanLimits 多 protect：新快照+active 都不删", () -> {
            File ws = Files.createTempDirectory("snap-step2").toFile();
            try {
                Files.write(new File(ws, "a.txt").toPath(),
                        "hello".getBytes("UTF-8"));
                String id1 = Snapshot.begin(ws, "one");
                Thread.sleep(5);
                String id2 = Snapshot.begin(ws, "two");
                Thread.sleep(5);
                String id3 = Snapshot.begin(ws, "three");
                Set<String> protect = new HashSet<String>(
                        Arrays.asList(id1, id2));
                String r = Snapshot.clean(ws, 0, protect);
                File root = new File(ws, ".snapshots");
                assertTrue(new File(root, id1).isDirectory(), "protect id1 被删 " + r);
                assertTrue(new File(root, id2).isDirectory(), "protect id2 被删 " + r);
                assertTrue(!new File(root, id3).exists(), "非 protect id3 应删 " + r);
                String r2 = Snapshot.cleanLimits(ws, 0, 0, 0, protect);
                assertTrue(new File(root, id1).isDirectory()
                        && new File(root, id2).isDirectory(),
                        "cleanLimits protect 被删 " + r2);
            } finally {
                deleteTree(ws);
            }
        });
        System.out.println("----");
        System.out.println("step2-java: " + pass + " pass / " + fail + " fail");
        if (fail > 0) System.exit(1);
    }
    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
