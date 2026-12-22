package com.lvmancang.apkaistudio;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * v4.2.2 Java 侧残留复现/回归测试：
 * InjectGuard shell 变体（命令替换逐个递归、sort/logcat 粘连选项、
 * find -fprint0、tar --create、sed --in-place、awk/sed 写、解释器 stdin）、
 * 跨 dex 重复定义计数、arsc spec/别名/悬空引用/config。
 * 自带最小 dex/arsc 构造器，不依赖夹具 APK。
 */
public class V422JavaTest {
    static int pass = 0, fail = 0;
    static final String WS = "/sdcard/apkstudio/ws1";
    static final String MAIN = "Lcom/example/Main;";
    static final String OBJECT = "Ljava/lang/Object;";

    interface Body { void run() throws Exception; }

    static void test(String name, Body b) {
        try {
            b.run();
            pass++;
            System.out.println("PASS [v422] " + name);
        } catch (Throwable e) {
            fail++;
            System.out.println("FAIL [v422] " + name + " :: " + e);
        }
    }

    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }

    static void assertContains(String text, String needle, String msg) {
        assertTrue(text != null && text.contains(needle),
                msg + " 缺少 <" + needle + "> 实际:\n" + text);
    }

    static boolean blocked(String cmd) {
        return !InjectGuard.shellBlockReason(cmd, WS).isEmpty();
    }

    static void assertBlocked(String... cmds) {
        for (String c : cmds)
            assertTrue(blocked(c), "应拦截: " + c);
    }

    static void assertAllowed(String... cmds) {
        for (String c : cmds)
            assertTrue(!blocked(c), "应放行: " + c + " :: "
                    + InjectGuard.shellBlockReason(c, WS));
    }

    // ------------------------------------------------------------ dex 构造器
    // 单类 MAIN（可重复 class_def），静态方法 ()I + 可选实例字段 count:I。

    static byte[] dexWith(String[] methodNames, boolean withField,
                          int constValue, int classDefCopies)
            throws Exception {
        Set<String> strings = new LinkedHashSet<String>();
        strings.add(MAIN); strings.add(OBJECT); strings.add("I");
        if (withField) strings.add("count");
        for (String m : methodNames) strings.add(m);
        List<String> sortedStrings = new ArrayList<String>(strings);
        Collections.sort(sortedStrings);
        Map<String, Integer> sIdx = new HashMap<String, Integer>();
        for (int i = 0; i < sortedStrings.size(); i++)
            sIdx.put(sortedStrings.get(i), i);
        List<String> types = Arrays.asList(MAIN, OBJECT, "I");
        List<String> sortedTypes = new ArrayList<String>(types);
        Collections.sort(sortedTypes, new Comparator<String>() {
            public int compare(String a, String b) {
                return sIdx.get(a) - sIdx.get(b);
            }
        });
        Map<String, Integer> tIdx = new HashMap<String, Integer>();
        for (int i = 0; i < sortedTypes.size(); i++)
            tIdx.put(sortedTypes.get(i), i);
        List<String> methods = new ArrayList<String>(
                Arrays.asList(methodNames));
        Collections.sort(methods, new Comparator<String>() {
            public int compare(String a, String b) {
                return sIdx.get(a) - sIdx.get(b);
            }
        });
        Map<String, Integer> mIdx = new HashMap<String, Integer>();
        for (int i = 0; i < methods.size(); i++) mIdx.put(methods.get(i), i);

        int header = 0x70;
        int stringIdsOff = header;
        int typeIdsOff = stringIdsOff + sortedStrings.size() * 4;
        int protoIdsOff = typeIdsOff + sortedTypes.size() * 4;
        int fieldIdsOff = protoIdsOff + 12;
        int methodIdsOff = fieldIdsOff + (withField ? 8 : 0);
        int classDefsOff = methodIdsOff + methods.size() * 8;
        int dataOff = classDefsOff + classDefCopies * 32;

        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int[] stringDataOff = new int[sortedStrings.size()];
        for (int i = 0; i < sortedStrings.size(); i++) {
            stringDataOff[i] = dataOff + data.size();
            String s = sortedStrings.get(i);
            writeUleb(data, s.length());
            data.write(DexTools.encodeMutf8(s));
            data.write(0);
        }
        int[] classDataOff = new int[classDefCopies];
        for (int copy = 0; copy < classDefCopies; copy++) {
            int[] codeOff = new int[methods.size()];
            for (int i = 0; i < methods.size(); i++) {
                while ((dataOff + data.size()) % 4 != 0) data.write(0);
                codeOff[i] = dataOff + data.size();
                write16(data, 1); write16(data, 0);
                write16(data, 0); write16(data, 0);
                write32(data, 0); write32(data, 2);
                write16(data, 0x12 | ((constValue & 0xf) << 8));
                write16(data, 0x0f);
            }
            classDataOff[copy] = dataOff + data.size();
            writeUleb(data, 0);
            writeUleb(data, withField ? 1 : 0);
            writeUleb(data, methods.size());
            writeUleb(data, 0);
            if (withField) { writeUleb(data, 0); writeUleb(data, 0x1); }
            int prev = 0;
            for (String m : methods) {
                int id = mIdx.get(m);
                writeUleb(data, id - prev);
                writeUleb(data, 0x9);
                writeUleb(data, codeOff[mIdx.get(m)]);
                prev = id;
            }
        }
        byte[] dex = new byte[dataOff + data.size()];
        System.arraycopy("dex\n039\0".getBytes("UTF-8"), 0, dex, 0, 8);
        put32(dex, 32, dex.length);
        put32(dex, 36, header);
        put32(dex, 40, 0x12345678);
        put32(dex, 56, sortedStrings.size()); put32(dex, 60, stringIdsOff);
        put32(dex, 64, sortedTypes.size());   put32(dex, 68, typeIdsOff);
        put32(dex, 72, 1);                   put32(dex, 76, protoIdsOff);
        put32(dex, 80, withField ? 1 : 0);    put32(dex, 84, fieldIdsOff);
        put32(dex, 88, methods.size());       put32(dex, 92, methodIdsOff);
        put32(dex, 96, classDefCopies);       put32(dex, 100, classDefsOff);
        put32(dex, 104, data.size());         put32(dex, 108, dataOff);
        for (int i = 0; i < sortedStrings.size(); i++)
            put32(dex, stringIdsOff + i * 4, stringDataOff[i]);
        for (int i = 0; i < sortedTypes.size(); i++)
            put32(dex, typeIdsOff + i * 4, sIdx.get(sortedTypes.get(i)));
        put32(dex, protoIdsOff, sIdx.get("I"));
        put32(dex, protoIdsOff + 4, tIdx.get("I"));
        put32(dex, protoIdsOff + 8, 0);
        if (withField) {
            put16(dex, fieldIdsOff, tIdx.get(MAIN));
            put16(dex, fieldIdsOff + 2, tIdx.get("I"));
            put32(dex, fieldIdsOff + 4, sIdx.get("count"));
        }
        for (int i = 0; i < methods.size(); i++) {
            int at = methodIdsOff + i * 8;
            put16(dex, at, tIdx.get(MAIN));
            put16(dex, at + 2, 0);
            put32(dex, at + 4, sIdx.get(methods.get(i)));
        }
        for (int copy = 0; copy < classDefCopies; copy++) {
            int at = classDefsOff + copy * 32;
            put32(dex, at, tIdx.get(MAIN));
            put32(dex, at + 4, 0x1);
            put32(dex, at + 8, tIdx.get(OBJECT));
            put32(dex, at + 16, -1);
            put32(dex, at + 24, classDataOff[copy]);
        }
        System.arraycopy(data.toByteArray(), 0, dex, dataOff, data.size());
        DexTools.fixChecksums(dex);
        return dex;
    }

    static void writeUleb(ByteArrayOutputStream out, int v) {
        int x = v;
        do {
            int b = x & 0x7f;
            x >>>= 7;
            out.write(x != 0 ? b | 0x80 : b);
        } while (x != 0);
    }

    static void write16(ByteArrayOutputStream out, int v) {
        out.write(v & 0xff);
        out.write((v >>> 8) & 0xff);
    }

    static void write32(ByteArrayOutputStream out, int v) {
        write16(out, v);
        write16(out, v >>> 16);
    }

    static void put16(byte[] d, int off, int v) {
        d[off] = (byte) v;
        d[off + 1] = (byte) (v >>> 8);
    }

    static void put32(byte[] d, int off, int v) {
        put16(d, off, v);
        put16(d, off + 2, v >>> 16);
    }

    // ------------------------------------------------------------ arsc 构造器

    static void put16(ByteArrayOutputStream out, int v) { write16(out, v); }
    static void put32(ByteArrayOutputStream out, int v) { write32(out, v); }

    static byte[] len8(int v) {
        if (v <= 0x7f) return new byte[]{(byte) v};
        return new byte[]{(byte) (0x80 | (v >>> 8)), (byte) (v & 0xff)};
    }

    static byte[] stringPool(List<String> strings) throws Exception {
        int headerSize = 28;
        int stringsStart = headerSize + strings.size() * 4;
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
        int total = stringsStart + body.size();
        int padded = (total + 3) & ~3;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, 0x0001); put16(out, headerSize); put32(out, padded);
        put32(out, strings.size()); put32(out, 0); put32(out, 0x100);
        put32(out, stringsStart); put32(out, 0);
        for (int off : offsets) put32(out, off);
        out.write(body.toByteArray());
        while (out.size() < padded) out.write(0);
        return out.toByteArray();
    }

    static byte[] simpleEntry(int keyIdx, int dataType, int dataValue) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, 8); put16(out, 0); put32(out, keyIdx);
        put16(out, 8); out.write(0); out.write(dataType);
        put32(out, dataValue);
        return out.toByteArray();
    }

    /** complex(bag) entry：parent + maps{attrResId,dataType,dataValue}。 */
    static byte[] complexEntry(int keyIdx, int parent, int[][] maps) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, 16); put16(out, 0x0001); put32(out, keyIdx);
        put32(out, parent); put32(out, maps.length);
        for (int[] m : maps) {
            put32(out, m[0]);
            put16(out, 8); out.write(0); out.write(m[1]);
            put32(out, m[2]);
        }
        return out.toByteArray();
    }

    static byte[] typeSpec(int typeId, int entryCount) {
        return typeSpecRaw(typeId, entryCount, 16 + entryCount * 4, 16);
    }

    /** 可构造截断/畸形 header 的 spec。 */
    static byte[] typeSpecRaw(int typeId, int entryCount, int chunkSize,
                              int headerSize) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, 0x0202); put16(out, headerSize); put32(out, chunkSize);
        out.write(typeId); out.write(0); put16(out, 0);
        put32(out, entryCount);
        while (out.size() < chunkSize) put32(out, 0);
        byte[] b = out.toByteArray();
        return b.length == chunkSize ? b
                : Arrays.copyOf(b, chunkSize);
    }

    static class TypeChunkOpts {
        int flags = 0;
        int configSize = 32;      // config.size 字段值
        int headerSize = -1;      // -1 = 20+configSize
        int entriesStart = -1;    // -1 = header+offset 表
        int[] explicitOffsets;    // 非 null 时用它作 offset 表（别名构造）
        byte[] configBytes;       // 非 null 时填充 config 区（长度=configSize）
    }

    /** entries[i] 为 null 表示 NO_ENTRY（normal 编码）。 */
    static byte[] typeChunk(int typeId, byte[][] entries, TypeChunkOpts o)
            throws Exception {
        if (o == null) o = new TypeChunkOpts();
        int headerSize = o.headerSize >= 0 ? o.headerSize
                : 20 + o.configSize;
        int tableBytes = entries.length * 4;
        int entriesStart = o.entriesStart >= 0 ? o.entriesStart
                : headerSize + tableBytes;
        while (entriesStart % 4 != 0) entriesStart++;
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        int[] offsets = new int[entries.length];
        for (int i = 0; i < entries.length; i++) {
            if (entries[i] == null) { offsets[i] = -1; continue; }
            while (body.size() % 4 != 0) body.write(0);
            offsets[i] = body.size();
            body.write(entries[i], 0, entries[i].length);
        }
        if (o.explicitOffsets != null) offsets = o.explicitOffsets;
        int total = entriesStart + body.size();
        int padded = (total + 3) & ~3;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, 0x0201); put16(out, headerSize); put32(out, padded);
        out.write(typeId); out.write(o.flags); put16(out, 0);
        put32(out, entries.length); put32(out, entriesStart);
        // config 区：首 u32 = configSize，其余按 configBytes/0 填充到 headerSize
        if (headerSize > 20) {
            put32(out, o.configSize);
            for (int i = 4; i < headerSize - 20; i++) {
                int v = o.configBytes != null && i < o.configBytes.length
                        ? o.configBytes[i] & 0xff : 0;
                out.write(v);
            }
        }
        for (int off : offsets) put32(out, off);
        while (out.size() < entriesStart) out.write(0);
        out.write(body.toByteArray());
        while (out.size() < padded) out.write(0);
        return out.toByteArray();
    }

    static class Pkg {
        int packageId = 0x7f;
        int typeIdOffset = 0;
        List<String> typeNames = Arrays.asList("string", "color");
        List<String> keyNames = Arrays.asList(
                "app_name", "greeting", "count", "theme");
        List<byte[]> subChunks = new ArrayList<byte[]>();
    }

    static byte[] buildArsc(List<String> globalStrings, Pkg... pkgs)
            throws Exception {
        byte[] globalPool = stringPool(globalStrings);
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        for (Pkg p : pkgs) {
            byte[] typePool = stringPool(p.typeNames);
            byte[] keyPool = stringPool(p.keyNames);
            int pkgHeader = 288;
            int typeStringsOff = pkgHeader;
            int keyStringsOff = typeStringsOff + typePool.length;
            int subOff = keyStringsOff + keyPool.length;
            int pkgSize = subOff;
            for (byte[] c : p.subChunks) pkgSize += c.length;
            ByteArrayOutputStream pkg = new ByteArrayOutputStream();
            put16(pkg, 0x0200); put16(pkg, pkgHeader); put32(pkg, pkgSize);
            put32(pkg, p.packageId);
            String name = "com.example";
            for (int i = 0; i < 128; i++)
                put16(pkg, i < name.length() ? name.charAt(i) : 0);
            put32(pkg, typeStringsOff); put32(pkg, 0);
            put32(pkg, keyStringsOff); put32(pkg, 0);
            put32(pkg, p.typeIdOffset);
            pkg.write(typePool);
            pkg.write(keyPool);
            for (byte[] c : p.subChunks) pkg.write(c);
            all.write(pkg.toByteArray());
        }
        int total = 12 + globalPool.length + all.size();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        put16(out, 0x0002); put16(out, 12); put32(out, total);
        put32(out, pkgs.length);
        out.write(globalPool);
        out.write(all.toByteArray());
        return out.toByteArray();
    }

    /** 标准好 arsc：spec(1,4) + type1 两字符串一整数一空。 */
    static byte[] normalArsc() throws Exception {
        Pkg p = new Pkg();
        p.subChunks.add(typeSpec(1, 4));
        p.subChunks.add(typeChunk(1, new byte[][]{
                simpleEntry(0, 0x03, 0), simpleEntry(1, 0x03, 1),
                simpleEntry(2, 0x10, 42), null}, null));
        return buildArsc(Arrays.asList("Hello", "World", "b"), p);
    }

    static void assertArscWarning(byte[] arsc, String needle, String msg) {
        Arsc.ConsistencyReport r = Arsc.checkConsistency(arsc);
        assertTrue(r.ok, msg + " 应只 warning 不阻断: " + r.summary());
        if (needle != null)
            assertContains(r.warnings.toString(), needle, msg);
    }

    static void assertArscProblem(byte[] arsc, String needle, String msg) {
        Arsc.ConsistencyReport r = Arsc.checkConsistency(arsc);
        assertTrue(!r.ok, msg + " 应 problem: " + r.summary());
        if (needle != null)
            assertContains(r.problems.toString(), needle, msg);
    }

    // ------------------------------------------------------------ 测试

    public static void main(String[] args) throws Exception {

        test("命令替换逐个递归（第二个/反引号/嵌套/引号内括号）", () -> {
            assertBlocked(
                    "echo $(cat /tmp/a) $(rm " + WS + "/a.txt)",
                    "echo `cat /tmp/a` `rm " + WS + "/a.txt`",
                    "echo $(echo $(rm " + WS + "/a.txt))",
                    "echo $(echo ')') $(rm " + WS + "/a.txt)",
                    "echo \"x $(cat /tmp/a) y $(rm " + WS + "/a.txt)\"",
                    "echo $(cat /tmp/a) `rm " + WS + "/a.txt`",
                    "cat <(rm " + WS + "/a.txt)",
                    "echo $(sh -c 'rm " + WS + "/a.txt')",
                    "sh -c 'cat /tmp/a'; sh -c 'rm " + WS + "/a.txt'",
                    "bash -lc 'rm " + WS + "/a.txt'",
                    "su --command='rm " + WS + "/a.txt'",
                    "env FOO=1 rm " + WS + "/a.txt",
                    "env -u FOO rm " + WS + "/a.txt",
                    "xargs -a /tmp/list rm " + WS + "/a.txt",
                    "env -S 'rm " + WS + "/a.txt'",
                    "sudo -u root rm " + WS + "/a.txt",
                    "sudo -i",
                    "echo \"don't $(rm " + WS + "/a.txt)\"");
            assertAllowed(
                    "echo $(cat " + WS + "/a.txt) $(cat /tmp/b)",
                    "echo '$(rm " + WS + "/a.txt)'",
                    "echo \\$(rm " + WS + "/a.txt)",
                    "cat <(cat " + WS + "/a.txt)",
                    "sh -c 'cat " + WS + "/a.txt'",
                    "echo $((1 + 2))",
                    "grep -E 'error|mount' " + WS + "/a.txt");
        });

        test("sort/logcat 粘连选项与长选项", () -> {
            assertBlocked(
                    "sort -o" + WS + "/a.txt " + WS + "/a.txt",
                    "sort -ro" + WS + "/a.txt " + WS + "/a.txt",
                    "sort --output=" + WS + "/a.txt " + WS + "/a.txt",
                    "sort --output " + WS + "/a.txt " + WS + "/a.txt",
                    "sort -o /tmp/a.txt " + WS + "/a.txt",
                    "logcat -f" + WS + "/log.txt",
                    "logcat -df" + WS + "/log.txt",
                    "logcat --file=" + WS + "/log.txt",
                    "logcat -v threadtime -f" + WS + "/log.txt",
                    "curl -o" + WS + "/a.txt http://example.com/a");
            assertAllowed(
                    "sort " + WS + "/a.txt",
                    "sort -k2,2 " + WS + "/a.txt",
                    "sort -t: -k2 " + WS + "/a.txt",
                    "sort -to " + WS + "/a.txt",
                    "logcat -d -t 100",
                    "logcat -v threadtime -d",
                    "logcat --pid=123 -d");
        });

        test("find -fprint0 / tar --create / sed --in-place", () -> {
            assertBlocked(
                    "find " + WS + " -fprint0 /tmp/list",
                    "find " + WS + " -fprintf /tmp/list '%p\\n'",
                    "tar --create -f /tmp/x.tar " + WS,
                    "tar --extract -f /tmp/x.tar",
                    "tar -f /tmp/x.tar -c " + WS,
                    "tar --file=/tmp/x.tar --create " + WS,
                    "tar --append -f /tmp/x.tar " + WS + "/a.txt",
                    "tar -rf /tmp/x.tar " + WS + "/a.txt",
                    "sed --in-place 's/a/b/' " + WS + "/a.txt",
                    "sed --in-place=.bak 's/a/b/' " + WS + "/a.txt",
                    "sed -i.bak 's/a/b/' " + WS + "/a.txt");
            assertAllowed(
                    "find " + WS + " -name '*.txt' -print0",
                    "tar tf /tmp/x.tar",
                    "tar --list -f /tmp/x.tar",
                    "tar -tf /tmp/x.tar",
                    "tar --list --file=/tmp/x.tar",
                    "sed -n '1,5p' " + WS + "/a.txt");
        });

        test("awk/sed 写形式", () -> {
            assertBlocked(
                    "sed -n 'w " + WS + "/out.txt' " + WS + "/a.txt",
                    "sed 's/a/b/w " + WS + "/out.txt' " + WS + "/a.txt",
                    "sed 's/a/b/e' " + WS + "/a.txt",
                    "sed -n '1e rm " + WS + "/a.txt' " + WS + "/a.txt",
                    "sed -f /tmp/script.sed " + WS + "/a.txt",
                    "sed --file=/tmp/script.sed " + WS + "/a.txt",
                    "awk '{print > \"" + WS + "/out.txt\"}' " + WS + "/a.txt",
                    "awk '{print >> \"" + WS + "/out.txt\"}' " + WS + "/a.txt",
                    "awk 'BEGIN{system(\"rm " + WS + "/a.txt\")}'",
                    "awk '{print | \"tee " + WS + "/out.txt\"}' " + WS + "/a.txt",
                    "awk '\"cat " + WS + "/a.txt\" | getline x'",
                    "awk -f /tmp/prog.awk " + WS + "/a.txt",
                    "awk -i inplace '{print}' " + WS + "/a.txt",
                    "gawk -i inplace '{print}' " + WS + "/a.txt");
            assertAllowed(
                    "sed 's/w/x/' " + WS + "/a.txt",
                    "sed 's/a/w/' " + WS + "/a.txt",
                    "sed 's/a/b/g' " + WS + "/a.txt",
                    "sed -n '/error/p' " + WS + "/a.txt",
                    "awk '{print $1}' " + WS + "/a.txt",
                    "awk '$1 > 5 {print}' " + WS + "/a.txt",
                    "awk '{print ($1 > 5)}' " + WS + "/a.txt",
                    "awk -F: '{print $1}' " + WS + "/a.txt",
                    "awk '{print \"a>b\"}' " + WS + "/a.txt");
        });

        test("解释器 stdin 执行", () -> {
            assertBlocked(
                    "echo x | python3",
                    "python3",
                    "python3 -",
                    "python3 -u",
                    "python3 - < /tmp/script.py",
                    "node",
                    "node -",
                    "perl",
                    "ruby -",
                    "php",
                    "lua",
                    "echo x | lua",
                    "sh -",
                    "bash -s",
                    "sh -x",
                    "python3 -m http.server",
                    "node -r ./evil.js -e 'console.log(1)'",
                    "echo hi | bash");
            assertAllowed(
                    "python3 -c 'print(1+1)'",
                    "python3 --version",
                    "node -e 'console.log(1)'",
                    "node --version",
                    "sh -c 'cat " + WS + "/a.txt'");
        });

        test("跨 dex 重复定义 definitionCount 计数并警告", () -> {
            byte[] d0 = dexWith(new String[]{"answer"}, true, 1, 1);
            byte[] d1 = dexWith(new String[]{"answer", "extra"}, true, 2, 1);
            assertTrue(DexTools.validateError(d0) == null,
                    "d0 valid: " + DexTools.validateError(d0));
            assertTrue(DexTools.validateError(d1) == null,
                    "d1 valid: " + DexTools.validateError(d1));
            DexIndex idx = DexIndex.of(d0, d1);
            DexIndex.MethodEntry answer = null, extra = null;
            for (DexIndex.MethodEntry m : idx.methods()) {
                if (m.full.equals(MAIN + "->answer()I")) answer = m;
                if (m.full.equals(MAIN + "->extra()I")) extra = m;
            }
            assertTrue(answer != null && answer.defined
                    && answer.dexIndex == 0, "answer 首定义 dex0");
            assertTrue(answer.definitionCount == 2,
                    "跨 dex 重复定义应计数 2，实际 "
                            + answer.definitionCount);
            // 只在第二个（重复类）dex 里定义的方法也不能报 referenced-only
            assertTrue(extra != null && extra.defined
                    && extra.dexIndex == 1 && extra.definitionCount == 1,
                    "extra 应 defined@dex1: defined=" + extra.defined
                            + " dex=" + extra.dexIndex);
            DexIndex.FieldEntry count = null;
            for (DexIndex.FieldEntry f : idx.fields())
                if (f.full.equals(MAIN + "->count:I")) count = f;
            assertTrue(count != null && count.definitionCount == 2,
                    "字段跨 dex 重复应计数 2，实际 "
                            + (count == null ? -1 : count.definitionCount));
            assertTrue(idx.stats().duplicateClassDefs == 1,
                    "duplicateClassDefs=1");
            DexIndex.MethodDetail detail =
                    idx.methodDetail(MAIN, "answer", "()I");
            assertTrue(detail != null && detail.defined
                    && detail.warnings.toString().contains("重复")
                    || detail != null && detail.defined
                    && detail.warnings.toString().contains("duplicate"),
                    "methodDetail 应警告重复定义: "
                            + (detail == null ? null : detail.warnings));
            // 单 dex 内重复 class_def 同样计数
            byte[] dup = dexWith(new String[]{"answer"}, true, 1, 2);
            DexIndex idx2 = DexIndex.of(dup);
            for (DexIndex.MethodEntry m : idx2.methods())
                if (m.full.equals(MAIN + "->answer()I"))
                    assertTrue(m.definitionCount == 2,
                            "单 dex 重复 class_def 计数 2，实际 "
                                    + m.definitionCount);
        });

        test("arsc spec 顺序/缺失/截断不绕过", () -> {
            // type 在 spec 之前：entryCount 与 spec 不符仍须检出
            Pkg p1 = new Pkg();
            p1.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 0), simpleEntry(1, 0x03, 1),
                    simpleEntry(2, 0x10, 42), null}, null));
            p1.subChunks.add(typeSpec(1, 2));
            assertArscProblem(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p1),
                    "spec", "spec 在 type 后 entryCount 不符");
            // type 无 spec
            Pkg p2 = new Pkg();
            p2.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 0), null, null, null}, null));
            assertArscProblem(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p2),
                    "spec", "缺 spec");
            // spec 截断：entryCount=4 但 chunk 只容 1 个 flag
            Pkg p3 = new Pkg();
            p3.subChunks.add(typeSpecRaw(1, 4, 20, 16));
            p3.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 0), simpleEntry(1, 0x03, 1),
                    simpleEntry(2, 0x10, 42), null}, null));
            assertArscProblem(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p3),
                    "spec", "spec 截断");
            // spec headerSize<16
            Pkg p4 = new Pkg();
            p4.subChunks.add(typeSpecRaw(1, 4, 32, 8));
            p4.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 0), simpleEntry(1, 0x03, 1),
                    simpleEntry(2, 0x10, 42), null}, null));
            assertArscProblem(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p4),
                    "spec", "spec headerSize 畸形");
            // spec 有但无 type：合法（空类型），不误报
            Pkg p5 = new Pkg();
            p5.subChunks.add(typeSpec(1, 4));
            p5.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 0), null, null, null}, null));
            assertTrue(Arsc.checkConsistency(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p5)).ok,
                    "正常 spec+type 通过");
            assertTrue(Arsc.checkConsistency(normalArsc()).ok,
                    "normalArsc 通过");
        });

        test("arsc 条目别名改值不误改其它条目", () -> {
            // entry0 与 entry1 共享同一 entry offset（别名）
            TypeChunkOpts o = new TypeChunkOpts();
            o.explicitOffsets = new int[]{0, 0, 16, -1};
            Pkg p = new Pkg();
            p.subChunks.add(typeSpec(1, 4));
            p.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 0), simpleEntry(1, 0x03, 1),
                    simpleEntry(2, 0x10, 42), null}, o));
            byte[] arsc = buildArsc(Arrays.asList("Hello", "World", "b"), p);
            boolean thrown = false;
            try {
                Arsc.setStringEntryValue(arsc, 0x7f010000, "Changed");
            } catch (IllegalArgumentException e) {
                thrown = e.getMessage() != null
                        && (e.getMessage().contains("alias")
                                || e.getMessage().contains("别名")
                                || e.getMessage().contains("shared"));
            }
            assertTrue(thrown, "别名条目改值应拒绝并明示别名");
        });

        test("arsc 悬空引用降 warning 不阻断（v4.2.3 C2），外部包不误报", () -> {
            // 简单引用指向本包不存在的 entry（0x7f010003 为 NO_ENTRY）
            Pkg p1 = new Pkg();
            p1.subChunks.add(typeSpec(1, 4));
            p1.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x01, 0x7f010003),
                    simpleEntry(1, 0x03, 1),
                    simpleEntry(2, 0x10, 42), null}, null));
            assertArscWarning(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p1),
                    "reference", "悬空简单引用");
            // 引用本包不存在的 type
            Pkg p2 = new Pkg();
            p2.subChunks.add(typeSpec(1, 4));
            p2.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x01, 0x7f090000),
                    null, null, null}, null));
            assertArscWarning(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p2),
                    "reference", "悬空 type 引用");
            // bag 内引用悬空 + parent 悬空
            Pkg p3 = new Pkg();
            p3.subChunks.add(typeSpec(1, 4));
            p3.subChunks.add(typeChunk(1, new byte[][]{
                    complexEntry(3, 0x7f010003, new int[][]{
                            {0x01010001, 0x01, 0x7f010003}}),
                    null, null, null}, null));
            assertArscWarning(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p3),
                    "reference", "bag/parent 悬空引用");
            // 引用 android 框架包（0x01）与本包存在条目：不误报
            Pkg p4 = new Pkg();
            p4.subChunks.add(typeSpec(1, 4));
            p4.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x01, 0x01010001),
                    simpleEntry(1, 0x01, 0x7f010000),
                    simpleEntry(2, 0x10, 42), null}, null));
            Arsc.ConsistencyReport r = Arsc.checkConsistency(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p4));
            assertTrue(r.ok, "外部/有效引用不误报: " + r.summary());
        });

        test("arsc config 缺失/畸形与重复 config", () -> {
            // headerSize=20：无 config 区
            TypeChunkOpts o1 = new TypeChunkOpts();
            o1.headerSize = 20;
            o1.configSize = 0;
            Pkg p1 = new Pkg();
            p1.subChunks.add(typeSpec(1, 4));
            p1.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 0), null, null, null}, o1));
            assertArscProblem(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p1),
                    "config", "config 缺失");
            // configSize 超出 header
            TypeChunkOpts o2 = new TypeChunkOpts();
            o2.configSize = 4096;
            o2.headerSize = 52;
            Pkg p2 = new Pkg();
            p2.subChunks.add(typeSpec(1, 4));
            p2.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 0), null, null, null}, o2));
            assertArscProblem(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p2),
                    "config", "configSize 超 header");
            // entriesStart 与 offset 表重叠
            TypeChunkOpts o3 = new TypeChunkOpts();
            o3.entriesStart = 52;
            Pkg p3 = new Pkg();
            p3.subChunks.add(typeSpec(1, 4));
            p3.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 0), simpleEntry(1, 0x03, 1),
                    simpleEntry(2, 0x10, 42), null}, o3));
            assertArscProblem(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p3),
                    "entriesStart", "entriesStart 重叠 offset 表");
            // 重复 config（同 typeId 同 config 字节两 chunk）
            Pkg p4 = new Pkg();
            p4.subChunks.add(typeSpec(1, 4));
            p4.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 0), null, null, null}, null));
            p4.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 1), null, null, null}, null));
            // 重复 config：后者运行时被前者遮蔽，须 warning 明示
            // （旧夹具以同 config 第二 chunk 作 cfg2，不能硬判 problem
            // 断掉全部编辑；但编辑结果必须带 warning 降档，不假成功）
            byte[] dupCfg = buildArsc(
                    Arrays.asList("Hello", "World", "b"), p4);
            Arsc.ConsistencyReport dupReport =
                    Arsc.checkConsistency(dupCfg);
            assertContains(dupReport.warnings.toString(), "duplicate config",
                    "重复 config warning");
            Arsc.EditResult dupEdit = Arsc.setStringEntryValue(
                    dupCfg, 0x7f010000, "DupNew");
            assertContains(dupEdit.warnings.toString(), "duplicate config",
                    "重复 config 编辑结果带 warning");
            // 不同 config（config 字节不同）合法
            TypeChunkOpts o5 = new TypeChunkOpts();
            o5.configBytes = new byte[32];
            o5.configBytes[8] = 1; // mcc 等字段不同
            Pkg p5 = new Pkg();
            p5.subChunks.add(typeSpec(1, 4));
            p5.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 0), null, null, null}, null));
            p5.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 1), null, null, null}, o5));
            assertTrue(Arsc.checkConsistency(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p5)).ok,
                    "不同 config 合法");
        });

        test("arsc packageId/typeId/entryCount 别名与 typeIdOffset", () -> {
            // packageId 超 0xff（resId 别名截断）
            Pkg p1 = new Pkg();
            p1.packageId = 0x17f;
            p1.subChunks.add(typeSpec(1, 4));
            p1.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 0), null, null, null}, null));
            assertArscProblem(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p1),
                    "packageId", "packageId>0xff");
            // typeId=0
            Pkg p2 = new Pkg();
            p2.subChunks.add(typeSpec(0, 4));
            p2.subChunks.add(typeChunk(0, new byte[][]{
                    simpleEntry(0, 0x03, 0), null, null, null}, null));
            assertArscProblem(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p2),
                    "typeId", "typeId=0");
            // spec entryCount 超 0x10000（entryIndex 别名）
            Pkg p3 = new Pkg();
            p3.subChunks.add(typeSpecRaw(1, 0x10001, 16 + 4, 16));
            assertArscProblem(buildArsc(
                    Arrays.asList("Hello", "World", "b"), p3),
                    "entryCount", "spec entryCount>0x10000");
            // 重复 packageId 两 package chunk
            Pkg pa = new Pkg();
            pa.subChunks.add(typeSpec(1, 4));
            pa.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 0), null, null, null}, null));
            Pkg pb = new Pkg();
            pb.subChunks.add(typeSpec(1, 4));
            pb.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 1), null, null, null}, null));
            assertArscProblem(buildArsc(
                    Arrays.asList("Hello", "World", "b"), pa, pb),
                    "packageId", "重复 packageId");
            // typeIdOffset 非 0：有效 typeId = 原始 id + offset，
            // 条目 resId/改值须按有效 typeId 定位，不忽略
            Pkg p4 = new Pkg();
            p4.typeIdOffset = 1;
            p4.subChunks.add(typeSpec(1, 4));
            p4.subChunks.add(typeChunk(1, new byte[][]{
                    simpleEntry(0, 0x03, 0), null, null, null}, null));
            byte[] arsc = buildArsc(
                    Arrays.asList("Hello", "World", "b"), p4);
            assertTrue(Arsc.checkConsistency(arsc).ok,
                    "typeIdOffset arsc 一致性: "
                            + Arsc.checkConsistency(arsc).summary());
            List<Arsc.StringEntry> list = Arsc.listStringEntries(arsc, 0);
            assertTrue(list.size() == 1 && list.get(0).typeId == 2
                    && list.get(0).resId == 0x7f020000,
                    "有效 typeId=2 resId=0x7f020000，实际 "
                            + (list.isEmpty() ? "空" : list.get(0)
                                    .resIdText() + " typeId="
                                    + list.get(0).typeId));
            Arsc.EditResult er = Arsc.setStringEntryValue(
                    arsc, 0x7f020000, "OffsetNew");
            assertTrue("OffsetNew".equals(
                    Arsc.listStringEntries(er.data, 0).get(0).value),
                    "按有效 resId 改值");
        });

        test("v4.2.3 C3/C4 长选项缩写/sed W/awk |&/xxd 输出", () -> {
            assertBlocked(
                    "sed --in-pl 's/a/b/' " + WS + "/a.txt",
                    "sed --fi=script.sed " + WS + "/a.txt",
                    "awk --in-pl '{print}' " + WS + "/a.txt",
                    "awk --fi=prog.awk " + WS + "/a.txt",
                    "tar --cre -f /tmp/x.tar " + WS,
                    "sort --out=" + WS + "/a.txt " + WS + "/b.txt",
                    "sed 'W " + WS + "/out.txt' " + WS + "/a.txt",
                    "sed 's/a/b/W " + WS + "/out.txt' " + WS + "/a.txt",
                    "awk '\"cat " + WS + "/a.txt\" |& getline x'",
                    "awk '{print |& \"cat > " + WS + "/a.txt\"}'",
                    "xxd " + WS + "/a.bin " + WS + "/out.txt",
                    "xxd -c 16 " + WS + "/a.bin /tmp/out.txt");
            assertAllowed(
                    "sed -n '1p' " + WS + "/a.txt",
                    "awk '{print $1}' " + WS + "/a.txt",
                    "xxd " + WS + "/a.bin",
                    "xxd -c 16 " + WS + "/a.bin",
                    "xxd " + WS + "/a.bin -",
                    "xxd -R never " + WS + "/a.bin",
                    "xxd -Rnever " + WS + "/a.bin",
                    "tar --list -f /tmp/x.tar",
                    "tar --to-stdout -f /tmp/x.tar");
            assertBlocked(
                    "tar --to-command=cat -O -f /tmp/x.tar",
                    "tar --to-com=cat -O -f /tmp/x.tar",
                    "tar --rmt-command=/tmp/rmt -tf /tmp/x.tar",
                    "tar --rsh-command=ssh -tf host:/tmp/x.tar",
                    "xxd -R never " + WS + "/a.bin " + WS + "/out.txt",
                    // v4.2.5 F2: tar -F 短选项/旧式 F、--index-file/--volno-file 写文件
                    "tar -M -F /tmp/hook.sh -tf /tmp/x.tar",
                    "tar -tF/tmp/hook.sh -f /tmp/x.tar",
                    "tar MtF /tmp/hook.sh -f /tmp/x.tar",
                    "tar --list --index-file=" + WS + "/idx.txt -f /tmp/x.tar",
                    "tar --list --volno-file " + WS + "/volno -f /tmp/x.tar",
                    // v4.2.6 G1: tar 远程归档 host:path 执行远程 shell
                    "tar tf host:/tmp/x.tar",
                    "tar -tf host:/tmp/x.tar",
                    "tar -tfhost:/tmp/x.tar",
                    "tar --list --file=host:/tmp/x.tar",
                    "tar --list --file user@host:/tmp/x.tar",
                    "tar tbf 20 host:/tmp/x.tar",
                    // v4.2.7 H1: --file 缩写远程归档
                    "tar --list --fil=host:/tmp/x.tar",
                    "tar --list --fi user@host:/tmp/x.tar",
                    // v4.2.8 I1: TAPE 环境变量远程归档（无 -f 时生效）
                    "TAPE=host:/tmp/x.tar tar t",
                    "TAPE=user@host:/tmp/x.tar tar --list",
                    "env TAPE=host:/tmp/x.tar tar t",
                    "export TAPE=host:/tmp/x.tar; tar t",
                    "TAPE=host:/tmp/x.tar; export TAPE; tar t",
                    "export TAPE=host:/tmp/x.tar; sh -c 'tar t'",
                    "TAPE=/tmp/a.tar TAPE=host:/tmp/x.tar tar t",
                    // v4.2.9 J1: 前缀赋值进子进程环境，sh -c/eval 继承
                    "TAPE=host:/tmp/x.tar sh -c 'tar t'",
                    "TAPE=host:/tmp/x.tar eval 'tar t'",
                    "env TAPE=host:/tmp/x.tar sh -c 'tar t'",
                    // v4.2.10 K1/K2: env '-' 跳过看真命令、名单外套壳递归
                    "env - tar tf host:/tmp/x.tar",
                    "dash -c 'tar tf host:/tmp/x.tar'",
                    "mksh -c 'tar tf host:/tmp/x.tar'",
                    "zsh -c 'tar tf host:/tmp/x.tar'",
                    "fish -c 'tar tf host:/tmp/x.tar'",
                    "export TAPE=host:/tmp/x.tar; dash -c 'tar t'",
                    "echo $(dash -c 'tar tf host:/tmp/x.tar')",
                    // v4.2.11 L1: 名单外执行前缀后远程 tar（旧漏放）
                    "chroot / tar tf host:/tmp/x.tar",
                    "chroot --userspec=root / tar tf host:/tmp/x.tar",
                    "nsenter -t 1 tar tf host:/tmp/x.tar",
                    "ionice -c2 tar tf host:/tmp/x.tar",
                    "taskset 1 tar tf host:/tmp/x.tar",
                    "taskset -c 0 tar tf host:/tmp/x.tar",
                    "taskset --cpu-list 0 tar tf host:/tmp/x.tar",
                    "unshare -r tar tf host:/tmp/x.tar",
                    "flock /tmp/l tar tf host:/tmp/x.tar",
                    "flock /tmp/l -c 'tar tf host:/tmp/x.tar'",
                    "flock /tmp/l --command 'tar tf host:/tmp/x.tar'",
                    "watch 'tar tf host:/tmp/x.tar'",
                    "watch -n 5 tar tf host:/tmp/x.tar",
                    "doas -u root tar tf host:/tmp/x.tar",
                    "runuser root -c 'tar tf host:/tmp/x.tar'",
                    "runuser -u root tar tf host:/tmp/x.tar",
                    "runuser --session-command 'tar tf host:/tmp/x.tar' root",
                    "setpriv --reuid=0 tar tf host:/tmp/x.tar",
                    "export TAPE=host:/tmp/x.tar; flock /tmp/l tar t",
                    "chroot /",
                    "unshare -r",
                    "runuser root");
            assertAllowed(
                    "tar --force-local -tf host:/tmp/x.tar",
                    "tar -tf ./a:b.tar",
                    "tar -tf /tmp/a:b.tar",
                    "tar -tf 'host\\:x.tar'",
                    // v4.2.8 I1 放行：显式 -f 覆盖 TAPE、--force-local、
                    // 本地 TAPE、env -u/-i 清除、未导出纯赋值、unset
                    "TAPE=host:/tmp/x.tar tar -tf /tmp/a.tar",
                    "TAPE=host:/tmp/x.tar tar --force-local -t",
                    "TAPE=./a:b.tar tar t",
                    "TAPE=/tmp/a.tar tar t",
                    "env -u TAPE tar t",
                    "export TAPE=host:/tmp/x.tar; env -u TAPE tar t",
                    "export TAPE=host:/tmp/x.tar; env -i tar t",
                    "TAPE=host:/tmp/x.tar; tar t",
                    "export TAPE=host:/tmp/x.tar; unset TAPE; tar t",
                    "TAPE=host:/tmp/x.tar TAPE=/tmp/a.tar tar t",
                    // v4.2.9 J2: env 粘连/组合清除形式放行
                    "export TAPE=host:/tmp/x.tar; env -uTAPE tar t",
                    "export TAPE=host:/tmp/x.tar; env -iu TAPE tar t",
                    "export TAPE=host:/tmp/x.tar; env -i -uTAPE tar t",
                    "export TAPE=host:/tmp/x.tar; env -uTAPE sh -c 'tar t'",
                    "export TAPE=host:/tmp/x.tar; env -u TAPE sh -c 'tar t'",
                    // v4.2.10 K1/K2 放行：env '-' 清 TAPE、套壳内本地 tar
                    "export TAPE=host:/tmp/x.tar; env - tar t",
                    "env - tar -tf /tmp/a.tar",
                    "dash -c 'tar -tf /tmp/a.tar'",
                    "export TAPE=host:/tmp/x.tar; env - dash -c 'tar t'",
                    // v4.2.11 L1 放行：前缀后本地 tar、env '-' 清后前缀
                    "flock /tmp/l tar -tf /tmp/a.tar",
                    "flock /tmp/l -c 'tar -tf /tmp/a.tar'",
                    "chroot / tar -tf /tmp/a.tar",
                    "taskset 1 tar -tf /tmp/a.tar",
                    "ionice -c2 tar -tf /tmp/a.tar",
                    "watch 'tar -tf /tmp/a.tar'",
                    "runuser root -c 'tar -tf /tmp/a.tar'",
                    "export TAPE=host:/tmp/x.tar; env - flock /tmp/l tar t");
        });

        System.out.println("V422_JAVA_TEST pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
