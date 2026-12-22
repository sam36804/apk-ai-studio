package com.lvmancang.apkaistudio;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * v4.4.1 第2阶段桌面测试：真实 dex（带 map_list）smali 加长走 data 区
 * 重建——加长成功、validate、复导出含新指令、他法仍可读、二次加长。
 * ART/dexdump 验收在本机手工探针（日志记录），桌面测试不冒充 ART。
 */
public class V441JavaTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }
    static void test(String name, Body b) {
        try { b.run(); pass++; System.out.println("PASS [v441] " + name); }
        catch (Throwable e) {
            fail++;
            System.out.println("FAIL [v441] " + name + " :: " + e);
        }
    }
    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }

    static byte[] realDex() throws Exception {
        String[] candidates = {
            System.getenv("FIXTURE_APK"),
            "gh_v271/apk-ai-studio-v2.7.1.apk",
            "output/APK_AI工坊_v4.4.1.apk",
            "output/APK_AI工坊_v4.3.1.apk"
        };
        for (String path : candidates) {
            if (path == null) continue;
            File f = new File(path);
            if (!f.isFile()) continue;
            ZipFile zf = new ZipFile(f);
            try {
                ZipEntry e = zf.getEntry("classes.dex");
                if (e == null) continue;
                InputStream in = zf.getInputStream(e);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                return bos.toByteArray();
            } finally {
                zf.close();
            }
        }
        throw new AssertionError("找不到真实 dex 夹具 APK");
    }

    public static void main(String[] args) {
        test("真实 dex 加长：data 重建+复导出+他法不变+二次加长", () -> {
            byte[] dex = realDex();
            assertTrue(DexTools.u32(dex, 52) != 0, "真实 dex 应带 map_list");
            DexIndex idx = DexIndex.of(dex);
            DexIndex.MethodEntry pick = null;
            String exported = null;
            for (DexIndex.MethodEntry m : idx.methods()) {
                if (!m.defined || m.codeOff == 0) continue;
                DexIndex.MethodDetail det = idx.methodDetail(m);
                if (det == null || !det.hasCode || det.triesSize > 0
                        || det.insnsSize < 2 || det.insnsSize > 40) continue;
                String ex;
                try {
                    ex = SmaliEngine.exportMethod(dex, m.owner, m.name, m.signature);
                } catch (RuntimeException e) {
                    continue;
                }
                if (ex.contains(SmaliEngine.UNSUPPORTED_MARKER)) continue;
                if (!ex.contains(".registers")) continue;
                pick = m;
                exported = ex;
                break;
            }
            assertTrue(pick != null, "应找到可加长的真实方法");
            String edited = exported.replaceFirst("(?m)^(\\s*\\.registers \\d+.*)$",
                    "$1\n    nop\n    nop\n    nop\n    nop\n    nop\n    nop");
            assertTrue(!edited.equals(exported), "应插入 nop");
            SmaliEngine.PatchResult r = SmaliEngine.patchMethod(
                    dex, pick.owner, pick.name, pick.signature, edited);
            assertTrue(r.ok, r.summary());
            assertTrue(r.relocated, "应走重建加长");
            assertTrue(r.newInsnsSize == r.oldInsnsSize + 6,
                    "insns +6: " + r.summary());
            assertTrue(DexTools.validate(r.newDex), "重建后 validate");
            String re = SmaliEngine.exportMethod(
                    r.newDex, pick.owner, pick.name, pick.signature);
            assertTrue(re.contains("nop"), "复导出含 nop:\n" + re);
            // 他法仍可读：索引新 dex 类数不变
            DexIndex idx2 = DexIndex.of(r.newDex);
            assertTrue(idx2.definedClasses().size() == idx.definedClasses().size(),
                    "定义类数不变");
            // 二次加长
            String edited2 = re.replaceFirst("(?m)^(\\s*\\.registers \\d+.*)$",
                    "$1\n    nop\n    nop");
            SmaliEngine.PatchResult r2 = SmaliEngine.patchMethod(
                    r.newDex, pick.owner, pick.name, pick.signature, edited2);
            assertTrue(r2.ok && r2.relocated, "二次加长: " + r2.summary());
            assertTrue(DexTools.validate(r2.newDex), "二次加长 validate");
        });
        System.out.println("V441JavaTest pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
