package com.lvmancang.apkaistudio;

import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** v7.5.0 UI/性能改版的 Java 侧回归：中继并发/轮询/连接复用、严格解码、接线。 */
public final class V750UiPerfJavaTest {
    interface T { void run() throws Exception; }
    static int pass, fail;

    static void test(String name, T t) {
        try { t.run(); pass++; System.out.println("PASS [v750-java] " + name); }
        catch (Throwable e) { fail++; System.out.println("FAIL [v750-java] " + name + " :: " + e); }
    }
    static void ok(boolean c, String m) { if (!c) throw new AssertionError(m); }
    static String src(String p)throws Exception{
  String s=new String(Files.readAllBytes(new File(p).toPath()),"UTF-8");
  if(p.endsWith("MainActivity.java")){String[] ps={"ActivityProcessBase","BridgeCore","BridgeMcpHttp","BridgeDevice","BridgeWorkspaceOpen","BridgeWorkspaceFiles","BridgePack","BridgeSearchFiles","BridgePlugin","BridgeCapture","BridgeBundle","BridgeShellSandbox","BridgeManifestDexEdit","BridgeInstall","BridgeSnapshot","BridgeDexTools","BridgeAnalysis","BridgeMiscUpdate","Bridge"};
   for(String n:ps){File f=new File(p.replace("MainActivity.java",n+".java"));
    if(f.isFile()){String t=new String(Files.readAllBytes(f.toPath()),"UTF-8");
     int cut=t.indexOf("// ---- 各职责层方法抽象声明"); if(cut>=0)t=t.substring(0,cut);
     s+="\n"+t;}}}
  return s;}

    static final McpRemoteRelay.Listener NOOP = new McpRemoteRelay.Listener() {
        public void onStatus(String d) {}
        public void onSeenChanged(List<String> s) {}
    };
    static McpRemote.Seen seen() { return new McpRemote.Seen(null, System.currentTimeMillis()); }

    /** 内存中转站：每个实例只有一条请求。 */
    static McpRemoteRelay.Transport hub(final String req) {
        long now = System.currentTimeMillis();
        String msg = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{}}";
        Map<String, Object> env = new LinkedHashMap<String, Object>();
        env.put("v", 2L); env.put("req", req); env.put("ts", now); env.put("messageJson", msg);
        env.put("sig", McpRemote.sign("tok", McpRemote.reqSignData(req, now, msg)));
        final String body = CaptureBlock.Json.write(env);
        Map<String, Object> item = new HashMap<String, Object>();
        item.put("id", "i"); item.put("note", McpRemote.reqNote(req)); item.put("size", 10L);
        item.put("time", now / 1000L);
        final String list = CaptureBlock.Json.write(Collections.singletonMap("items",
                (Object) Collections.singletonList(item)));
        return new McpRemoteRelay.Transport() {
            public String get(String url, int max) { return url.contains("/api/download") ? body : list; }
            public void post(String url, String b) {}
        };
    }

    public static void main(String[] a) throws Exception {
        test("总开关关→开时旧工具未结束，新中继不并发执行写工具", () -> {
            final AtomicInteger active = new AtomicInteger(), peak = new AtomicInteger(), done = new AtomicInteger();
            McpRemoteRelay.Handler h = m -> {
                peak.accumulateAndGet(active.incrementAndGet(), Math::max);
                Thread.sleep(700);
                active.decrementAndGet(); done.incrementAndGet();
                return "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}";
            };
            McpRemoteRelay r1 = new McpRemoteRelay("https://h.example.com", "", "tok", 2, h, seen(), NOOP, hub("reqaaaa1"));
            r1.start();
            for (int i = 0; i < 200 && active.get() == 0; i++) Thread.sleep(10);
            r1.stop();
            McpRemoteRelay r2 = new McpRemoteRelay("https://h.example.com", "", "tok", 2, h, seen(), NOOP, hub("reqaaaa2"));
            r2.start();
            for (int i = 0; i < 300 && done.get() < 2; i++) Thread.sleep(10);
            r2.stop();
            ok(done.get() == 2, "两个工具都应执行 " + done.get());
            ok(peak.get() == 1, "并发峰值 " + peak.get());
        });
        test("空闲降频边界：有请求期间不降，封顶 10 秒，不低于用户设定", () -> {
            ok(McpRemote.idlePollSeconds(3, 0) == 3 && McpRemote.idlePollSeconds(3, 39) == 3, "2 分钟内不变");
            ok(McpRemote.idlePollSeconds(3, 40) == 9 && McpRemote.idlePollSeconds(5, 24) == 10, "降频值");
            ok(McpRemote.idlePollSeconds(60, 9999) == 60, "用户设 60 秒不得变快");
        });
        test("总开关停止后零请求", () -> {
            // 内存 Transport 计数（真回环 HTTP 在沙箱/CI 网络受限环境会被
            // 拦截误报零轮询；停止语义与传输层无关）
            final AtomicInteger n = new AtomicInteger();
            McpRemoteRelay.Transport t = new McpRemoteRelay.Transport() {
                public String get(String url, int max) {
                    n.incrementAndGet();
                    return "{\"items\":[]}";
                }
                public void post(String url, String b) {}
            };
            McpRemoteRelay r = new McpRemoteRelay("https://h.example.com", "", "tok", 2, m -> null, seen(), NOOP, t);
            r.start(); Thread.sleep(6500); r.stop();
            int polls = n.get(); Thread.sleep(2600);
            ok(polls >= 3, "轮询次数 " + polls);
            ok(n.get() == polls, "停止后仍有请求");
        });
        test("严格 UTF-8：GBK 拒绝、合法文本往返一致", () -> {
            ok(WorkspaceController.decodeUtf8Strict("中文=1".getBytes("GBK")) == null, "GBK 应拒绝");
            byte[] u = "中文\r\n\uD83D\uDE00".getBytes("UTF-8");
            ok(java.util.Arrays.equals(u, WorkspaceController.decodeUtf8Strict(u).getBytes("UTF-8")), "往返");
        });
        test("接线：补丁走严格解码、应用列表失败不写缓存不报空、搜索上报跳过数", () -> {
            String m = src("app/src/com/lvmancang/apkaistudio/MainActivity.java");
            int i = m.indexOf("public String replaceText(");
            ok(m.indexOf("decodeUtf8Strict(raw)", i) > i, "replaceText");
            int j = m.indexOf("appsRaw() throws Exception {");
            ok(j > 0 && !m.substring(j, m.indexOf("JSONObject appJson", j)).contains("catch"), "appsRaw 不吞异常");
            ok(m.contains("ERROR: 应用列表读取失败"), "listApps 报错");
            ok(m.contains("put(\"largeSkipped\", binarySkipped[1])"), "largeSkipped");
        });
        System.out.println("V750UiPerf " + pass + " PASS " + fail + " FAIL");
        System.exit(fail > 0 ? 1 : 0);
    }
}
