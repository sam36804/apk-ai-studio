package com.lvmancang.apkaistudio;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.jf.dexlib2.AccessFlags;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.Opcodes;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.immutable.ImmutableClassDef;
import org.jf.dexlib2.immutable.ImmutableDexFile;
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

import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;

/** 阶段3 探针：jadx 只读反编译（合成 dex 类/方法/重载/内部类/
 *  分页/降级/守卫拒绝 + 真实夹具 dex）与 DexKit（参数校验/
 *  matcher 构建/桌面 native 明示失败/.so ELF 架构对齐符号/
 *  许可证/接线）。DexKit 真查询桌面无 arm64 .so 不跑，真机未验。 */
public class JadxDexKitTest {
    static int pass = 0, fail = 0;
    interface Body { void run() throws Exception; }
    static void test(String n, Body b) {
        try { b.run(); pass++; System.out.println("PASS [jadx-dexkit] " + n); }
        catch (Throwable e) {
            fail++; System.out.println("FAIL [jadx-dexkit] " + n + " :: " + e);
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
    static Map<String, String> params(String... kv) {
        Map<String, String> m = new HashMap<String, String>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    /** 合成 dex：Main.greet()/greet(String)/calc + Main$Inner.ping。 */
    static File syntheticDex(File dir) throws Exception {
        int pubStatic = AccessFlags.PUBLIC.getValue()
                | AccessFlags.STATIC.getValue();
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
                "greet", null, "Ljava/lang/String;", pubStatic, null, null,
                new ImmutableMethodImplementation(1,
                        Arrays.<Instruction>asList(
                            new ImmutableInstruction21c(Opcode.CONST_STRING,
                                    0, new ImmutableStringReference(
                                            "hello-jadx-probe")),
                            new ImmutableInstruction11x(
                                    Opcode.RETURN_OBJECT, 0)),
                        null, null));
        ImmutableMethod greetArg = new ImmutableMethod("Lcom/example/Main;",
                "greet",
                Arrays.asList(new ImmutableMethodParameter(
                        "Ljava/lang/String;", null, null)),
                "Ljava/lang/String;", pubStatic, null, null,
                new ImmutableMethodImplementation(2,
                        Arrays.<Instruction>asList(
                            new ImmutableInstruction21c(Opcode.CONST_STRING,
                                    0, new ImmutableStringReference(
                                            "hello-arg-probe")),
                            new ImmutableInstruction11x(
                                    Opcode.RETURN_OBJECT, 0)),
                        null, null));
        ImmutableClassDef main = new ImmutableClassDef(
                "Lcom/example/Main;", AccessFlags.PUBLIC.getValue(),
                "Ljava/lang/Object;", null, null, null, null,
                Arrays.asList(ctor, greet, greetArg));
        ImmutableMethod ping = new ImmutableMethod(
                "Lcom/example/Main$Inner;", "ping", null, "V", pubStatic,
                null, null,
                new ImmutableMethodImplementation(0,
                        Arrays.<Instruction>asList(
                            new ImmutableInstruction10x(Opcode.RETURN_VOID)),
                        null, null));
        ImmutableClassDef inner = new ImmutableClassDef(
                "Lcom/example/Main$Inner;",
                AccessFlags.PUBLIC.getValue()
                        | AccessFlags.STATIC.getValue(),
                "Ljava/lang/Object;", null, null, null, null,
                Arrays.asList(ping));
        MemoryDataStore store = new MemoryDataStore();
        DexPool.writeTo(store, new ImmutableDexFile(
                Opcodes.forDexVersion(38),
                Arrays.<ClassDef>asList(main, inner)));
        File f = new File(dir, "classes.dex");
        Files.write(f.toPath(), store.getData());
        return f;
    }

    public static void main(String[] args) throws Exception {
        final File tmp = Files.createTempDirectory("jadx-dexkit-test")
                .toFile();
        final File dex = syntheticDex(tmp);
        final List<File> one = Arrays.asList(dex);
        final long used = MemoryGuard.usedHeap();
        final long max = MemoryGuard.maxHeap();

        test("jadx 合成 dex 整类反编译", () -> {
            String out = JadxBackend.decompile(one, dex.length(), 1,
                    "Lcom/example/Main;", "", "", 0, 0, used, max);
            assertTrue(out.contains("[jadx 只读反编译]"), "头: " + out);
            assertTrue(out.contains("class Main"), "类名: " + out);
            assertTrue(out.contains("hello-jadx-probe"), "字符串: " + out);
            assertTrue(out.contains("只读未写回"), "只读明示");
        });
        test("jadx 方法级+重载签名过滤", () -> {
            String all = JadxBackend.decompile(one, dex.length(), 1,
                    "com.example.Main", "greet", "", 0, 0, used, max);
            assertTrue(all.contains("2 个重载"), "重载计数: " + all);
            assertTrue(all.contains("hello-jadx-probe")
                    && all.contains("hello-arg-probe"), "两重载都在");
            String oneSig = JadxBackend.decompile(one, dex.length(), 1,
                    "com.example.Main", "greet",
                    "(Ljava/lang/String;)Ljava/lang/String;",
                    0, 0, used, max);
            assertTrue(oneSig.contains("1 个重载"), "签名过滤: " + oneSig);
            assertTrue(oneSig.contains("hello-arg-probe")
                    && !oneSig.contains("hello-jadx-probe"), "只剩带参重载");
        });
        test("jadx 内部类 $ 名查找", () -> {
            String out = JadxBackend.decompile(one, dex.length(), 1,
                    "com.example.Main$Inner", "ping", "", 0, 0, used, max);
            assertTrue(out.contains("ping"), "内部类方法: " + out);
        });
        test("jadx 临时目录：清理死进程留下的，不动存活进程和无关目录", () -> {
            File jtmp = new File(System.getProperty("java.io.tmpdir"));
            String self = new File("/proc/self").getCanonicalFile().getName();
            File dead = new File(jtmp, "jadx-999999999-1"), legacy = new File(jtmp, "jadx-123456");
            File live = new File(jtmp, "jadx-" + self + "-1"), other = new File(jtmp, "jadx-keep");
            for (File d : new File[]{dead, legacy, live, other}) {
                new File(d, "sub").mkdirs();
            }
            JadxBackend.decompile(one, dex.length(), 1,
                    "com.example.Main", "", "", 0, 0, used, max);
            assertTrue(!dead.exists() && !legacy.exists(), "残留未清理");
            assertTrue(live.exists() && other.exists(), "误删");
            for (File d : new File[]{live, other}) { new File(d, "sub").delete(); d.delete(); }
        });
        test("jadx 分页/归一化/降级文案", () -> {
            assertTrue(JadxBackend.normalizeClassName("Lcom/foo/Bar;")
                    .equals("com.foo.Bar"), "描述符归一化");
            assertTrue(JadxBackend.normalizeClassName("com/foo/Bar")
                    .equals("com.foo.Bar"), "斜杠归一化");
            String code = "0123456789";
            String p1 = JadxBackend.page(code, 0, 500);
            assertTrue(p1.contains("全文共 10 字") && p1.contains("已读完"),
                    "整页: " + p1);
            String big = new String(new char[3000]).replace('\0', 'x');
            String p2 = JadxBackend.page(big, 0, 500);
            assertTrue(p2.contains("offset=500"), "续页提示: " + p2);
            String p3 = JadxBackend.page(big, 99999, 500);
            assertTrue(p3.contains("已达末尾"), "越界明示");
            String note = JadxBackend.degradeNote(1024, 1, 50L << 20, 5);
            assertTrue(note.contains("降级") && note.contains("单个 dex"),
                    "多 dex 降级: " + note);
            String note2 = JadxBackend.degradeNote(
                    JadxBackend.DEGRADE_TOTAL_BYTES + 1, 1,
                    JadxBackend.DEGRADE_TOTAL_BYTES + 1, 1);
            assertTrue(note2.contains("只反编译单类"), "大输入降级");
            assertTrue(JadxBackend.degradeNote(1024, 1, 1024, 1).isEmpty(),
                    "小包不降级");
        });
        test("jadx 守卫拒绝（堆估算/总量上限/未找到）", () -> {
            boolean refused = false;
            try {
                JadxBackend.decompile(one, dex.length(), 1,
                        "com.example.Main", "", "", 0, 0,
                        500L << 20, 512L << 20);
            } catch (IllegalStateException e) {
                refused = e.getMessage().contains("内存守卫")
                        && e.getMessage().contains("已拒绝未加载");
            }
            assertTrue(refused, "堆余量不足应守卫拒绝");
            File huge = new File(tmp, "huge.dex");
            java.io.RandomAccessFile raf =
                    new java.io.RandomAccessFile(huge, "rw");
            raf.setLength(JadxBackend.MAX_TOTAL_BYTES + 1);
            raf.close();
            refused = false;
            try {
                JadxBackend.decompile(Arrays.asList(huge), huge.length(), 1,
                        "com.example.Main", "", "", 0, 0, used, max);
            } catch (IllegalArgumentException e) {
                refused = e.getMessage().contains("超 jadx 只读上限");
            }
            assertTrue(refused, "总量超上限应拒绝");
            refused = false;
            try {
                JadxBackend.decompile(one, dex.length(), 1,
                        "com.example.NotExist", "", "", 0, 0, used, max);
            } catch (IllegalArgumentException e) {
                refused = e.getMessage().contains("未找到类");
            }
            assertTrue(refused, "未找到类应明示");
            refused = false;
            try {
                JadxBackend.decompile(one, dex.length(), 1,
                        "com.example.Main", "noSuchMethod", "", 0, 0,
                        used, max);
            } catch (IllegalArgumentException e) {
                refused = e.getMessage().contains("未找到方法");
            }
            assertTrue(refused, "未找到方法应明示");
        });
        test("jadx 真实夹具 dex 方法反编译（内存/耗时实测打印）", () -> {
            String fixture = System.getenv("FIXTURE_APK");
            if (fixture == null || fixture.isEmpty())
                fixture = "output/APK_AI工坊_v5.1.1.apk";
            File apk = new File(fixture);
            assertTrue(apk.isFile(), "夹具 APK 存在: " + fixture);
            File realDex = new File(tmp, "real-classes.dex");
            ZipFile zf = new ZipFile(apk);
            ZipEntry e = zf.getEntry("classes.dex");
            assertTrue(e != null, "夹具含 classes.dex");
            Files.copy(zf.getInputStream(e), realDex.toPath());
            zf.close();
            System.gc();
            long base = MemoryGuard.usedHeap();
            long t0 = System.currentTimeMillis();
            String out = JadxBackend.decompile(Arrays.asList(realDex),
                    realDex.length(), 1,
                    "com.lvmancang.apkaistudio.MemoryGuard",
                    "heapPressure", "", 0, 0,
                    MemoryGuard.usedHeap(), MemoryGuard.maxHeap());
            long ms = System.currentTimeMillis() - t0;
            long heap = MemoryGuard.usedHeap();
            System.out.println("  [measure] jadx real dex "
                    + realDex.length() + "B method decompile ms=" + ms
                    + " heapMB=" + (heap >> 20) + " baseMB=" + (base >> 20));
            assertTrue(out.contains("heapPressure"), "方法名: " + out);
            assertTrue(out.contains("85"), "方法体常量: " + out);
        });
        test("dexkit 参数校验四模式", () -> {
            assertTrue(DexKitBackend.validate("find_class",
                    params("nameContains", "Foo")) == null, "find_class ok");
            assertTrue(DexKitBackend.validate("find_class", params())
                    .contains("至少给一个条件"), "find_class 无条件拒绝");
            assertTrue(DexKitBackend.validate("find_method",
                    params("usingString", "x")) == null, "find_method ok");
            assertTrue(DexKitBackend.validate("find_method", params())
                    .contains("至少给一个条件"), "find_method 无条件拒绝");
            assertTrue(DexKitBackend.validate("find_usage", params())
                    .contains("usingString"), "find_usage 缺串拒绝");
            assertTrue(DexKitBackend.validate("find_usage",
                    params("usingString", "x")) == null, "find_usage ok");
            assertTrue(DexKitBackend.validate("find_caller",
                    params("targetClass", "com.foo.Bar"))
                    .contains("targetMethod"), "find_caller 缺方法拒绝");
            assertTrue(DexKitBackend.validate("find_caller",
                    params("targetClass", "com.foo.Bar",
                            "targetMethod", "baz")) == null,
                    "find_caller ok");
            assertTrue(DexKitBackend.validate("find_field", params())
                    .contains("mode 须为"), "未落地 mode 明示");
            assertTrue(DexKitBackend.validate("find_class",
                    params("nameContains", "x", "limit", "abc"))
                    .contains("limit"), "limit 非整数拒绝");
            assertTrue(DexKitBackend.clampLimit("9999")
                    == DexKitBackend.MAX_LIMIT, "limit 封顶");
            assertTrue(DexKitBackend.MODES.size() == 4, "四模式清单");
        });
        test("dexkit matcher 构建（Java 层接线）", () -> {
            ClassMatcher cm = DexKitBackend.buildClassMatcher(params(
                    "nameContains", "Foo", "superClass", "com.foo.Base",
                    "interfaceName", "com.foo.Iface",
                    "usingString", "needle"));
            assertTrue(cm.getClassNameMatcher() != null, "className matcher");
            assertTrue(cm.getSuperClassMatcher() != null, "super matcher");
            assertTrue(cm.getInterfacesMatcher() != null, "iface matcher");
            assertTrue(cm.getUsingStringsMatcher().size() == 1,
                    "usingStrings matcher");
            MethodMatcher mm = DexKitBackend.buildMethodMatcher(params(
                    "nameContains", "baz", "declaredClass", "com.foo.Bar",
                    "returnType", "java.lang.String",
                    "paramTypes", "int,java.lang.String",
                    "usingString", "needle"));
            assertTrue(mm.getNameMatcher() != null, "name matcher");
            assertTrue(mm.getClassMatcher() != null, "declared matcher");
            assertTrue(mm.getReturnTypeMatcher() != null, "return matcher");
            assertTrue(mm.getParamsMatcher() != null, "params matcher");
            assertTrue(mm.getUsingStringsMatcher().size() == 1,
                    "method usingStrings matcher");
        });
        test("dexkit 桌面查询 native 明示失败（不假成功）", () -> {
            boolean explicit = false;
            try {
                DexKitBackend.query(one, "find_class",
                        params("nameContains", "Main"), used, max);
            } catch (IllegalStateException e) {
                explicit = e.getMessage().contains("libdexkit.so")
                        && e.getMessage().contains("arm64");
            }
            assertTrue(explicit,
                    "桌面无 arm64 .so 应明示加载失败而非假结果");
        });
        test("libdexkit.so ELF arm64/16K 对齐/JNI 符号", () -> {
            File so = new File("app/lib/arm64-v8a/libdexkit.so");
            assertTrue(so.isFile() && so.length() > 100000,
                    ".so 存在: " + so.length());
            byte[] b = Files.readAllBytes(so.toPath());
            assertTrue(b[0] == 0x7f && b[1] == 'E' && b[2] == 'L'
                    && b[3] == 'F', "ELF 魔数");
            int machine = (b[18] & 0xff) | ((b[19] & 0xff) << 8);
            assertTrue(machine == 183, "e_machine AArch64=183 实际 " + machine);
            long phoff = 0;
            for (int i = 7; i >= 0; i--)
                phoff = (phoff << 8) | (b[32 + i] & 0xffL);
            int phentsize = (b[54] & 0xff) | ((b[55] & 0xff) << 8);
            int phnum = (b[56] & 0xff) | ((b[57] & 0xff) << 8);
            boolean load16k = false;
            for (int i = 0; i < phnum; i++) {
                int off = (int) phoff + i * phentsize;
                long type = 0;
                for (int j = 3; j >= 0; j--)
                    type = (type << 8) | (b[off + j] & 0xffL);
                if (type != 1) continue; // PT_LOAD
                long align = 0;
                for (int j = 7; j >= 0; j--)
                    align = (align << 8) | (b[off + 48 + j] & 0xffL);
                if (align >= 0x4000) load16k = true;
                assertTrue(align >= 0x4000,
                        "LOAD 段对齐须 >=16K 实际 0x"
                                + Long.toHexString(align));
            }
            assertTrue(load16k, "存在 16K 对齐 LOAD 段");
            String blob = new String(b, "ISO-8859-1");
            for (String sym : new String[]{
                    "Java_org_luckypray_dexkit_DexKitBridge_nativeFindClass",
                    "Java_org_luckypray_dexkit_DexKitBridge_nativeFindMethod",
                    "Java_org_luckypray_dexkit_DexKitBridge_nativeGetCallMethods",
                    "libdexkit.so"})
                assertTrue(blob.contains(sym), ".so 符号/SONAME: " + sym);
            System.out.println("  [measure] libdexkit.so bytes="
                    + so.length());
        });
        test("许可证双份保留+DexKit 双许可注明", () -> {
            for (String lic : new String[]{"LICENSE-jadx.txt",
                    "LICENSE-gson.txt", "LICENSE-slf4j.txt",
                    "LICENSE-dexkit.txt", "LICENSE-flatbuffers.txt",
                    "LICENSE-kotlin.txt"}) {
                assertTrue(new File("libs/" + lic).length() > 200,
                        "libs/" + lic);
                assertTrue(new File("app/assets/licenses/" + lic).length()
                        > 200, "assets/licenses/" + lic);
                assertTrue(src("libs/" + lic).equals(
                        src("app/assets/licenses/" + lic)),
                        lic + " 双份一致");
            }
            String dk = src("libs/LICENSE-dexkit.txt");
            assertTrue(dk.contains("LGPL-3.0") && dk.contains("Core/")
                    && dk.contains("Apache License")
                    && dk.contains("separate shared library"),
                    "DexKit 双许可+分发注明");
            assertTrue(src("libs/LICENSE-jadx.txt")
                    .contains("io.github.skylot:jadx-core:1.5.6"),
                    "jadx 坐标署名");
        });
        test("接线：工具规格/前端/桥/build/守卫", () -> {
            assertTrue(ToolSpecs.ALL.get("jadx_decompile").readOnly,
                    "jadx_decompile 只读规格");
            assertTrue(ToolSpecs.ALL.get("dexkit_query").readOnly,
                    "dexkit_query 只读规格");
            assertTrue(MemoryGuard.heavyMustRefuse("jadx_decompile",
                    950, 1000), "jadx 临界堆拒绝");
            assertTrue(MemoryGuard.heavyMustRefuse("dexkit_query",
                    950, 1000), "dexkit 临界堆拒绝");
            String core = src("app/web/core.js");
            assertTrue(core.contains("\"jadx_decompile\"")
                    && core.contains("\"dexkit_query\"")
                    && core.contains("CAPABILITY_VERSION='cap-48'"),
                    "core.js 工具表+cap-14");
            String chat = src("app/web/chat.js");
            assertTrue(chat.contains("name:'jadx_decompile'")
                    && chat.contains("name:'dexkit_query'")
                    && chat.contains("bridgeCall('jadxDecompile'")
                    && chat.contains("bridgeCall('dexkitQuery'")
                    && chat.contains("只读不写回")
                    && chat.contains("find_caller"),
                    "chat.js 工具注册+执行+描述口径");
            String main = src("app/src/com/lvmancang/apkaistudio/"
                    + "MainActivity.java");
            assertTrue(main.contains("withHeavyLock(\"jadx_decompile\"")
                    && main.contains("withHeavyLock(\"dexkit_query\"")
                    && main.contains("\"jadxDecompile\".equals(m)")
                    && main.contains("\"dexkitQuery\".equals(m)"),
                    "MainActivity 重型锁+dispatch");
            String build = src("build.sh");
            for (String needle : new String[]{"jadx-core-1.5.6.jar",
                    "jadx-dex-input-1.5.6.jar", "dexkit-2.3.1-classes.jar",
                    "dexkit-2.3.1.aar", "kotlin-stdlib-1.5.0.jar",
                    "lib/arm64-v8a/libdexkit.so", "LICENSE-dexkit.txt",
                    "zip -0", "-P 16", "classes*.dex"})
                assertTrue(build.contains(needle), "build.sh 含 " + needle);
            assertTrue(src("app/AndroidManifest.xml")
                    .contains("extractNativeLibs=\"false\""),
                    "Manifest extractNativeLibs=false");
            assertTrue(src("tools/verify_apk.py")
                    .contains("lib/arm64-v8a/libdexkit.so"),
                    "verify_apk .so 断言");
            assertTrue(src("tests_v272/run_all.sh")
                    .contains("JadxDexKitTest"), "run_all 含本探针");
            List<String> jars = new ArrayList<String>(Arrays.asList(
                    "jadx-core-1.5.6.jar", "jadx-dex-input-1.5.6.jar",
                    "jadx-input-api-1.5.6.jar", "jadx-zip-1.5.6.jar",
                    "slf4j-api-2.0.18.jar", "gson-2.14.0.jar",
                    "dexkit-2.3.1-classes.jar",
                    "flatbuffers-java-23.5.26.jar",
                    "kotlin-stdlib-1.5.0.jar", "dexkit-2.3.1.aar"));
            long sum = 0;
            for (String j : jars) {
                File f = new File("libs/" + j);
                assertTrue(f.isFile() && f.length() > 1000, "libs/" + j);
                sum += f.length();
            }
            System.out.println("  [measure] stage3 libs total bytes=" + sum);
        });

        System.out.println("JadxDexKitTest: " + pass + " PASS, "
                + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
