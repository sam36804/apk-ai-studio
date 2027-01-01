package com.lvmancang.apkaistudio;

import java.io.File;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.Adler32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.jf.dexlib2.AccessFlags;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.Opcodes;
import org.jf.dexlib2.dexbacked.DexBackedDexFile;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.Field;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.iface.instruction.SwitchElement;
import org.jf.dexlib2.iface.instruction.formats.ArrayPayload;
import org.jf.dexlib2.iface.instruction.formats.Instruction21c;
import org.jf.dexlib2.iface.instruction.formats.Instruction31t;
import org.jf.dexlib2.iface.instruction.formats.PackedSwitchPayload;
import org.jf.dexlib2.iface.instruction.formats.SparseSwitchPayload;
import org.jf.dexlib2.iface.reference.Reference;
import org.jf.dexlib2.immutable.ImmutableClassDef;
import org.jf.dexlib2.immutable.ImmutableDexFile;
import org.jf.dexlib2.immutable.ImmutableField;
import org.jf.dexlib2.immutable.ImmutableMethod;
import org.jf.dexlib2.immutable.ImmutableMethodImplementation;
import org.jf.dexlib2.immutable.ImmutableMethodParameter;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21c;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction35c;
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference;
import org.jf.dexlib2.immutable.reference.ImmutableStringReference;
import org.jf.dexlib2.writer.io.MemoryDataStore;
import org.jf.dexlib2.writer.pool.DexPool;

/** dexlib2 后端探针（阶段2）：新增引用/类/方法/字段/payload 回读结构
 *  正确、旧引擎三大限拒绝不回归、真实 dex 整写、接线静态检查。 */
