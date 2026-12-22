package com.lvmancang.apkaistudio;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Arsc v420 增强测试：手工构造 resources.arsc（全局 UTF-8 池带 1 条 style、
 * 一个 package、type=string 四条目、两个 config、一条 bag 复杂条目），
 * 验证任意长度池重建、条目级改值、引用一致性检查与文件版快照/不落盘。
 * 不依赖夹具 APK。
 *
 * <p>条目布局（packageId=0x7f, typeId=1）：0 app_name="Hello"（两 config 都有）、
 * 1 greeting="World"（仅默认 config）、2 count=整数 42、3 theme=bag（map 值
 * 引用池中 "shared"）。全局池：["Hello","World","shared","b"]，style 引用 "b"。</p>
 */
public class ArscV420Test {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }

    static void test(String name, Body b) {
        try {
            b.run();
            pass++;
            System.out.println("PASS [arsc-v420] " + name);
        } catch (Throwable e) {
            fail++;
            System.out.println("FAIL [arsc-v420] " + name + " :: " + e);
        }
    }

    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }

    static void assertContains(String text, String needle, String msg) {
        assertTrue(text != null && text.contains(needle),
                msg + " 缺少 <" + needle + "> 实际:\n" + text);
    }

    // ------------------------------------------------------------ arsc 构造器

    static class Fixture {
        byte[] data;
        int appValueDataOff; // 默认 config app_name 值 data 字段绝对偏移（供腐败测试）
    }

    static void put16(ByteArrayOutputStream out, int v) {
        out.write(v & 0xff);
        out.write((v >>> 8) & 0xff);
    }

    static void put32(ByteArrayOutputStream out, int v) {
        put16(out, v);
        put16(out, v >>> 16);
    }

    static void align4(ByteArrayOutputStream out) {
        while (out.size() % 4 != 0) out.write(0);
    }

    static byte[] len8(int v) {
        if (v <= 0x7f) return new byte[]{(byte) v};
        return new byte[]{(byte) (0x80 | (v >>> 8)), (byte) (v & 0xff)};
    }

    /** UTF-8(CESU-8) 字符串池 chunk；同值字符串共享 offset；可选 1 条 style。 */
    static byte[] stringPool(List<String> strings, boolean sortedFlag,
                             int styleNameIndex) throws Exception {
        int styleCount = styleNameIndex >= 0 ? 1 : 0;
        int headerSize = 28;
        int stringsStart = headerSize + (strings.size() + styleCount) * 4;
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        int[] offsets = new int[strings.size()];
        for (int i = 0; i < strings.size(); i++) {
            int dup = strings.indexOf(strings.get(i));
            if (dup < i) {
                offsets[i] = offsets[dup]; // 共享 offset
                continue;
            }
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
            put32(styleData, styleNameIndex);
            put32(styleData, 0);
            put32(styleData, 4);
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
        put32(out, 0x100 | (sortedFlag ? 1 : 0)); // UTF8_FLAG | SORTED?
        put32(out, stringsStart);
        put32(out, stylesStart);
        for (int off : offsets) put32(out, off);
        if (styleCount > 0) put32(out, 0);
        out.write(body.toByteArray());
        out.write(styleData.toByteArray());
        while (out.size() < padded) out.write(0);
        return out.toByteArray();
    }

    /** 简单条目：size/flags/key + value(size,res0,type,data)。 */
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

    /** bag 条目：一个 map，值是字符串池索引。 */
    static byte[] bagEntry(int keyIdx, int stringIndex) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, 16);
        put16(out, 1); // FLAG_COMPLEX
        put32(out, keyIdx);
        put32(out, 0); // parent
        put32(out, 1); // map count
        put32(out, 0x01010001); // map name（任意属性 id）
        put16(out, 8);
        out.write(0);
        out.write(0x03); // string
        put32(out, stringIndex);
        return out.toByteArray();
    }

    /**
     * type chunk。entries[i] 为 null 表示该 config 无此条目（NO_ENTRY）。
     * 返回 chunk 字节；entryValueOffsOut（可选）记录各条目值 data 字段的 chunk 内偏移。
     */
    static byte[] typeChunk(int typeId, byte[][] entries, int[] entryValueOffsOut) throws Exception {
        int configSize = 32;
        int headerSize = 20 + configSize;
        int entriesStart = headerSize + entries.length * 4;
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        int[] offsets = new int[entries.length];
        for (int i = 0; i < entries.length; i++) {
            if (entries[i] == null) {
                offsets[i] = -1;
                continue;
            }
            while (body.size() % 4 != 0) body.write(0);
            offsets[i] = body.size();
            if (entryValueOffsOut != null) {
                entryValueOffsOut[i] = entriesStart + offsets[i] + 12;
            }
            body.write(entries[i], 0, entries[i].length);
        }
        int total = entriesStart + body.size();
        int padded = (total + 3) & ~3;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, 0x0201);
        put16(out, headerSize);
        put32(out, padded);
        out.write(typeId);
        out.write(0); // flags
        put16(out, 0); // reserved
        put32(out, entries.length);
        put32(out, entriesStart);
        put32(out, configSize);
        for (int i = 4; i < configSize; i++) out.write(0);
        for (int off : offsets) put32(out, off);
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

    static Fixture buildArsc(List<String> globalStrings, boolean sortedFlag)
            throws Exception {
        int hello = globalStrings.indexOf("Hello");
        int world = globalStrings.indexOf("World");
        int shared = globalStrings.indexOf("shared");
        int bTag = globalStrings.indexOf("b");
        byte[] globalPool = stringPool(globalStrings, sortedFlag, bTag);
        byte[] typePool = stringPool(Arrays.asList("string"), false, -1);
        byte[] keyPool = stringPool(
                Arrays.asList("app_name", "greeting", "count", "theme"), false, -1);
        byte[] spec = typeSpec(1, 4);
        int[] valueOffs = new int[4];
        byte[] typeDefault = typeChunk(1, new byte[][]{
                simpleEntry(0, 0x03, hello),
                simpleEntry(1, 0x03, world),
                simpleEntry(2, 0x10, 42),
                bagEntry(3, shared),
        }, valueOffs);
        byte[] typeCfg2 = typeChunk(1, new byte[][]{
                simpleEntry(0, 0x03, hello),
                null,
                simpleEntry(2, 0x10, 43),
                null,
        }, null);

        int pkgHeader = 288;
        int typeStringsOff = pkgHeader;
        int keyStringsOff = typeStringsOff + typePool.length;
        int specOff = keyStringsOff + keyPool.length;
        int typeDefaultOff = specOff + spec.length;
        int typeCfg2Off = typeDefaultOff + typeDefault.length;
        int pkgSize = typeCfg2Off + typeCfg2.length;

        ByteArrayOutputStream pkg = new ByteArrayOutputStream();
        put16(pkg, 0x0200);
        put16(pkg, pkgHeader);
        put32(pkg, pkgSize);
        put32(pkg, 0x7f);
        String name = "com.example";
        for (int i = 0; i < 128; i++) {
            put16(pkg, i < name.length() ? name.charAt(i) : 0);
        }
        put32(pkg, typeStringsOff);
        put32(pkg, 0); // lastPublicType
        put32(pkg, keyStringsOff);
        put32(pkg, 0); // lastPublicKey
        put32(pkg, 0); // typeIdOffset
        pkg.write(typePool);
        pkg.write(keyPool);
        pkg.write(spec);
        pkg.write(typeDefault);
        pkg.write(typeCfg2);

        int tableHeader = 12;
        int total = tableHeader + globalPool.length + pkg.size();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, 0x0002);
        put16(out, tableHeader);
        put32(out, total);
        put32(out, 1); // packageCount
        out.write(globalPool);
        out.write(pkg.toByteArray());

        Fixture f = new Fixture();
        f.data = out.toByteArray();
        f.appValueDataOff = tableHeader + globalPool.length + typeDefaultOff + valueOffs[0];
        return f;
    }

    static Fixture sample() throws Exception {
        return buildArsc(Arrays.asList("Hello", "World", "shared", "b"), false);
    }

    static Arsc.StringEntry find(List<Arsc.StringEntry> list, String key, int cfg) {
        for (Arsc.StringEntry e : list) {
            if (e.key.equals(key) && e.configIndex == cfg) return e;
        }
        return null;
    }

    // ------------------------------------------------------------ 测试

    public static void main(String[] args) throws Exception {
        final Fixture fx = sample();
        final byte[] arsc = fx.data;

        test("夹具一致性检查通过且计数正确", () -> {
            Arsc.ConsistencyReport r = Arsc.checkConsistency(arsc);
            assertTrue(r.ok, r.summary());
            assertTrue(r.packagesParsed == 1 && r.packageCount == 1, "package 数");
            assertTrue(r.globalStringCount == 4, "全局池 4");
            assertTrue(r.typeChunks == 2, "type chunk 2");
            assertTrue(r.stringEntryValues == 3,
                    "字符串值条目 3（app x2 + greeting）实际 " + r.stringEntryValues);
            assertTrue(r.maxReferencedStringIndex == 3,
                    "最大引用索引 3（style 引用 b）实际 " + r.maxReferencedStringIndex);
            Arsc.Info info = Arsc.info(arsc);
            assertTrue(info.globalStyleCount == 1 && info.utf8, "info style/utf8");
        });

        test("listStringEntries 条目/键/resId/config", () -> {
            List<Arsc.StringEntry> list = Arsc.listStringEntries(arsc, 0);
            assertTrue(list.size() == 3, "3 条实际 " + list.size() + " " + list);
            Arsc.StringEntry app = find(list, "app_name", 0);
            assertTrue(app != null && "Hello".equals(app.value), "app_name cfg0");
            assertTrue(app.resId == 0x7f010000, "resId " + app.resIdText());
            assertTrue("string".equals(app.typeName)
                    && "com.example".equals(app.packageName), "type/package 名");
            assertTrue(find(list, "greeting", 1) == null, "greeting cfg1 缺失");
            assertTrue("Hello".equals(find(list, "app_name", 1).value), "app_name cfg1");
        });

        test("replaceStringAnyLength 变长+emoji，输入不变，条目值同步", () -> {
            byte[] before = arsc.clone();
            String newVal = "你好，世界！这是一个明显更长的应用名称 😀😀";
            Arsc.EditResult r = Arsc.replaceStringAnyLength(arsc, "Hello", newVal);
            assertTrue(r.entries == 1 && r.data != null, "命中 1 条池条目");
            assertTrue(Arrays.equals(before, arsc), "输入不修改");
            assertTrue(Arsc.checkConsistency(r.data).ok, "重建后一致性");
            List<Arsc.StringEntry> list = Arsc.listStringEntries(r.data, 0);
            assertTrue(newVal.equals(find(list, "app_name", 0).value), "cfg0 新值");
            assertTrue(newVal.equals(find(list, "app_name", 1).value), "cfg1 新值");
            assertTrue(Arsc.info(r.data).globalStyleCount == 1, "style 保留");
        });

        test("replaceStringAnyLength 未命中 data=null", () -> {
            Arsc.EditResult r = Arsc.replaceStringAnyLength(arsc, "不存在", "x");
            assertTrue(r.entries == 0 && r.data == null, "未命中不产出");
        });

        test("replaceStringAtAnyLength 共享 offset 仅本条变化", () -> {
            Fixture dup = buildArsc(
                    Arrays.asList("Hello", "Hello", "World", "shared", "b"), false);
            // app_name->index0, greeting->index2(World)；index1 与 index0 共享 offset
            Arsc.EditResult r = Arsc.replaceStringAtAnyLength(dup.data, 0, "Changed!");
            assertTrue(r.entries == 1, "entries=1");
            List<Arsc.Entry> pool = Arsc.listStrings(r.data, null, 100);
            assertTrue("Changed!".equals(pool.get(0).value), "index0 已改");
            assertTrue("Hello".equals(pool.get(1).value),
                    "共享 offset 的 index1 保持原值，实际 " + pool.get(1).value);
            assertContains(r.note, "共享 offset", "note 明示共享");
        });

        test("addString 追加与复用、孤儿警告", () -> {
            Arsc.EditResult r = Arsc.addString(arsc, "brand new");
            assertTrue(r.appended && r.newIndex == 4, "追加 index=4");
            assertTrue(Arsc.countStrings(r.data, null) == 5, "池变 5");
            assertTrue(!r.warnings.isEmpty(), "孤儿警告");
            assertTrue(Arsc.checkConsistency(r.data).ok, "一致性");
            Arsc.EditResult r2 = Arsc.addString(arsc, "World");
            assertTrue(!r2.appended && r2.newIndex == 1, "复用已有 index=1");
        });

        test("setStringEntryValue resId 全 config 改值（追加新串）", () -> {
            String newVal = "My Longer App Name 应用程序";
            Arsc.EditResult r = Arsc.setStringEntryValue(arsc, 0x7f010000, newVal);
            assertTrue(r.entries == 2, "两 config 都改，实际 " + r.entries);
            assertTrue(r.appended && r.newIndex == 4 && r.oldIndex == 0, "池索引 0->4");
            List<Arsc.StringEntry> list = Arsc.listStringEntries(r.data, 0);
            assertTrue(newVal.equals(find(list, "app_name", 0).value), "cfg0");
            assertTrue(newVal.equals(find(list, "app_name", 1).value), "cfg1");
            assertTrue("World".equals(find(list, "greeting", 0).value), "其它条目不受影响");
            assertTrue(Arsc.checkConsistency(r.data).ok, "一致性");
        });

        test("setStringEntryValue 指定 config 只改该 config（复用已有串）", () -> {
            Arsc.EditResult r = Arsc.setStringEntryValue(
                    arsc, 0x7f, 1, 0, 1, "World");
            assertTrue(r.entries == 1 && !r.appended && r.newIndex == 1, "复用 World");
            List<Arsc.StringEntry> list = Arsc.listStringEntries(r.data, 0);
            assertTrue("Hello".equals(find(list, "app_name", 0).value), "cfg0 不变");
            assertTrue("World".equals(find(list, "app_name", 1).value), "cfg1 已改");
        });

        test("setStringEntryValue 拒绝非字符串/bag/不存在条目", () -> {
            String[] errors = new String[3];
            try {
                Arsc.setStringEntryValue(arsc, 0x7f010002, "x"); // count 整数
            } catch (IllegalArgumentException e) {
                errors[0] = e.getMessage();
            }
            try {
                Arsc.setStringEntryValue(arsc, 0x7f010003, "x"); // theme bag
            } catch (IllegalArgumentException e) {
                errors[1] = e.getMessage();
            }
            try {
                Arsc.setStringEntryValue(arsc, 0x7f010009, "x"); // 不存在
            } catch (IllegalArgumentException e) {
                errors[2] = e.getMessage();
            }
            assertTrue(errors[0] != null && errors[0].contains("not string"),
                    "整数条目拒绝: " + errors[0]);
            assertTrue(errors[1] != null && errors[1].contains("complex"),
                    "bag 拒绝: " + errors[1]);
            assertTrue(errors[2] != null, "不存在条目拒绝");
        });

        test("一致性检查抓出字符串索引越界与截断", () -> {
            byte[] bad = arsc.clone();
            Axml.put32(bad, fx.appValueDataOff, 999);
            Arsc.ConsistencyReport r = Arsc.checkConsistency(bad);
            assertTrue(!r.ok, "应报问题");
            assertContains(r.summary(), "pool index 999", "越界索引");
            byte[] truncated = Arrays.copyOf(arsc, arsc.length - 10);
            assertTrue(!Arsc.checkConsistency(truncated).ok, "截断应报问题");
            assertTrue(!Arsc.checkConsistency(new byte[]{1, 2, 3}).ok, "垃圾输入不抛异常");
        });

        test("SORTED 标志在破坏排序的替换后被清除", () -> {
            // 池已排序：Hello < World < b < shared（大写 < 小写）
            Fixture sorted = buildArsc(
                    Arrays.asList("Hello", "World", "b", "shared"), true);
            assertTrue(Arsc.info(sorted.data).sortedFlag, "夹具带 SORTED");
            Arsc.EditResult r = Arsc.replaceStringAnyLength(
                    sorted.data, "Hello", "zzzzzz");
            assertTrue(!Arsc.info(r.data).sortedFlag, "排序破坏后 SORTED 应清除");
            Arsc.ConsistencyReport report = Arsc.checkConsistency(r.data);
            assertTrue(report.ok, report.summary());
            for (String w : report.warnings) {
                assertTrue(!w.contains("SORTED"), "不应再有 SORTED 警告: " + w);
            }
        });

        test("超长字符串触发 UTF-16 池转换且可再编辑", () -> {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 40000; i++) sb.append('x');
            String huge = sb.toString();
            Arsc.EditResult r = Arsc.replaceStringAnyLength(arsc, "Hello", huge);
            assertTrue(!Arsc.info(r.data).utf8, "应转 UTF-16 池");
            List<Arsc.StringEntry> list = Arsc.listStringEntries(r.data, 0);
            assertTrue(huge.equals(find(list, "app_name", 0).value), "超长值复读");
            assertTrue(Arsc.checkConsistency(r.data).ok, "一致性");
            Arsc.EditResult r2 = Arsc.setStringEntryValue(r.data, 0x7f010000, "短");
            assertTrue("短".equals(
                    find(Arsc.listStringEntries(r2.data, 0), "app_name", 0).value),
                    "UTF-16 池上再改值");
        });

        test("文件版改值成功快照，失败不落盘", () -> {
            File dir = Files.createTempDirectory("arsc-test").toFile();
            File f = new File(dir, "resources.arsc");
            Files.write(f.toPath(), arsc);
            Arsc.EditResult r = Arsc.setStringEntryValueFile(f, 0x7f010001, "世界你好");
            assertTrue(r.snapshotPath != null && new File(r.snapshotPath).isFile(),
                    "快照存在");
            assertTrue(Arrays.equals(
                    Files.readAllBytes(new File(r.snapshotPath).toPath()), arsc),
                    "快照为原文件");
            byte[] after = Files.readAllBytes(f.toPath());
            assertTrue("世界你好".equals(
                    find(Arsc.listStringEntries(after, 0), "greeting", 0).value),
                    "落盘新值");
            int filesBefore = dir.list().length;
            boolean threw = false;
            try {
                Arsc.setStringEntryValueFile(f, 0x7f010002, "x");
            } catch (IllegalArgumentException e) {
                threw = true;
            }
            assertTrue(threw, "整数条目文件版应抛异常");
            assertTrue(Arrays.equals(Files.readAllBytes(f.toPath()), after),
                    "失败后文件不变");
            assertTrue(dir.list().length == filesBefore, "失败不产生新快照");
            // 未命中整串替换文件版不写
            Arsc.EditResult miss = Arsc.replaceStringAnyLengthFile(f, "不存在", "y");
            assertTrue(miss.entries == 0 && miss.snapshotPath == null, "未命中不写");
            assertTrue(dir.list().length == filesBefore, "未命中不产生快照");
        });

        test("等长旧 API 仍可用（回归）", () -> {
            byte[] data = arsc.clone();
            int n = Arsc.replaceString(data, "Hello", "Hallo");
            assertTrue(n == 1, "等长替换命中 1");
            assertTrue("Hallo".equals(
                    find(Arsc.listStringEntries(data, 0), "app_name", 0).value),
                    "等长替换生效");
        });

        System.out.println("ARSC_V420_TEST pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
