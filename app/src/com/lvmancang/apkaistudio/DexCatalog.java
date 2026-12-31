package com.lvmancang.apkaistudio;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * 按单个 DEX 持久化的类、方法、字符串目录。只重建内容变化的 DEX，
 * 同一时刻只加载一个 DEX，内存不够建完整索引时仍可用来定位。
 */
final class DexCatalog {
    /** 行格式变化时加一；旧文件名对不上，自然失效并被清理。 */
    static final int VERSION = 1;
    private static final int KEEP = 60;

    interface Progress { void dex(int no, int total, String name); }

    private DexCatalog() {}

    static String locate(List<File> dexes, File dir, String query, int limit, Progress progress)
            throws Exception {
        if (query.trim().isEmpty()) throw new IllegalArgumentException("query 不能为空");
        String want = query.toLowerCase(Locale.ROOT);
        List<String> hits = new ArrayList<String>();
        int total = 0, built = 0;
        for (int i = 0; i < dexes.size(); i++) {
            if (Thread.interrupted()) throw new InterruptedException("已取消");
            File dex = dexes.get(i);
            progress.dex(i + 1, dexes.size(), dex.getName());
            File cat = new File(dir, TaskRules.fingerprint(dex) + ".v" + VERSION + ".gz");
            List<String> found = new ArrayList<String>();
            int n = cat.isFile() ? scan(cat, want, limit, found) : -1;
            if (n < 0) {
                build(dex, cat);
                built++;
                found.clear();
                n = scan(cat, want, limit, found);
                if (n < 0) throw new IOException("目录写入后复读失败 " + cat);
            }
            cat.setLastModified(System.currentTimeMillis());
            total += n;
            for (String s : found) if (hits.size() < limit) hits.add(dex.getName() + "  " + s);
        }
        prune(dir);
        StringBuilder b = new StringBuilder("命中 ").append(total).append(" 处，显示 ")
                .append(hits.size()).append(" 处；").append(dexes.size()).append(" 个 DEX 中重建目录 ")
                .append(built).append(" 个。只含定义的类和方法、字符串池，不含调用关系。\n");
        for (String s : hits) b.append(s).append('\n');
        return b.toString();
    }

    private static void build(File dex, File cat) throws Exception {
        File dir = cat.getParentFile();
        Files.createDirectories(dir.toPath());
        File tmp = File.createTempFile("cat", ".tmp", dir);
        int n = 0;
        try (DexIndex x = DexIndex.fromFiles(Collections.singletonList(dex));
             Writer w = new BufferedWriter(new OutputStreamWriter(
                     new GZIPOutputStream(new FileOutputStream(tmp)), "UTF-8"))) {
            for (DexIndex.ClassEntry c : x.definedClasses()) {
                w.append("类 ").append(c.descriptor).append('\n');
                n++;
                for (String m : c.definedMethods) {
                    w.append("方法 ").append(m).append('\n');
                    n++;
                }
            }
            for (String s : x.strings()) {
                w.append("字符串 ").append(s.replace("\\", "\\\\").replace("\n", "\\n")
                        .replace("\r", "\\r")).append('\n');
                n++;
            }
            w.append("end ").append(String.valueOf(n)).append('\n');
        } catch (Throwable e) {
            tmp.delete();
            throw e;
        }
        // 并发构建时各写各的临时文件，最后一次原子替换，内容相同
        Files.move(tmp.toPath(), cat.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    /** 返回命中数；文件损坏或不完整返回 -1。 */
    private static int scan(File cat, String want, int limit, List<String> found)
            throws InterruptedException {
        int lines = 0, hits = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(new FileInputStream(cat)), "UTF-8"))) {
            for (String s; (s = r.readLine()) != null; lines++) {
                if ((lines & 4095) == 0 && Thread.interrupted())
                    throw new InterruptedException("已取消");
                // 再读一次到文件尾，触发 gzip 的 CRC 校验
                if (s.startsWith("end "))
                    return s.equals("end " + lines) && r.readLine() == null ? hits : -1;
                if (!s.toLowerCase(Locale.ROOT).contains(want)) continue;
                if (++hits <= limit) found.add(s.length() > 300 ? s.substring(0, 300) + "…" : s);
            }
        } catch (IOException e) {
            return -1;
        }
        return -1;
    }

    private static void prune(File dir) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        long old = System.currentTimeMillis() - 3600000L;
        for (File f : fs) if (f.getName().endsWith(".tmp") && f.lastModified() < old) f.delete();
        if (fs.length <= KEEP) return;
        Arrays.sort(fs, Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < fs.length - KEEP; i++) fs[i].delete();
    }
}
