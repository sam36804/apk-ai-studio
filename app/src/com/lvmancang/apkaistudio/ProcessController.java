package com.lvmancang.apkaistudio;

import java.io.File;
import java.util.ArrayList;

/** 进程/procfs 纯逻辑（setsid 包装、pid/进程组/子孙枚举、存活判定）。
 * 自 MainActivity 逐字抽出，行为不变；MainActivity 保留同名委托。 */
final class ProcessController {
    private ProcessController() {}

    static String setsidPath() {
        if (new File("/system/bin/setsid").canExecute()) return "/system/bin/setsid";
        if (new File("/system/xbin/setsid").canExecute()) return "/system/xbin/setsid";
        return null;
    }

    static String[] wrapSetsid(String[] argv) {
        String s = setsidPath();
        if (s == null || argv.length == 0 || s.equals(argv[0])) return argv;
        String[] out = new String[argv.length + 1];
        out[0] = s;
        System.arraycopy(argv, 0, out, 1, argv.length);
        return out;
    }

    static int processPid(Process p) {
        try {
            Class<?> c = p.getClass();
            while (c != null) {
                try {
                    java.lang.reflect.Field f = c.getDeclaredField("pid");
                    f.setAccessible(true);
                    return f.getInt(p);
                } catch (NoSuchFieldException e) { c = c.getSuperclass(); }
            }
        } catch (Exception ignored) {}
        return -1;
    }

    static int[] procStat(int pid) {
        try {
            String s = new String(java.nio.file.Files.readAllBytes(
                    new File("/proc/" + pid + "/stat").toPath()), "UTF-8");
            int rp = s.lastIndexOf(')');
            if (rp < 0) return null;
            String[] f = s.substring(rp + 2).trim().split("\\s+");
            return new int[]{Integer.parseInt(f[1]), Integer.parseInt(f[2])};
        } catch (Exception e) { return null; }
    }

    static java.util.List<Integer> descendantPids(int rootPid) {
        java.util.List<Integer> out = new ArrayList<Integer>();
        try {
            java.util.Map<Integer, java.util.List<Integer>> kids =
                    new java.util.HashMap<Integer, java.util.List<Integer>>();
            File[] dirs = new File("/proc").listFiles();
            if (dirs != null) for (File d : dirs) {
                String n = d.getName();
                if (!n.matches("[0-9]+")) continue;
                int pid = Integer.parseInt(n);
                int[] st = procStat(pid);
                if (st == null) continue;
                java.util.List<Integer> l = kids.get(st[0]);
                if (l == null) { l = new ArrayList<Integer>(); kids.put(st[0], l); }
                l.add(pid);
            }
            java.util.List<Integer> stack = new ArrayList<Integer>();
            stack.add(rootPid);
            while (!stack.isEmpty()) {
                int cur = stack.remove(stack.size() - 1);
                java.util.List<Integer> l = kids.get(cur);
                if (l == null) continue;
                for (int k : l) { out.add(k); stack.add(k); }
            }
        } catch (Exception ignored) {}
        return out;
    }

    static boolean procAlive(int pid) {
        try {
            String st = new String(java.nio.file.Files.readAllBytes(
                    new File("/proc/" + pid + "/stat").toPath()), "UTF-8");
            int rp = st.lastIndexOf(')');
            if (rp < 0 || rp + 2 >= st.length()) return false;
            return st.charAt(rp + 2) != 'Z' && st.charAt(rp + 2) != 'X';
        } catch (Exception e) { return false; }
    }

    static long procStartTime(int pid) {
        try {
            String st = new String(java.nio.file.Files.readAllBytes(
                    new File("/proc/" + pid + "/stat").toPath()), "UTF-8");
            int rp = st.lastIndexOf(')');
            if (rp < 0) return 0;
            String[] f = st.substring(rp + 2).trim().split("\\s+");
            return Long.parseLong(f[19]); // f[0]=state(字段3)，starttime=字段22
        } catch (Exception e) { return 0; }
    }

    static java.util.List<Integer> pgidMembers(int pgid) {
        java.util.List<Integer> out = new ArrayList<Integer>();
        if (pgid <= 0) return out;
        try {
            File[] dirs = new File("/proc").listFiles();
            if (dirs != null) for (File d : dirs) {
                String n = d.getName();
                if (!n.matches("[0-9]+")) continue;
                int pid = Integer.parseInt(n);
                int[] st = procStat(pid);
                if (st != null && st[1] == pgid && procAlive(pid)) out.add(pid);
            }
        } catch (Exception ignored) {}
        return out;
    }

    static boolean procScanOk() {
        try {
            return new File("/proc").listFiles() != null
                    && procStat(android.os.Process.myPid()) != null;
        } catch (Exception e) { return false; }
    }}
