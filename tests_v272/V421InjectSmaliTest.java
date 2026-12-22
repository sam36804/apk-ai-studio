package com.lvmancang.apkaistudio;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * v4.2.1 回归测试：InjectGuard/ToolSpecs 单一来源与 shell 绕过、
 * SmaliEngine/DexIndex 导出标记与语义校验。自带最小 dex 构造器。
 */
public class V421InjectSmaliTest {
    static int pass = 0, fail = 0;
    static final String WS = "/sdcard/apkstudio/ws1";
    static final String MAIN = "Lcom/example/Main;";
    static final String UTIL = "Lcom/example/Util;";
    static final String OBJECT = "Ljava/lang/Object;";
    static final String STRING = "Ljava/lang/String;";
    static final String MARKER_STRING =
            "unknown-opcode <未解析> -payload SMALI-EXPORT-UNSUPPORTED -> @99";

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

    static boolean shellBlocked(String cmd) {
        return !InjectGuard.shellBlockReason(cmd, WS).isEmpty();
    }

    static boolean bridgeBlocked(String method) {
        return !InjectGuard.bridgeBlockReason("inject", method,
                new String[]{WS}, WS).isEmpty();
    }

    static void assertInvalid(String smali, String needle) {
        SmaliEngine.ValidationResult v = SmaliEngine.validateSmali(smali);
        assertTrue(!v.ok, "应校验失败: " + smali + " -> " + v.summary());
        if (needle != null) assertContains(v.summary(), needle, "校验原因");
    }

    static void assertValid(String smali) {
        SmaliEngine.ValidationResult v = SmaliEngine.validateSmali(smali);
        assertTrue(v.ok, "应校验通过: " + smali + " -> " + v.summary());
    }

    // ------------------------------------------------------------ dex 构造器

    interface CodeGen { Code gen(Idx idx); }

    static class Code {
        int regs, ins, outs;
        int[] units;
        boolean debug;
        String shareKey;
        Code(int regs, int ins, int outs, int[] units) {
            this.regs = regs; this.ins = ins; this.outs = outs;
            this.units = units;
        }
    }

    static class Idx {
        final DexBuilder b;
        Idx(DexBuilder b) { this.b = b; }
        int string(String s) { return b.stringIdx.get(s); }
        int type(String s) { return b.typeIdx.get(s); }
        int field(String full) { return b.fieldIdx.get(full); }
        int method(String full) { return b.methodIdx.get(full); }
    }

    static class Member {
        String full;
        int flags;
        CodeGen codeGen;
        int codeOff;
        Member(String full, int flags, CodeGen codeGen) {
            this.full = full; this.flags = flags; this.codeGen = codeGen;
        }
    }

    static class ClassDef {
        String desc, superDesc;
        int access = 0x1;
        List<Member> fields = new ArrayList<Member>();
        List<Member> methods = new ArrayList<Member>();
        int classDataOff;
    }

    static class DexBuilder {
        final Set<String> strings = new LinkedHashSet<String>();
        final Set<String> types = new LinkedHashSet<String>();
        final Set<String> protos = new LinkedHashSet<String>();
        final Map<String, String[]> fieldDefs =
                new LinkedHashMap<String, String[]>();
        final Map<String, String[]> methodDefs =
                new LinkedHashMap<String, String[]>();
        final List<ClassDef> classes = new ArrayList<ClassDef>();
        Map<String, Integer> stringIdx, typeIdx, protoIdx, fieldIdx, methodIdx;
        List<String> sortedStrings, sortedTypes, sortedProtos,
                sortedFields, sortedMethods;

        DexBuilder addString(String s) { strings.add(s); return this; }

        DexBuilder addType(String desc) {
            types.add(desc); strings.add(desc); return this;
        }

        DexBuilder addProto(String sig) {
            protos.add(sig);
            strings.add(shorty(sig));
            for (String t : sigTypes(sig)) addType(t);
            return this;
        }

        DexBuilder addField(String owner, String type, String name) {
            addType(owner); addType(type); strings.add(name);
            fieldDefs.put(owner + "->" + name + ":" + type,
                    new String[]{owner, type, name});
            return this;
        }

        DexBuilder addMethod(String owner, String name, String sig) {
            addType(owner); strings.add(name); addProto(sig);
            methodDefs.put(owner + "->" + name + sig,
                    new String[]{owner, name, sig});
            return this;
        }

        DexBuilder addClass(ClassDef c) {
            addType(c.desc);
            if (c.superDesc != null) addType(c.superDesc);
            classes.add(c);
            return this;
        }

        static List<String> sigTypes(String sig) {
            List<String> out = new ArrayList<String>();
            int close = sig.indexOf(')');
            int i = 1;
            while (i < close) {
                int end = typeEnd(sig, i);
                out.add(sig.substring(i, end));
                i = end;
            }
            out.add(sig.substring(close + 1));
            return out;
        }

        static int typeEnd(String sig, int i) {
            while (sig.charAt(i) == '[') i++;
            if (sig.charAt(i) == 'L') return sig.indexOf(';', i) + 1;
            return i + 1;
        }

        static char shortyChar(String type) {
            char c = type.charAt(0);
            return "VZBCSIJFD".indexOf(c) >= 0 && type.length() == 1 ? c : 'L';
        }

        static String shorty(String sig) {
            List<String> ts = sigTypes(sig);
            StringBuilder sb = new StringBuilder();
            sb.append(shortyChar(ts.get(ts.size() - 1)));
            for (int i = 0; i + 1 < ts.size(); i++) {
                sb.append(shortyChar(ts.get(i)));
            }
            return sb.toString();
        }

