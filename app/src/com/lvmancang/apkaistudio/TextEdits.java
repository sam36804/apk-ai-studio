package com.lvmancang.apkaistudio;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 把一组文本修改算成每个文件的新内容，并做语法检查。不写盘，写盘由 FileTransaction 完成。 */
final class TextEdits {
    private static final long MAX_BYTES = 8L << 20;

    static final class Edit {
        /** replace、write 或 delete。 */
        String action = "", path = "", old = "", text = "";
        int count = 1;
    }

    static final class Result {
        final String path, oldText, newText, before;

        Result(String path, String oldText, String newText, String before) {
            this.path = path;
            this.oldText = oldText;
            this.newText = newText;
            this.before = before;
        }
    }

    private TextEdits() {}

    /** 同一文件的多处修改按顺序叠加。newText 为 null 表示删除，oldText 为 null 表示新建。 */
    static List<Result> compute(List<Edit> edits) throws Exception {
        Map<String, String> before = new LinkedHashMap<String, String>();
        Map<String, String> old = new LinkedHashMap<String, String>();
        Map<String, String> now = new LinkedHashMap<String, String>();
        long total = 0;
        for (Edit e : edits) {
            File f = new File(e.path);
            String p = f.getCanonicalPath();
            if (!before.containsKey(p)) {
                byte[] raw = f.isFile() ? read(f) : null;
                if (raw == null && f.exists()) throw new IOException("不是普通文件：" + p);
                String text = raw == null ? null : decode(p, raw);
                before.put(p, raw == null ? TaskRules.ABSENT : TaskRules.sha256(raw));
                old.put(p, text);
                now.put(p, text);
            }
            String cur = now.get(p);
            if (e.action.equals("write")) now.put(p, e.text);
            else if (cur == null) throw new IOException("文件不存在：" + p);
            else if (e.action.equals("delete")) now.put(p, null);
            else if (e.action.equals("replace")) now.put(p, replace(p, cur, e));
            else throw new IOException("action 须为 replace、write 或 delete：" + e.action);
        }
        List<Result> out = new ArrayList<Result>();
        for (String p : now.keySet()) {
            String a = old.get(p), b = now.get(p);
            if (a == null ? b == null : a.equals(b)) continue;
            total += (a == null ? 0 : a.length()) + (b == null ? 0 : b.length());
            if (total > MAX_BYTES) throw new IOException("修改总量超过 8MB，请分批");
            String bad = b == null ? "" : syntax(p, b);
            // 原文件本来就过不了检查时不拦，只拦这次改坏的
            if (!bad.isEmpty() && (a == null || syntax(p, a).isEmpty()))
                throw new IOException(p + " 语法检查不通过：" + bad);
            out.add(new Result(p, a, b, before.get(p)));
        }
        return out;
    }

    /** 去掉首尾相同的行，返回 {起始行号, 旧片段, 新片段}，供界面展示。 */
    static String[] hunk(String a, String b) {
        String[] x = (a == null ? "" : a).split("\n", -1), y = (b == null ? "" : b).split("\n", -1);
        int p = 0, q = 0, min = Math.min(x.length, y.length);
        while (p < min && x[p].equals(y[p])) p++;
        while (q < min - p && x[x.length - 1 - q].equals(y[y.length - 1 - q])) q++;
        return new String[]{String.valueOf(p + 1), join(x, p, x.length - q), join(y, p, y.length - q)};
    }

    private static String join(String[] l, int from, int to) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < to && b.length() < 8000; i++)
            b.append(i > from ? "\n" : "").append(l[i]);
        return b.length() < 8000 ? b.toString() : b.substring(0, 8000) + "\n…（片段过长，未全部显示）";
    }

    private static String replace(String p, String cur, Edit e) throws IOException {
        if (e.old.isEmpty()) throw new IOException("expected_old 不能为空：" + p);
        int n = 0;
        for (int at = 0; (at = cur.indexOf(e.old, at)) >= 0; at += e.old.length()) n++;
        if (n != e.count)
            throw new IOException("匹配次数不符：" + p + " 期望 " + e.count + "，实际 " + n);
        return cur.replace(e.old, e.text);
    }

    private static byte[] read(File f) throws IOException {
        if (f.length() > MAX_BYTES / 2) throw new IOException("文件超过 4MB：" + f);
        return Files.readAllBytes(f.toPath());
    }

    private static String decode(String p, byte[] raw) throws IOException {
        for (byte b : raw) if (b == 0) throw new IOException("二进制文件，不能按文本修改：" + p);
        String s = WorkspaceController.decodeUtf8Strict(raw);
        if (s == null) throw new IOException("不是 UTF-8 编码：" + p);
        return s;
    }

    static String syntax(String path, String text) {
        try {
            if (path.endsWith(".smali")) {
                SmaliEngine.ValidationResult r = SmaliEngine.validateSmali(text);
                return r.ok ? "" : r.summary();
            }
            if (path.endsWith(".json"))
                new com.google.gson.Gson().getAdapter(com.google.gson.JsonElement.class)
                        .fromJson(text);
            if (path.endsWith(".xml"))
                javax.xml.parsers.SAXParserFactory.newInstance().newSAXParser().parse(
                        new ByteArrayInputStream(text.getBytes("UTF-8")), new NoEntities());
            return "";
        } catch (Exception e) {
            return String.valueOf(e.getMessage());
        }
    }

    private static final class NoEntities extends org.xml.sax.helpers.DefaultHandler {
        @Override public org.xml.sax.InputSource resolveEntity(String pub, String sys) {
            return new org.xml.sax.InputSource(new java.io.StringReader(""));
        }
        @Override public void fatalError(org.xml.sax.SAXParseException e)
                throws org.xml.sax.SAXException {
            throw e;
        }
    }
}
