package com.lvmancang.apkaistudio;
import java.io.File;
import java.nio.file.Files;
/** v9.0.13 统一事务守卫纯逻辑。 */
public class V9012MutationTest {
    static int pass, fail;
    static void ok(boolean c, String n) {
        if (c) { pass++; System.out.println("PASS [v9012] " + n); }
        else { fail++; System.out.println("FAIL [v9012] " + n); }
    }
    public static void main(String[] a) throws Exception {
        String root = "/sdcard/APK工坊/projects";
        ok((root + "/com.a").equals(WorkspaceMutation.workspaceOf(
                root, root + "/com.a/AndroidManifest.xml")), "工作区归属");
        ok(WorkspaceMutation.workspaceOf(root, "/sdcard/other/x") == null,
                "区外不归属");
        ok(WorkspaceMutation.workspaceOf(root,
                root + "/.trash-com.a-1/x") == null, "回收站不归属");
        ok(WorkspaceMutation.workspaceOf(root,
                root + "/com.a/../com.b/x").endsWith("com.b"),
                "穿越规范化后归属真实区");
        String ws = root + "/com.a";
        ok(WorkspaceMutation.isExcluded(ws, ws + "/out/x.apk"), "out 排除");
        ok(!WorkspaceMutation.isExcluded(ws, ws + "/.ai/project.json"),
                ".ai 不排除");
        ok("a/b".equals(WorkspaceMutation.relOf(ws, ws + "/a/b")), "rel");
        String line = WorkspaceMutation.ledgerLine("tx\t1", "task", ws,
                "write_file", ws + "/a\nb", "h1", "h2", 123, "COMMITTED", "");
        ok(line.split("\t", -1).length == 10 && line.endsWith("\n")
                && !line.contains("a\nb"), "台账行转义字段数");
        File t = File.createTempFile("v9012", ".txt");
        Files.write(t.toPath(), "abc".getBytes("UTF-8"));
        ok("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
                .equals(WorkspaceMutation.sha256File(t)), "sha256 真值");
        ok(WorkspaceMutation.sha256File(new File("/nonexistent/x")).isEmpty(),
                "不存在哈希为空不伪造");
        t.delete();
        System.out.println("V9012JAVA " + pass + " PASS " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