        private void sortIds() {
            sortedStrings = new ArrayList<String>(strings);
            Collections.sort(sortedStrings);
            stringIdx = indexMap(sortedStrings);
            sortedTypes = new ArrayList<String>(types);
            Collections.sort(sortedTypes, new Comparator<String>() {
                public int compare(String a, String b) {
                    return stringIdx.get(a) - stringIdx.get(b);
                }
            });
            typeIdx = indexMap(sortedTypes);
            sortedProtos = new ArrayList<String>(protos);
            Collections.sort(sortedProtos, new Comparator<String>() {
                public int compare(String a, String b) {
                    List<String> ta = sigTypes(a), tb = sigTypes(b);
                    int c = typeIdx.get(ta.get(ta.size() - 1))
                            - typeIdx.get(tb.get(tb.size() - 1));
                    if (c != 0) return c;
                    for (int i = 0; i + 1 < ta.size()
                            && i + 1 < tb.size(); i++) {
                        c = typeIdx.get(ta.get(i)) - typeIdx.get(tb.get(i));
                        if (c != 0) return c;
                    }
                    return ta.size() - tb.size();
                }
            });
            protoIdx = indexMap(sortedProtos);
            sortedFields = new ArrayList<String>(fieldDefs.keySet());
            Collections.sort(sortedFields, new Comparator<String>() {
                public int compare(String a, String b) {
                    String[] fa = fieldDefs.get(a), fb = fieldDefs.get(b);
                    int c = typeIdx.get(fa[0]) - typeIdx.get(fb[0]);
                    if (c != 0) return c;
                    c = stringIdx.get(fa[2]) - stringIdx.get(fb[2]);
                    return c != 0 ? c : typeIdx.get(fa[1]) - typeIdx.get(fb[1]);
                }
            });
            fieldIdx = indexMap(sortedFields);
            sortedMethods = new ArrayList<String>(methodDefs.keySet());
            Collections.sort(sortedMethods, new Comparator<String>() {
                public int compare(String a, String b) {
                    String[] ma = methodDefs.get(a), mb = methodDefs.get(b);
                    int c = typeIdx.get(ma[0]) - typeIdx.get(mb[0]);
                    if (c != 0) return c;
                    c = stringIdx.get(ma[1]) - stringIdx.get(mb[1]);
                    return c != 0 ? c : protoIdx.get(ma[2]) - protoIdx.get(mb[2]);
                }
            });
            methodIdx = indexMap(sortedMethods);
            Collections.sort(classes, new Comparator<ClassDef>() {
                public int compare(ClassDef a, ClassDef b) {
                    return typeIdx.get(a.desc) - typeIdx.get(b.desc);
                }
            });
        }

        private static Map<String, Integer> indexMap(List<String> list) {
            Map<String, Integer> map = new HashMap<String, Integer>();
            for (int i = 0; i < list.size(); i++) map.put(list.get(i), i);
            return map;
        }

