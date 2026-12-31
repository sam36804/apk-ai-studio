package com.lvmancang.apkaistudio;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** v7.7.0 传输层：对着真实 socket 的可控服务器跑，不 mock 网络。 */
public class V770HttpEngineTest {
    static int pass, fail;
    static final AtomicInteger posts = new AtomicInteger();
    static ServerSocket server;

    interface Body { void run() throws Exception; }

    static void test(String name, Body b) {
        try { b.run(); pass++; System.out.println("PASS [v770-http] " + name); }
        catch (Throwable e) { fail++; System.out.println("FAIL [v770-http] " + name + " :: " + e); }
    }

    static void eq(Object want, Object got) {
        if (!String.valueOf(want).equals(String.valueOf(got)))
            throw new AssertionError("期望 " + want + "，实得 " + got);
    }

    static void readRequest(InputStream in) throws Exception {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        while (!head.toString("ISO-8859-1").endsWith("\r\n\r\n")) {
            int c = in.read();
            if (c < 0) return;
            head.write(c);
        }
        int len = 0;
        for (String l : head.toString("ISO-8859-1").split("\r\n"))
            if (l.toLowerCase().startsWith("content-length:"))
                len = Integer.parseInt(l.substring(15).trim());
        while (len-- > 0) in.read();
    }

    static void chunk(OutputStream o, byte[] b, int off, int n) throws Exception {
        o.write((Integer.toHexString(n) + "\r\n").getBytes());
        o.write(b, off, n);
        o.write("\r\n".getBytes());
        o.flush();
    }

