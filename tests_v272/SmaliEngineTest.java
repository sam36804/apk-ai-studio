package com.lvmancang.apkaistudio;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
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
 * SmaliEngine 桌面测试：自带最小 dex 构造器（id 表按 dex 规范排序、code_item
 * 手工拼装），验证导出/校验/原地补丁/文件快照与拒绝路径。不依赖夹具 APK。
 *
 * <p>样本类 Lcom/example/Main;：calc(I)I、greet()String、run()V、loop()I（分支）、
 * risky()V（含 try）、answer()I（短方法）、getCount()I（字段访问）。</p>
 */
public class SmaliEngineTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }

    static void test(String name, Body b) {
        try {
            b.run();
            pass++;
            System.out.println("PASS [smali] " + name);
        } catch (Throwable e) {
            fail++;
            System.out.println("FAIL [smali] " + name + " :: " + e);
        }
    }

    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }

    static void assertContains(String text, String needle, String msg) {
        assertTrue(text != null && text.contains(needle),
                msg + " 缺少 <" + needle + "> 实际:\n" + text);
    }

    // ------------------------------------------------------------ dex 构造器（精简版）

    interface CodeGen { Code gen(Idx idx); }

    static class Code {
        int regs, ins, outs;
        int[] units;
        boolean withTry;
        Code(int regs, int ins, int outs, int[] units) {
            this.regs = regs; this.ins = ins; this.outs = outs; this.units = units;
        }
    }

    static class Idx {
        final DexBuilder b;
        Idx(DexBuilder b) { this.b = b; }
        int string(String s) { return b.stringIdx.get(s); }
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
        int access;
        List<Member> fields = new ArrayList<Member>();
        List<Member> methods = new ArrayList<Member>();
        int classDataOff;
    }

    static class DexBuilder {
        final Set<String> strings = new LinkedHashSet<String>();
        final Set<String> types = new LinkedHashSet<String>();
        final Set<String> protos = new LinkedHashSet<String>();
        final Map<String, String[]> fieldDefs = new LinkedHashMap<String, String[]>();
        final Map<String, String[]> methodDefs = new LinkedHashMap<String, String[]>();
        final List<ClassDef> classes = new ArrayList<ClassDef>();
        Map<String, Integer> stringIdx, typeIdx, protoIdx, fieldIdx, methodIdx;
        List<String> sortedStrings, sortedTypes, sortedProtos, sortedFields, sortedMethods;

        DexBuilder addString(String s) { strings.add(s); return this; }

        DexBuilder addType(String desc) {
            types.add(desc);
            strings.add(desc);
            return this;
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
            methodDefs.put(owner + "->" + name + sig, new String[]{owner, name, sig});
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
            for (int i = 0; i + 1 < ts.size(); i++) sb.append(shortyChar(ts.get(i)));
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
                    for (int i = 0; i + 1 < ta.size() && i + 1 < tb.size(); i++) {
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
            Map<String, Integer> protoParamsOff = new HashMap<String, Integer>();
            for (String sig : sortedProtos) {
                List<String> ts = sigTypes(sig);
                if (ts.size() <= 1) continue;
                align4(data, dataOff);
                protoParamsOff.put(sig, dataOff + data.size());
                write32(data, ts.size() - 1);
                for (int i = 0; i + 1 < ts.size(); i++) write16(data, typeIdx.get(ts.get(i)));
            }
            Idx idx = new Idx(this);
            for (ClassDef c : classes) {
                for (Member m : c.methods) {
                    if (m.codeGen == null) continue;
                    Code code = m.codeGen.gen(idx);
                    align4(data, dataOff);
                    m.codeOff = dataOff + data.size();
                    write16(data, code.regs);
                    write16(data, code.ins);
                    write16(data, code.outs);
                    write16(data, code.withTry ? 1 : 0);
                    write32(data, 0);
                    write32(data, code.units.length);
                    for (int unit : code.units) write16(data, unit);
                    if (code.withTry) {
                        if (code.units.length % 2 != 0) write16(data, 0);
                        write32(data, 0);          // try start pc
                        write16(data, 1);          // insn count
                        write16(data, 1);          // handler_off
                        writeUleb(data, 1);        // handler list size
                        writeUleb(data, 1);        // one catch, no catch-all
                        writeUleb(data, typeIdx.get("Ljava/lang/Exception;"));
                        writeUleb(data, 1);        // handler addr
                    }
                }
            }
            for (ClassDef c : classes) {
                if (c.fields.isEmpty() && c.methods.isEmpty()) continue;
                c.classDataOff = dataOff + data.size();
                List<Member> staticFields = new ArrayList<Member>();
                List<Member> instanceFields = new ArrayList<Member>();
                for (Member f : c.fields) {
                    ((f.flags & 0x8) != 0 ? staticFields : instanceFields).add(f);
                }
                List<Member> direct = new ArrayList<Member>();
                List<Member> virtual = new ArrayList<Member>();
                for (Member m : c.methods) {
                    boolean isDirect = (m.flags & 0x8) != 0 || (m.flags & 0x2) != 0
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
                put32(dex, at + 8, c.superDesc == null ? -1 : typeIdx.get(c.superDesc));
                put32(dex, at + 16, -1);
                put32(dex, at + 24, c.classDataOff);
            }
            System.arraycopy(data.toByteArray(), 0, dex, dataOff, data.size());
            DexTools.fixChecksums(dex);
            return dex;
        }

        private void sortMembers(List<Member> members, final Map<String, Integer> idx) {
            Collections.sort(members, new Comparator<Member>() {
                public int compare(Member a, Member b) {
                    return idx.get(a.full) - idx.get(b.full);
                }
            });
        }

        private void writeFieldGroup(ByteArrayOutputStream data, List<Member> group)
                throws Exception {
            int prev = 0;
            for (Member f : group) {
                int id = fieldIdx.get(f.full);
                writeUleb(data, id - prev);
                writeUleb(data, f.flags);
                prev = id;
            }
        }

        private void writeMethodGroup(ByteArrayOutputStream data, List<Member> group)
                throws Exception {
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

    static int[] cat(int[]... parts) {
        int n = 0;
        for (int[] p : parts) n += p.length;
        int[] out = new int[n];
        int at = 0;
        for (int[] p : parts) {
            System.arraycopy(p, 0, out, at, p.length);
            at += p.length;
        }
        return out;
    }

    // ------------------------------------------------------------ 样本 dex

    static final String MAIN = "Lcom/example/Main;";
    static final String UTIL = "Lcom/example/Util;";
    static final String OBJECT = "Ljava/lang/Object;";
    static final String STRING = "Ljava/lang/String;";

    static byte[] sampleDex() throws Exception {
        DexBuilder b = new DexBuilder();
        b.addString("hello dex");
        b.addString("bye dex");
        b.addType("Ljava/lang/Exception;");
        b.addField(MAIN, "I", "count");
        b.addField(MAIN, STRING, "TAG");
        b.addMethod(OBJECT, "<init>", "()V");
        b.addMethod(MAIN, "<init>", "()V");
        b.addMethod(MAIN, "calc", "(I)I");
        b.addMethod(MAIN, "greet", "()" + STRING);
        b.addMethod(MAIN, "run", "()V");
        b.addMethod(MAIN, "loop", "()I");
        b.addMethod(MAIN, "risky", "()V");
        b.addMethod(MAIN, "answer", "()I");
        b.addMethod(MAIN, "getCount", "()I");
        b.addMethod(UTIL, "log", "(" + STRING + ")V");

        ClassDef main = new ClassDef();
        main.desc = MAIN;
        main.superDesc = OBJECT;
        main.access = 0x1;
        main.fields.add(new Member(MAIN + "->count:I", 0x1, null));
        main.fields.add(new Member(MAIN + "->TAG:" + STRING, 0x19, null));
        main.methods.add(new Member(MAIN + "-><init>()V", 0x10001, new CodeGen() {
            public Code gen(Idx idx) {
                // invoke-direct {v0}, Object.<init> ; return-void
                return new Code(1, 1, 1, new int[]{
                        u(0x70, 0x10), idx.method(OBJECT + "-><init>()V"), 0x0000, 0x0e});
            }
        }));
        main.methods.add(new Member(MAIN + "->calc(I)I", 0x1, new CodeGen() {
            public Code gen(Idx idx) {
                // const/4 v0, 1 ; add-int v0, v0, v2(p1) ; return v0
                return new Code(3, 2, 0, new int[]{0x1012, 0x90, 0x0200, 0x0f});
            }
        }));
        main.methods.add(new Member(MAIN + "->greet()" + STRING, 0x1, new CodeGen() {
            public Code gen(Idx idx) {
                return new Code(2, 1, 0, new int[]{
                        u(0x1a, 0), idx.string("hello dex"), u(0x11, 0)});
            }
        }));
        main.methods.add(new Member(MAIN + "->run()V", 0x1, new CodeGen() {
            public Code gen(Idx idx) {
                // const-string v0, "hello dex" ; invoke-static {v0}, Util.log ; return-void
                return new Code(2, 1, 1, new int[]{
                        u(0x1a, 0), idx.string("hello dex"),
                        u(0x71, 0x10), idx.method(UTIL + "->log(" + STRING + ")V"), 0x0000,
                        0x0e});
            }
        }));
        main.methods.add(new Member(MAIN + "->loop()I", 0x1, new CodeGen() {
            public Code gen(Idx idx) {
                // const/4 v0,0 ; const/4 v1,3 ; :loop add-int/lit8 v0,v0,1 ;
                // if-lt v0,v1,:loop ; return v0
                return new Code(3, 1, 0, new int[]{
                        0x0012, 0x3112, 0xd8, 0x0100,
                        u(0x34, 0x10), (-2) & 0xffff, 0x0f});
            }
        }));
        main.methods.add(new Member(MAIN + "->risky()V", 0x1, new CodeGen() {
            public Code gen(Idx idx) {
                Code c = new Code(2, 1, 0, new int[]{0x1012, 0x0e});
                c.withTry = true;
                return c;
            }
        }));
        main.methods.add(new Member(MAIN + "->answer()I", 0x9, new CodeGen() {
            public Code gen(Idx idx) {
                return new Code(1, 0, 0, new int[]{0x7012, 0x0f});
            }
        }));
        main.methods.add(new Member(MAIN + "->getCount()I", 0x1, new CodeGen() {
            public Code gen(Idx idx) {
                // iget v0, v1(p0), Main->count:I ; return v0
                return new Code(2, 1, 0, new int[]{
                        u(0x52, 0x10), idx.field(MAIN + "->count:I"), 0x0f});
            }
        }));
        b.addClass(main);
        return b.build();
    }

    // ------------------------------------------------------------ 测试

    public static void main(String[] args) throws Exception {
        final byte[] dex = sampleDex();
        test("样本 dex 自身 validate 通过", () -> {
            String err = DexTools.validateError(dex);
            assertTrue(err == null, "sample dex invalid: " + err);
        });

        test("exportClass 含类/字段/方法/寄存器/标签", () -> {
            String smali = SmaliEngine.exportClass(dex, MAIN);
            assertContains(smali, ".class public " + MAIN, "class 头");
            assertContains(smali, ".super " + OBJECT, "super");
            assertContains(smali, ".field public count:I", "field");
            assertContains(smali, ".method public calc(I)I", "method");
            assertContains(smali, ".registers 3", "registers");
            assertContains(smali, "add-int v0, v0, p1", "add-int 反汇编（参数区 v2 渲染 p1）");
            assertContains(smali, ":L0002", "loop 标签");
            assertContains(smali, "if-lt v0, v1, :L0002", "分支转标签");
            assertContains(smali, "const-string v0, \"hello dex\"", "const-string");
            SmaliEngine.ValidationResult v = SmaliEngine.validateSmali(smali);
            // risky 含 .catch 导出，整类校验应无 error
            assertTrue(v.ok, "导出类文本校验应通过: " + v.summary());
            assertTrue("class".equals(v.kind), "kind=class");
        });

        test("exportMethod + validate（insnsSize/registers）", () -> {
            String smali = SmaliEngine.exportMethod(dex, MAIN, "calc", "(I)I");
            assertContains(smali, "const/4 v0, 1", "字面量去 # 前缀");
            SmaliEngine.ValidationResult v = SmaliEngine.validateSmali(smali);
            assertTrue(v.ok, v.summary());
            assertTrue(v.insnsSize == 4, "insnsSize=4 实际 " + v.insnsSize);
            assertTrue(v.registers == 3, "registers=3");
        });

        test("exportMethod <init> invoke-direct {p0} 往返（35c 真实编码）", () -> {
            // 真实 dex 35c A|G|op：寄存器数在第二字节高 nibble。
            // 旧版读反导出 invoke-direct {}、汇编也写反，合成 dex
            // 用同一错误口径构造故往返假绿；本样本已改真实编码
            // （u(0x70,0x10)），导出须 {p0} 且回贴成功、复导出一致。
            String smali = SmaliEngine.exportMethod(dex, MAIN, "<init>", "()V");
            assertContains(smali, "invoke-direct {p0}, " + OBJECT + "-><init>()V",
                    "<init> 导出寄存器表");
            assertTrue(!smali.contains("{}"), "不应导出空寄存器表:\n" + smali);
            SmaliEngine.ValidationResult v = SmaliEngine.validateSmali(smali);
            assertTrue(v.ok, v.summary());
            SmaliEngine.PatchResult r = SmaliEngine.patchMethod(
                    dex, MAIN, "<init>", "()V", smali);
            assertTrue(r.ok, "导出回贴应成功: " + r.summary());
            String re = SmaliEngine.exportMethod(r.newDex, MAIN, "<init>", "()V");
            assertContains(re, "invoke-direct {p0}, " + OBJECT + "-><init>()V",
                    "回贴后复导出");
            // invoke-static {v0} 同样走 35c：导出/回贴/复导出不丢寄存器
            String run = SmaliEngine.exportMethod(dex, MAIN, "run", "()V");
            assertContains(run, "invoke-static {v0}, " + UTIL + "->log("
                    + STRING + ")V", "run 导出寄存器表");
            SmaliEngine.PatchResult r2 = SmaliEngine.patchMethod(
                    dex, MAIN, "run", "()V", run);
            assertTrue(r2.ok, r2.summary());
            assertContains(SmaliEngine.exportMethod(r2.newDex, MAIN, "run", "()V"),
                    "invoke-static {v0},", "run 回贴后复导出");
        });

        test("validate 错误带行号（寄存器越界/未知指令/未定义标签/重复标签）", () -> {
            String bad = ".method public calc(I)I\n"
                    + "    .registers 3\n"
                    + "    const/4 v9, 1\n"
                    + "    frobnicate v0\n"
                    + "    goto :nowhere\n"
                    + "    :dup\n"
                    + "    :dup\n"
                    + "    return v0\n"
                    + ".end method\n";
            SmaliEngine.ValidationResult v = SmaliEngine.validateSmali(bad);
            assertTrue(!v.ok, "应校验失败");
            String s = v.summary();
            assertContains(s, "line 3", "寄存器越界行号");
            assertContains(s, "line 4", "未知指令行号");
            assertContains(s, "line 5", "未定义标签行号");
            assertContains(s, "duplicate label", "重复标签");
        });

        test("validate .registers/.locals 冲突与 const/4 范围与引用格式", () -> {
            String bad = ".method public calc(I)I\n"
                    + "    .registers 3\n"
                    + "    .locals 1\n"
                    + "    const/4 v0, 100\n"
                    + "    iget v0, v1, not-a-field-ref\n"
                    + "    return v0\n"
                    + ".end method\n";
            SmaliEngine.ValidationResult v = SmaliEngine.validateSmali(bad);
            assertTrue(!v.ok, "应失败: " + v.summary());
            assertContains(v.summary(), ".registers and .locals", "冲突");
            // const/4 范围在汇编阶段报（解析无 error 时才汇编，故单独测）
            String bad2 = ".registers 2\n    const/4 v0, 100\n    return v0\n";
            SmaliEngine.ValidationResult v2 = SmaliEngine.validateSmali(bad2);
            assertTrue(!v2.ok && v2.summary().contains("const/4"),
                    "const/4 范围: " + v2.summary());
            String bad3 = ".registers 2\n    iget v0, v1, not-a-field-ref\n    return v0\n";
            SmaliEngine.ValidationResult v3 = SmaliEngine.validateSmali(bad3);
            assertTrue(!v3.ok && v3.summary().contains("field reference"),
                    "字段引用格式: " + v3.summary());
        });

        test("validate 不支持指令只 warning（packed-switch）", () -> {
            String text = ".method public calc(I)I\n"
                    + "    .registers 3\n"
                    + "    packed-switch v0, :data\n"
                    + "    return v0\n"
                    + "    :data\n"
                    + ".end method\n";
            SmaliEngine.ValidationResult v = SmaliEngine.validateSmali(text);
            assertTrue(v.ok, "warning 不应使 ok=false: " + v.summary());
            assertContains(v.summary(), "not supported by patcher", "warning 内容");
        });

        test("patch calc：const/16 改返回值，复检+复导出，输入不变", () -> {
            byte[] before = dex.clone();
            String edited = ".method public calc(I)I\n"
                    + "    .registers 3\n"
                    + "    const/16 v0, 0x1234\n"
                    + "    return v0\n"
                    + ".end method\n";
            SmaliEngine.PatchResult r =
                    SmaliEngine.patchMethod(dex, MAIN, "calc", "(I)I", edited);
            assertTrue(r.ok, r.summary());
            assertTrue(r.oldInsnsSize == 4 && r.newInsnsSize == 3, "insns 4->3");
            assertTrue(DexTools.validate(r.newDex), "补丁后 validate");
            assertTrue(Arrays.equals(before, dex), "输入 dex 不应被修改");
            String re = SmaliEngine.exportMethod(r.newDex, MAIN, "calc", "(I)I");
            assertContains(re, "const/16 v0, 4660", "复导出新常量");
        });

        test("patch greet：const-string 换池中已有串", () -> {
            String edited = ".registers 2\n"
                    + "    const-string v0, \"bye dex\"\n"
                    + "    return-object v0\n";
            SmaliEngine.PatchResult r =
                    SmaliEngine.patchMethod(dex, MAIN, "greet", "()" + STRING, edited);
            assertTrue(r.ok, r.summary());
            assertContains(SmaliEngine.exportMethod(r.newDex, MAIN, "greet", null),
                    "\"bye dex\"", "新字符串");
        });

        test("patch 拒绝：引用不在 id 池（新字符串/新方法）", () -> {
            String edited = ".registers 2\n"
                    + "    const-string v0, \"brand new string\"\n"
                    + "    return-object v0\n";
            SmaliEngine.PatchResult r =
                    SmaliEngine.patchMethod(dex, MAIN, "greet", "()" + STRING, edited);
            assertTrue(!r.ok && r.newDex == null, "应拒绝");
            assertContains(r.error, "not present in dex string pool", "原因");
            String edited2 = ".registers 2\n"
                    + "    invoke-static {v0}, Lcom/example/Util;->missing()V\n"
                    + "    return-void\n";
            SmaliEngine.PatchResult r2 =
                    SmaliEngine.patchMethod(dex, MAIN, "run", "()V", edited2);
            assertTrue(!r2.ok, "新方法引用应拒绝: " + r2.summary());
            assertContains(r2.error, "not present in dex method pool", "原因2");
        });

        test("patch 加长：code_item 重定位（2->4 units）复检+复导出+他法不变", () -> {
            byte[] before = dex.clone();
            String edited = ".method public static answer()I\n"
                    + "    .registers 1\n"
                    + "    const/4 v0, 1\n"
                    + "    add-int/lit8 v0, v0, 1\n"
                    + "    return v0\n"
                    + ".end method\n";
            SmaliEngine.PatchResult r =
                    SmaliEngine.patchMethod(dex, MAIN, "answer", "()I", edited);
            assertTrue(r.ok, r.summary());
            assertTrue(r.relocated && r.newCodeOff >= dex.length
                    && r.newCodeOff % 4 == 0, "relocated/newCodeOff " + r.summary());
            assertTrue(r.oldInsnsSize == 2 && r.newInsnsSize == 4, "insns 2->4");
            assertTrue(r.newDex.length > dex.length, "dex 应变长");
            assertTrue(DexTools.validate(r.newDex), "加长后 validate");
            assertTrue(Arrays.equals(before, dex), "输入 dex 不应被修改");
            String re = SmaliEngine.exportMethod(r.newDex, MAIN, "answer", "()I");
            assertContains(re, "add-int/lit8", "复导出新指令");
            // 同类其它方法经新 class_data 仍可读（code_off 未被误改）
            assertContains(SmaliEngine.exportMethod(r.newDex, MAIN, "calc", "(I)I"),
                    "add-int v0, v0, p1", "calc 不变");
            // 重定位后的 dex 可再补丁：再加长一档
            String edited2 = ".registers 2\n"
                    + "    const/4 v0, 2\n"
                    + "    add-int/lit8 v0, v0, 3\n"
                    + "    add-int/lit8 v0, v0, 4\n"
                    + "    add-int/lit8 v1, v0, 1\n"
                    + "    return v1\n";
            SmaliEngine.PatchResult r2 =
                    SmaliEngine.patchMethod(r.newDex, MAIN, "answer", "()I", edited2);
            assertTrue(r2.ok && r2.relocated, r2.summary());
            assertTrue(DexTools.validate(r2.newDex), "二次加长 validate");
            assertContains(SmaliEngine.exportMethod(r2.newDex, MAIN, "answer", "()I"),
                    "return v1", "二次加长复导出");
        });

        test("patch 加长带分支标签：loop 加长后分支偏移正确", () -> {
            String edited = ".method public loop()I\n"
                    + "    .registers 3\n"
                    + "    const/4 v0, 0\n"
                    + "    const/4 v1, 5\n"
                    + "    :loop\n"
                    + "    add-int/lit8 v0, v0, 1\n"
                    + "    add-int/lit8 v0, v0, 0\n"
                    + "    if-lt v0, v1, :loop\n"
                    + "    return v0\n"
                    + ".end method\n";
            SmaliEngine.PatchResult r =
                    SmaliEngine.patchMethod(dex, MAIN, "loop", "()I", edited);
            assertTrue(r.ok && r.relocated, r.summary());
            assertTrue(DexTools.validate(r.newDex), "validate");
            String re = SmaliEngine.exportMethod(r.newDex, MAIN, "loop", "()I");
            assertContains(re, "if-lt v0, v1, :L", "分支标签复导出:\n" + re);
        });

        test("patch 加长拒绝：map_list 不完整/不平铺的 dex（重建明确拒绝）", () -> {
            // 给合成 dex 尾部拼一个最小 map_list（仅 map 自身条目），
            // map 只含自身、其余 section 不在 map 内，重建无法定位目标 code_item，必须拒绝且不产出 newDex（真实完整 map 走 V441JavaTest 重建）。
            byte[] mapped = Arrays.copyOf(dex, dex.length + 16);
            int mapOff = dex.length;
            put32(mapped, mapOff, 1);
            mapped[mapOff + 4] = 0x00; mapped[mapOff + 5] = 0x10; // type 0x1000
            put32(mapped, mapOff + 8, 1);
            put32(mapped, mapOff + 12, mapOff);
            put32(mapped, 52, mapOff);
            put32(mapped, 32, mapped.length);
            int dataSize = (mapped[104] & 0xff) | ((mapped[105] & 0xff) << 8)
                    | ((mapped[106] & 0xff) << 16) | ((mapped[107] & 0xff) << 24);
            put32(mapped, 104, dataSize + 16);
            DexTools.fixChecksums(mapped);
            assertTrue(DexTools.validate(mapped), "mapped dex 应先通过 validate");
            String edited = ".registers 1\n    const/4 v0, 1\n"
                    + "    add-int/lit8 v0, v0, 2\n"
                    + "    add-int/lit8 v0, v0, 3\n    return v0\n";
            SmaliEngine.PatchResult r =
                    SmaliEngine.patchMethod(mapped, MAIN, "answer", "()I", edited);
            assertTrue(!r.ok && r.newDex == null, "不完整 map 加长应拒绝: " + r.summary());
            assertContains(r.error, "data rebuild", "原因");
        });

        test("patch try/catch：导出 .catch 往返+改代码保 handler", () -> {
            String exported = SmaliEngine.exportMethod(dex, MAIN, "risky", "()V");
            assertTrue(!exported.contains(SmaliEngine.UNSUPPORTED_MARKER),
                    "try 导出不应再标记 unsupported:\n" + exported);
            assertContains(exported, ".catch Ljava/lang/Exception;", "导出 .catch");
            SmaliEngine.ValidationResult v = SmaliEngine.validateSmali(exported);
            assertTrue(v.ok, "导出 try 文本校验: " + v.summary());
            SmaliEngine.PatchResult r =
                    SmaliEngine.patchMethod(dex, MAIN, "risky", "()V", exported);
            assertTrue(r.ok, "try 往返补丁: " + r.summary());
            String re = SmaliEngine.exportMethod(r.newDex, MAIN, "risky", "()V");
            assertContains(re, ".catch Ljava/lang/Exception;", "往返后 handler 仍在");
            // 改 try 内指令值，handler 表同步重编码
            String edited = exported.replace("const/4 v0, 1", "const/4 v0, 2");
            SmaliEngine.PatchResult r2 =
                    SmaliEngine.patchMethod(dex, MAIN, "risky", "()V", edited);
            assertTrue(r2.ok, r2.summary());
            assertContains(SmaliEngine.exportMethod(r2.newDex, MAIN, "risky", "()V"),
                    "const/4 v0, 2", "try 内改动生效");
            assertTrue(DexTools.validateError(r2.newDex) == null, "补丁后 dex 校验");
        });

        test("patch body + .locals + p 寄存器", () -> {
            String body = ".locals 1\n"
                    + "    move v0, p1\n"
                    + "    return v0\n";
            SmaliEngine.PatchResult r =
                    SmaliEngine.patchMethod(dex, MAIN + "->calc(I)I", body);
            assertTrue(r.ok, r.summary());
            assertTrue(r.newRegisters == 3, "locals1+ins2=3");
            assertContains(SmaliEngine.exportMethod(r.newDex, MAIN, "calc", "(I)I"),
                    "move v0, p1", "p1 换算为 v2 后复导出渲染 p1");
        });

        test("patch invoke 与 outs 重算", () -> {
            String edited = ".registers 2\n    return-void\n";
            SmaliEngine.PatchResult r =
                    SmaliEngine.patchMethod(dex, MAIN, "run", "()V", edited);
            assertTrue(r.ok, r.summary());
            assertTrue(r.outsSize == 0, "无 invoke 时 outs=0");
            String edited2 = ".registers 2\n"
                    + "    const-string v0, \"bye dex\"\n"
                    + "    invoke-static {v0}, " + UTIL + "->log(" + STRING + ")V\n"
                    + "    return-void\n";
            SmaliEngine.PatchResult r2 =
                    SmaliEngine.patchMethod(dex, MAIN, "run", "()V", edited2);
            assertTrue(r2.ok && r2.outsSize == 1, r2.summary());
            assertTrue(DexTools.validate(r2.newDex), "validate");
        });

        test("patch loop 导出回写往返（标签/分支）", () -> {
            String exported = SmaliEngine.exportMethod(dex, MAIN, "loop", "()I");
            SmaliEngine.PatchResult r =
                    SmaliEngine.patchMethod(dex, MAIN, "loop", "()I", exported);
            assertTrue(r.ok, r.summary());
            assertTrue(Arrays.equals(dex, r.newDex),
                    "原样回写应与原 dex 字节一致（校验和重算后相同）");
        });

        test("patch 字段访问与 const/high16、算术 lit8", () -> {
            String edited = ".registers 2\n"
                    + "    iget v0, p0, " + MAIN + "->count:I\n"
                    + "    return v0\n";
            SmaliEngine.PatchResult r =
                    SmaliEngine.patchMethod(dex, MAIN, "getCount", "()I", edited);
            assertTrue(r.ok, r.summary());
            String edited2 = ".registers 3\n"
                    + "    const/high16 v0, 0x12340000\n"
                    + "    return v0\n";
            SmaliEngine.PatchResult r2 =
                    SmaliEngine.patchMethod(dex, MAIN, "calc", "(I)I", edited2);
            assertTrue(r2.ok, r2.summary());
            assertContains(SmaliEngine.exportMethod(r2.newDex, MAIN, "calc", "(I)I"),
                    "const/high16 v0, 305397760", "high16 复导出");
        });

        test("patch 拒绝：.method 头与目标不一致", () -> {
            String edited = ".method public greet()" + STRING + "\n"
                    + "    .registers 3\n"
                    + "    const/4 v0, 1\n"
                    + "    return v0\n"
                    + ".end method\n";
            SmaliEngine.PatchResult r =
                    SmaliEngine.patchMethod(dex, MAIN, "calc", "(I)I", edited);
            assertTrue(!r.ok, "应拒绝");
            assertContains(r.error, "does not match target", "原因");
        });

        test("patch 整类文本抽取目标方法", () -> {
            String classText = SmaliEngine.exportClass(dex, MAIN)
                    .replace("const/4 v0, 1", "const/4 v0, 5");
            // v4416: 标记在非目标方法 risky 不误杀 calc（只查目标块）
            SmaliEngine.PatchResult r =
                    SmaliEngine.patchMethod(dex, MAIN, "calc", "(I)I", classText);
            assertTrue(r.ok, "标记在非目标方法应放行: " + r.summary());
            String clean = classText.replaceAll("(?m)^.*"
                    + SmaliEngine.UNSUPPORTED_MARKER + ".*\n", "");
            SmaliEngine.PatchResult r2 =
                    SmaliEngine.patchMethod(dex, MAIN, "calc", "(I)I", clean);
            assertTrue(r2.ok, r2.summary());
            assertContains(SmaliEngine.exportMethod(r2.newDex, MAIN, "calc", "(I)I"),
                    "const/4 v0, 5", "整类抽取补丁生效");
        });

        test("patchMethodFile 成功快照+原子写，失败不落盘", () -> {
            File dir = Files.createTempDirectory("smali-test").toFile();
            File f = new File(dir, "classes.dex");
            Files.write(f.toPath(), dex);
            String edited = ".registers 3\n"
                    + "    const/4 v0, 7\n"
                    + "    return v0\n";
            SmaliEngine.PatchResult r = SmaliEngine.patchMethodFile(
                    f, MAIN, "calc", "(I)I", edited);
            assertTrue(r.ok, r.summary());
            assertTrue(r.snapshotPath != null && new File(r.snapshotPath).isFile(),
                    "快照存在");
            assertTrue(Arrays.equals(Files.readAllBytes(new File(r.snapshotPath).toPath()), dex),
                    "快照为原 dex");
            byte[] after = Files.readAllBytes(f.toPath());
            assertTrue(DexTools.validate(after), "落盘 dex validate");
            assertContains(SmaliEngine.exportMethod(after, MAIN, "calc", "(I)I"),
                    "const/4 v0, 7", "落盘内容");
            int filesBefore = dir.list().length;
            SmaliEngine.PatchResult bad = SmaliEngine.patchMethodFile(
                    f, MAIN, "calc", "(I)I",
                    ".registers 3\n    const-string v0, \"nope\"\n    return v0\n");
            assertTrue(!bad.ok, "失败补丁");
            assertTrue(Arrays.equals(Files.readAllBytes(f.toPath()), after),
                    "失败后文件字节不变");
            assertTrue(dir.list().length == filesBefore, "失败不产生新快照/残片");
        });

        test("validate move/from16 大寄存器与 goto/16", () -> {
            String text = ".registers 300\n"
                    + "    move/from16 v0, v299\n"
                    + "    goto/16 :end\n"
                    + "    const/4 v0, 1\n"
                    + "    :end\n"
                    + "    return v0\n";
            SmaliEngine.ValidationResult v = SmaliEngine.validateSmali(text);
            assertTrue(v.ok, v.summary());
            assertTrue(v.insnsSize == 2 + 2 + 1 + 1, "insnsSize 估算 " + v.insnsSize);
        });

        System.out.println("SMALI_ENGINE_TEST pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
