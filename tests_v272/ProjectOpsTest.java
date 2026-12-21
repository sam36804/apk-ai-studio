package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * ProjectOps 桌面测试：构造样本 zip / 工作区 / 脚本 / logcat 文本验证。
 * 编译运行：
 *   javac -encoding UTF-8 -d /tmp/po-test \
 *     app/src/com/lvmancang/apkaistudio/ProjectOps.java \
 *     tests_v272/ProjectOpsTest.java
 *   java -cp /tmp/po-test com.lvmancang.apkaistudio.ProjectOpsTest
 */
public class ProjectOpsTest {
    static int pass = 0, fail = 0;

    interface Body { void run() throws Exception; }

    static void test(String name, Body b) {
        try {
            b.run();
            pass++;
            System.out.println("PASS [projectops] " + name);
        } catch (Throwable e) {
            fail++;
            System.out.println("FAIL [projectops] " + name + " :: " + e);
        }
    }

    static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }

    static void assertEq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(msg + " expected=" + expected
                    + " actual=" + actual);
        }
    }

    static File makeZip(File dir, String name, String[][] entries)
            throws IOException {
        File f = new File(dir, name);
        ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(f));
        try {
            for (String[] e : entries) {
                zos.putNextEntry(new ZipEntry(e[0]));
                zos.write(e[1].getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        } finally {
            zos.close();
        }
        return f;
    }

    static void writeFile(File f, int bytes) throws IOException {
        f.getParentFile().mkdirs();
        FileOutputStream out = new FileOutputStream(f);
        try {
            byte[] chunk = new byte[1024];
            int left = bytes;
            while (left > 0) {
                int n = Math.min(left, chunk.length);
                out.write(chunk, 0, n);
                left -= n;
            }
        } finally {
            out.close();
        }
    }

    public static void main(String[] args) throws Exception {
        final File tmp = Files.createTempDirectory("projectops-test").toFile();

        // ---------- 1. APK 对比 ----------
        final File apkA = makeZip(tmp, "a.apk", new String[][]{
                {"AndroidManifest.xml", "manifest-a"},
                {"classes.dex", "dex-one-content"},
                {"classes2.dex", "dex-two"},
                {"lib/arm64-v8a/libx.so", "so-arm64"},
                {"lib/armeabi-v7a/libx.so", "so-arm32"},
                {"res/layout/main.xml", "layout"},
                {"assets/old.txt", "old"},
                {"META-INF/MANIFEST.MF", "mf-a"},
                {"META-INF/CERT.SF", "sf-a"},
                {"META-INF/CERT.RSA", "rsa-a"},
        });
        final File apkB = makeZip(tmp, "b.apk", new String[][]{
                {"AndroidManifest.xml", "manifest-a"},
                {"classes.dex", "dex-1"},
                {"lib/arm64-v8a/libx.so", "so-arm64"},
                {"lib/x86_64/libx.so", "so-x86"},
                {"res/layout/main.xml", "layout"},
                {"assets/new.txt", "new-file"},
                {"META-INF/MANIFEST.MF", "mf-b"},
                {"META-INF/CERT.SF", "sf-a"},
                {"META-INF/CERT.RSA", "rsa-a"},
        });

        test("compareApk 条目增删改/dex/ABI/签名/体积", () -> {
            ProjectOps.CompareResult r = ProjectOps.compareApk(apkA, apkB);
            assertEq(2, r.added.size(), "added 应为 x86 so + new.txt");
            assertEq(3, r.removed.size(),
                    "removed 应为 classes2.dex + v7a so + old.txt");
            // classes.dex 与 MANIFEST.MF 内容变化
            assertEq(2, r.changed.size(), "changed");
            assertTrue(r.unchangedCount >= 5, "unchanged=" + r.unchangedCount);
            assertEq(2, r.a.dexCount(), "A dex 数");
            assertEq(1, r.b.dexCount(), "B dex 数");
            assertTrue(r.a.dexTotalBytes > r.b.dexTotalBytes, "dex 总大小");
            assertTrue(r.abiAdded.contains("x86_64"), "abiAdded=" + r.abiAdded);
            assertTrue(r.abiRemoved.contains("armeabi-v7a"),
                    "abiRemoved=" + r.abiRemoved);
            assertTrue(r.signatureChanged.contains("META-INF/MANIFEST.MF"),
                    "signatureChanged=" + r.signatureChanged);
            assertTrue(r.signatureAdded.isEmpty()
                    && r.signatureRemoved.isEmpty(), "签名增删应为空");
            assertEq(apkB.length() - apkA.length(), r.totalDelta(), "totalDelta");
            // changed 条目带 crc/hash 且确实不同
            for (ProjectOps.EntryChange c : r.changed) {
                assertTrue(!c.oldEntry.sha256.equals(c.newEntry.sha256),
                        "sha 应不同 " + c.name);
                assertTrue(ProjectOps.isValidSha256(c.newEntry.sha256),
                        "sha 格式 " + c.name);
            }
            String text = r.toText();
            assertTrue(text.contains("未提供已解析摘要"),
                    "无摘要时必须明说未提供:\n" + text);
            String json = r.toJson();
            assertTrue(json.contains("\"abiAdded\":[\"x86_64\"]"), json);
            assertTrue(json.contains("\"parsedSummaryProvided\":false"), json);
            // JSON 可被本模块解析器读回（结构合法）
            Object parsed = new ProjectOps.JsonParser(json).parseValue();
            assertTrue(parsed instanceof java.util.Map, "compare JSON 应为对象");
        });

        test("compareApk 合并调用方摘要（相同/不同/缺项不编造）", () -> {
            ProjectOps.ParsedSummary sa = new ProjectOps.ParsedSummary(
                    "package=com.example.app versionCode=1",
                    "com.example.app.Main\ncom.example.app.Util", null);
            ProjectOps.ParsedSummary sb = new ProjectOps.ParsedSummary(
                    "package=com.example.app versionCode=2",
                    "com.example.app.Main\ncom.example.app.Util", "res=10");
            ProjectOps.CompareResult r =
                    ProjectOps.compareApk(apkA, apkB, sa, sb);
            assertTrue(r.parsedSummaryProvided, "provided");
            String joined = String.join("\n", r.parsedSummaryLines);
            assertTrue(joined.contains("Manifest: 不同"), joined);
            assertTrue(joined.contains("versionCode=2"), joined);
            assertTrue(joined.contains("类: 相同"), joined);
            assertTrue(joined.contains("资源: 未提供"), joined);
        });

        test("compareApk 同文件无差异 + 非 zip 报错", () -> {
            ProjectOps.CompareResult r = ProjectOps.compareApk(apkA, apkA);
            assertTrue(r.identicalEntries(), "同文件应无条目差异");
            assertEq(0L, r.totalDelta(), "delta 0");
            File notZip = new File(tmp, "notzip.apk");
            Files.write(notZip.toPath(), "hello".getBytes(StandardCharsets.UTF_8));
            boolean threw = false;
            try {
                ProjectOps.compareApk(apkA, notZip);
            } catch (IOException e) {
                threw = true;
            }
            assertTrue(threw, "非 zip 应抛 IOException");
            threw = false;
            try {
                ProjectOps.compareApk(apkA, new File(tmp, "missing.apk"));
            } catch (IOException e) {
                threw = true;
            }
            assertTrue(threw, "文件不存在应抛 IOException");
        });

        // ---------- 2. 工作区统计 ----------
        test("workspaceStats 总量/一级占用/最大文件/清理候选只列不删", () -> {
            File ws = new File(tmp, "ws");
            writeFile(new File(ws, "src/Main.java"), 100);
            writeFile(new File(ws, "src/Util.java"), 50);
            writeFile(new File(ws, "build/intermediates/a.o"), 5000);
            writeFile(new File(ws, "build/output.apk"), 3000);
            writeFile(new File(ws, "cache/img.bin"), 2000);
            writeFile(new File(ws, "data/big.bin"), 9000);
            writeFile(new File(ws, "readme.txt"), 10);
            writeFile(new File(ws, "scratch.tmp"), 123);

            ProjectOps.WorkspaceStats s = ProjectOps.workspaceStats(ws, 3);
            assertEq(100L + 50 + 5000 + 3000 + 2000 + 9000 + 10 + 123,
                    s.totalBytes, "totalBytes");
            assertEq(8, s.fileCount, "fileCount");
            assertEq("data", s.topDirs.get(0).name, "一级占用最大应为 data");
            assertEq(9000L, s.topDirs.get(0).bytes, "data bytes");
            assertEq(3, s.largestFiles.size(), "topN=3");
            assertEq("data/big.bin", s.largestFiles.get(0).path, "最大文件");
            // 候选：build(8000) + cache(2000) + scratch.tmp(123)；
            // build/intermediates 不重复列
            assertEq(3, s.cleanupCandidates.size(),
                    "candidates=" + s.toText());
            assertEq(8000L + 2000 + 123, s.cleanupBytes, "cleanupBytes");
            boolean sawBuild = false, sawCache = false, sawTmp = false;
            for (ProjectOps.CleanupCandidate c : s.cleanupCandidates) {
                if (c.path.equals("build")) {
                    sawBuild = true;
                    assertEq("构建产物目录", c.reason, "build reason");
                }
                if (c.path.equals("cache")) sawCache = true;
                if (c.path.equals("scratch.tmp")) sawTmp = true;
                assertTrue(!c.path.contains("intermediates"),
                        "子候选不应重复列: " + c.path);
            }
            assertTrue(sawBuild && sawCache && sawTmp, "候选齐全");
            // 只列不删：文件都还在
            assertTrue(new File(ws, "build/output.apk").isFile(), "不应删除");
            assertTrue(s.toText().contains("仅列出，未删除"), s.toText());
            Object parsed = new ProjectOps.JsonParser(s.toJson()).parseValue();
            assertTrue(parsed instanceof java.util.Map, "stats JSON 合法");
        });

        test("workspaceStats 目录不存在报错", () -> {
            boolean threw = false;
            try {
                ProjectOps.workspaceStats(new File(tmp, "no-such-dir"));
            } catch (IOException e) {
                threw = true;
            }
            assertTrue(threw, "应抛 IOException");
        });

        // ---------- 3. 构建历史 ----------
        test("BuildRecord JSON 往返（含中文/引号/换行）+ 校验", () -> {
            ProjectOps.BuildRecord r = new ProjectOps.BuildRecord(
                    1766000000000L, "3.3.0", "/sdcard/out/app \"final\".apk",
                    12345678L,
                    "0123456789abcdef0123456789abcdef"
                            + "0123456789abcdef0123456789abcdef",
                    "v1+v2", "已启动", "备注第一行\n第二行\t制表 \\ 反斜杠");
            String json = r.toJson();
            ProjectOps.BuildRecord back = ProjectOps.BuildRecord.fromJson(json);
            assertEq(r.timeMillis, back.timeMillis, "timeMillis");
            assertEq(r.version, back.version, "version");
            assertEq(r.artifact, back.artifact, "artifact 引号往返");
            assertEq(r.sizeBytes, back.sizeBytes, "sizeBytes");
            assertEq(r.sha256, back.sha256, "sha256");
            assertEq(r.signType, back.signType, "signType");
            assertEq(r.verifyLevel, back.verifyLevel, "verifyLevel");
            assertEq(r.note, back.note, "note 换行/制表往返");
            assertTrue(back.validate().isEmpty(),
                    "validate 应无问题: " + back.validate());
            ProjectOps.BuildRecord bad = new ProjectOps.BuildRecord(
                    0, "1", "", -1, "not-a-hash", "", "", "");
            assertEq(4, bad.validate().size(), "bad validate: " + bad.validate());
            // unicode 转义解析
            ProjectOps.BuildRecord u = ProjectOps.BuildRecord.fromJson(
                    "{\"version\":\"\\u4e2d\\u6587\",\"sizeBytes\":42}");
            assertEq("中文", u.version, "\\u 解析");
            assertEq(42L, u.sizeBytes, "数字解析");
        });

        test("构建历史追加/读取（JSON Lines + 数组 + 损坏行报错）", () -> {
            File hist = new File(tmp, "history/builds.jsonl");
            assertTrue(ProjectOps.readBuildHistory(hist).isEmpty(),
                    "不存在文件返回空");
            ProjectOps.BuildRecord r1 = ProjectOps.BuildRecord.ofArtifact(
                    apkA, "3.3.0", "debug", "未验证", "");
            assertEq(apkA.length(), r1.sizeBytes, "ofArtifact size");
            assertEq(ProjectOps.sha256Hex(apkA), r1.sha256, "ofArtifact sha");
            ProjectOps.appendBuildRecord(hist, r1);
            ProjectOps.appendBuildRecord(hist, new ProjectOps.BuildRecord(
                    1766000001000L, "3.3.1", "b.apk", 999,
                    ProjectOps.sha256Hex(apkB), "v2", "已安装", "第二条"));
            List<ProjectOps.BuildRecord> list = ProjectOps.readBuildHistory(hist);
            assertEq(2, list.size(), "追加后条数");
            assertEq("3.3.1", list.get(1).version, "第二条 version");
            assertEq("第二条", list.get(1).note, "第二条 note");

            // 数组形式
            String arr = ProjectOps.buildHistoryToJson(list);
            List<ProjectOps.BuildRecord> back =
                    ProjectOps.buildHistoryFromJson(arr);
            assertEq(2, back.size(), "数组往返条数");
            assertEq(list.get(0).sha256, back.get(0).sha256, "数组往返 sha");
            File arrFile = new File(tmp, "history-array.json");
            Files.write(arrFile.toPath(), arr.getBytes(StandardCharsets.UTF_8));
            assertEq(2, ProjectOps.readBuildHistory(arrFile).size(),
                    "数组文件读取");

            // 损坏行不静默丢弃
            File corrupt = new File(tmp, "corrupt.jsonl");
            Files.write(corrupt.toPath(),
                    (r1.toJson() + "\n{bad json\n").getBytes(StandardCharsets.UTF_8));
            boolean threw = false;
            try {
                ProjectOps.readBuildHistory(corrupt);
            } catch (IOException e) {
                threw = e.getMessage().contains("第 2 行");
            }
            assertTrue(threw, "损坏行应报错并指出行号");
        });

        // ---------- 4. 测试脚本 ----------
        final String script = "# 冒烟测试\n"
                + "launch com.example.app/.MainActivity\n"
                + "wait 2s\n"
                + "tap 500 1200\n"
                + "input hello world\n"
                + "back\n"
                + "restart com.example.app\n"
                + "wait 1500\n"
                + "screenshot /sdcard/shots/after.png\n"
                + "check alive com.example.app\n"
                + "check foreground com.example.app\n"
                + "check text 欢迎使用\n"
                + "check logcat=ActivityTaskManager\n";

        test("parseScript 全步骤类型 + 生成 shell 命令", () -> {
            ProjectOps.ParseResult pr = ProjectOps.parseScript(script);
            assertTrue(pr.ok(), "errors=" + pr.errors);
            assertEq(12, pr.steps.size(), "步骤数");
            assertEq(ProjectOps.StepType.LAUNCH, pr.steps.get(0).type, "launch");
            assertEq(2000L, pr.steps.get(1).millis, "wait 2s");
            assertEq(500, pr.steps.get(2).x, "tap x");
            assertEq(1500L, pr.steps.get(6).millis, "wait 1500ms");
            assertTrue(ProjectOps.validateSteps(pr.steps).isEmpty(),
                    "validateSteps");

            List<String> cmds = ProjectOps.toShellCommands(pr.steps);
            assertEq(12, cmds.size(), "命令数与步骤一一对应");
            assertEq("am start -W -n 'com.example.app/.MainActivity'",
                    cmds.get(0), "launch 组件命令");
            assertEq("sleep 2", cmds.get(1), "wait 命令");
            assertEq("input tap 500 1200", cmds.get(2), "tap 命令");
            assertEq("input text 'hello%sworld'", cmds.get(3),
                    "input 空格转 %s");
            assertEq("input keyevent 4", cmds.get(4), "back 命令");
            assertTrue(cmds.get(5).startsWith(
                    "am force-stop 'com.example.app' && sleep 1 && monkey -p"),
                    "restart 命令: " + cmds.get(5));
            assertEq("sleep 1.5", cmds.get(6), "wait 1.5s 命令");
            assertEq("mkdir -p '/sdcard/shots' && screencap -p "
                    + "'/sdcard/shots/after.png'", cmds.get(7), "screenshot 命令");
            assertTrue(cmds.get(8).contains("pidof 'com.example.app'")
                    && cmds.get(8).contains("CHECK_OK"), cmds.get(8));
            assertTrue(cmds.get(9).contains("dumpsys activity activities"),
                    cmds.get(9));
            assertTrue(cmds.get(10).contains("uiautomator dump")
                    && cmds.get(10).contains("欢迎使用"), cmds.get(10));
            assertTrue(cmds.get(11).contains("logcat -d"), cmds.get(11));
        });

        test("parseScript 坏行收集错误好行保留 + 非ASCII警告 + 默认截图路径", () -> {
            ProjectOps.ParseResult pr = ProjectOps.parseScript(
                    "launch notapackage\n"
                    + "tap -1 100\n"
                    + "wait 999s\n"
                    + "fly 1 2\n"
                    + "check bogus com.example.app\n"
                    + "input 中文输入\n"
                    + "screenshot\n"
                    + "launch com.example.app\n");
            assertEq(5, pr.errors.size(), "errors=" + pr.errors);
            assertEq(3, pr.steps.size(), "好行保留: input/screenshot/launch");
            assertEq(1, pr.warnings.size(), "非 ASCII 警告");
            assertTrue(pr.errors.get(0).contains("第 1 行"), pr.errors.get(0));
            // screenshot 在第 7 行 -> 默认路径带行号
            assertEq("/sdcard/apk_ai_test_shot_7.png",
                    pr.steps.get(1).path, "默认截图路径");
            // 包名启动走 monkey，不猜 Activity
            String cmd = ProjectOps.toShellCommand(pr.steps.get(2));
            assertTrue(cmd.startsWith("monkey -p 'com.example.app'"), cmd);
        });

        test("shellQuote 转义 + evaluateStep 判定", () -> {
            assertEq("'a'\\''b'", ProjectOps.shellQuote("a'b"), "单引号转义");
            ProjectOps.ParseResult pr = ProjectOps.parseScript(
                    "check alive com.example.app\ntap 1 2\n");
            ProjectOps.Step check = pr.steps.get(0);
            ProjectOps.Step tap = pr.steps.get(1);
            assertTrue(ProjectOps.evaluateStep(check, 0, "CHECK_OK alive x"),
                    "check OK");
            assertTrue(!ProjectOps.evaluateStep(check, 0, "CHECK_FAIL alive x"),
                    "check FAIL 即使 exit=0");
            assertTrue(ProjectOps.evaluateStep(tap, 0, ""), "tap exit 0");
            assertTrue(!ProjectOps.evaluateStep(tap, 1, "err"), "tap exit 1");
        });

        test("TestReport 文本/JSON 汇总", () -> {
            ProjectOps.ParseResult pr = ProjectOps.parseScript(script);
            List<String> cmds = ProjectOps.toShellCommands(pr.steps);
            List<ProjectOps.StepResult> results =
                    new ArrayList<ProjectOps.StepResult>();
            for (int i = 0; i < pr.steps.size(); i++) {
                boolean isCheck = pr.steps.get(i).type
                        == ProjectOps.StepType.CHECK;
                // 让最后一个 check 失败，其余通过
                String out = isCheck
                        ? (i == pr.steps.size() - 1 ? "CHECK_FAIL" : "CHECK_OK")
                        : "";
                results.add(new ProjectOps.StepResult(
                        i + 1, pr.steps.get(i), cmds.get(i), 0, out, 100));
            }
            ProjectOps.TestReport report = new ProjectOps.TestReport(
                    "冒烟", 1766000000000L, results);
            assertEq(11, report.passed(), "passed");
            assertEq(1, report.failed(), "failed");
            assertTrue(!report.allPassed(), "not allPassed");
            String text = report.toText();
            assertTrue(text.contains("11 通过 / 1 失败"), text);
            assertTrue(text.contains("[FAIL] #12"), text);
            Object parsed = new ProjectOps.JsonParser(report.toJson())
                    .parseValue();
            assertTrue(parsed instanceof java.util.Map, "report JSON 合法");
            assertTrue(report.toJson().contains("\"allPassed\":false"),
                    report.toJson());
        });

        // ---------- 5. 崩溃日志 ----------
        final String logcat =
                "12-21 20:00:01.100  1000  1000 I ActivityManager: Start proc com.example.app\n"
                + "12-21 20:00:02.200  1234  1234 E AndroidRuntime: FATAL EXCEPTION: main\n"
                + "12-21 20:00:02.200  1234  1234 E AndroidRuntime: Process: com.example.app, PID: 1234\n"
                + "12-21 20:00:02.201  1234  1234 E AndroidRuntime: java.lang.NullPointerException: Attempt to invoke virtual method on null\n"
                + "12-21 20:00:02.201  1234  1234 E AndroidRuntime: \tat com.example.app.MainActivity.onCreate(MainActivity.java:42)\n"
                + "12-21 20:00:02.201  1234  1234 E AndroidRuntime: \tat android.app.Activity.performCreate(Activity.java:8000)\n"
                + "12-21 20:00:02.201  1234  1234 E AndroidRuntime: Caused by: java.lang.IllegalStateException: bad state\n"
                + "12-21 20:00:02.201  1234  1234 E AndroidRuntime: \tat com.example.app.Util.init(Util.java:10)\n"
                + "12-21 20:01:00.000  2000  2000 E AndroidRuntime: FATAL EXCEPTION: worker\n"
                + "12-21 20:01:00.000  2000  2000 E AndroidRuntime: Process: com.other.app, PID: 2000\n"
                + "12-21 20:01:00.001  2000  2000 E AndroidRuntime: java.lang.RuntimeException: boom\n"
                + "12-21 20:01:00.001  2000  2000 E AndroidRuntime: \tat com.other.app.Worker.run(Worker.java:7)\n"
                + "12-21 20:02:00.000  1000  1000 E ActivityManager: ANR in com.example.app (com.example.app/.MainActivity)\n"
                + "12-21 20:02:00.000  1000  1000 E ActivityManager: PID: 1234\n"
                + "12-21 20:02:00.000  1000  1000 E ActivityManager: Reason: Input dispatching timed out\n"
                + "12-21 20:03:00.000  1000  1000 I ActivityManager: Process com.example.app died\n";

        test("analyzeLogcat FATAL/ANR 提取与目标包相关性", () -> {
            ProjectOps.CrashReport r =
                    ProjectOps.analyzeLogcat(logcat, "com.example.app");
            assertEq(2, r.fatalCount(), "fatal 数: " + r.toText());
            assertEq(1, r.anrCount(), "anr 数");
            assertEq(2, r.relatedCount(), "相关数（目标 FATAL + ANR）");
            assertTrue(r.hasRelatedCrash(), "hasRelatedCrash");

            ProjectOps.Incident first = r.incidents.get(0);
            assertEq("FATAL", first.type, "type");
            assertEq("com.example.app", first.packageName, "packageName");
            assertEq(1234, first.pid, "pid");
            assertEq("main", first.thread, "thread");
            assertEq("java.lang.NullPointerException",
                    first.exceptionClass, "exceptionClass");
            assertTrue(first.message.contains("null"), first.message);
            assertEq("java.lang.IllegalStateException",
                    first.causedBy, "causedBy");
            assertTrue(first.topFrames.get(0).startsWith(
                    "com.example.app.MainActivity.onCreate"), first.topFrames.toString());
            assertTrue(first.related, "first related");
            assertEq(2, first.lineNo, "lineNo");

            ProjectOps.Incident other = r.incidents.get(1);
            assertEq("com.other.app", other.packageName, "other pkg");
            assertTrue(!other.related, "other 不相关");

            ProjectOps.Incident anr = r.incidents.get(2);
            assertEq("ANR", anr.type, "anr type");
            assertEq("com.example.app", anr.packageName, "anr pkg");
            assertEq(1234, anr.pid, "anr pid");
            assertTrue(anr.message.contains("timed out"), anr.message);
            assertTrue(anr.related, "anr related");

            assertEq(2, r.relatedIncidents().size(), "relatedIncidents");
            assertTrue(r.toText().contains("与目标包相关 2 条"), r.toText());
            Object parsed = new ProjectOps.JsonParser(r.toJson()).parseValue();
            assertTrue(parsed instanceof java.util.Map, "crash JSON 合法");
        });

        test("analyzeLogcat 无前缀/brief 格式 + 子进程 + 空日志", () -> {
            String plain = "FATAL EXCEPTION: main\n"
                    + "Process: com.example.app:remote, PID: 555\n"
                    + "java.lang.SecurityException: denied\n"
                    + "\tat com.example.app.Remote.handle(Remote.java:3)\n";
            ProjectOps.CrashReport r =
                    ProjectOps.analyzeLogcat(plain, "com.example.app");
            assertEq(1, r.fatalCount(), "plain fatal");
            assertEq("com.example.app", r.incidents.get(0).packageName,
                    "子进程归到主包");
            assertTrue(r.incidents.get(0).related, "子进程相关");

            String brief = "E/AndroidRuntime( 777): FATAL EXCEPTION: main\n"
                    + "E/AndroidRuntime( 777): Process: com.example.app, PID: 777\n"
                    + "E/AndroidRuntime( 777): java.lang.OutOfMemoryError: heap\n"
                    + "E/AndroidRuntime( 777): \tat com.example.app.Big.alloc(Big.java:1)\n";
            ProjectOps.CrashReport rb =
                    ProjectOps.analyzeLogcat(brief, "com.example.app");
            assertEq(1, rb.fatalCount(), "brief fatal: " + rb.toText());
            assertEq("java.lang.OutOfMemoryError",
                    rb.incidents.get(0).exceptionClass, "brief 异常类");

            ProjectOps.CrashReport empty =
                    ProjectOps.analyzeLogcat("", "com.example.app");
            assertTrue(empty.incidents.isEmpty() && !empty.hasRelatedCrash(),
                    "空日志");
            ProjectOps.CrashReport noTarget =
                    ProjectOps.analyzeLogcat(plain, null);
            assertEq(1, noTarget.fatalCount(), "无目标仍提取");
            assertEq(0, noTarget.relatedCount(), "无目标 related 恒 0");
            ProjectOps.CrashReport clean = ProjectOps.analyzeLogcat(
                    "I/Tag(1): all good\n", "com.example.app");
            assertTrue(clean.incidents.isEmpty(), "干净日志无事件");
        });

        test("humanBytes/humanDelta 基本格式", () -> {
            assertEq("0 B", ProjectOps.humanBytes(0), "0");
            assertEq("512 B", ProjectOps.humanBytes(512), "512");
            assertEq("1.0 KB", ProjectOps.humanBytes(1024), "1KB");
            assertEq("1.5 MB", ProjectOps.humanBytes(1536 * 1024), "1.5MB");
            assertEq("+1.0 KB", ProjectOps.humanDelta(1024), "+delta");
            assertEq("-512 B", ProjectOps.humanDelta(-512), "-delta");
            assertEq("0 B", ProjectOps.humanDelta(0), "0 delta");
        });

        System.out.println("----\nprojectops: " + pass + " pass / "
                + fail + " fail");
        if (fail > 0) System.exit(1);
    }
}