public class Dexlib2BackendTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }
    static void test(String n, Body b) {
        try { b.run(); pass++; System.out.println("PASS [dexlib2] " + n); }
        catch (Throwable e) {
            fail++; System.out.println("FAIL [dexlib2] " + n + " :: " + e);
        }
    }
    static void assertTrue(boolean c, String m) {
        if (!c) throw new AssertionError(m);
    }
    static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}

    /** 基础 dex：Lcom/example/Main; greet()String/calc(I)I/count 字段/ctor。 */
    static byte[] baseDex() throws Exception {
        ImmutableMethod ctor = new ImmutableMethod("Lcom/example/Main;",
                "<init>", null, "V",
                AccessFlags.PUBLIC.getValue()
                        | AccessFlags.CONSTRUCTOR.getValue(), null, null,
                new ImmutableMethodImplementation(1,
                        Arrays.<Instruction>asList(
                            new ImmutableInstruction35c(Opcode.INVOKE_DIRECT,
                                    1, 0, 0, 0, 0, 0,
                                    new ImmutableMethodReference(
                                            "Ljava/lang/Object;", "<init>",
                                            null, "V")),
                            new ImmutableInstruction10x(Opcode.RETURN_VOID)),
                        null, null));
        ImmutableMethod greet = new ImmutableMethod("Lcom/example/Main;",
                "greet", null, "Ljava/lang/String;",
                AccessFlags.PUBLIC.getValue()
                        | AccessFlags.STATIC.getValue(), null, null,
                new ImmutableMethodImplementation(1,
                        Arrays.<Instruction>asList(
                            new ImmutableInstruction21c(Opcode.CONST_STRING,
                                    0, new ImmutableStringReference("hi")),
                            new ImmutableInstruction11x(
                                    Opcode.RETURN_OBJECT, 0)),
                        null, null));
        ImmutableMethod calc = new ImmutableMethod("Lcom/example/Main;",
                "calc",
                Arrays.asList(new ImmutableMethodParameter("I", null, null)),
                "I",
                AccessFlags.PUBLIC.getValue()
                        | AccessFlags.STATIC.getValue(), null, null,
                new ImmutableMethodImplementation(2,
                        Arrays.<Instruction>asList(
                            new ImmutableInstruction11x(Opcode.RETURN, 1)),
                        null, null));
        ImmutableField count = new ImmutableField("Lcom/example/Main;",
                "count", "I",
                AccessFlags.PUBLIC.getValue()
                        | AccessFlags.STATIC.getValue(), null, null, null);
        ImmutableClassDef cls = new ImmutableClassDef("Lcom/example/Main;",
                AccessFlags.PUBLIC.getValue(), "Ljava/lang/Object;",
                null, null, null, Arrays.asList(count),
                Arrays.asList(ctor, greet, calc));
        MemoryDataStore store = new MemoryDataStore();
        DexPool.writeTo(store, new ImmutableDexFile(
                Opcodes.forDexVersion(38), Arrays.asList(cls)));
        byte[] dex = store.getData();
        assertTrue(DexTools.validateError(dex) == null, "base dex 校验");
        return dex;
    }

    static ClassDef findClass(byte[] dex, String type) {
        for (ClassDef c : new DexBackedDexFile(null, dex).getClasses())
            if (c.getType().equals(type)) return c;
        return null;
    }
    static Method findMethod(ClassDef c, String name) {
        if (c == null) return null;
        for (Method m : c.getMethods())
            if (m.getName().equals(name)) return m;
        return null;
    }
    static List<Instruction> insns(Method m) {
        List<Instruction> out = new ArrayList<Instruction>();
        for (Instruction i : m.getImplementation().getInstructions())
            out.add(i);
        return out;
    }
    static List<Integer> addrs(Method m) {
        List<Integer> out = new ArrayList<Integer>();
        int a = 0;
        for (Instruction i : m.getImplementation().getInstructions()) {
            out.add(a);
            a += i.getCodeUnits();
        }
        return out;
    }

    public static void main(String[] args) throws Exception {
        final byte[] base = baseDex();

        test("新增引用:字符串/类型/方法/字段入池且回读", () -> {
            String smali = ".method public static greet()Ljava/lang/String;\n"
                    + "    .registers 2\n"
                    + "    const-class v0, Lcom/example/BrandNew;\n"
                    + "    sget v0, Lcom/example/Other;->flag:I\n"
                    + "    invoke-static {}, Lcom/example/Other;->make()Ljava/lang/String;\n"
                    + "    move-result-object v0\n"
                    + "    const-string v1, \"brand-new-string\"\n"
                    + "    return-object v1\n"
                    + ".end method\n";
            Dexlib2Backend.Result r = Dexlib2Backend.patch(base,
                    "Lcom/example/Main;", "greet", "()Ljava/lang/String;",
                    smali);
            assertTrue(r.ok, "应成功: " + r.error);
            assertTrue("method-replace".equals(r.mode), "mode=" + r.mode);
            assertTrue(DexTools.validateError(r.newDex) == null,
                    "产物结构校验");
            String added = r.addedReferences.toString();
            assertTrue(added.contains("string:brand-new-string"), added);
            assertTrue(added.contains("type:Lcom/example/BrandNew;"), added);
            assertTrue(added.contains(
                    "method:Lcom/example/Other;->make()Ljava/lang/String;"),
                    added);
            assertTrue(added.contains(
                    "field:Lcom/example/Other;->flag:I"), added);
            Method m = findMethod(findClass(r.newDex, "Lcom/example/Main;"),
                    "greet");
            boolean sawString = false;
            StringBuilder seen = new StringBuilder();
            for (Instruction i : insns(m)) {
                seen.append(i.getOpcode()).append(' ');
                if (i instanceof Instruction21c) {
                    Reference ref = ((Instruction21c) i).getReference();
                    if (ref instanceof org.jf.dexlib2.iface.reference
                            .StringReference
                            && "brand-new-string".equals(
                                ((org.jf.dexlib2.iface.reference
                                    .StringReference) ref).getString()))
                        sawString = true;
                }
            }
            assertTrue(sawString, "回读应含新字符串引用 seen=" + seen);
            // 原有成员保留
            assertTrue(findMethod(findClass(r.newDex, "Lcom/example/Main;"),
                    "calc") != null, "calc 应保留");
        });

        test("新增方法+packed-switch payload 偏移回读", () -> {
            String smali = ".method public static extra(I)I\n"
                    + "    .registers 3\n"
                    + "    packed-switch p0, :pswitch_data\n"
                    + "    const/4 v0, 0\n"
                    + "    return v0\n"
                    + "    :case_1\n"
                    + "    const/4 v0, 1\n"
                    + "    return v0\n"
                    + "    :case_2\n"
                    + "    const/4 v0, 2\n"
                    + "    return v0\n"
                    + "    :pswitch_data\n"
                    + "    .packed-switch 1\n"
                    + "        :case_1\n"
                    + "        :case_2\n"
                    + "    .end packed-switch\n"
                    + ".end method\n";
            Dexlib2Backend.Result r = Dexlib2Backend.patch(base,
                    "Lcom/example/Main;", "extra", "(I)I", smali);
            assertTrue(r.ok, "应成功: " + r.error);
            assertTrue("method-add".equals(r.mode), "mode=" + r.mode);
            Method m = findMethod(findClass(r.newDex, "Lcom/example/Main;"),
                    "extra");
            assertTrue(m != null, "extra 应存在");
            List<Instruction> list = insns(m);
            List<Integer> at = addrs(m);
            int switchAddr = -1, payloadAddr = -1;
            PackedSwitchPayload payload = null;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).getOpcode() == Opcode.PACKED_SWITCH) {
                    switchAddr = at.get(i);
                    int off = ((Instruction31t) list.get(i)).getCodeOffset();
                    assertTrue(switchAddr + off > switchAddr, "payload 在后");
                }
                if (list.get(i) instanceof PackedSwitchPayload) {
                    payload = (PackedSwitchPayload) list.get(i);
                    payloadAddr = at.get(i);
                    assertTrue(payloadAddr % 2 == 0, "payload 4 字节对齐");
                }
            }
            assertTrue(payload != null && switchAddr >= 0, "payload 存在");
            List<? extends SwitchElement> els = payload.getSwitchElements();
            assertTrue(els.size() == 2, "元素数 " + els.size());
            assertTrue(els.get(0).getKey() == 1 && els.get(1).getKey() == 2,
                    "键 1/2");
            // 元素偏移相对 switch 地址，落点须是指令边界（const/4 处）
            for (SwitchElement e : els) {
                int target = switchAddr + e.getOffset();
                assertTrue(at.contains(target),
                        "switch 落点非指令边界: " + target + " in " + at);
            }
        });

        test("新增类+sparse-switch+fill-array-data+字段初始值", () -> {
            String smali = ".class public Lcom/example/New;\n"
                    + ".super Ljava/lang/Object;\n"
                    + ".field public static final TAG:Ljava/lang/String; = \"new-tag\"\n"
                    + ".field public value:I\n"
                    + ".method public constructor <init>()V\n"
                    + "    .registers 1\n"
                    + "    invoke-direct {p0}, Ljava/lang/Object;-><init>()V\n"
                    + "    return-void\n"
                    + ".end method\n"
                    + ".method public static pick(I)I\n"
                    + "    .registers 4\n"
                    + "    const/4 v0, 3\n"
                    + "    new-array v0, v0, [I\n"
                    + "    fill-array-data v0, :arr_data\n"
                    + "    sparse-switch p0, :sswitch_data\n"
                    + "    const/4 v1, 0\n"
                    + "    return v1\n"
                    + "    :case_a\n"
                    + "    aget v1, v0, v1\n"
                    + "    return v1\n"
                    + "    :arr_data\n"
                    + "    .array-data 4\n"
                    + "        0xa\n        0x14\n        0x1e\n"
                    + "    .end array-data\n"
                    + "    :sswitch_data\n"
                    + "    .sparse-switch\n"
                    + "        0x64 -> :case_a\n"
                    + "        0x2 -> :case_a\n"
                    + "    .end sparse-switch\n"
                    + ".end method\n";
            Dexlib2Backend.Result r = Dexlib2Backend.patch(base,
                    "Lcom/example/New;", "", "", smali);
            assertTrue(r.ok, "应成功: " + r.error);
            assertTrue("class-add".equals(r.mode), "mode=" + r.mode);
            assertTrue(r.newClassCount == r.oldClassCount + 1,
                    "类数 +1: " + r.summary());
            ClassDef nc = findClass(r.newDex, "Lcom/example/New;");
            assertTrue(nc != null, "新类回读");
            boolean tagOk = false;
            for (Field f : nc.getFields())
                if (f.getName().equals("TAG") && f.getInitialValue() != null
                        && f.getInitialValue().toString().contains("new-tag"))
                    tagOk = true;
            assertTrue(tagOk, "TAG 初始值回读");
            Method pick = findMethod(nc, "pick");
            boolean arrOk = false, sparseOk = false;
            for (Instruction i : insns(pick)) {
                if (i instanceof ArrayPayload) {
                    ArrayPayload ap = (ArrayPayload) i;
                    arrOk = ap.getElementWidth() == 4
                            && ap.getArrayElements().toString()
                                    .equals("[10, 20, 30]");
                }
                if (i instanceof SparseSwitchPayload) {
                    List<? extends SwitchElement> els =
                            ((SparseSwitchPayload) i).getSwitchElements();
                    sparseOk = els.size() == 2
                            && els.get(0).getKey() == 2
                            && els.get(1).getKey() == 100;
                }
            }
            assertTrue(arrOk, "array payload 回读 [10,20,30]");
            assertTrue(sparseOk, "sparse 键排序回读 2/100");
            assertTrue(findClass(r.newDex, "Lcom/example/Main;") != null,
                    "原类保留");
        });

        test("新增字段模式+重复字段拒绝", () -> {
            Dexlib2Backend.Result r = Dexlib2Backend.patch(base,
                    "Lcom/example/Main;", "", "",
                    ".field public static extraCount:J = 0x2a\n"
                    + ".field private label:Ljava/lang/String;\n");
            assertTrue(r.ok, "应成功: " + r.error);
            assertTrue("field-add".equals(r.mode), "mode=" + r.mode);
            ClassDef c = findClass(r.newDex, "Lcom/example/Main;");
            boolean found = false;
            for (Field f : c.getFields())
                if (f.getName().equals("extraCount")) found = true;
            assertTrue(found, "extraCount 回读");
            Dexlib2Backend.Result dup = Dexlib2Backend.patch(r.newDex,
                    "Lcom/example/Main;", "", "",
                    ".field public static extraCount:J\n");
            assertTrue(!dup.ok && dup.error.contains("已存在"),
                    "重复字段应拒绝: " + dup.error);
        });

        test("嵌套 try/catch 分段+新异常类型引用", () -> {
            String smali = ".method public static risky()I\n"
                    + "    .registers 2\n"
                    + "    :try_start\n"
                    + "    const/4 v0, 1\n"
                    + "    :inner_start\n"
                    + "    invoke-static {}, Lcom/example/Other;->boom()V\n"
                    + "    :inner_end\n"
                    + "    :try_end\n"
                    + "    return v0\n"
                    + "    :handler_inner\n"
                    + "    move-exception v0\n"
                    + "    const/4 v0, 2\n"
                    + "    return v0\n"
                    + "    :handler_outer\n"
                    + "    move-exception v0\n"
                    + "    const/4 v0, 3\n"
                    + "    return v0\n"
                    + "    .catch Lcom/example/NewError; {:inner_start .. :inner_end} :handler_inner\n"
                    + "    .catchall {:try_start .. :try_end} :handler_outer\n"
                    + ".end method\n";
            Dexlib2Backend.Result r = Dexlib2Backend.patch(base,
                    "Lcom/example/Main;", "risky", "()I", smali);
            assertTrue(r.ok, "应成功: " + r.error);
            Method m = findMethod(findClass(r.newDex, "Lcom/example/Main;"),
                    "risky");
            assertTrue(m.getImplementation().getTryBlocks().size() >= 2,
                    "嵌套 try 应分段: "
                    + m.getImplementation().getTryBlocks().size());
            assertTrue(r.addedReferences.toString()
                    .contains("type:Lcom/example/NewError;"),
                    r.addedReferences.toString());
        });

        test("拒绝路径:invoke-custom/未知标签/dex040/超限/类不存在新增方法", () -> {
            Dexlib2Backend.Result r1 = Dexlib2Backend.patch(base,
                    "Lcom/example/Main;", "x", "()V",
                    ".method public static x()V\n    .registers 1\n"
                    + "    invoke-custom {v0}, call_site_0\n"
                    + "    return-void\n.end method\n");
            assertTrue(!r1.ok && r1.error.contains("invoke-custom"),
                    "invoke-custom 拒绝: " + r1.error);
            Dexlib2Backend.Result r2 = Dexlib2Backend.patch(base,
                    "Lcom/example/Main;", "x", "()V",
                    ".method public static x()V\n    .registers 1\n"
                    + "    goto :nowhere\n.end method\n");
            assertTrue(!r2.ok && r2.error.contains("标签未定义"),
                    "未知标签拒绝: " + r2.error);
            byte[] v40 = base.clone();
            v40[4] = '0'; v40[5] = '4'; v40[6] = '0';
            fixChecksums(v40);
            Dexlib2Backend.Result r3 = Dexlib2Backend.patch(v40,
                    "Lcom/example/Main;", "", "",
                    ".field public static z:I\n");
            assertTrue(!r3.ok && r3.error.contains("039"),
                    "dex040 拒绝: " + r3.error);
            Dexlib2Backend.Result r4 = Dexlib2Backend.patch(
                    new byte[Dexlib2Backend.MAX_DEX_BYTES + 1],
                    "Lcom/example/Main;", "", "",
                    ".field public static z:I\n");
            assertTrue(!r4.ok && r4.error.contains("上限"),
                    "超限拒绝: " + r4.error);
            Dexlib2Backend.Result r5 = Dexlib2Backend.patch(base,
                    "Lcom/example/Ghost;", "x", "()V",
                    ".method public static x()V\n    .registers 1\n"
                    + "    return-void\n.end method\n");
            assertTrue(!r5.ok && r5.error.contains("class not defined"),
                    "类不存在拒绝: " + r5.error);
        });

        test("旧引擎三大限拒绝不回归", () -> {
            SmaliEngine.PatchResult a = SmaliEngine.patchMethod(base,
                    "Lcom/example/Main;", "greet", "()Ljava/lang/String;",
                    ".method public static greet()Ljava/lang/String;\n"
                    + "    .registers 1\n"
                    + "    const-string v0, \"not-in-pool-xyz\"\n"
                    + "    return-object v0\n.end method\n");
            assertTrue(!a.ok, "旧引擎新字符串引用应拒绝");
            SmaliEngine.PatchResult b = SmaliEngine.patchMethod(base,
                    "Lcom/example/Main;", "calc", "(I)I",
                    ".method public static calc(I)I\n"
                    + "    .registers 2\n"
                    + "    packed-switch p0, :data\n"
                    + "    return p0\n"
                    + "    :data\n.end method\n");
            assertTrue(!b.ok, "旧引擎 payload 应拒绝");
        });

        test("真实 dex 整写新增类(夹具 APK classes.dex)", () -> {
            String fixture = System.getenv("FIXTURE_APK");
            if (fixture == null || fixture.isEmpty())
                fixture = "output/APK_AI工坊_v5.1.1.apk";
            File apk = new File(fixture);
            assertTrue(apk.isFile(), "夹具 APK 不存在: " + fixture);
            byte[] realDex;
            ZipFile zf = new ZipFile(apk);
            try {
                ZipEntry e = zf.getEntry("classes.dex");
                assertTrue(e != null, "夹具无 classes.dex");
                java.io.InputStream in = zf.getInputStream(e);
                java.io.ByteArrayOutputStream bos =
                        new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                realDex = bos.toByteArray();
            } finally { zf.close(); }
            Runtime rt = Runtime.getRuntime();
            System.gc();
            long used0 = rt.totalMemory() - rt.freeMemory();
            Dexlib2Backend.Result r = Dexlib2Backend.patch(realDex,
                    "Lcom/example/ProbeAdded;", "", "",
                    ".class public Lcom/example/ProbeAdded;\n"
                    + ".super Ljava/lang/Object;\n"
                    + ".method public static hello()Ljava/lang/String;\n"
                    + "    .registers 1\n"
                    + "    const-string v0, \"probe-added\"\n"
                    + "    return-object v0\n"
                    + ".end method\n");
            long used1 = rt.totalMemory() - rt.freeMemory();
            assertTrue(r.ok, "真实 dex 应成功: " + r.error);
            assertTrue(r.newClassCount == r.oldClassCount + 1,
                    r.summary());
            assertTrue(DexTools.validateError(r.newDex) == null,
                    "真实 dex 产物校验");
            System.out.println("  [dexlib2] real dex in=" + realDex.length
                    + " out=" + r.newDex.length + " classes="
                    + r.oldClassCount + "->" + r.newClassCount
                    + " elapsedMs=" + r.elapsedMs
                    + " heapDeltaMB=" + (used1 - used0) / 1048576);
            // 写出产物供外部 dexdump 复核（/tmp，不进工程）
            Files.write(new File(System.getProperty("java.io.tmpdir"), "dexlib2-probe-real-"
                    + System.getProperty("user.name") + ".dex").toPath(),
                    r.newDex);
        });

        test("接线静态检查:工具/backend/守卫/许可证/build", () -> {
            String chat = src("app/web/chat.js");
            assertTrue(chat.contains("backend:{type:'string',enum:"
                    + "['legacy','dexlib2']"), "chat backend enum");
            assertTrue(chat.contains("args.backend||''"),
                    "chat dispatch backend");
            assertTrue(src("app/web/core.js").contains("cap-14"),
                    "cap-14");
            String main = src(
                    "app/src/com/lvmancang/apkaistudio/MainActivity.java");
            assertTrue(main.contains("smaliPatchDexlib2"), "MainActivity 路径");
            assertTrue(main.contains("\"smali_patch_dexlib2\""),
                    "重型锁名");
            assertTrue(src("app/src/com/lvmancang/apkaistudio/"
                    + "MemoryGuard.java").contains("smali_patch_dexlib2"),
                    "MemoryGuard 临界拒绝名单");
            String build = src("build.sh");
            assertTrue(build.contains("libs/dexlib2-2.5.2.jar")
                    && build.contains("libs/guava-27.1-android.jar")
                    && build.contains("libs/jsr305-3.0.2.jar"),
                    "build.sh 三 jar");
            for (String lic : new String[]{
                    "libs/LICENSE-dexlib2.txt", "libs/LICENSE-guava.txt",
                    "libs/LICENSE-jsr305.txt",
                    "app/assets/licenses/LICENSE-dexlib2.txt",
                    "app/assets/licenses/LICENSE-guava.txt",
                    "app/assets/licenses/LICENSE-jsr305.txt"})
                assertTrue(new File(lic).length() > 100, "许可证 " + lic);
            assertTrue(src("libs/LICENSE-dexlib2.txt")
                    .contains("Ben Gruver"), "dexlib2 BSD 署名");
            for (String jar : new String[]{"libs/dexlib2-2.5.2.jar",
                    "libs/guava-27.1-android.jar",
                    "libs/jsr305-3.0.2.jar"})
                assertTrue(new File(jar).length() > 10000, "jar " + jar);
        });

        System.out.println("Dexlib2BackendTest pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }

    static void fixChecksums(byte[] dex) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-1");
        sha.update(dex, 32, dex.length - 32);
        System.arraycopy(sha.digest(), 0, dex, 12, 20);
        Adler32 adler = new Adler32();
        adler.update(dex, 12, dex.length - 12);
        long v = adler.getValue();
        dex[8] = (byte) v;
        dex[9] = (byte) (v >> 8);
        dex[10] = (byte) (v >> 16);
        dex[11] = (byte) (v >> 24);
    }
}
