package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.zip.*;

/**
 * v9.1.3 阶段2（Java CallGate 竞态压力）+ 阶段3（数据分析回归）。
 * 无参：样本由 FIXTURE_APK/工坊 APK 派生（原包/多 dex 重复/小包），
 * 自包含可进 run_all；带 3 个 APK 路径参数：对真实样本跑同一套
 * 分析（报告记录哈希与来源）。Bridge/UI 真机不在此列（BLOCKED），
 * 这里跑 Bridge 委托的同一纯逻辑类 + 调用链静态核对。
 */
public class V912RaceAnalysisTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }
    static void test(String n, Body b) {
        try { b.run(); pass++; System.out.println("PASS [v912ra] " + n); }
        catch (Throwable e) { fail++; System.out.println("FAIL [v912ra] " + n + " :: " + e); }
    }
    static void ok(boolean c, String m) { if (!c) throw new AssertionError(m); }
    static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }
    static byte[] entry(File apk, String name) throws Exception {
        try (ZipFile z = new ZipFile(apk)) {
            ZipEntry e = z.getEntry(name);
            if (e == null) return null;
            try (InputStream in = z.getInputStream(e)) {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                return o.toByteArray();
            }
        }
    }
    static List<String> dexNames(File apk) throws Exception {
        List<String> out = new ArrayList<String>();
        try (ZipFile z = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if (n.matches("classes\\d*\\.dex")) out.add(n);
            }
        }
        Collections.sort(out);
        return out;
    }
    static File makeApk(File out, Map<String, byte[]> entries) throws Exception {
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(out))) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                z.putNextEntry(new ZipEntry(e.getKey()));
                z.write(e.getValue()); z.closeEntry();
            }
        }
        return out;
    }
    static String src(String p) throws Exception {
        return new String(Files.readAllBytes(new File(p).toPath()), "UTF-8");
    }

    public static void main(String[] args) throws Exception {
        final File tmp = Files.createTempDirectory("v912ra").toFile();
        final List<File> samples = new ArrayList<File>();
        final List<String> origins = new ArrayList<String>();
        if (args.length >= 3) {
            for (int i = 0; i < 3; i++) {
                samples.add(new File(args[i]));
                origins.add("真实本地样本 " + args[i]);
            }
        } else {
            String fx = System.getenv("FIXTURE_APK");
            File fixture = fx != null && !fx.isEmpty() ? new File(fx)
                    : new File("output/APK_AI工坊_v10.0.0.apk");
            ok(fixture.isFile(), "夹具 APK 存在 " + fixture);
            byte[] manifest = entry(fixture, "AndroidManifest.xml");
            byte[] dex = entry(fixture, "classes.dex");
            ok(manifest != null && dex != null, "夹具含 Manifest+dex");
            samples.add(fixture); origins.add("工坊夹具原包");
            Map<String, byte[]> multi = new LinkedHashMap<String, byte[]>();
            multi.put("AndroidManifest.xml", manifest);
            multi.put("classes.dex", dex);
            multi.put("classes2.dex", dex); // 同 dex 双份：重复定义夹具
            samples.add(makeApk(new File(tmp, "sample-multidex.apk"), multi));
            origins.add("合成多 dex（夹具 dex 双份，重复定义）");
            Map<String, byte[]> small = new LinkedHashMap<String, byte[]>();
            small.put("AndroidManifest.xml", manifest);
            small.put("classes.dex", dex);
            samples.add(makeApk(new File(tmp, "sample-small.apk"), small));
            origins.add("合成小包（仅 Manifest+dex）");
        }
        for (int i = 0; i < samples.size(); i++) {
            File f = samples.get(i);
            System.out.println("SAMPLE " + (i + 1) + " " + f.getName()
                    + " bytes=" + f.length() + " sha256=" + sha256(f)
                    + " dex=" + dexNames(f) + " 来源=" + origins.get(i));
        }

        // ---------- 阶段2：Java CallGate 多线程竞态 ----------
        test("CallGate 600 调用完成/取消竞态终态唯一+残留归零", () -> {
            final ProcessManager.CallGate g = new ProcessManager.CallGate();
            final int N = 600;
            final AtomicInteger terminals = new AtomicInteger();
            final ConcurrentHashMap<String, AtomicInteger> perId =
                    new ConcurrentHashMap<String, AtomicInteger>();
            ExecutorService pool = Executors.newFixedThreadPool(8);
            List<Future<?>> futs = new ArrayList<Future<?>>();
            final Random rnd = new Random(20270101L);
            for (int i = 0; i < N; i++) {
                final String id = "call-" + i;
                perId.put(id, new AtomicInteger());
                ok(g.register(id, i % 2 == 0 ? "agent" : "ui", null), "register " + id);
                ok(!g.register(id, "ui", null), "重复 id register 拒绝 " + id);
                final boolean cancelFirst = rnd.nextBoolean();
                futs.add(pool.submit(() -> {
                    if (g.tryStart(id) && g.claimFinish(id)) {
                        perId.get(id).incrementAndGet(); terminals.incrementAndGet();
                    }
                    return null;
                }));
                futs.add(pool.submit(() -> {
                    ProcessManager.CallGate.CancelResult cr = g.cancel(id);
                    if (cr.outcome == ProcessManager.CallGate.CANCEL_QUEUED_CLAIMED) {
                        perId.get(id).incrementAndGet(); terminals.incrementAndGet();
                    } else if (cr.outcome == ProcessManager.CallGate.CANCEL_RUNNING) {
                        // 运行中取消只标记，终结由执行方 claimFinish
                        if (!cancelFirst) g.isCancelled(id);
                    }
                    return null;
                }));
            }
            for (Future<?> f : futs) f.get(30, TimeUnit.SECONDS);
            pool.shutdown();
            // RUNNING 被取消者执行方已 claimFinish；个别时序下条目可能
            // 仍在（tryStart 成功但 claimFinish 前取消标记）——收尾扫一遍
            for (String id : g.allIds())
                if (g.claimFinish(id)) {
                    perId.get(id).incrementAndGet(); terminals.incrementAndGet();
                }
            for (Map.Entry<String, AtomicInteger> e : perId.entrySet())
                ok(e.getValue().get() == 1, e.getKey() + " 终态恰一次=" + e.getValue().get());
            ok(terminals.get() == N, "终态总数 " + terminals.get());
            ok(g.size() == 0 && g.allIds().isEmpty(), "CallGate 残留归零 size=" + g.size());
            ok(g.cancel("call-0").outcome
                    == ProcessManager.CallGate.CANCEL_NOT_FOUND, "终态后重复取消 NOT_FOUND");
            ok(!g.claimFinish("call-0"), "终态后重复 claimFinish 拒绝");
            System.out.println("CALLGATE calls=" + N + " terminals=" + terminals.get()
                    + " residual=" + g.size());
        });
        test("CallGate 50 次停止/重启循环+owner(kind)隔离", () -> {
            ProcessManager.CallGate g = new ProcessManager.CallGate();
            for (int cycle = 0; cycle < 50; cycle++) {
                for (int i = 0; i < 4; i++)
                    ok(g.register("c" + i, i < 2 ? "agent" : "ui", null), "cycle register");
                List<String> agent = g.idsByKind("agent");
                ok(agent.size() == 2, "kind 索引只含 agent");
                for (String id : agent) g.cancel(id); // 排队取消认领终结
                ok(g.idsByKind("ui").size() == 2, "取消 agent 不误伤 ui");
                for (String id : g.allIds()) g.claimFinish(id);
                ok(g.size() == 0, "cycle " + cycle + " 残留归零");
            }
        });

        // ---------- 阶段3：调用链静态核对 ----------
        test("分析调用链 前端注册/工具分发/Bridge dispatch/Java 实现/UI", () -> {
            String chat = src("app/web/chat.js"), core = src("app/web/core.js");
            String bridge = src("app/src/com/lvmancang/apkaistudio/Bridge.java");
            String analysis = src("app/src/com/lvmancang/apkaistudio/BridgeAnalysis.java");
            String coreJava = src("app/src/com/lvmancang/apkaistudio/BridgeCore.java");
            ok(chat.contains("name:'apk_deep_analysis'"), "工具注册 apk_deep_analysis");
            ok(chat.contains("name:'compare_apk'"), "工具注册 compare_apk");
            ok(core.contains("\"apk_deep_analysis\"") && core.contains("\"compare_apk\""),
                    "TOOL_SPECS 登记");
            ok(chat.contains("bridgeCall('deepAnalysis'"), "分发 deepAnalysis");
            ok(chat.contains("bridgeCall('compareApk'"), "分发 compareApk");
            ok(chat.contains("function stagedAnalysisUi()")
                    && chat.contains("function compareApksUi()"), "UI 入口 staged/compare");
            for (String m : new String[]{"deepAnalysis", "compareApk",
                    "manifestInfo", "dexIndex", "analyzeApk", "analyzeWorkspace"})
                ok(bridge.contains("\"" + m + "\".equals(m)"), "dispatch " + m);
            ok(analysis.contains("withHeavyLock(\"apk_deep_analysis\""), "deepAnalysis 重型锁");
            ok(analysis.contains("withHeavyLock(\"compare_apk\""), "compareApk 重型锁");
            ok(coreJava.contains("executor.execute(ft)"), "callAsync 后台线程池不阻塞 UI");
            for (String mode : new String[]{"staged", "locate", "overview",
                    "duplicates", "inheritance", "call_path", "candidates"})
                ok(analysis.contains("\"" + mode + "\""), "mode 实现 " + mode);
        });

        // ---------- 阶段3：每样本端到端 ----------
        for (int si = 0; si < samples.size(); si++) {
            final File apk = samples.get(si);
            final int idxNo = si + 1;
            test("样本" + idxNo + " Manifest/DEX索引/overview/重复/继承/调用路径/候选/locate", () -> {
                File ws = new File(tmp, "ws" + idxNo);
                ok(ws.mkdirs() || ws.isDirectory(), "ws 建目录");
                byte[] manifest = entry(apk, "AndroidManifest.xml");
                ok(manifest != null, "样本含 Manifest");
                Files.write(new File(ws, "AndroidManifest.xml").toPath(), manifest);
                List<String> dexes = dexNames(apk);
                ok(!dexes.isEmpty(), "样本含 dex");
                for (String d : dexes)
                    Files.write(new File(ws, d).toPath(), entry(apk, d));
                Files.write(new File(ws, ".opened").toPath(),
                        apk.getAbsolutePath().getBytes("UTF-8"));

                Axml.Info info = Axml.parse(manifest);
                ok(info.pkg != null && !info.pkg.isEmpty(), "Manifest pkg=" + info.pkg);
                ok(info.permissions != null && info.components != null,
                        "Manifest 权限/组件结构完整 perms=" + info.permissions.size()
                        + " comps=" + info.components.size());

                List<File> dexFiles = WorkspaceController.wsDexFiles(ws.getPath());
                ok(dexFiles.size() == dexes.size(), "ws dex 文件数 " + dexFiles.size());
                long t0 = System.currentTimeMillis();
                // 内存字节建索引（与 fromFiles 同一解析器；文件窗口源另有
                // DexIndexTest 覆盖，此处避免桌面随机读拖慢回归）
                List<byte[]> dexBytes = new ArrayList<byte[]>();
                for (File df : dexFiles) dexBytes.add(Files.readAllBytes(df.toPath()));
                DexIndex idx = new DexIndex(dexBytes);
                try {
                    String ov = DeepAnalysis.overview(idx);
                    ok(ov.contains("definedClasses=") && ov.contains("静态不确定"), "overview 完整");
                    ok(!ov.contains("definedClasses=0 "), "overview 类数非零");
                    ok(ov.equals(DeepAnalysis.overview(idx)), "重复执行 overview 一致");
                    String dup = DeepAnalysis.duplicates(idx, 50);
                    ok(dup.contains("total="), "duplicates 格式 " + dup.trim());
                    // 继承：取首个有父类的已定义类
                    DexIndex.ClassEntry probe = null;
                    for (DexIndex.ClassEntry c : idx.definedClasses())
                        if (c.superclass != null) { probe = c; break; }
                    ok(probe != null, "有可查继承的类");
                    String inh = DeepAnalysis.inheritance(idx, probe.descriptor, 20);
                    ok(inh.contains("superclass=" + probe.superclass)
                            && inh.contains("transitiveDescendants="), "inheritance 结果");
                    ok(DeepAnalysis.inheritance(idx, "com.nope.NotExist", 5)
                            .startsWith("ERROR:"), "inheritance 不存在类明确 ERROR");
                    // 静态调用路径：取一条真实边
                    DexIndex.Ref edge = null;
                    for (DexIndex.Ref r : idx.callEdges())
                        if (!r.fromMethod.equals(r.target)) { edge = r; break; }
                    ok(edge != null, "有静态调用边");
                    String path = DeepAnalysis.callPath(idx, edge.fromMethod, edge.target, 6);
                    ok(path.contains("静态调用路径") && path.contains(edge.target),
                            "call_path 找到真实边");
                    ok(DeepAnalysis.callPath(idx, "noSuchMethodXyz", edge.target, 6)
                            .startsWith("ERROR:"), "call_path 不存在起点明确 ERROR");
                    String cand = DeepAnalysis.candidates(idx, "android", 10);
                    ok(cand.contains("candidates=") && cand.contains("不认定业务功能"),
                            "candidates 格式+不认定声明");
                    ok(DeepAnalysis.candidates(idx, "  ", 10).startsWith("ERROR:"),
                            "candidates 空关键词明确 ERROR");
                } finally { idx.close(); }
                final int[] progress = {0};
                String loc = DexCatalog.locate(dexFiles, new File(tmp, "dexcat" + idxNo),
                        "Activity", 20, (no, total, name) -> progress[0]++);
                ok(loc != null && !loc.isEmpty(), "locate 有结果");
                ok(progress[0] == dexFiles.size(), "locate 进度逐 dex 回报 " + progress[0]);
                System.out.println("ANALYSIS sample=" + idxNo + " ms="
                        + (System.currentTimeMillis() - t0) + " pkg=" + info.pkg
                        + " perms=" + info.permissions.size()
                        + " comps=" + info.components.size());
            });
            test("样本" + idxNo + " 分阶段分析+缓存重复执行+取消", () -> {
                File ws = new File(tmp, "ws" + idxNo);
                File cache = new File(tmp, "cache" + idxNo);
                final int[] stages = {0};
                StagedAnalysis.IndexSource source = () -> {
                    List<byte[]> bs = new ArrayList<byte[]>();
                    for (File df : WorkspaceController.wsDexFiles(ws.getPath()))
                        bs.add(Files.readAllBytes(df.toPath()));
                    return new DexIndex(bs);
                };
                String r1 = StagedAnalysis.run(ws, apk, cache, source,
                        (no, total, name) -> stages[0]++);
                ok(r1.contains("6 个阶段") && r1.contains("0 个未完成"),
                        "staged 6 阶段全完成: " + r1.split("\n")[0]);
                ok(stages[0] == 6, "staged 进度 6 次");
                for (String s : new String[]{"文件完整性", "Manifest", "DEX 概况",
                        "资源与本地库", "代码索引", "加固与动态加载"})
                    ok(r1.contains(s), "staged 含阶段 " + s);
                String r2 = StagedAnalysis.run(ws, apk, cache, source,
                        (no, total, name) -> { });
                ok(r2.contains("6 个用缓存"), "staged 重复执行走缓存: "
                        + r2.split("\n")[0]);
                // 取消：预置中断标志，首阶段前即抛 InterruptedException
                Thread.currentThread().interrupt();
                boolean cancelled = false;
                try {
                    StagedAnalysis.run(ws, apk, new File(tmp, "cache-cancel" + idxNo),
                            source, (no, total, name) -> { });
                } catch (InterruptedException e) { cancelled = true; }
                Thread.interrupted();
                ok(cancelled, "staged 取消明确抛 InterruptedException（Bridge 映射 ERROR: 已取消）");
            });
        }

        test("多 dex 重复定义检出（合成双份 dex）", () -> {
            File ws = new File(tmp, "ws-dup"); ws.mkdirs();
            byte[] dex = entry(samples.get(0), dexNames(samples.get(0)).get(0));
            Files.write(new File(ws, "classes.dex").toPath(), dex);
            Files.write(new File(ws, "classes2.dex").toPath(), dex);
            DexIndex idx = new DexIndex(dex, dex);
            try {
                String dup = DeepAnalysis.duplicates(idx, 10);
                ok(!dup.contains("total=0"), "重复定义 total>0: "
                        + dup.substring(dup.lastIndexOf("total=")).trim());
                ok(DeepAnalysis.overview(idx).contains("dex=2"), "overview dex=2");
            } finally { idx.close(); }
        });
        test("APK 对比 样本1vs2/自比/深度差异", () -> {
            String cmp = ProjectOps.compareApk(samples.get(0), samples.get(1)).toText()
                    + DeepAnalysis.apkDiffExtra(samples.get(0), samples.get(1));
            ok(cmp.contains("深度差异") && cmp.contains("permissions:"), "compare 深度差异段");
            String self = DeepAnalysis.apkDiffExtra(samples.get(0), samples.get(0));
            ok(self.contains("added=0") && self.contains("removed=0"),
                    "自比无增删（不报假差异）");
            String cmp2 = ProjectOps.compareApk(samples.get(0), samples.get(2)).toText();
            ok(cmp2 != null && !cmp2.isEmpty(), "compare 样本1vs3 有结果");
        });
        test("损坏输入明确错误不伪造成功", () -> {
            boolean threw = false;
            try { new DexIndex(new byte[]{1, 2, 3, 4}); }
            catch (IllegalArgumentException e) { threw = true; }
            ok(threw, "坏 dex 抛 IllegalArgumentException");
            threw = false;
            try { new DexIndex(new ArrayList<byte[]>()); }
            catch (IllegalArgumentException e) { threw = true; }
            ok(threw, "空 dex 列表抛错");
            File bad = new File(tmp, "bad.apk");
            Files.write(bad.toPath(), "not a zip".getBytes("UTF-8"));
            String diff = DeepAnalysis.apkDiffExtra(bad, samples.get(0));
            ok(diff.contains("解析降级") && diff.contains("不可用"),
                    "损坏 APK 对比明示降级不报假差异");
            threw = false;
            try { ProjectOps.compareApk(bad, samples.get(0)); }
            catch (IOException e) { threw = true; }
            ok(threw, "损坏 APK compareApk 抛 IOException（Bridge 映射 ERROR）");
            threw = false;
            try {
                DexCatalog.locate(new ArrayList<File>(), new File(tmp, "dc"),
                        "  ", 10, (n, t, name) -> { });
            } catch (IllegalArgumentException e) { threw = true; }
            ok(threw, "locate 空 query 明确抛错");
            // 无 dex 工作区：staged 不伪造成功，DEX 阶段明示
            File ws = new File(tmp, "ws-empty"); ws.mkdirs();
            String r = StagedAnalysis.run(ws, new File(tmp, "missing.apk"),
                    new File(tmp, "cache-empty"), () -> null,
                    (no, total, name) -> { });
            ok(r.contains("无法判断"), "空工作区 staged 明示无法判断不伪造");
        });
        System.out.println("V912RA " + pass + " PASS " + fail + " FAIL");
        // 清理临时样本/工作区（派生样本数十 MB，不清会塞满 /tmp 拖垮后续沙箱测试）
        try (java.util.stream.Stream<Path> walk = Files.walk(tmp.toPath())) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) { }
            });
        } catch (Exception ignored) { }
        if (fail > 0) System.exit(1);
    }
}
