package com.lvmancang.apkaistudio;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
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
 * DexIndex 桌面测试：用自带构造器生成两个最小 dex（参考 Step4JavaTest.minimalDex 的
 * 手工布局方式，扩展到 proto/field/method/class_data/code_item/try-handler），
 * 验证索引（定义/引用分离、跨 dex 聚合）、xref、方法详情/反汇编、搜索与 JSON/文本输出。
 * 若 build/dex/classes.dex 存在，另对真实 dex 做冒烟索引。
 *
 * <p>样本结构：dex0 定义 Base/Helper/Main，引用 Object/String/Exception/Runnable/Util；
 * dex1 定义 Extra，引用 Main.run 与同一字符串 "hello dex"（跨 dex 聚合验证）。</p>
 *
 * <p>运行：javac 编译 Axml+DexTools+DexIndex+本文件后 java com.lvmancang.apkaistudio.DexIndexTest</p>
 */
public class DexIndexTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }

    static void test(String name, Body b) {
        try {
            b.run();
            pass++;
            System.out.println("PASS [dex-index] " + name);
        } catch (Throwable e) {
            fail++;
            System.out.println("FAIL [dex-index] " + name + " :: " + e);
        }
    }

    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }

    static void assertEq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(msg + " expected=" + expected + " actual=" + actual);
        }
    }

    static void assertContains(String text, String needle, String msg) {
        assertTrue(text != null && text.contains(needle),
                msg + " 缺少 <" + needle + "> 实际:\n" + text);
    }

    // ------------------------------------------------------------ dex 构造器

    interface CodeGen { Code gen(Idx idx); }

    static class Code {
        int regs, ins, outs;
        int[] units;
        int tryStart = -1, tryCount, handlerAddr;
        String catchType;
        Code(int regs, int ins, int outs, int[] units) {
            this.regs = regs; this.ins = ins; this.outs = outs; this.units = units;
        }
    }

    static class Idx {
        final DexBuilder b;
        Idx(DexBuilder b) { this.b = b; }
        int string(String s) { return b.stringIdx.get(s); }
        int type(String desc) { return b.typeIdx.get(desc); }
        int field(String full) { return b.fieldIdx.get(full); }
        int method(String full) { return b.methodIdx.get(full); }
    }

    static class Member {
        String full;
        int flags;
        CodeGen codeGen;
        Code code;
        int codeOff;
        Member(String full, int flags, CodeGen codeGen) {
            this.full = full; this.flags = flags; this.codeGen = codeGen;
        }
    }

    static class ClassDef {
        String desc, superDesc;
        int access;
        List<String> interfaces = new ArrayList<String>();
        List<Member> fields = new ArrayList<Member>();
        List<Member> methods = new ArrayList<Member>();
        int interfacesOff, classDataOff;
    }

    static class DexBuilder {
        final Set<String> strings = new LinkedHashSet<String>();
        final Set<String> types = new LinkedHashSet<String>();
        final Set<String> protos = new LinkedHashSet<String>(); // 签名 "(...)R"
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
            methodDefs.put(owner + "->" + name + sig,
                    new String[]{owner, name, sig});
            return this;
        }

        DexBuilder addClass(ClassDef c) {
            addType(c.desc);
            if (c.superDesc != null) addType(c.superDesc);
            for (String i : c.interfaces) addType(i);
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
                    // field_id 排序键：class_idx, name_idx, type_idx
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
                    // method_id 排序键：class_idx, name_idx, proto_idx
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
            // proto 参数 type_list
            Map<String, Integer> protoParamsOff = new HashMap<String, Integer>();
            for (String sig : sortedProtos) {
                List<String> ts = sigTypes(sig);
                if (ts.size() <= 1) continue;
                align4(data, dataOff);
                protoParamsOff.put(sig, dataOff + data.size());
                write32(data, ts.size() - 1);
                for (int i = 0; i + 1 < ts.size(); i++) write16(data, typeIdx.get(ts.get(i)));
            }
            // 接口 type_list
            for (ClassDef c : classes) {
                if (c.interfaces.isEmpty()) continue;
                align4(data, dataOff);
                c.interfacesOff = dataOff + data.size();
                write32(data, c.interfaces.size());
                for (String i : c.interfaces) write16(data, typeIdx.get(i));
            }
            // code_item
            Idx idx = new Idx(this);
            for (ClassDef c : classes) {
                for (Member m : c.methods) {
                    if (m.codeGen == null) continue;
                    m.code = m.codeGen.gen(idx);
                    align4(data, dataOff);
                    m.codeOff = dataOff + data.size();
                    write16(data, m.code.regs);
                    write16(data, m.code.ins);
                    write16(data, m.code.outs);
                    write16(data, m.code.tryStart >= 0 ? 1 : 0);
                    write32(data, 0); // debug_info_off
                    write32(data, m.code.units.length);
                    for (int unit : m.code.units) write16(data, unit);
                    if (m.code.tryStart >= 0) {
                        if (m.code.units.length % 2 != 0) write16(data, 0);
                        write32(data, m.code.tryStart);
                        write16(data, m.code.tryCount);
                        write16(data, 1); // handler_off：相对 handler list 起点，
                                          // 首个 handler 在 list-size uleb(1 字节)之后
                        writeUleb(data, 1); // handler list size
                        writeUleb(data, 1); // sleb size=1（一个 catch，无 catch-all）
                        writeUleb(data, typeIdx.get(m.code.catchType));
                        writeUleb(data, m.code.handlerAddr);
                    }
                }
            }
            // class_data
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
                put32(dex, at + 12, c.interfacesOff);
                put32(dex, at + 16, -1); // source_file_idx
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

    // ------------------------------------------------------------ 指令拼装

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

    static int[] ins21c(int op, int reg, int ref) {
        return new int[]{u(op, reg), ref};
    }

    static int[] ins22c(int op, int a, int b, int ref) {
        return new int[]{u(op, a | (b << 4)), ref};
    }

    static int[] invoke(int op, int methodIdx, int... regs) {
        int g = regs.length == 5 ? regs[4] : 0;
        int cdef = 0;
        for (int i = 0; i < regs.length && i < 4; i++) cdef |= regs[i] << (i * 4);
        // 35c A|G|op：第二字节高 nibble=寄存器数，低 nibble=G
        return new int[]{u(op, g | (regs.length << 4)), methodIdx, cdef};
    }

    static CodeGen ctorGen(final String superCtor) {
        return new CodeGen() {
            public Code gen(Idx idx) {
                return new Code(1, 1, 1, cat(
                        invoke(0x70, idx.method(superCtor), 0),
                        new int[]{0x0e})); // return-void
            }
        };
    }

    // ------------------------------------------------------------ 样本 dex

    static final String BASE = "Lcom/example/Base;";
    static final String MAIN = "Lcom/example/Main;";
    static final String HELPER = "Lcom/example/Helper;";
    static final String EXTRA = "Lcom/example/Extra;";
    static final String UTIL = "Lcom/example/Util;";
    static final String OBJECT = "Ljava/lang/Object;";
    static final String STRING = "Ljava/lang/String;";
    static final String EXCEPTION = "Ljava/lang/Exception;";
    static final String RUNNABLE = "Ljava/lang/Runnable;";

    static ClassDef classDef(String desc, String superDesc, int access) {
        ClassDef c = new ClassDef();
        c.desc = desc;
        c.superDesc = superDesc;
        c.access = access;
        return c;
    }

    static byte[] dex0() throws Exception {
        DexBuilder b = new DexBuilder();
        b.addString("hello dex");
        b.addType(EXCEPTION);
        b.addType("[Lcom/example/Helper;");
        b.addField(BASE, STRING, "TAG");
        b.addField(MAIN, "I", "count");
        b.addField(MAIN, MAIN, "instance");
        b.addField(HELPER, "I", "value");
        b.addMethod(OBJECT, "<init>", "()V");
        b.addMethod(BASE, "<init>", "()V");
        b.addMethod(BASE, "greet", "()Ljava/lang/String;");
        b.addMethod(HELPER, "<init>", "()V");
        b.addMethod(HELPER, "work", "(I)I");
        b.addMethod(MAIN, "<init>", "()V");
        b.addMethod(MAIN, "run", "()V");
        b.addMethod(UTIL, "log", "(Ljava/lang/String;)V");

        ClassDef base = classDef(BASE, OBJECT, 0x1);
        base.fields.add(new Member(BASE + "->TAG:" + STRING, 0x19, null));
        base.methods.add(new Member(BASE + "-><init>()V", 0x10001,
                ctorGen(OBJECT + "-><init>()V")));
        base.methods.add(new Member(BASE + "->greet()" + STRING, 0x1, new CodeGen() {
            public Code gen(Idx idx) {
                return new Code(2, 1, 0, cat(
                        ins21c(0x1a, 0, idx.string("hello dex")), // const-string v0
                        new int[]{u(0x11, 0)}));                  // return-object v0
            }
        }));
        b.addClass(base);

        ClassDef helper = classDef(HELPER, OBJECT, 0x1);
        helper.fields.add(new Member(HELPER + "->value:I", 0x1, null));
        helper.methods.add(new Member(HELPER + "-><init>()V", 0x10001,
                ctorGen(OBJECT + "-><init>()V")));
        helper.methods.add(new Member(HELPER + "->work(I)I", 0x1, new CodeGen() {
            public Code gen(Idx idx) {
                return new Code(3, 2, 0, cat(
                        ins22c(0x52, 0, 1, idx.field(HELPER + "->value:I")), // iget v0,v1
                        new int[]{u(0xb0, 0x20)},   // add-int/2addr v0, v2
                        new int[]{0x00e3},          // 未定义 opcode，验证未覆盖标注
                        new int[]{u(0x0f, 0)}));    // return v0
            }
        }));
        b.addClass(helper);

        ClassDef main = classDef(MAIN, BASE, 0x1);
        main.interfaces.add(RUNNABLE);
        main.fields.add(new Member(MAIN + "->instance:" + MAIN, 0x9, null));
        main.fields.add(new Member(MAIN + "->count:I", 0x2, null));
        main.methods.add(new Member(MAIN + "-><init>()V", 0x10001,
                ctorGen(BASE + "-><init>()V")));
        main.methods.add(new Member(MAIN + "->run()V", 0x1, new CodeGen() {
            public Code gen(Idx idx) {
                // pc 布局（v3=this）见断言：insnsSize=37，try @16..19，
                // handler @35 catch Exception
                int[] units = cat(
                        ins21c(0x22, 0, idx.type(HELPER)),                    // 0 new-instance
                        invoke(0x70, idx.method(HELPER + "-><init>()V"), 0),  // 2 invoke-direct
                        new int[]{u(0x12, 1 | (7 << 4))},                     // 5 const/4 v1,#7
                        invoke(0x6e, idx.method(HELPER + "->work(I)I"), 0, 1),// 6 invoke-virtual
                        new int[]{u(0x0a, 1)},                                // 9 move-result v1
                        ins22c(0x59, 1, 3, idx.field(MAIN + "->count:I")),     // 10 iput
                        ins22c(0x52, 2, 3, idx.field(MAIN + "->count:I")),     // 12 iget
                        ins21c(0x62, 2, idx.field(BASE + "->TAG:" + STRING)),  // 14 sget-object
                        invoke(0x71, idx.method(UTIL + "->log(" + STRING + ")V"), 2), // 16
                        ins21c(0x1a, 2, idx.string("hello dex")),             // 19 const-string
                        ins21c(0x1f, 0, idx.type(HELPER)),                    // 21 check-cast
                        ins22c(0x20, 1, 0, idx.type(HELPER)),                 // 23 instance-of
                        ins21c(0x1c, 2, idx.type(HELPER)),                    // 25 const-class
                        ins22c(0x23, 2, 1, idx.type("[Lcom/example/Helper;")), // 27 new-array
                        new int[]{u(0x38, 1), 4},                             // 29 if-eqz +4 ->33
                        new int[]{u(0x12, 1 | (1 << 4))},                     // 31 const/4 v1,#1
                        new int[]{u(0x28, 2)},                                // 32 goto +2 ->34
                        new int[]{u(0x12, 1 | (2 << 4))},                     // 33 const/4 v1,#2
                        new int[]{0x0e},                                      // 34 return-void
                        new int[]{u(0x0d, 2)},                                // 35 move-exception
                        new int[]{0x0e});                                     // 36 return-void
                Code code = new Code(4, 1, 2, units);
                code.tryStart = 16;
                code.tryCount = 3;
                code.catchType = EXCEPTION;
                code.handlerAddr = 35;
                return code;
            }
        }));
        b.addClass(main);
        return b.build();
    }

    static byte[] dex1() throws Exception {
        DexBuilder b = new DexBuilder();
        b.addString("hello dex");
        b.addField(MAIN, MAIN, "instance");
        b.addMethod(OBJECT, "<init>", "()V");
        b.addMethod(EXTRA, "<init>", "()V");
        b.addMethod(EXTRA, "extra", "()V");
        b.addMethod(MAIN, "run", "()V");
        ClassDef extra = classDef(EXTRA, OBJECT, 0x1);
        extra.methods.add(new Member(EXTRA + "-><init>()V", 0x10001,
                ctorGen(OBJECT + "-><init>()V")));
        extra.methods.add(new Member(EXTRA + "->extra()V", 0x1, new CodeGen() {
            public Code gen(Idx idx) {
                return new Code(2, 1, 1, cat(
                        ins21c(0x62, 0, idx.field(MAIN + "->instance:" + MAIN)),
                        invoke(0x6e, idx.method(MAIN + "->run()V"), 0),
                        ins21c(0x1a, 0, idx.string("hello dex")),
                        new int[]{0x0e}));
            }
        }));
        b.addClass(extra);
        return b.build();
    }

    // ------------------------------------------------------------ 测试

    public static void main(String[] args) throws Exception {
        final byte[] d0 = dex0();
        final byte[] d1 = dex1();
        final DexIndex index = new DexIndex(d0, d1);

        test("样本 dex 通过 DexTools.validate", () -> {
            assertEq(null, DexTools.validateError(d0), "dex0 validate");
            assertEq(null, DexTools.validateError(d1), "dex1 validate");
        });

        test("索引统计：定义/引用分离与跨 dex 聚合", () -> {
            DexIndex.Stats s = index.stats();
            assertEq(2, s.dexCount, "dexCount");
            assertEq(4, s.definedClasses, "definedClasses Base/Helper/Main/Extra");
            assertEq(5, s.referencedOnlyClasses,
                    "referencedOnly Object/String/Exception/Runnable/Util");
            assertEq(8, s.definedMethods, "definedMethods");
            assertEq(2, s.referencedOnlyMethods, "Object.<init>/Util.log");
            assertEq(10, s.distinctMethods, "distinctMethods");
            assertEq(4, s.definedFields, "definedFields");
            assertEq(0, s.referencedOnlyFields, "referencedOnlyFields");
            assertEq(8, s.methodsWithCode, "methodsWithCode");
            assertEq(8, s.scannedMethods, "scannedMethods");
            assertEq(1, s.codeReferencedStrings, "codeReferencedStrings");
            assertEq(0, s.skippedMalformedMethods, "skippedMalformedMethods");
            assertEq(0, s.malformedCodeRefs, "malformedCodeRefs");
            // Main.run 在 dex0 定义、dex1 引用，聚合为 defined 且指向 dex0
            DexIndex.MethodEntry run = null;
            for (DexIndex.MethodEntry m : index.methods()) {
                if (m.full.equals(MAIN + "->run()V")) run = m;
            }
            assertTrue(run != null && run.defined && run.dexIndex == 0
                    && run.occurrences == 2, "Main.run 跨 dex 聚合: " + run);
            DexIndex.ClassEntry main = index.classEntry("com.example.Main");
            assertTrue(main != null && main.defined, "Main defined");
            assertEq(BASE, main.superclass, "Main superclass");
            assertEq(Arrays.asList(RUNNABLE), main.interfaces, "Main interfaces");
            assertEq(2, main.definedFields.size(), "Main definedFields");
            assertEq(2, main.definedMethods.size(), "Main definedMethods");
            assertTrue(!index.classEntry(UTIL).defined, "Util referenced-only");
        });

        test("搜索：class/method/field/string 标注定义与引用", () -> {
            DexIndex.SearchHits c = index.searchClass("helper");
            assertEq(1, c.total, "searchClass helper total");
            assertContains(c.hits.get(0), "[defined] " + HELPER, "helper defined 标注");
            DexIndex.SearchHits u = index.searchClass("Util");
            assertContains(u.hits.get(0), "[referenced] " + UTIL, "Util referenced 标注");
            DexIndex.SearchHits m = index.searchMethod("work");
            assertEq(1, m.total, "searchMethod work");
            assertContains(m.hits.get(0), HELPER + "->work(I)I", "work 命中");
            DexIndex.SearchHits f = index.searchField("count");
            assertContains(f.hits.get(0), MAIN + "->count:I", "count 命中");
            DexIndex.SearchHits str = index.searchString("HELLO");
            assertEq(1, str.total, "searchString 大小写不敏感");
            assertContains(str.hits.get(0), "[code-referenced] hello dex", "字符串标注");
        });

        test("xref 方法/字段/字符串：引用者类与方法、pc、opcode", () -> {
            DexIndex.XrefResult work = index.xrefMethod(HELPER + "->work(I)I");
            assertTrue(work.defined, "work defined");
            assertEq(1, work.totalCodeRefs, "work refs");
            DexIndex.Ref r = work.codeRefs.get(0);
            assertEq(MAIN + "->run()V", r.fromMethod, "work 引用者");
            assertEq(6, r.pc, "work pc");
            assertEq("invoke-virtual", r.opcodeName, "work opcode");

            DexIndex.XrefResult run = index.xrefMethod("run"); // 简单名聚合
            assertEq(1, run.totalCodeRefs, "run refs");
            assertEq(EXTRA + "->extra()V", run.codeRefs.get(0).fromMethod, "run 引用者");
            assertEq(1, run.codeRefs.get(0).dexIndex, "run 引用在 dex1");

            DexIndex.XrefResult count = index.xrefField(MAIN + "->count:I");
            assertEq(2, count.totalCodeRefs, "count refs iput+iget");
            assertEq("iput", count.codeRefs.get(0).opcodeName, "count 第一个 iput");
            assertEq("iget", count.codeRefs.get(1).opcodeName, "count 第二个 iget");

            DexIndex.XrefResult hello = index.xrefString("hello dex");
            assertTrue(hello.defined, "hello 在池中");
            assertEq(3, hello.totalCodeRefs, "hello refs greet/run/extra");
            DexIndex.XrefResult missing = index.xrefString("no such string");
            assertEq(0, missing.totalCodeRefs, "不存在字符串 refs=0");
            assertTrue(!missing.defined, "不存在字符串 defined=false");
        });

        test("xref 类：类型指令 + 方法/字段所属类派生 + 结构引用", () -> {
            DexIndex.XrefResult helper = index.xrefClass("Helper"); // 简单名
            assertEq(HELPER, helper.target, "简单名归一化");
            assertTrue(helper.defined, "Helper defined");
            // Main.run: new-instance/invoke-direct(via)/invoke-virtual(via)/check-cast/
            // instance-of/const-class/new-array(元素类) =7；Helper.work iget value(via)=1
            assertEq(8, helper.totalCodeRefs, "Helper codeRefs");
            boolean sawVia = false, sawNewArray = false;
            for (DexIndex.Ref ref : helper.codeRefs) {
                if (ref.via != null && ref.via.contains("work")) sawVia = true;
                if ("new-array".equals(ref.opcodeName)) sawNewArray = true;
            }
            assertTrue(sawVia, "Helper via 方法派生引用");
            assertTrue(sawNewArray, "Helper new-array 元素类引用");

            DexIndex.XrefResult util = index.xrefClass(UTIL);
            assertTrue(!util.defined, "Util 未定义");
            assertEq(1, util.totalCodeRefs, "Util refs invoke-static via");
            assertEq("invoke-static", util.codeRefs.get(0).opcodeName, "Util opcode");

            DexIndex.XrefResult base = index.xrefClass(BASE);
            assertEq(2, base.totalCodeRefs, "Base refs invoke <init> via + sget TAG via");
            boolean sawExtends = false;
            for (String s : base.structuralRefs) {
                if (s.equals("extends: " + MAIN)) sawExtends = true;
            }
            assertTrue(sawExtends, "Base 结构引用 extends Main");

            DexIndex.XrefResult object = index.xrefClass(OBJECT);
            assertEq(3, object.totalCodeRefs, "Object refs 三个构造器 invoke");
        });

        test("方法详情：签名/flags/code 偏移/寄存器/tries/handlers", () -> {
            DexIndex.MethodDetail d = index.methodDetail(MAIN + "->run()V");
            assertTrue(d != null && d.defined && d.hasCode, "run detail");
            assertEq("public", d.accessFlagsText, "run access");
            assertEq(4, d.registersSize, "run registers");
            assertEq(1, d.insSize, "run ins");
            assertEq(2, d.outsSize, "run outs");
            assertEq(1, d.triesSize, "run tries");
            assertEq(37, d.insnsSize, "run insnsSize");
            assertTrue(d.codeOff > 0, "run codeOff");
            assertEq(1, d.handlers.size(), "run handlers");
            assertContains(d.handlers.get(0), "try @16..19", "handler try 范围");
            assertContains(d.handlers.get(0), "catch " + EXCEPTION + " -> @35",
                    "handler catch");
        });

        test("反汇编子集：invoke/const-string/分支/字段/数组", () -> {
            DexIndex.MethodDetail d = index.methodDetail(MAIN, "run", "()V");
            String text = String.join("\n", d.disassembly);
            assertContains(text, "new-instance v0, " + HELPER, "new-instance");
            assertContains(text, "invoke-virtual {v0, v1}, " + HELPER + "->work(I)I",
                    "invoke-virtual 寄存器表");
            assertContains(text, "const/4 v1, #7", "const/4");
            assertContains(text, "move-result v1", "move-result");
            assertContains(text, "iput v1, v3, " + MAIN + "->count:I", "iput");
            assertContains(text, "sget-object v2, " + BASE + "->TAG:" + STRING,
                    "sget-object");
            assertContains(text, "const-string v2, \"hello dex\"", "const-string");
            assertContains(text, "check-cast v0, " + HELPER, "check-cast");
            assertContains(text, "instance-of v1, v0, " + HELPER, "instance-of");
            assertContains(text, "const-class v2, " + HELPER, "const-class");
            assertContains(text, "new-array v2, v1, [Lcom/example/Helper;", "new-array");
            assertContains(text, "if-eqz v1, +4", "if-eqz 相对偏移");
            assertContains(text, "goto +2", "goto 相对偏移");
            assertContains(text, "move-exception v2", "move-exception");
            assertContains(text, "return-void", "return-void");
        });

        test("反汇编未覆盖 opcode 如实标注；仅引用方法无代码", () -> {
            DexIndex.MethodDetail work = index.methodDetail(HELPER + "->work(I)I");
            String text = String.join("\n", work.disassembly);
            assertContains(text, "iget v0, v1, " + HELPER + "->value:I", "iget");
            assertContains(text, "add-int/2addr v0, v2", "add-int/2addr");
            assertContains(text, "0xe3", "未知 opcode 原始值");
            assertContains(text, "未覆盖", "未知 opcode 标注");
            assertContains(text, "return v0", "return");

            DexIndex.MethodDetail log = index.methodDetail(UTIL + "->log(" + STRING + ")V");
            assertTrue(log != null && !log.defined && !log.hasCode, "Util.log 仅引用");
            assertEq(null, index.methodDetail("noSuchMethod"), "不存在方法返回 null");
            boolean ambiguous = false;
            try {
                index.methodDetail("<init>");
            } catch (IllegalArgumentException e) {
                ambiguous = e.getMessage().contains("ambiguous");
            }
            assertTrue(ambiguous, "简单名 <init> 歧义抛异常");
        });

        test("文本/JSON 输出供桥接层调用", () -> {
            String summary = index.indexSummary();
            assertContains(summary, "dexCount=2", "summary dexCount");
            assertContains(summary, "classes: defined=4 referencedOnly=5", "summary classes");
            assertContains(summary, "coverage:", "summary 覆盖说明");
            String summaryJson = index.indexSummaryJson();
            assertContains(summaryJson, "\"dexCount\":2", "summaryJson dexCount");
            assertContains(summaryJson, "\"defined\":4", "summaryJson defined classes");
            assertContains(summaryJson, "\"coverage\":", "summaryJson coverage");

            String xrefText = index.xrefText("string", "hello dex", 10);
            assertContains(xrefText, "codeRefs=3", "xrefText codeRefs");
            assertContains(xrefText, BASE + "->greet()" + STRING, "xrefText 引用者");
            String xrefJson = index.xrefJson("method", HELPER + "->work(I)I", 10);
            assertContains(xrefJson, "\"totalCodeRefs\":1", "xrefJson total");
            assertContains(xrefJson, "\"opcode\":\"invoke-virtual\"", "xrefJson opcode");
            assertContains(xrefJson, "\"pc\":6", "xrefJson pc");

            String detailText = index.methodDetailText(MAIN + "->run()V");
            assertContains(detailText, "registers=4", "detailText registers");
            assertContains(detailText, "disassembly:", "detailText disassembly");
            String detailJson = index.methodDetailJson(MAIN + "->run()V");
            assertContains(detailJson, "\"insnsSize\":37", "detailJson insnsSize");
            assertContains(detailJson, "\"tries\":1", "detailJson tries");
            assertContains(index.methodDetailJson("nope"), "\"found\":false",
                    "detailJson not found");

            assertContains(index.searchText("class", "helper", 10), "total=1",
                    "searchText");
            assertContains(index.searchJson("string", "hello", 10), "\"total\":1",
                    "searchJson");
        });

        test("畸形输入抛 IllegalArgumentException，不崩溃", () -> {
            boolean thrown = false;
            try {
                new DexIndex(new byte[10]);
            } catch (IllegalArgumentException e) {
                thrown = true;
            }
            assertTrue(thrown, "过短 dex 抛异常");
            thrown = false;
            try {
                new DexIndex();
            } catch (IllegalArgumentException e) {
                thrown = true;
            }
            assertTrue(thrown, "空 dex 列表抛异常");
            thrown = false;
            try {
                new DexIndex(Arrays.copyOf(d0, d0.length / 2));
            } catch (IllegalArgumentException e) {
                thrown = e.getMessage().contains("dex0");
            }
            assertTrue(thrown, "截断 dex 抛异常且带 dex 序号");
        });

        test("真实 dex 冒烟（build/dex/classes.dex 存在时）", () -> {
            if (!Files.exists(Paths.get("build/dex/classes.dex"))) {
                System.out.println("  (skip: 无 build/dex/classes.dex)");
                return;
            }
            byte[] real = Files.readAllBytes(Paths.get("build/dex/classes.dex"));
            DexIndex realIndex = new DexIndex(real);
            DexIndex.Stats s = realIndex.stats();
            System.out.println("  real dex: definedClasses=" + s.definedClasses
                    + " definedMethods=" + s.definedMethods
                    + " scanned=" + s.scannedMethods
                    + " instructions=" + s.scannedInstructions
                    + " codeRefs=" + s.codeRefs
                    + " skippedMalformedMethods=" + s.skippedMalformedMethods);
            assertTrue(s.definedClasses > 0, "真实 dex 已定义类 >0");
            assertTrue(s.scannedMethods > 0, "真实 dex 扫描方法 >0");
            assertTrue(s.codeRefs > 0, "真实 dex codeRefs >0");
            DexIndex.SearchHits hits = realIndex.searchClass("DexTools");
            assertTrue(hits.total >= 1, "真实 dex 搜到 DexTools");
            DexIndex.MethodDetail detail = null;
            for (DexIndex.MethodEntry m : realIndex.methods()) {
                if (m.defined && m.codeOff != 0) {
                    detail = realIndex.methodDetail(m);
                    break;
                }
            }
            assertTrue(detail != null && detail.hasCode
                    && !detail.disassembly.isEmpty(), "真实 dex 方法详情+反汇编");
        });

        System.out.println("DexIndexTest: pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