    static void serve(Socket s) {
        try {
            byte[] peek = new byte[64];
            java.io.PushbackInputStream in =
                    new java.io.PushbackInputStream(s.getInputStream(), 64);
            int n = in.read(peek);
            if (n <= 0) return;
            if (peek[0] == 0x16) { // TLS ClientHello：回明文，制造握手失败
                s.getOutputStream().write("HTTP/1.1 400 X\r\n\r\n".getBytes()); s.close(); return;
            }
            in.unread(peek, 0, n);
            String path = new String(peek, 0, n).split(" ")[1];
            readRequest(in);
            posts.incrementAndGet();
            OutputStream o = s.getOutputStream();
            if (path.equals("/close")) { s.close(); return; }
            if (path.equals("/silent")) { Thread.sleep(5000); return; }
            if (path.startsWith("/status/")) {
                String code = path.substring(8);
                o.write(("HTTP/1.1 " + code + " X\r\nRetry-After: 7\r\nCF-RAY: ray1\r\n"
                        + "Content-Length: 4\r\nConnection: close\r\n\r\nbody").getBytes());
                o.flush(); s.close(); return;
            }
            if (path.equals("/short")) {
                o.write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\n{\"a\":".getBytes());
                o.flush(); s.close(); return;
            }
            o.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n"
                    + "Transfer-Encoding: chunked\r\n\r\n").getBytes());
            byte[] b = "data: 你好\r\n\r\n: ping\r\n\r\ndata: a\ndata: b\n\n".getBytes("UTF-8");
            if (path.equals("/sse")) {
                for (int i = 0; i < b.length; i++) chunk(o, b, i, 1); // 逐字节，切开多字节字符
                o.write("0\r\n\r\n".getBytes()); o.flush();
            } else {
                chunk(o, b, 0, b.length);
                if (path.equals("/stall")) Thread.sleep(5000);
            }
            s.close();
        } catch (Exception ignored) {}
    }

    static AiHttpEngine.Call call(String path, long first, long idle, long deadline) {
        AiHttpEngine.Options o = new AiHttpEngine.Options();
        o.connectMs = 1000; o.firstByteMs = first; o.idleMs = idle; o.deadlineMs = deadline;
        String url = path.startsWith("http") ? path
                : "http://127.0.0.1:" + server.getLocalPort() + path;
        Map<String, String> h = new HashMap<String, String>();
        h.put("Content-Type", "application/json");
        return new AiHttpEngine.Call(url, h, "{}".getBytes(), o);
    }

    static AiHttpEngine.Result run(String path) {
        return call(path, 2000, 2000, 0).execute(null);
    }

    public static void main(String[] a) throws Exception {
        server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            try { while (true) { Socket s = server.accept(); new Thread(() -> serve(s)).start(); } }
            catch (Exception ignored) {}
        });
        t.setDaemon(true); t.start();

        test("SSE 逐字节到达：中文不乱码、空行保留、注释不计事件", () -> {
            List<String> lines = new ArrayList<>();
            AiHttpEngine.Result r = call("/sse", 2000, 2000, 0).execute(new AiHttpEngine.Sink() {
                public void phase(AiHttpEngine.Phase p) {}
                public void line(int s, String l) { lines.add(l); }
            });
            eq("[data: 你好, , : ping, , data: a, data: b, ]", lines);
            eq(true, r.ok()); eq(2, r.events); eq("", r.category);
        });
        test("SSE 中途断开：不完整，归 NETWORK_READ", () -> {
            AiHttpEngine.Result r = run("/cut");
            eq(false, r.complete); eq("NETWORK_READ", r.category); eq(200, r.status);
        });
        test("首字节超时与流式空闲超时分开", () -> {
            eq("FIRST_BYTE_TIMEOUT", call("/silent", 300, 3000, 0).execute(null).category);
            eq("STREAM_IDLE", call("/stall", 3000, 300, 0).execute(null).category);
        });
        test("请求总期限独立生效", () ->
            eq("REQUEST_DEADLINE", call("/silent", 3000, 3000, 300).execute(null).category));
        test("DNS 失败、连接拒绝分开", () -> {
            eq("NETWORK_DNS", run("http://no-such-host.invalid/").category);
            ServerSocket p = new ServerSocket(0); int port = p.getLocalPort(); p.close();
            eq("NETWORK_CONNECT", run("http://127.0.0.1:" + port + "/").category);
        });
        test("TLS 握手失败归 NETWORK_TLS", () ->
            eq("NETWORK_TLS", run("https://127.0.0.1:" + server.getLocalPort() + "/x").category));
        test("状态码分类，保留 Retry-After 与 CF-Ray", () -> {
            String[][] c = {{"400", "HTTP_400"}, {"401", "HTTP_401"}, {"429", "HTTP_429"},
                    {"503", "HTTP_5XX"}, {"522", "CF_52X"}, {"524", "CF_52X"}};
            for (String[] x : c) {
                AiHttpEngine.Result r = run("/status/" + x[0]);
                eq(x[1], r.category); eq(true, r.complete); eq(false, r.ok());
                eq("7", r.headers.get("retry-after")); eq("ray1", r.headers.get("cf-ray"));
                // JDK 在固定长度模式下遇 401 会丢正文，属平台行为；Android 侧另测
                if (!x[0].equals("401")) eq("body", r.body);
            }
        });
        test("非流式响应体不足长度：不完整，不返回半截正文", () -> {
            AiHttpEngine.Result r = run("/short");
            eq(false, r.complete); eq("", r.body);
        });
        test("服务端收到后断开：POST 只发一次", () -> {
            posts.set(0);
            eq(false, run("/close").complete);
            Thread.sleep(200);
            eq(1, posts.get());
        });
        test("等首字节时取消：立即结束并归 USER_CANCELLED", () -> {
            AiHttpEngine.Call c = call("/silent", 4000, 4000, 0);
            new Thread(() -> { try { Thread.sleep(300); } catch (Exception e) {} c.cancel(); }).start();
            AiHttpEngine.Result r = c.execute(null);
            eq("USER_CANCELLED", r.category); eq(true, r.totalMs < 2000);
        });
        System.out.println("V770HTTP " + pass + " PASS " + fail + " FAIL");
        System.exit(fail > 0 ? 1 : 0);
    }
}
