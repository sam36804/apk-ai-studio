package com.lvmancang.apkaistudio;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * v4.2.1 回归测试（Arsc/Packer/Verify/Axml/DexIndexCache 部分）：
 * sparse type 不误判、compact entry 正确解析/改值、style 畸形不抛
 * 与 span 范围 warning、precheck 校验 resources.arsc、resId 截断
 * 拒绝、warning 降档、signing 实测字段、out/ 排除降档、Axml
 * 重复权限/重复属性/resmap 共用串/chunk 对齐、索引缓存竞态、
 * arscEntries 分页（Arsc 层）。不依赖夹具 APK。
 */
public class V421ArscPackTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }

    static void test(String name, Body b) {
        try {
            b.run();
            pass++;
            System.out.println("PASS [v421] " + name);
        } catch (Throwable e) {
            fail++;
            System.out.println("FAIL [v421] " + name + " :: " + e);
        }
    }

    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }

    static void assertContains(String text, String needle, String msg) {
        assertTrue(text != null && text.contains(needle),
                msg + " 缺少 <" + needle + "> 实际:\n" + text);
    }

    // ------------------------------------------------------------ 通用构造

    static void put16(ByteArrayOutputStream out, int v) {
        out.write(v & 0xff);
        out.write((v >>> 8) & 0xff);
    }

    static void put32(ByteArrayOutputStream out, int v) {
        put16(out, v);
        put16(out, v >>> 16);
    }

    static void put32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    static byte[] len8(int v) {
        if (v <= 0x7f) return new byte[]{(byte) v};
        return new byte[]{(byte) (0x80 | (v >>> 8)), (byte) (v & 0xff)};
    }

    /** UTF-8 池；styleSpan = {nameIdx, first, last} 或 null；styleOffsetOverride>=0 时覆盖 style offset。 */
    static byte[] stringPool(List<String> strings, int[] styleSpan,
                             int styleOffsetOverride) throws Exception {
        int styleCount = styleSpan != null ? 1 : 0;
        int headerSize = 28;
        int stringsStart = headerSize + (strings.size() + styleCount) * 4;
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        int[] offsets = new int[strings.size()];
        for (int i = 0; i < strings.size(); i++) {
            offsets[i] = body.size();
            String s = strings.get(i);
            byte[] bytes = Axml.encodeUtf8Cesu(s);
            body.write(len8(s.length()));
            body.write(len8(bytes.length));
            body.write(bytes);
            body.write(0);
        }
        int stylesStart = 0;
        ByteArrayOutputStream styleData = new ByteArrayOutputStream();
        if (styleCount > 0) {
            while ((stringsStart + body.size()) % 4 != 0) body.write(0);
            stylesStart = stringsStart + body.size();
            put32(styleData, styleSpan[0]);
            put32(styleData, styleSpan[1]);
            put32(styleData, styleSpan[2]);
            put32(styleData, -1);
            put32(styleData, 0);
            put32(styleData, 0);
        }
        int total = stringsStart + body.size() + styleData.size();
        int padded = (total + 3) & ~3;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, 0x0001);
        put16(out, headerSize);
        put32(out, padded);
        put32(out, strings.size());
        put32(out, styleCount);
        put32(out, 0x100);
        put32(out, stringsStart);
        put32(out, stylesStart);
        for (int off : offsets) put32(out, off);
        if (styleCount > 0)
            put32(out, styleOffsetOverride >= 0 ? styleOffsetOverride : 0);
        out.write(body.toByteArray());
        out.write(styleData.toByteArray());
        while (out.size() < padded) out.write(0);
        return out.toByteArray();
    }

    static byte[] simpleEntry(int keyIdx, int dataType, int dataValue) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, 8);
        put16(out, 0);
        put32(out, keyIdx);
        put16(out, 8);
        out.write(0);
        out.write(dataType);
        put32(out, dataValue);
        return out.toByteArray();
    }

    /** compact entry：{u16 key, u16 flags=0x08|(dataType<<8), u32 data}。 */
    static byte[] compactEntry(int keyIdx, int dataType, int dataValue) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, keyIdx);
        put16(out, 0x0008 | (dataType << 8));
        put32(out, dataValue);
        return out.toByteArray();
    }

    static final int ENC_NORMAL = 0, ENC_SPARSE = 1, ENC_OFFSET16 = 2;

    /**
     * type chunk。indices[i] 是 entries[i] 的 entryIndex（sparse 用；
     * normal/offset16 须为 0..n-1 且 entries 可为 null 表示 NO_ENTRY）。
     */
    static byte[] typeChunk(int typeId, int encoding, int[] indices,
                            byte[][] entries) throws Exception {
        int configSize = 32;
        int headerSize = 20 + configSize;
        int tableBytes = encoding == ENC_OFFSET16
                ? entries.length * 2 : entries.length * 4;
        int entriesStart = headerSize + tableBytes;
        while (entriesStart % 4 != 0) entriesStart++;
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        int[] offsets = new int[entries.length];
        for (int i = 0; i < entries.length; i++) {
            if (entries[i] == null) {
                offsets[i] = -1;
                continue;
            }
            while (body.size() % 4 != 0) body.write(0);
            offsets[i] = body.size();
            body.write(entries[i], 0, entries[i].length);
        }
        int total = entriesStart + body.size();
        int padded = (total + 3) & ~3;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, 0x0201);
        put16(out, headerSize);
        put32(out, padded);
        out.write(typeId);
        out.write(encoding == ENC_SPARSE ? 0x01
                : encoding == ENC_OFFSET16 ? 0x02 : 0);
        put16(out, 0);
        put32(out, entries.length);
        put32(out, entriesStart);
        put32(out, configSize);
        for (int i = 4; i < configSize; i++) out.write(0);
        for (int i = 0; i < entries.length; i++) {
            if (encoding == ENC_SPARSE) {
                put16(out, indices[i]);
                put16(out, offsets[i] / 4);
            } else if (encoding == ENC_OFFSET16) {
                put16(out, offsets[i] < 0 ? 0xffff : offsets[i] / 4);
            } else {
                put32(out, offsets[i]);
            }
        }
        while (out.size() < entriesStart) out.write(0);
        out.write(body.toByteArray());
        while (out.size() < padded) out.write(0);
        return out.toByteArray();
    }

    static byte[] typeSpec(int typeId, int entryCount) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, 0x0202);
        put16(out, 16);
        put32(out, 16 + entryCount * 4);
        out.write(typeId);
        out.write(0);
        put16(out, 0);
        put32(out, entryCount);
        for (int i = 0; i < entryCount; i++) put32(out, 0);
        return out.toByteArray();
    }

    /** 组装 arsc：全局池 + 一个 package（spec entryCount=4 + 给定 type chunks）。 */
    static byte[] buildArsc(List<String> globalStrings, int[] styleSpan,
                            int styleOffsetOverride, byte[]... typeChunks)
            throws Exception {
        byte[] globalPool = stringPool(globalStrings, styleSpan,
                styleOffsetOverride);
        byte[] typePool = stringPool(Arrays.asList("string"), null, -1);
        byte[] keyPool = stringPool(Arrays.asList(
                "app_name", "greeting", "count", "theme"), null, -1);
        byte[] spec = typeSpec(1, 4);
        int pkgHeader = 288;
        int typeStringsOff = pkgHeader;
        int keyStringsOff = typeStringsOff + typePool.length;
        int specOff = keyStringsOff + keyPool.length;
        int pkgSize = specOff + spec.length;
        for (byte[] tc : typeChunks) pkgSize += tc.length;

        ByteArrayOutputStream pkg = new ByteArrayOutputStream();
        put16(pkg, 0x0200);
        put16(pkg, pkgHeader);
        put32(pkg, pkgSize);
        put32(pkg, 0x7f);
        String name = "com.example";
        for (int i = 0; i < 128; i++)
            put16(pkg, i < name.length() ? name.charAt(i) : 0);
        put32(pkg, typeStringsOff);
        put32(pkg, 0);
        put32(pkg, keyStringsOff);
        put32(pkg, 0);
        put32(pkg, 0);
        pkg.write(typePool);
        pkg.write(keyPool);
        pkg.write(spec);
        for (byte[] tc : typeChunks) pkg.write(tc);

        int total = 12 + globalPool.length + pkg.size();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, 0x0002);
        put16(out, 12);
        put32(out, total);
        put32(out, 1);
        out.write(globalPool);
        out.write(pkg.toByteArray());
        return out.toByteArray();
    }

    static byte[] normalArsc() throws Exception {
        return buildArsc(Arrays.asList("Hello", "World", "b"),
                new int[]{2, 0, 4}, -1,
                typeChunk(1, ENC_NORMAL, new int[]{0, 1, 2, 3},
                        new byte[][]{
                                simpleEntry(0, 0x03, 0),
                                simpleEntry(1, 0x03, 1),
                                simpleEntry(2, 0x10, 42),
                                null}));
    }

    // ------------------------------------------------------------ AXML 构造

    static class AxmlBuilder {
        List<String> strings = new ArrayList<String>();
        List<byte[]> chunks = new ArrayList<byte[]>();
        boolean withResmap = false;

        int intern(String s) {
            int i = strings.indexOf(s);
            if (i >= 0) return i;
            strings.add(s);
            return strings.size() - 1;
        }

        int addRaw(String s) {
            strings.add(s);
            return strings.size() - 1;
        }

        int androidNs() { return intern(Axml.ANDROID_NS); }

        /** attr = {nsIdx, nameIdx, rawIdx, dataType, data} */
        byte[] startElem(String elem, int[][] attrs) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            put16(out, 0x0102);
            put16(out, 16);
            put32(out, 36 + attrs.length * 20);
            put32(out, 0);
            put32(out, -1);
            put32(out, -1);
            put32(out, intern(elem));
            put16(out, 20);
            put16(out, 20);
            put16(out, attrs.length);
            put16(out, 0);
            put16(out, 0);
            put16(out, 0);
            for (int[] a : attrs) {
                put32(out, a[0]);
                put32(out, a[1]);
                put32(out, a[2]);
                put16(out, 8);
                out.write(0);
                out.write(a[3]);
                put32(out, a[4]);
            }
            return out.toByteArray();
        }

        byte[] endElem(String elem) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            put16(out, 0x0103);
            put16(out, 16);
            put32(out, 24);
            put32(out, 0);
            put32(out, -1);
            put32(out, -1);
            put32(out, intern(elem));
            return out.toByteArray();
        }

        byte[] nsChunk(int type) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            put16(out, type);
            put16(out, 16);
            put32(out, 24);
            put32(out, 0);
            put32(out, -1);
            put32(out, intern("android"));
            put32(out, androidNs());
            return out.toByteArray();
        }

        int[] strAttr(String name, String value) {
            int v = intern(value);
            return new int[]{androidNs(), intern(name), v, 0x03, v};
        }

        int[] intAttr(String name, int value) {
            return new int[]{androidNs(), intern(name), -1, 0x10, value};
        }

        byte[] build() throws Exception {
            byte[] pool = stringPool(strings, null, -1);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            put16(out, 0x0003);
            put16(out, 8);
            put32(out, 0); // size 后填
            out.write(pool);
            if (withResmap) {
                ByteArrayOutputStream rm = new ByteArrayOutputStream();
                put16(rm, 0x0180);
                put16(rm, 8);
                put32(rm, 8 + strings.size() * 4);
                for (int i = 0; i < strings.size(); i++) put32(rm, 0);
                out.write(rm.toByteArray());
            }
            for (byte[] c : chunks) out.write(c);
            byte[] data = out.toByteArray();
            put32(data, 4, data.length);
            return data;
        }
    }

    /** 标准清单：manifest(package/version) + uses-sdk(minSdk) + application(label)。 */
    static AxmlBuilder baseManifest(int minSdk) {
        AxmlBuilder b = new AxmlBuilder();
        int pkgVal = b.intern("com.example");
        b.chunks.add(b.nsChunk(0x0100));
        b.chunks.add(b.startElem("manifest", new int[][]{
                {-1, b.intern("package"), pkgVal, 0x03, pkgVal},
                b.intAttr("versionCode", 1),
                b.strAttr("versionName", "1.0")}));
        if (minSdk > 0) {
            b.chunks.add(b.startElem("uses-sdk", new int[][]{
                    b.intAttr("minSdkVersion", minSdk),
                    b.intAttr("targetSdkVersion", 34)}));
            b.chunks.add(b.endElem("uses-sdk"));
        }
        return b;
    }

    static byte[] finishManifest(AxmlBuilder b, int[][] appAttrs)
            throws Exception {
        b.chunks.add(b.startElem("application", appAttrs));
        b.chunks.add(b.endElem("application"));
        b.chunks.add(b.endElem("manifest"));
        b.chunks.add(b.nsChunk(0x0101));
        return b.build();
    }

    static byte[] minimalDex() throws Exception {
        String[] strings = {"Lcom/example/Defined;", "hello"};
        int header = 0x70;
        int stringIdsOff = header;
        int typeIdsOff = stringIdsOff + strings.length * 4;
        int classDefsOff = typeIdsOff + 4;
        int dataOff = classDefsOff + 32;
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int[] stringDataOff = new int[strings.length];
        for (int i = 0; i < strings.length; i++) {
            stringDataOff[i] = dataOff + data.size();
            data.write(strings[i].length());
            data.write(DexTools.encodeMutf8(strings[i]));
            data.write(0);
        }
        byte[] dex = new byte[dataOff + data.size()];
        System.arraycopy("dex\n039\0".getBytes("UTF-8"), 0, dex, 0, 8);
        put32(dex, 32, dex.length);
        put32(dex, 36, header);
        put32(dex, 40, 0x12345678);
        put32(dex, 56, strings.length);
        put32(dex, 60, stringIdsOff);
        put32(dex, 64, 1);
        put32(dex, 68, typeIdsOff);
        put32(dex, 96, 1);
        put32(dex, 100, classDefsOff);
        put32(dex, 104, data.size());
        put32(dex, 108, dataOff);
        for (int i = 0; i < strings.length; i++)
            put32(dex, stringIdsOff + i * 4, stringDataOff[i]);
        put32(dex, typeIdsOff, 0);
        put32(dex, classDefsOff, 0);
        put32(dex, classDefsOff + 8, -1);
        put32(dex, classDefsOff + 16, -1);
        System.arraycopy(data.toByteArray(), 0, dex, dataOff, data.size());
        DexTools.fixChecksums(dex);
        return dex;
    }

    static File tempDir(String prefix) throws Exception {
        return Files.createTempDirectory(prefix).toFile();
    }

    static void write(File f, byte[] data) throws Exception {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), data);
    }

    static void deleteTree(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteTree(k);
        }
        f.delete();
    }

    // ------------------------------------------------------------ 测试

    public static void main(String[] args) throws Exception {

        test("sparse type entryCount<spec 不误判，条目正确", () -> {
            byte[] arsc = buildArsc(Arrays.asList("Hello", "World", "b"),
                    null, -1,
                    typeChunk(1, ENC_SPARSE, new int[]{0, 2},
                            new byte[][]{
                                    simpleEntry(0, 0x03, 0),
                                    simpleEntry(2, 0x10, 42)}));
            Arsc.ConsistencyReport r = Arsc.checkConsistency(arsc);
            assertTrue(r.ok, "sparse 应通过: " + r.summary());
            List<Arsc.StringEntry> list = Arsc.listStringEntries(arsc, 0);
            assertTrue(list.size() == 1
                    && "app_name".equals(list.get(0).key)
                    && "Hello".equals(list.get(0).value), "sparse 条目: " + list);
            // sparse 改值
            Arsc.EditResult er = Arsc.setStringEntryValue(arsc,
                    0x7f010000, "SparseNew");
            assertTrue("SparseNew".equals(
                    Arsc.listStringEntries(er.data, 0).get(0).value),
                    "sparse 改值后复读");
        });

        test("sparse idx 越界/重复判 problem 不静默", () -> {
            byte[] bad = buildArsc(Arrays.asList("Hello", "b"), null, -1,
                    typeChunk(1, ENC_SPARSE, new int[]{0, 9},
                            new byte[][]{
                                    simpleEntry(0, 0x03, 0),
                                    simpleEntry(1, 0x03, 1)}));
            Arsc.ConsistencyReport r = Arsc.checkConsistency(bad);
            assertTrue(!r.ok && r.problems.toString().contains("sparse"),
                    "idx 越界应 problem: " + r.summary());
            byte[] dup = buildArsc(Arrays.asList("Hello", "b"), null, -1,
                    typeChunk(1, ENC_SPARSE, new int[]{1, 1},
                            new byte[][]{
                                    simpleEntry(0, 0x03, 0),
                                    simpleEntry(1, 0x03, 1)}));
            assertTrue(!Arsc.checkConsistency(dup).ok,
                    "重复 idx 应 problem");
        });

        test("compact entry 解析 key/value 正确，改值不损坏相邻条目", () -> {
            byte[] arsc = buildArsc(Arrays.asList("Hello", "World", "b"),
                    null, -1,
                    typeChunk(1, ENC_NORMAL, new int[]{0, 1, 2, 3},
                            new byte[][]{
                                    compactEntry(0, 0x03, 0),
                                    compactEntry(1, 0x03, 1),
                                    compactEntry(2, 0x10, 42),
                                    null}));
            Arsc.ConsistencyReport r = Arsc.checkConsistency(arsc);
            assertTrue(r.ok, "compact 一致性: " + r.summary());
            List<Arsc.StringEntry> list = Arsc.listStringEntries(arsc, 0);
            assertTrue(list.size() == 2, "compact 字符串条目 2: " + list);
            assertTrue("app_name".equals(list.get(0).key)
                    && "Hello".equals(list.get(0).value), "compact app");
            assertTrue("greeting".equals(list.get(1).key)
                    && "World".equals(list.get(1).value), "compact greeting");
            Arsc.EditResult er = Arsc.setStringEntryValue(arsc,
                    0x7f010000, "CompactNewValue");
            List<Arsc.StringEntry> after =
                    Arsc.listStringEntries(er.data, 0);
            assertTrue("CompactNewValue".equals(after.get(0).value),
                    "compact 改值: " + after);
            assertTrue("World".equals(after.get(1).value),
                    "相邻 compact 条目未被写坏: " + after);
            assertTrue(Arsc.checkConsistency(er.data).ok, "改后一致性");
        });

        test("offset16 type 解析", () -> {
            byte[] arsc = buildArsc(Arrays.asList("Hello", "World", "b"),
                    null, -1,
                    typeChunk(1, ENC_OFFSET16, new int[]{0, 1, 2, 3},
                            new byte[][]{
                                    compactEntry(0, 0x03, 0),
                                    null,
                                    simpleEntry(2, 0x10, 7),
                                    null}));
            assertTrue(Arsc.checkConsistency(arsc).ok,
                    Arsc.checkConsistency(arsc).summary());
            List<Arsc.StringEntry> list = Arsc.listStringEntries(arsc, 0);
            assertTrue(list.size() == 1
                    && "Hello".equals(list.get(0).value), "offset16 条目");
        });

        test("style offset 畸形不抛，记 problem", () -> {
            byte[] arsc = buildArsc(Arrays.asList("Hello", "b"),
                    new int[]{1, 0, 4}, 0x7ffffff0,
                    typeChunk(1, ENC_NORMAL, new int[]{0, 1, 2, 3},
                            new byte[][]{simpleEntry(0, 0x03, 0),
                                    null, null, null}));
            Arsc.ConsistencyReport r = Arsc.checkConsistency(arsc);
            assertTrue(!r.ok, "畸形 style offset 应 problem");
            assertContains(r.problems.toString(), "style", "style problem");
            // offset = 0xffffffff（负数 cast）
            byte[] arsc2 = buildArsc(Arrays.asList("Hello", "b"),
                    new int[]{1, 0, 4}, -1,
                    typeChunk(1, ENC_NORMAL, new int[]{0, 1, 2, 3},
                            new byte[][]{simpleEntry(0, 0x03, 0),
                                    null, null, null}));
            // 手工把 style offset 改成 0xffffffff：池在 table 头后，
            // style offset 表项在池头 28 + stringCount*4 处
            int styleOffPos = 12 + 28 + 2 * 4;
            put32(arsc2, styleOffPos, -1);
            Arsc.ConsistencyReport r2 = Arsc.checkConsistency(arsc2);
            assertTrue(!r2.ok, "0xffffffff style offset 应 problem 不抛");
        });

        test("style span 越界 warning 不吞，改短串后 EditResult 带 warning", () -> {
            // style 对 strings[0]="Hello"，span last=4 合法
            byte[] arsc = normalArsc();
            assertTrue(Arsc.checkConsistency(arsc).warnings.isEmpty(),
                    "合法 span 无 warning: "
                            + Arsc.checkConsistency(arsc).warnings);
            // 把 Hello 改成 "Hi"（任意长度）：span last=4 超出长度 2
            Arsc.EditResult er = Arsc.replaceStringAnyLength(arsc,
                    "Hello", "Hi");
            assertTrue(er.data != null, "改串成功");
            assertContains(er.warnings.toString(), "span",
                    "span warning 应透传到 EditResult");
            Arsc.ConsistencyReport r = Arsc.checkConsistency(er.data);
            assertTrue(r.ok && !r.warnings.isEmpty(),
                    "span 越界是 warning: " + r.summary());
            // first>last
            byte[] badSpan = buildArsc(Arrays.asList("Hello", "b"),
                    new int[]{1, 3, 1}, -1,
                    typeChunk(1, ENC_NORMAL, new int[]{0, 1, 2, 3},
                            new byte[][]{simpleEntry(0, 0x03, 0),
                                    null, null, null}));
            assertContains(Arsc.checkConsistency(badSpan).warnings
                    .toString(), "span", "first>last warning");
        });

        test("parseResId 截断拒绝", () -> {
            assertTrue(Arsc.parseResId("0x7f010000") == 0x7f010000, "hex");
            assertTrue(Arsc.parseResId("2130771968") == 0x7f010000, "dec");
            String[] bad = {"0x17f010000", "-1", "0x", "", "+123",
                    "0x00010000", "0x7f000000", "12.5", "0xzz",
                    "4294967296"};
            for (String b : bad) {
                boolean thrown = false;
                try { Arsc.parseResId(b); }
                catch (IllegalArgumentException e) { thrown = true; }
                assertTrue(thrown, "应拒绝 resId: " + b);
            }
        });

        test("arscEntries 分页（Arsc 层 offset/limit/total）", () -> {
            byte[] arsc = normalArsc();
            assertTrue(Arsc.countStringEntries(arsc) == 2, "total=2");
            assertTrue(Arsc.listStringEntries(arsc, 0, 1).size() == 1,
                    "第一页 1 条");
            List<Arsc.StringEntry> p2 = Arsc.listStringEntries(arsc, 1, 1);
            assertTrue(p2.size() == 1
                    && "greeting".equals(p2.get(0).key), "第二页 greeting");
            assertTrue(Arsc.listStringEntries(arsc, 5, 10).isEmpty(),
                    "越界页为空");
        });

        test("Verify warning 降档不报 VERIFIED", () -> {
            String json = Verify.result(Verify.VERIFIED, "ok",
                    Verify.list("check"), Verify.list("有警告"));
            assertContains(json, "\"status\":\"unverified\"",
                    "warning 降档");
            String clean = Verify.result(Verify.VERIFIED, "ok",
                    Verify.list("check"), null);
            assertContains(clean, "\"status\":\"verified\"", "无 warning");
            assertTrue(Verify.UNVERIFIED.equals(Verify.packStatus(
                    null, null, Verify.list("w"))), "packStatus warning");
            assertTrue(Verify.VERIFIED.equals(Verify.packStatus(
                    null, null, null)), "packStatus clean");
        });

        test("signing 字段实测不硬编码", () -> {
            Packer.SignResult sr = new Packer.SignResult();
            sr.mode = "custom";
            sr.alias = "mykey";
            sr.schemes = Arrays.asList("v1", "v2");
            sr.minSdkVersion = 21;
            sr.signingMinSdkVersion = 21;
            String json = Verify.resultSigning(Verify.VERIFIED, "packed",
                    Verify.list("check"), null, false, sr);
            assertContains(json, "\"mode\":\"custom\"", "实测 mode");
            assertContains(json, "\"requestedMode\":\"debug\"", "请求 mode");
            assertContains(json, "\"fallback\":true", "回退判定");
            assertContains(json, "\"schemes\":[\"v1\",\"v2\"]", "实测 schemes");
            assertContains(json, "\"minSdk\":21", "实测 minSdk");
            assertContains(json, "\"status\":\"unverified\"",
                    "回退不报 verified");
            String json2 = Verify.resultSigning(Verify.VERIFIED, "packed",
                    Verify.list("check"), null, true, sr);
            assertContains(json2, "\"fallback\":false", "无回退");
            assertContains(json2, "\"status\":\"verified\"", "实测齐全 verified");
            String json3 = Verify.resultSigning(Verify.VERIFIED, "packed",
                    Verify.list("check"), null, true, null);
            assertContains(json3, "\"mode\":\"\"", "sr 缺失 mode 空");
            assertContains(json3, "\"minSdk\":-1", "sr 缺失 minSdk -1");
            assertContains(json3, "\"status\":\"unverified\"",
                    "未实测不报 verified");
        });

        test("precheck 校验 resources.arsc", () -> {
            File ws = tempDir("v421-precheck");
            try {
                AxmlBuilder b = baseManifest(21);
                write(new File(ws, "AndroidManifest.xml"),
                        finishManifest(b, new int[][]{
                                b.strAttr("label", "App")}));
                write(new File(ws, "classes.dex"), minimalDex());
                // 无 arsc：OK
                assertTrue("OK".equals(Packer.precheck(ws)),
                        "无 arsc 应 OK: " + Packer.precheck(ws));
                // 坏 arsc：拒绝
                write(new File(ws, "resources.arsc"),
                        "not an arsc".getBytes("UTF-8"));
                String err = Packer.precheck(ws);
                assertContains(err, "resources.arsc", "坏 arsc 应拒绝");
                // 好 arsc：OK
                write(new File(ws, "resources.arsc"), normalArsc());
                assertTrue("OK".equals(Packer.precheck(ws)),
                        "好 arsc 应 OK: " + Packer.precheck(ws));
                // span warning 的 arsc：可打包但 warnings 明示
                byte[] warnArsc = buildArsc(Arrays.asList("Hi", "b"),
                        new int[]{1, 0, 4}, -1,
                        typeChunk(1, ENC_NORMAL, new int[]{0, 1, 2, 3},
                                new byte[][]{simpleEntry(0, 0x03, 0),
                                        null, null, null}));
                write(new File(ws, "resources.arsc"), warnArsc);
                Packer.PrecheckResult pr = Packer.precheckReport(ws);
                assertTrue("OK".equals(pr.error), "warning arsc 可打包");
                assertTrue(!pr.warnings.isEmpty(),
                        "precheck warnings 应明示 span");
            } finally { deleteTree(ws); }
        });

        test("顶层 out/ 含用户文件降档，仅 apk 例行", () -> {
            File ws = tempDir("v421-out");
            try {
                write(new File(ws, "a.txt"), "x".getBytes("UTF-8"));
                write(new File(ws, "out/notes.txt"),
                        "user".getBytes("UTF-8"));
                Packer.ZipResult zr = Packer.zipWorkspaceReport(ws,
                        new File(ws.getParentFile(),
                                ws.getName() + "-out.zip"));
                assertContains(zr.excludedDowngrade.toString(), "out",
                        "out 含用户文件应降档");
                assertTrue(!zr.routineExcluded.contains("out"),
                        "out 非例行");
                // 清掉用户文件，只留 apk 产物
                new File(ws, "out/notes.txt").delete();
                write(new File(ws, "out/app.apk"),
                        "apk".getBytes("UTF-8"));
                Packer.ZipResult zr2 = Packer.zipWorkspaceReport(ws,
                        new File(ws.getParentFile(),
                                ws.getName() + "-out2.zip"));
                assertTrue(zr2.excludedDowngrade.isEmpty(),
                        "out 仅 apk 不降档: " + zr2.excludedDowngrade);
                assertTrue(zr2.routineExcluded.contains("out"),
                        "out 例行记录");
            } finally {
                deleteTree(ws);
                new File(ws.getParentFile(), ws.getName() + "-out.zip")
                        .delete();
                new File(ws.getParentFile(), ws.getName() + "-out2.zip")
                        .delete();
            }
        });

        test("Axml uses-sdk minSdk 解析", () -> {
            AxmlBuilder b = baseManifest(21);
            byte[] data = finishManifest(b, new int[][]{
                    b.strAttr("label", "App")});
            Axml.Info info = Axml.parse(data);
            assertTrue(info.minSdkVersion == 21,
                    "minSdk=" + info.minSdkVersion);
            assertTrue(info.targetSdkVersion == 34, "targetSdk");
            assertTrue("com.example".equals(info.pkg), "pkg");
        });

        test("Axml 重复权限声明不重复添加（sdk-23 在前普通在后）", () -> {
            AxmlBuilder b = baseManifest(21);
            String perm = "android.permission.CAMERA";
            b.chunks.add(b.startElem("uses-permission-sdk-23",
                    new int[][]{b.strAttr("name", perm)}));
            b.chunks.add(b.endElem("uses-permission-sdk-23"));
            b.chunks.add(b.startElem("uses-permission",
                    new int[][]{b.strAttr("name", perm)}));
            b.chunks.add(b.endElem("uses-permission"));
            byte[] data = finishManifest(b, new int[][]{
                    b.strAttr("label", "App")});
            Axml.Edit ed = new Axml.Edit();
            ed.addPerms = Arrays.asList(perm);
            Axml.EditResult r = Axml.editWithReport(data, ed);
            assertContains(r.warnings.toString(), "已存在",
                    "应判已存在不重复添加");
            // 数 uses-permission 普通声明元素个数（chunk walker）
            int plain = 0;
            int off = 8;
            List<String> pool = null;
            while (off + 8 <= r.data.length) {
                int type = (r.data[off] & 0xff)
                        | ((r.data[off + 1] & 0xff) << 8);
                long size = (r.data[off + 4] & 0xffL)
                        | ((r.data[off + 5] & 0xffL) << 8)
                        | ((r.data[off + 6] & 0xffL) << 16)
                        | ((r.data[off + 7] & 0xffL) << 24);
                if (size < 8 || off + size > r.data.length) break;
                if (type == 0x0001) {
                    byte[] chunk = Arrays.copyOfRange(r.data, off,
                            off + (int) size);
                    pool = Axml.Pool.parse(chunk).strings;
                } else if (type == 0x0102 && pool != null) {
                    int nameIdx = (int) ((r.data[off + 20] & 0xffL)
                            | ((r.data[off + 21] & 0xffL) << 8)
                            | ((r.data[off + 22] & 0xffL) << 16)
                            | ((r.data[off + 23] & 0xffL) << 24));
                    if (nameIdx >= 0 && nameIdx < pool.size()
                            && "uses-permission".equals(pool.get(nameIdx)))
                        plain++;
                }
                off += (int) size;
            }
            assertTrue(plain == 1, "普通声明应恰 1 条，实际 " + plain);
        });

        test("Axml 重复属性按解析后名字拒绝", () -> {
            // 两个 label 属性，名字是池中两个不同副本
            AxmlBuilder b = baseManifest(21);
            int label1 = b.intern("label");
            int label2 = b.addRaw("label");
            int v1 = b.intern("App");
            int v2 = b.intern("Other");
            byte[] data = finishManifest(b, new int[][]{
                    {b.androidNs(), label1, v1, 0x03, v1},
                    {b.androidNs(), label2, v2, 0x03, v2}});
            boolean thrown = false;
            try { Axml.parse(data); }
            catch (IllegalArgumentException e) {
                thrown = e.getMessage().contains("duplicate");
            }
            assertTrue(thrown, "同名不同副本应判重复属性");
            // android:label + 无命名空间 label
            AxmlBuilder b2 = baseManifest(21);
            int l1 = b2.intern("label");
            int vv = b2.intern("App");
            byte[] data2 = finishManifest(b2, new int[][]{
                    {b2.androidNs(), l1, vv, 0x03, vv},
                    {-1, l1, vv, 0x03, vv}});
            thrown = false;
            try { Axml.parse(data2); }
            catch (IllegalArgumentException e) {
                thrown = e.getMessage().contains("duplicate");
            }
            assertTrue(thrown, "android/无命名空间同名应判重复");
        });

        test("Axml resmap 共用串不误挂 id", () -> {
            // 无 resmap；"label" 同时作 application android:name 的值
            AxmlBuilder b = baseManifest(21);
            int labelIdx = b.intern("label");
            byte[] data = finishManifest(b, new int[][]{
                    b.strAttr("label", "App"),
                    {b.androidNs(), b.intern("name"), labelIdx, 0x03,
                            labelIdx}});
            Axml.Edit ed = new Axml.Edit();
            ed.label = "NewApp";
            Axml.EditResult r = Axml.editWithReport(data, ed);
            Axml.Info info = Axml.parse(r.data);
            assertTrue("NewApp".equals(info.label),
                    "label 改后: " + info.label);
            assertTrue("label".equals(info.applicationClass),
                    "共用串值未被改: " + info.applicationClass);
            // resmap 中 label 的 id 不得挂在共用条目（原 labelIdx）上
            int off = 8;
            List<String> pool = null;
            int[] resmap = null;
            while (off + 8 <= r.data.length) {
                int type = (r.data[off] & 0xff)
                        | ((r.data[off + 1] & 0xff) << 8);
                long size = (r.data[off + 4] & 0xffL)
                        | ((r.data[off + 5] & 0xffL) << 8)
                        | ((r.data[off + 6] & 0xffL) << 16)
                        | ((r.data[off + 7] & 0xffL) << 24);
                if (size < 8 || off + size > r.data.length) break;
                if (type == 0x0001) {
                    pool = Axml.Pool.parse(Arrays.copyOfRange(
                            r.data, off, off + (int) size)).strings;
                } else if (type == 0x0180) {
                    int n = (int) ((size - 8) / 4);
                    resmap = new int[n];
                    for (int i = 0; i < n; i++) {
                        int at = off + 8 + i * 4;
                        resmap[i] = (r.data[at] & 0xff)
                                | ((r.data[at + 1] & 0xff) << 8)
                                | ((r.data[at + 2] & 0xff) << 16)
                                | ((r.data[at + 3] & 0xff) << 24);
                    }
                }
                off += (int) size;
            }
            assertTrue(pool != null && resmap != null, "应有 pool+resmap");
            assertTrue(labelIdx >= resmap.length || resmap[labelIdx] == 0,
                    "共用条目不应挂 label id");
            boolean foundLabelId = false;
            for (int i = 0; i < resmap.length && i < pool.size(); i++)
                if (resmap[i] == 0x01010001
                        && "label".equals(pool.get(i)))
                    foundLabelId = true;
            assertTrue(foundLabelId, "应有拆出的 label 条目挂 id");
        });

        test("Axml chunk 对齐：奇数大小未知 chunk 编辑后对齐", () -> {
            AxmlBuilder b = baseManifest(21);
            // 未知 chunk，size=9（非 4 倍数）
            ByteArrayOutputStream odd = new ByteArrayOutputStream();
            put16(odd, 0x9999);
            put16(odd, 8);
            put32(odd, 9);
            odd.write(0x42);
            b.chunks.add(odd.toByteArray());
            byte[] data = finishManifest(b, new int[][]{
                    b.strAttr("label", "App")});
            Axml.Edit ed = new Axml.Edit();
            ed.versionName = "2.0";
            byte[] out = Axml.edit(data, ed);
            int off = 8;
            while (off + 8 <= out.length) {
                long size = (out[off + 4] & 0xffL)
                        | ((out[off + 5] & 0xffL) << 8)
                        | ((out[off + 6] & 0xffL) << 16)
                        | ((out[off + 7] & 0xffL) << 24);
                assertTrue(size >= 8 && off + size <= out.length,
                        "chunk size 合法 @" + off);
                assertTrue((off & 3) == 0 && (size & 3) == 0,
                        "chunk 应 4 对齐 @" + off + " size=" + size);
                off += (int) size;
            }
            assertTrue("2.0".equals(Axml.parse(out).versionName),
                    "编辑生效");
        });

        test("DexIndexCache 并发同键只建一次", () -> {
            final DexIndexCache<String> cache = new DexIndexCache<String>();
            final AtomicInteger loads = new AtomicInteger();
            final CountDownLatch start = new CountDownLatch(1);
            List<Thread> threads = new ArrayList<Thread>();
            final List<String> results =
                    java.util.Collections.synchronizedList(
                            new ArrayList<String>());
            for (int i = 0; i < 4; i++) {
                Thread t = new Thread(new Runnable() {
                    public void run() {
                        try {
                            start.await();
                            results.add(cache.get("k",
                                    new DexIndexCache.Loader<String>() {
                                public String load() throws Throwable {
                                    loads.incrementAndGet();
                                    Thread.sleep(100);
                                    return "v";
                                }
                            }));
                        } catch (Throwable e) {
                            results.add("ERR:" + e);
                        }
                    }
                });
                threads.add(t);
                t.start();
            }
            start.countDown();
            for (Thread t : threads) t.join(5000);
            assertTrue(loads.get() == 1,
                    "只建一次，实际 " + loads.get());
            assertTrue(results.size() == 4
                    && !results.toString().contains("ERR"),
                    "全部成功: " + results);
        });

        test("DexIndexCache 等待可中断、clear 不被旧加载复活", () -> {
            final DexIndexCache<String> cache = new DexIndexCache<String>();
            final CountDownLatch loading = new CountDownLatch(1);
            final CountDownLatch release = new CountDownLatch(1);
            Thread loader = new Thread(new Runnable() {
                public void run() {
                    try {
                        cache.get("k", new DexIndexCache.Loader<String>() {
                            public String load() throws Throwable {
                                loading.countDown();
                                release.await(5, TimeUnit.SECONDS);
                                return "v";
                            }
                        });
                    } catch (Throwable ignored) {}
                }
            });
            loader.start();
            assertTrue(loading.await(5, TimeUnit.SECONDS), "加载开始");
            // 等待者中断应立即退出（旧 synchronized 实现会卡住）
            final List<String> waiterResult =
                    java.util.Collections.synchronizedList(
                            new ArrayList<String>());
            Thread waiter = new Thread(new Runnable() {
                public void run() {
                    try {
                        cache.get("k", new DexIndexCache.Loader<String>() {
                            public String load() { return "other"; }
                        });
                        waiterResult.add("returned");
                    } catch (InterruptedException e) {
                        waiterResult.add("interrupted");
                    } catch (Throwable e) {
                        waiterResult.add("ERR:" + e);
                    }
                }
            });
            waiter.start();
            Thread.sleep(150);
            waiter.interrupt();
            waiter.join(3000);
            assertTrue(waiterResult.contains("interrupted"),
                    "等待者应可中断: " + waiterResult);
            // clear 后旧加载完成不回填
            cache.clear();
            release.countDown();
            loader.join(5000);
            assertTrue(!cache.has("k"), "clear 后旧结果不复活");
            // 之后可正常加载
            String v;
            try {
                v = cache.get("k", new DexIndexCache.Loader<String>() {
                    public String load() { return "v2"; }
                });
            } catch (Throwable e) { throw new AssertionError(e); }
            assertTrue("v2".equals(v) && cache.has("k"), "重新加载");
        });

        test("签名实测：custom 签名 mode/schemes/minSdk", () -> {
            File dir = tempDir("v421-sign");
            try {
                // keytool 生成 PKCS12
                String keytool = System.getProperty("java.home")
                        + File.separator + "bin" + File.separator
                        + "keytool";
                File ks = new File(dir, "test.p12");
                Process proc = new ProcessBuilder(keytool, "-genkeypair",
                        "-keystore", ks.getAbsolutePath(),
                        "-storetype", "PKCS12",
                        "-storepass", "android", "-keypass", "android",
                        "-alias", "mykey", "-keyalg", "RSA",
                        "-keysize", "2048", "-validity", "3650",
                        "-dname", "CN=Test").redirectErrorStream(true)
                        .start();
                byte[] outBytes = readAll(proc.getInputStream());
                assertTrue(proc.waitFor() == 0,
                        "keytool 失败: " + new String(outBytes, "UTF-8"));
                // 未签名包：manifest minSdk=21 + dex
                AxmlBuilder b = baseManifest(21);
                byte[] manifest = finishManifest(b, new int[][]{
                        b.strAttr("label", "App")});
                File unsigned = new File(dir, "unsigned.apk");
                ZipOutputStream zos = new ZipOutputStream(
                        new FileOutputStream(unsigned));
                zos.putNextEntry(new ZipEntry("AndroidManifest.xml"));
                zos.write(manifest);
                zos.closeEntry();
                zos.putNextEntry(new ZipEntry("classes.dex"));
                zos.write(minimalDex());
                zos.closeEntry();
                zos.close();
                File signed = new File(dir, "signed.apk");
                Packer.SignResult sr = Packer.signCustomWithResult(
                        unsigned, signed, ks.getAbsolutePath(),
                        "android", "mykey", "android");
                assertTrue("custom".equals(sr.mode), "mode 实测");
                assertTrue(sr.minSdkVersion == 21,
                        "minSdk 实测=" + sr.minSdkVersion);
                assertTrue(sr.signingMinSdkVersion == 21,
                        "signingMinSdk=" + sr.signingMinSdkVersion);
                assertTrue(sr.schemes.contains("v1")
                        && sr.schemes.contains("v2"),
                        "schemes 实测=" + sr.schemes);
                assertTrue(Verify.signatureProblems(signed,
                        sr.certSha256, sr.minSdkVersion).isEmpty(),
                        "签名校验通过");
                assertTrue(!Verify.measuredSchemes(signed, 21).isEmpty(),
                        "measuredSchemes 非空");
            } finally { deleteTree(dir); }
        });

        System.out.println("V421_ARSC_PACK_TEST pass=" + pass
                + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }

    static byte[] readAll(java.io.InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }
}