        byte[] build() throws Exception {
            sortIds();
            int header = 0x70;
            int stringIdsOff = header;
            int typeIdsOff = stringIdsOff + sortedStrings.size() * 4;
            int protoIdsOff = typeIdsOff + sortedTypes.size() * 4;
            int fieldIdsOff = protoIdsOff + sortedProtos.size() * 12;
            int methodIdsOff = fieldIdsOff + sortedFields.size() * 8;
            int classDefsOff = methodIdsOff + sortedMethods.size() * 8;
            int dataOff = classDefsOff + classes.size() * 32;

            ByteArrayOutputStream data = new ByteArrayOutputStream();
            int[] stringDataOff = new int[sortedStrings.size()];
            for (int i = 0; i < sortedStrings.size(); i++) {
                stringDataOff[i] = dataOff + data.size();
                String s = sortedStrings.get(i);
                writeUleb(data, s.length());
                data.write(DexTools.encodeMutf8(s));
                data.write(0);
            }
            Map<String, Integer> protoParamsOff =
                    new HashMap<String, Integer>();
            for (String sig : sortedProtos) {
                List<String> ts = sigTypes(sig);
                if (ts.size() <= 1) continue;
                align4(data, dataOff);
                protoParamsOff.put(sig, dataOff + data.size());
                write32(data, ts.size() - 1);
                for (int i = 0; i + 1 < ts.size(); i++) {
                    write16(data, typeIdx.get(ts.get(i)));
                }
            }
            Idx idx = new Idx(this);
            Map<String, Integer> sharedCode = new HashMap<String, Integer>();
            for (ClassDef c : classes) {
                for (Member m : c.methods) {
                    if (m.codeGen == null) continue;
                    Code code = m.codeGen.gen(idx);
                    if (code.shareKey != null
                            && sharedCode.containsKey(code.shareKey)) {
                        m.codeOff = sharedCode.get(code.shareKey);
                        continue;
                    }
                    align4(data, dataOff);
                    m.codeOff = dataOff + data.size();
                    if (code.shareKey != null) {
                        sharedCode.put(code.shareKey, m.codeOff);
                    }
                    write16(data, code.regs);
                    write16(data, code.ins);
                    write16(data, code.outs);
                    write16(data, 0); // tries
                    write32(data, code.debug ? dataOff : 0);
                    write32(data, code.units.length);
                    for (int unit : code.units) write16(data, unit);
                }
            }
            for (ClassDef c : classes) {
                if (c.fields.isEmpty() && c.methods.isEmpty()) continue;
                c.classDataOff = dataOff + data.size();
                List<Member> staticFields = new ArrayList<Member>();
                List<Member> instanceFields = new ArrayList<Member>();
                for (Member f : c.fields) {
                    ((f.flags & 0x8) != 0 ? staticFields : instanceFields)
                            .add(f);
                }
                List<Member> direct = new ArrayList<Member>();
                List<Member> virtual = new ArrayList<Member>();
                for (Member m : c.methods) {
                    boolean isDirect = (m.flags & 0x8) != 0
                            || (m.flags & 0x2) != 0
                            || (m.flags & 0x10000) != 0;
                    (isDirect ? direct : virtual).add(m);
                }
                sortMembers(staticFields, fieldIdx);
                sortMembers(instanceFields, fieldIdx);
                sortMembers(direct, methodIdx);
                sortMembers(virtual, methodIdx);
                writeUleb(data, staticFields.size());
                writeUleb(data, instanceFields.size());
                writeUleb(data, direct.size());
                writeUleb(data, virtual.size());
                writeFieldGroup(data, staticFields);
                writeFieldGroup(data, instanceFields);
                writeMethodGroup(data, direct);
                writeMethodGroup(data, virtual);
            }

            byte[] dex = new byte[dataOff + data.size()];
            System.arraycopy("dex\n039\0".getBytes("UTF-8"), 0, dex, 0, 8);
            put32(dex, 32, dex.length);
            put32(dex, 36, header);
            put32(dex, 40, 0x12345678);
            put32(dex, 56, sortedStrings.size()); put32(dex, 60, stringIdsOff);
            put32(dex, 64, sortedTypes.size());   put32(dex, 68, typeIdsOff);
            put32(dex, 72, sortedProtos.size());  put32(dex, 76, protoIdsOff);
            put32(dex, 80, sortedFields.size());  put32(dex, 84, fieldIdsOff);
            put32(dex, 88, sortedMethods.size()); put32(dex, 92, methodIdsOff);
            put32(dex, 96, classes.size());       put32(dex, 100, classDefsOff);
            put32(dex, 104, data.size());         put32(dex, 108, dataOff);
            for (int i = 0; i < sortedStrings.size(); i++) {
                put32(dex, stringIdsOff + i * 4, stringDataOff[i]);
            }
            for (int i = 0; i < sortedTypes.size(); i++) {
                put32(dex, typeIdsOff + i * 4, stringIdx.get(sortedTypes.get(i)));
            }
            for (int i = 0; i < sortedProtos.size(); i++) {
                String sig = sortedProtos.get(i);
                List<String> ts = sigTypes(sig);
                int at = protoIdsOff + i * 12;
                put32(dex, at, stringIdx.get(shorty(sig)));
                put32(dex, at + 4, typeIdx.get(ts.get(ts.size() - 1)));
                Integer params = protoParamsOff.get(sig);
                put32(dex, at + 8, params == null ? 0 : params);
            }
            for (int i = 0; i < sortedFields.size(); i++) {
                String[] f = fieldDefs.get(sortedFields.get(i));
                int at = fieldIdsOff + i * 8;
                put16(dex, at, typeIdx.get(f[0]));
                put16(dex, at + 2, typeIdx.get(f[1]));
                put32(dex, at + 4, stringIdx.get(f[2]));
            }
            for (int i = 0; i < sortedMethods.size(); i++) {
                String[] m = methodDefs.get(sortedMethods.get(i));
                int at = methodIdsOff + i * 8;
                put16(dex, at, typeIdx.get(m[0]));
                put16(dex, at + 2, protoIdx.get(m[2]));
                put32(dex, at + 4, stringIdx.get(m[1]));
            }
            for (int i = 0; i < classes.size(); i++) {
                ClassDef c = classes.get(i);
                int at = classDefsOff + i * 32;
                put32(dex, at, typeIdx.get(c.desc));
                put32(dex, at + 4, c.access);
                put32(dex, at + 8,
                        c.superDesc == null ? -1 : typeIdx.get(c.superDesc));
                put32(dex, at + 16, -1);
                put32(dex, at + 24, c.classDataOff);
            }
            System.arraycopy(data.toByteArray(), 0, dex, dataOff, data.size());
            DexTools.fixChecksums(dex);
            return dex;
        }

        private void sortMembers(List<Member> members,
                                 final Map<String, Integer> idx) {
            Collections.sort(members, new Comparator<Member>() {
                public int compare(Member a, Member b) {
                    return idx.get(a.full) - idx.get(b.full);
                }
            });
        }

        private void writeFieldGroup(ByteArrayOutputStream data,
                                     List<Member> group) throws Exception {
            int prev = 0;
            for (Member f : group) {
                int id = fieldIdx.get(f.full);
                writeUleb(data, id - prev);
                writeUleb(data, f.flags);
                prev = id;
            }
        }

        private void writeMethodGroup(ByteArrayOutputStream data,
                                      List<Member> group) throws Exception {
            int prev = 0;
            for (Member m : group) {
                int id = methodIdx.get(m.full);
                writeUleb(data, id - prev);
                writeUleb(data, m.flags);
                writeUleb(data, m.codeOff);
                prev = id;
            }
        }
    }

