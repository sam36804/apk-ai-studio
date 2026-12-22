package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** v4.4.6 第7轮：DexIndexCache 租约 close + split 重复类检测。 */
public class V446JavaTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Throwable; }
    static void test(String name, Body b) {
        try { b.run(); pass++; System.out.println("PASS [v446] " + name); }
        catch (Throwable e) {
            fail++;
            System.out.println("FAIL [v446] " + name + " :: " + e);
        }
    }
    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }
    static class Res implements AutoCloseable {
        final String id; boolean closed;
        Res(String id) { this.id = id; }
        public void close() { closed = true; }
    }

    public static void main(String[] args) throws Exception {
        test("缓存淘汰无租约立即close、有租约等释放", () -> {
            DexIndexCache<Res> cache = new DexIndexCache<Res>();
            Res a = new Res("a"), b = new Res("b"), c = new Res("c");
            DexIndexCache<Res>.Lease la = cache.acquire("k1", () -> a);
            // 持有租约时淘汰 k1：a 不得被关（正在用）
            DexIndexCache<Res>.Lease lb = cache.acquire("k2", () -> b);
            assertTrue(!a.closed, "有租约淘汰不应 close a");
            la.close();
            assertTrue(a.closed, "最后租约释放应 close a");
            // 无租约淘汰：立即 close
            lb.close();
            DexIndexCache<Res>.Lease lc = cache.acquire("k3", () -> c);
            assertTrue(b.closed, "无租约淘汰应立即 close b");
            // clear 有租约同样等释放；双 close 幂等
            cache.clear();
            assertTrue(!c.closed, "clear 有租约不应 close c");
            lc.close(); lc.close();
            assertTrue(c.closed, "clear 后释放应 close c");
            // get 兼容：命中复用、淘汰后 close
            Res d = new Res("d"), e = new Res("e");
            assertTrue(cache.get("k4", () -> d) == d, "get 返回 d");
            assertTrue(cache.get("k4", () -> e) == d, "get 命中复用 d");
            assertTrue(!d.closed, "缓存持有 d 未关");
            cache.get("k5", () -> e);
            assertTrue(d.closed, "get 路径淘汰也 close d");
        });

        test("split重复类verify报出且definedCount不误报引用", () -> {
            String fixture = System.getenv("FIXTURE_APK");
            assertTrue(fixture != null && new File(fixture).isFile(),
                    "FIXTURE_APK 夹具");
            File ws = Files.createTempDirectory("v446-dup").toFile();
            Files.write(new File(ws, "AndroidManifest.xml").toPath(),
                    "plain".getBytes("UTF-8"));
            // base 与 split 各带同一份真 dex：合并重编号后类全重复
            ZipFile zf = new ZipFile(fixture);
            ZipEntry entry = zf.getEntry("classes.dex");
            assertTrue(entry != null, "夹具应有 classes.dex");
            InputStream in = zf.getInputStream(entry);
            Files.copy(in, new File(ws, "classes.dex").toPath());
            in.close();
            File split = new File(ws, "_splits/split_a");
            split.mkdirs();
            in = zf.getInputStream(entry);
            Files.copy(in, new File(split, "classes.dex").toPath());
            in.close(); zf.close();
            // 同内容 dex merge 只留一份：先改一字节使内容不同但仍可解析
            // （改尾部 padding 区不影响结构时才行；改不动就直接复制为
            // classes2.dex 模拟重编号结果）
            Files.copy(new File(ws, "classes.dex").toPath(),
                    new File(ws, "classes2.dex").toPath());
            List<String> p = SplitMerge.verify(ws);
            assertTrue(p.toString().contains("重复类定义"),
                    "verify 应报重复类: " + p);
            // 单 dex 无重复：definedCount==1（引用多次不误报）
            new File(ws, "classes2.dex").delete();
            assertTrue(SplitMerge.duplicateClassProblems(ws).isEmpty(),
                    "单 dex 不应报重复");
            DexIndex idx = DexIndex.fromFile(new File(ws, "classes.dex"));
            try {
                for (DexIndex.ClassEntry ce : idx.definedClasses()) {
                    assertTrue(ce.definedCount == 1,
                            "单 dex definedCount 应为1: " + ce.descriptor
                            + "=" + ce.definedCount);
                }
            } finally { idx.close(); }
        });

        System.out.println("V446JavaTest pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