    static void align4(ByteArrayOutputStream data, int dataOff) {
        while ((dataOff + data.size()) % 4 != 0) data.write(0);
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

    static int u(int op, int hi) { return op | (hi << 8); }

    static byte[] sampleDex() throws Exception {
        DexBuilder b = new DexBuilder();
        b.addString(MARKER_STRING);
        b.addString("hello dex");
        b.addField(MAIN, "I", "count");
        b.addMethod(MAIN, "calc", "(I)I");
        b.addMethod(MAIN, "greet", "()" + STRING);
        b.addMethod(MAIN, "answer", "()I");
        b.addMethod(MAIN, "len", "([I)I");
        b.addMethod(MAIN, "poly", "()V");
        b.addMethod(MAIN, "polyRange", "()V");
        b.addMethod(MAIN, "rangeCall", "()V");
        b.addMethod(MAIN, "bad35", "()V");
        b.addMethod(MAIN, "branchEnd", "()V");
        b.addMethod(MAIN, "a", "()I");
        b.addMethod(MAIN, "b", "()I");
        b.addMethod(MAIN, "getCount", "()I");
        b.addMethod(UTIL, "log", "(" + STRING + ")V");
        b.addMethod(UTIL, "noop", "()V");

        ClassDef main = new ClassDef();
        main.desc = MAIN;
        main.superDesc = OBJECT;
        main.fields.add(new Member(MAIN + "->count:I", 0x1, null));
        main.methods.add(new Member(MAIN + "->calc(I)I", 0x1, new CodeGen() {
            public Code gen(Idx idx) {
                return new Code(3, 2, 0,
                        new int[]{0x1012, 0x90, 0x0200, 0x0f});
            }
        }));
        main.methods.add(new Member(MAIN + "->greet()" + STRING, 0x1,
                new CodeGen() {
                    public Code gen(Idx idx) {
                        return new Code(2, 1, 0, new int[]{
                                u(0x1a, 0), idx.string(MARKER_STRING),
                                u(0x11, 0)});
                    }
                }));
        main.methods.add(new Member(MAIN + "->answer()I", 0x9, new CodeGen() {
            public Code gen(Idx idx) {
                Code c = new Code(1, 0, 0, new int[]{0x7012, 0x0f});
                c.debug = true;
                return c;
            }
        }));
        main.methods.add(new Member(MAIN + "->len([I)I", 0x1, new CodeGen() {
            public Code gen(Idx idx) {
                // array-length v0, v2 (12x: B=v2, A=v0) ; return v0
                return new Code(3, 2, 0, new int[]{0x2021, 0x0f});
            }
        }));
        main.methods.add(new Member(MAIN + "->poly()V", 0x1, new CodeGen() {
            public Code gen(Idx idx) {
                return new Code(2, 1, 1, new int[]{
                        u(0xfa, 0x10), idx.method(UTIL + "->log(" + STRING + ")V"),
                        0x0000, 0x0000, 0x0e});
            }
        }));
        main.methods.add(new Member(MAIN + "->polyRange()V", 0x1,
                new CodeGen() {
                    public Code gen(Idx idx) {
                        return new Code(2, 1, 1, new int[]{
                                u(0xfb, 0x01),
                                idx.method(UTIL + "->log(" + STRING + ")V"),
                                0x0000, 0x0000, 0x0e});
                    }
                }));
        main.methods.add(new Member(MAIN + "->rangeCall()V", 0x9,
                new CodeGen() {
                    public Code gen(Idx idx) {
                        // invoke-static/range {}, Util.noop()V ; return-void
                        return new Code(0, 0, 0, new int[]{
                                u(0x77, 0x00), idx.method(UTIL + "->noop()V"),
                                0x0000, 0x0e});
                    }
                }));
        main.methods.add(new Member(MAIN + "->bad35()V", 0x9, new CodeGen() {
            public Code gen(Idx idx) {
                // invoke-static count=6（畸形 35c）; return-void
                return new Code(1, 0, 6, new int[]{
                        u(0x71, 0x60), idx.method(UTIL + "->noop()V"),
                        0x0000, 0x0e});
            }
        }));
        main.methods.add(new Member(MAIN + "->branchEnd()V", 0x9,
                new CodeGen() {
                    public Code gen(Idx idx) {
                        // goto +2（跳到方法末尾）; return-void
                        return new Code(0, 0, 0, new int[]{u(0x28, 0x02), 0x0e});
                    }
                }));
        CodeGen shared = new CodeGen() {
            public Code gen(Idx idx) {
                Code c = new Code(1, 0, 0, new int[]{0x1012, 0x0f});
                c.shareKey = "shared-ab";
                return c;
            }
        };
        main.methods.add(new Member(MAIN + "->a()I", 0x9, shared));
        main.methods.add(new Member(MAIN + "->b()I", 0x9, shared));
        main.methods.add(new Member(MAIN + "->getCount()I", 0x1,
                new CodeGen() {
                    public Code gen(Idx idx) {
                        return new Code(2, 1, 0, new int[]{
                                u(0x52, 0x10), idx.field(MAIN + "->count:I"),
                                0x0f});
                    }
                }));
        b.addClass(main);
        return b.build();
    }

    // ------------------------------------------------------------ 测试

    public static void main(String[] args) throws Exception {
        final byte[] dex = sampleDex();
        assertTrue(DexTools.validateError(dex) == null,
                "sample dex invalid: " + DexTools.validateError(dex));

        test("1) InjectGuard 单一来源补全部新写工具", () -> {
            for (String m : new String[]{"smaliPatch", "arscEntryEdit",
                    "arscReplaceAnyLength"}) {
                assertTrue(bridgeBlocked(m), "注入应拦截 " + m);
                assertTrue(InjectGuard.bridgeBlockReason("pack", m,
                        new String[]{WS}, WS).isEmpty(), "改包放行 " + m);
            }
            // 每个 injectBlocked 工具都必须有桥方法映射且全部被拦截
            int blockedTools = 0;
            for (ToolSpecs.Spec spec : ToolSpecs.ALL.values()) {
                if (!spec.injectBlocked) continue;
                blockedTools++;
                assertTrue(ToolSpecs.injectBlocked(spec.name), spec.name);
            }
            assertTrue(blockedTools >= 17, "injectBlocked 工具数 " + blockedTools);
            for (String m : ToolSpecs.injectBlockedBridgeMethods()) {
                assertTrue(bridgeBlocked(m), "派生拦截表应含 " + m);
            }
            assertTrue(ToolSpecs.bridgeInjectBlocked("smaliPatch"),
                    "bridgeInjectBlocked smaliPatch");
            assertTrue(!bridgeBlocked("smaliExport")
                    && !bridgeBlocked("smaliValidate")
                    && !bridgeBlocked("arscEntries")
                    && !bridgeBlocked("arscConsistency"), "只读新工具放行");
        });

        test("2) shell 绕过三例 cp -t / tee 多目标 / 多重定向", () -> {
            String[] bad = {
                    "cp -t " + WS + " /tmp/x.txt",
                    "cp -t" + WS + " /tmp/x.txt",
                    "cp --target-directory=" + WS + " /tmp/x.txt",
                    "cp --target-directory " + WS + " /tmp/x.txt",
                    "cp -rt " + WS + " /tmp/x.txt",
                    "mv -t " + WS + " /tmp/x.txt",
                    "install -t " + WS + " /tmp/x.txt",
                    "tee /dev/null " + WS + "/a.txt",
                    "tee " + WS + "/a.txt /dev/null",
                    "tee -a /dev/null /sdcard/a.txt",
                    "echo hi > /dev/null > " + WS + "/a.txt",
                    "echo hi 2>/dev/null >> " + WS + "/a.txt",
                    "echo hi > " + WS + "/a.txt 2>/dev/null",
                    "echo hi>" + WS + "/a.txt",
                    "cat " + WS + "/a.txt >/dev/null 2>" + WS + "/err.txt",
                    "rm /tmp/a.txt /sdcard/b.txt",
                    "cp /tmp/a.txt /tmp/b.txt " + WS + "/",
                    "logcat -f " + WS + "/log.txt",
                    "sort -o " + WS + "/a.txt " + WS + "/a.txt",
                    "find " + WS + " -fprint /tmp/list",
            };
            for (String c : bad) {
                assertTrue(shellBlocked(c), "应拦截: " + c);
            }
            String[] good = {
                    "cp -t /tmp " + WS + "/classes.dex",
                    "cp --target-directory=/data/local/tmp " + WS + "/a.txt",
                    "tee /dev/null",
                    "echo hi > /dev/null 2>&1",
                    "echo hi > '/dev/null'",
                    "cat " + WS + "/a.txt 2>/dev/null",
            };
            for (String c : good) {
                assertTrue(!shellBlocked(c), "应放行: " + c + " :: "
                        + InjectGuard.shellBlockReason(c, WS));
            }
        });

        test("3) 引号感知与前端同口径", () -> {
            String[] good = {
                    "grep -E 'error|mount|reboot' " + WS + "/a.txt",
                    "grep -E \"error|mount|reboot\" " + WS + "/a.txt",
                    "grep 'a>b' " + WS + "/a.txt",
                    "echo 'a; rm " + WS + "/a.txt'",
                    "echo \"mount reboot setprop\"",
                    "grep -E 'python -c open' " + WS + "/a.txt",
                    "grep 'x.apk' " + WS + "/a.txt",
                    "cp '" + WS + "/classes.dex' /tmp/classes.dex",
                    "logcat -d | grep -iE 'BRIDGE_OK|INJECTED'",
                    "echo '$(rm " + WS + "/a.txt)'",
            };
            for (String c : good) {
                assertTrue(!shellBlocked(c), "应放行: " + c + " :: "
                        + InjectGuard.shellBlockReason(c, WS));
            }
            String[] bad = {
                    "grep -E 'error' " + WS + "/a.txt; mount -o remount /",
                    "rm '" + WS + "/a.txt'",
                    "echo \"$(rm " + WS + "/a.txt)\"",
                    "python3 -c 'import os; os.system(\"id\")'",
            };
            for (String c : bad) {
                assertTrue(shellBlocked(c), "应拦截: " + c);
            }
        });

        test("5) array-length 12x 导出与往返", () -> {
            String smali = SmaliEngine.exportMethod(dex, MAIN, "len", "([I)I");
            assertContains(smali, "array-length v0, p1", "12x 双寄存器（参数区 v2 渲染 p1）");
            assertValid(smali);
            SmaliEngine.PatchResult r =
                    SmaliEngine.patchMethod(dex, MAIN, "len", "([I)I", smali);
            assertTrue(r.ok, r.summary());
            assertTrue(Arrays.equals(dex, r.newDex), "原样回写字节一致");
        });

        test("6) 共享/重复 code_item 补丁拒绝", () -> {
            SmaliEngine.PatchResult r = SmaliEngine.patchMethod(
                    dex, MAIN, "a", "()I",
                    ".registers 1\n    const/4 v0, 2\n    return v0\n");
            assertTrue(!r.ok && r.newDex == null, "共享 code 应拒绝");
            assertContains(r.error, "shared", "共享原因");
            // 重复定义同一方法
            DexBuilder b = new DexBuilder();
            b.addMethod(MAIN, "dup", "()I");
            ClassDef main = new ClassDef();
            main.desc = MAIN;
            main.superDesc = OBJECT;
            CodeGen gen = new CodeGen() {
                public Code gen(Idx idx) {
                    return new Code(1, 0, 0, new int[]{0x1012, 0x0f});
                }
            };
            main.methods.add(new Member(MAIN + "->dup()I", 0x9, gen));
            main.methods.add(new Member(MAIN + "->dup()I", 0x9, gen));
            b.addClass(main);
            byte[] dupDex = b.build();
            SmaliEngine.PatchResult r2 = SmaliEngine.patchMethod(
                    dupDex, MAIN, "dup", "()I",
                    ".registers 1\n    const/4 v0, 2\n    return v0\n");
            assertTrue(!r2.ok, "重复定义应拒绝: " + r2.summary());
            assertContains(r2.error, "defined 2 times", "重复原因");
        });

        test("7) .catch/.catchall 解析不静默丢弃（未定义标签拒绝）", () -> {
            assertValid(".method public run()V\n    .registers 2\n"
                    + "    :try_start\n    return-void\n    :try_end\n"
                    + "    .catch Ljava/lang/Exception; "
                    + "{:try_start .. :try_end} :handler\n"
                    + "    :handler\n    move-exception v0\n"
                    + "    return-void\n.end method\n");
            assertInvalid(".method public run()V\n    .registers 2\n"
                    + "    return-void\n"
                    + "    .catchall {:try_start .. :try_end} :handler\n"
                    + ".end method\n", ".catchall");
            SmaliEngine.PatchResult r = SmaliEngine.patchMethod(
                    dex, MAIN, "calc", "(I)I",
                    ".registers 3\n    const/4 v0, 1\n    return v0\n"
                    + "    .catch Ljava/lang/Exception; {:a .. :b} :h\n");
            assertTrue(!r.ok, "补丁 .catch 未定义标签应拒绝");
            assertContains(r.error, ".catch", "补丁 .catch 原因");
        });

        test("8) 负字面量溢出拒绝", () -> {
            assertInvalid(".registers 2\n"
                    + "    const-wide v0, -0xFFFFFFFFFFFFFFFF\n"
                    + "    return-wide v0\n", "literal");
            assertInvalid(".registers 2\n"
                    + "    const-wide v0, -18446744073709551615\n"
                    + "    return-wide v0\n", "literal");
            assertValid(".method public static f()J\n    .registers 2\n"
                    + "    const-wide v0, -0x8000000000000000\n"
                    + "    return-wide v0\n.end method\n");
            assertValid(".method public static f()J\n    .registers 2\n"
                    + "    const-wide v0, 0xFFFFFFFFFFFFFFFF\n"
                    + "    return-wide v0\n.end method\n");
        });

        test("9) .locals 帧校验与补丁推导", () -> {
            assertInvalid(".method public calc(I)I\n    .locals 65535\n"
                    + "    return v0\n.end method\n", ".locals");
            assertInvalid(".method public calc(I)I\n    .registers 1\n"
                    + "    return v0\n.end method\n", "parameter words");
            assertInvalid(".registers 70000\n    return-void\n", "too large");
            assertInvalid(".locals 1\n    return-void\n", ".locals");
            SmaliEngine.PatchResult r = SmaliEngine.patchMethod(
                    dex, MAIN + "->calc(I)I",
                    ".locals 5\n    move v0, p1\n    return v0\n");
            assertTrue(r.ok, r.summary());
            assertTrue(r.newRegisters == 7,
                    ".locals 5 + ins 2 = 7, 实际 " + r.newRegisters);
        });

        test("中等) smali 语义校验拦截明显错误", () -> {
            assertInvalid(".method public run()V\n    .registers 2\n"
                    + "    const/4 v0, 1\n    return v0\n.end method\n",
                    "return type");
            assertInvalid(".method public f()I\n    .registers 1\n"
                    + "    return-void\n.end method\n", "return type");
            assertInvalid(".method public f()J\n    .registers 2\n"
                    + "    const/4 v0, 1\n    return v0\n.end method\n",
                    "return-wide");
            assertInvalid(".method public run()V\n    .registers 3\n"
                    + "    invoke-static {v0, v1}, " + UTIL
                    + "->log(" + STRING + ")V\n    return-void\n.end method\n",
                    "register count");
            assertInvalid(".method public run()V\n    .registers 3\n"
                    + "    invoke-virtual {}, " + MAIN + "->calc(I)I\n"
                    + "    return-void\n.end method\n", "register count");
            assertInvalid(".method public run()V\n    .registers 3\n"
                    + "    invoke-static/range {v0 .. v1}, " + UTIL
                    + "->noop()V\n    return-void\n.end method\n",
                    "register count");
            assertInvalid(".registers 2\n    check-cast v0, I\n"
                    + "    return-void\n", "check-cast");
            assertInvalid(".registers 2\n    instance-of v0, v1, J\n"
                    + "    return-void\n", "instance-of");
            assertInvalid(".registers 2\n    new-instance v0, [I\n"
                    + "    return-void\n", "new-instance");
            assertInvalid(".registers 2\n    new-array v0, v1, I\n"
                    + "    return-void\n", "new-array");
            assertInvalid(".method public static f()J\n    .registers 2\n"
                    + "    const-wide v1, 0\n    return-wide v1\n.end method\n",
                    "wide register pair");
            assertInvalid(".method public run()V\n    .registers 1\n"
                    + "    goto :end\n    return-void\n    :end\n.end method\n",
                    "end of method");
            assertInvalid(".method public run()V\n    .registers 2\n"
                    + "    invoke-virtual {v0}, " + MAIN + "->greet()"
                    + STRING + "\n    move-result v0\n    return-void\n"
                    + ".end method\n", "move-result");
            assertInvalid(".registers 2\n    iget-object v0, v1, " + MAIN
                    + "->count:I\n    return-void\n", "field type");
            assertInvalid(".method public run()V\n    .registers 2\n"
                    + "    const/4 v0, 1\n.end method\n", "terminator");
            // 合法对照
            assertValid(".method public run()V\n    .registers 2\n"
                    + "    invoke-virtual {v0}, " + MAIN + "->greet()"
                    + STRING + "\n    move-result-object v0\n"
                    + "    return-void\n.end method\n");
            assertValid(".method public static f()J\n    .registers 2\n"
                    + "    const-wide v0, 0\n    return-wide v0\n.end method\n");
        });

        test("中等) validateSmali 假 OK 清除", () -> {
            assertInvalid(".registers 1\n", "no instructions");
            assertInvalid("# 只有注释\n# 第二行\n", "no instructions");
            assertInvalid(".method public run()V\n    .registers 1\n"
                    + ".end method\n", "no instructions");
            assertInvalid(".method public run()V\n    .registers 2\n"
                    + "    packed-switch garbage\n    return-void\n"
                    + ".end method\n", "packed-switch");
            assertInvalid(".method public run()V\n    .registers 2\n"
                    + "    invoke-polymorphic {v0}, not-a-ref\n"
                    + "    return-void\n.end method\n", null);
            assertInvalid(".registers 2\n"
                    + "    const-method-type v0, junk\n    return-void\n",
                    "const-method-type");
            assertInvalid("return-void\n", "missing .registers");
            assertInvalid(".registers 2\n    move v0, p5\n    return v0\n",
                    "p5");
            assertInvalid(".class public " + MAIN + "\n.super " + OBJECT
                    + "\n.method public f()V\n    .registers 1\n"
                    + "    return-void\n.end method\n"
                    + ".method public f()V\n    .registers 1\n"
                    + "    return-void\n.end method\n", "duplicate method");
            assertInvalid(".class public " + MAIN + "\n.super " + OBJECT
                    + "\n.field public x:I\n.field public x:I\n",
                    "duplicate field");
            assertInvalid("return-void\n.method public run()V\n"
                    + "    .registers 1\n    return-void\n.end method\n",
                    "before .method");
            assertInvalid(".registers 1\n.method public run()V\n"
                    + "    return-void\n.end method\n", "before .method");
            assertValid(".method public abstract f()V\n.end method\n");
            assertValid(".method public native f()V\n.end method\n");
            assertValid(".method public run()V\n    .registers 2\n"
                    + "    packed-switch v0, :data\n    return-void\n"
                    + "    :data\n.end method\n");
        });

        test("中等) 导出标记", () -> {
            String poly = SmaliEngine.exportMethod(dex, MAIN, "poly", "()V");
            assertContains(poly, SmaliEngine.UNSUPPORTED_MARKER,
                    "invoke-polymorphic 标记");
            String polyR = SmaliEngine.exportMethod(
                    dex, MAIN, "polyRange", "()V");
            assertContains(polyR, SmaliEngine.UNSUPPORTED_MARKER,
                    "invoke-polymorphic/range 标记");
            String bad35 = SmaliEngine.exportMethod(dex, MAIN, "bad35", "()V");
            assertContains(bad35, SmaliEngine.UNSUPPORTED_MARKER,
                    "35c count>5 标记");
            String branch = SmaliEngine.exportMethod(
                    dex, MAIN, "branchEnd", "()V");
            assertContains(branch, SmaliEngine.UNSUPPORTED_MARKER,
                    "分支到末尾标记");
            // 字符串内容含未覆盖字样：不注释、不拒绝补丁
            String greet = SmaliEngine.exportMethod(
                    dex, MAIN, "greet", "()" + STRING);
            assertContains(greet, "const-string v0, \"" + MARKER_STRING + "\"",
                    "字符串原样导出");
            assertTrue(!greet.contains("# " + SmaliEngine.UNSUPPORTED_MARKER),
                    "字符串内容不应变成标记注释:\n" + greet);
            SmaliEngine.PatchResult r = SmaliEngine.patchMethod(
                    dex, MAIN, "greet", "()" + STRING, greet);
            assertTrue(r.ok, "含标记字样的字符串补丁应成功: " + r.summary());
            // range count=0 导出 {}
            String range = SmaliEngine.exportMethod(
                    dex, MAIN, "rangeCall", "()V");
            assertContains(range, "invoke-static/range {},", "range count=0");
            assertTrue(!range.contains("v-1"), "不应导出 v-1:\n" + range);
            assertValid(range);
            SmaliEngine.PatchResult r2 = SmaliEngine.patchMethod(
                    dex, MAIN, "rangeCall", "()V", range);
            assertTrue(r2.ok, r2.summary());
            assertInvalid(".registers 2\n"
                    + "    invoke-static/range {v1 .. v0}, " + UTIL
                    + "->noop()V\n    return-void\n", "range");
        });

        test("中等) 整类补丁核对类名与重复方法块", () -> {
            String wrongClass = ".class public Lcom/example/Other;\n"
                    + ".super " + OBJECT + "\n"
                    + ".method public calc(I)I\n    .registers 3\n"
                    + "    const/4 v0, 5\n    return v0\n.end method\n";
            SmaliEngine.PatchResult r = SmaliEngine.patchMethod(
                    dex, MAIN, "calc", "(I)I", wrongClass);
            assertTrue(!r.ok, "类名不符应拒绝");
            assertContains(r.error, "does not match target class", "类名原因");
            String dupBlock = ".class public " + MAIN + "\n"
                    + ".super " + OBJECT + "\n"
                    + ".method public calc(I)I\n    .registers 3\n"
                    + "    const/4 v0, 5\n    return v0\n.end method\n"
                    + ".method public calc(I)I\n    .registers 3\n"
                    + "    const/4 v0, 6\n    return v0\n.end method\n";
            SmaliEngine.PatchResult r2 = SmaliEngine.patchMethod(
                    dex, MAIN, "calc", "(I)I", dupBlock);
            assertTrue(!r2.ok, "重复方法块应拒绝");
            assertContains(r2.error, "duplicate", "重复原因");
            String rightClass = wrongClass.replace(
                    "Lcom/example/Other;", MAIN);
            SmaliEngine.PatchResult r3 = SmaliEngine.patchMethod(
                    dex, MAIN, "calc", "(I)I", rightClass);
            assertTrue(r3.ok, r3.summary());
        });

        test("中等) debug_info 处理", () -> {
            DexIndex.MethodDetail d = DexIndex.of(dex)
                    .methodDetail(MAIN, "answer", "()I");
            assertTrue(d.debugInfoOff != 0, "样本应有 debug_info");
            // 同长改指令也清 debug_info
            SmaliEngine.PatchResult r = SmaliEngine.patchMethod(
                    dex, MAIN, "answer", "()I",
                    ".registers 1\n    const/4 v0, 6\n    return v0\n");
            assertTrue(r.ok, r.summary());
            long cleared = DexTools.u32(r.newDex, d.codeOff + 8);
            assertTrue(cleared == 0, "同长改码应清 debug_info_off");
            assertTrue(r.warnings.toString().contains("debug_info_off cleared"),
                    "应警告清 debug: " + r.warnings);
            // 原样回写保留 debug_info 且字节一致
            String exported = SmaliEngine.exportMethod(
                    dex, MAIN, "answer", "()I");
            SmaliEngine.PatchResult r2 = SmaliEngine.patchMethod(
                    dex, MAIN, "answer", "()I", exported);
            assertTrue(r2.ok, r2.summary());
            assertTrue(DexTools.u32(r2.newDex, d.codeOff + 8) != 0,
                    "未改码应保留 debug_info");
            assertTrue(Arrays.equals(dex, r2.newDex), "原样回写字节一致");
            // .line debug 指令明示忽略
            SmaliEngine.ValidationResult v = SmaliEngine.validateSmali(
                    ".method public run()V\n    .registers 1\n"
                    + "    .line 42\n    return-void\n.end method\n");
            assertTrue(v.ok, v.summary());
            assertContains(v.summary(), "debug directive is ignored",
                    ".line 警告");
        });

        test("4) field/method 索引 >65535 拒绝不截断", () -> {
            DexBuilder b = new DexBuilder();
            for (int i = 0; i < 65536; i++) {
                b.addField(MAIN, "I", String.format("f%06d", i));
                b.addMethod(UTIL, String.format("m%06d", i), "()V");
            }
            b.addField(MAIN, "I", "zzTarget");
            b.addMethod(UTIL, "zzTarget", "()V");
            b.addMethod(MAIN, "calc", "(I)I");
            ClassDef main = new ClassDef();
            main.desc = MAIN;
            main.superDesc = OBJECT;
            main.methods.add(new Member(MAIN + "->calc(I)I", 0x1,
                    new CodeGen() {
                        public Code gen(Idx idx) {
                            return new Code(3, 2, 0, new int[]{
                                    0x1012, 0x90, 0x0200, 0x0f});
                        }
                    }));
            b.addClass(main);
            byte[] big = b.build();
            assertTrue(b.fieldIdx.get(MAIN + "->zzTarget:I") > 0xffff,
                    "field idx 应 >65535");
            assertTrue(b.methodIdx.get(UTIL + "->zzTarget()V") > 0xffff,
                    "method idx 应 >65535");
            SmaliEngine.PatchResult rf = SmaliEngine.patchMethod(
                    big, MAIN, "calc", "(I)I",
                    ".registers 3\n    iget v0, p0, " + MAIN
                    + "->zzTarget:I\n    return v0\n");
            assertTrue(!rf.ok && rf.newDex == null,
                    "field 索引超限应拒绝: " + rf.summary());
            assertContains(rf.error, "field index", "field 索引原因");
            assertContains(rf.error, "65535", "field 索引上限");
            SmaliEngine.PatchResult rm = SmaliEngine.patchMethod(
                    big, MAIN, "calc", "(I)I",
                    ".registers 3\n    invoke-static {}, " + UTIL
                    + "->zzTarget()V\n    const/4 v0, 1\n    return v0\n");
            assertTrue(!rm.ok && rm.newDex == null,
                    "method 索引超限应拒绝: " + rm.summary());
            assertContains(rm.error, "method index", "method 索引原因");
            assertContains(rm.error, "65535", "method 索引上限");
        });

        System.out.println("V421_INJECT_SMALI_TEST pass=" + pass
                + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
