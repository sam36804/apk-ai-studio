package com.lvmancang.apkaistudio;

import java.util.ArrayList;
import java.util.List;

/**
 * LSPosed 插件配置（纯逻辑，无 Android 依赖，桌面可测）。
 *
 * 存储格式：一行一个插件，字段以 tab 分隔并转义（\\ \t \n \r）：
 *   id \t enabled(1/0) \t targetPkg(空=所有已勾作用域) \t type \t name \t cls \t method \t text
 * type: probe（BRIDGE_OK 探针）/ method_log（方法日志）/
 *       toast（屏幕提示：Hook Activity.onResume 后延迟弹 Toast，text 为提示文字，
 *       空=默认「注入成功」；第 8 字段 v3.9.1 新增，旧配置无此字段兼容）
 *
 * 配置存工坊私有目录文件 + SharedPreferences 双写：目标进程主通道
 * XSharedPreferences（包可见性下 ContentProvider 查询在 targetSdk>=30
 * 的应用里返回 null，插件不生效），Provider 只读导出作兜底。
 *
 * v3.7.1：双写文本首行带序号 `#meta\t<seq>`（旧解析器字段数不足
 * 自动跳过，向后兼容）。保存时 seq 取文件/prefs 两边最大值+1，
 * 两路写同一份带序号文本；注入端两路都读、按 seq 取新者，prefs
 * 同步失败留下的旧配置盖不过文件里的新配置（关掉的插件不复活）。
 * 无序号的旧配置 seq=0，两边同为 0 时以文件为准（文件先写、
 * 是真相源，旧版 prefs 同步失败的残留由此被文件纠正）。
 */
public final class PluginConfig {
    public static final String TYPE_PROBE = "probe";
    public static final String TYPE_METHOD_LOG = "method_log";
    public static final String TYPE_TOAST = "toast";
    public static final String TYPE_METHOD_HOOK = "method_hook";
    public static final String TYPE_UI_PROBE = "ui_probe";
    public static final String DEFAULT_TOAST_TEXT = "注入成功";
    public static final String DEFAULT_ID = "bridge_ok_probe";
    /** XSharedPreferences 通道（v3.1.3 主通道）：工坊以
     *  MODE_WORLD_READABLE 写此 prefs，目标进程经 XSharedPreferences
     *  读取，不受 Android 11 包可见性限制。Provider 仅作兜底。 */
    public static final String PREFS_NAME = "lsposed_plugins";
    public static final String PREFS_KEY = "config_text";

    public static final class Plugin {
        public String id = "", target = "", type = TYPE_PROBE;
        public String name = "", cls = "", method = "", text = "";
        public String returnSpec = ""; public boolean logArgs = false;
        /** 方法签名过滤（描述符如 (Ljava/lang/String;I)Z，空=全部重载） */
        public String signature = "";
        public boolean enabled = true;
        /** 是否对该包生效：启用且（目标为空=所有作用域，或与包名相等） */
        public boolean appliesTo(String pkg) {
            return enabled && pkg != null
                    && (target.isEmpty() || target.equals(pkg));
        }
    }

    /**
     * 默认探针：一个启用的 BRIDGE_OK 探针（所有作用域）。
     * v3.7.1 起首次列出插件（配置文件不存在）时由工坊真正落盘
     * 并同步 prefs，界面显示「已打开」与实际生效一致，新用户按
     * 页面步骤重启目标即可看到 BRIDGE_OK。HookEntry 读不到配置
     * 时仍绝不回退到此默认（fail-closed，防已禁用插件因配置
     * 缺失/损坏复活）；空文件（删光插件）不重新落盘默认探针。
     */
    public static String defaultText() {
        Plugin p = new Plugin();
        p.id = DEFAULT_ID;
        p.name = "BRIDGE_OK 探针";
        p.enabled = true;
        List<Plugin> one = new ArrayList<Plugin>();
        one.add(p);
        return serialize(one);
    }

    public static List<Plugin> parse(String text) {
        List<Plugin> out = new ArrayList<Plugin>();
        if (text == null) return out;
        for (String line : text.split("\n")) {
            if (line.trim().isEmpty()) continue;
            List<String> f = splitEscaped(line);
            if (f.size() < 4) continue;
            Plugin p = new Plugin();
            p.id = f.get(0).trim();
            if (p.id.isEmpty() || p.id.startsWith("#")) continue;
            p.enabled = "1".equals(f.get(1).trim());
            p.target = f.get(2).trim();
            String ty = f.get(3).trim();
            p.type = TYPE_METHOD_LOG.equals(ty) ? TYPE_METHOD_LOG
                    : TYPE_METHOD_HOOK.equals(ty) ? TYPE_METHOD_HOOK
                    : TYPE_UI_PROBE.equals(ty) ? TYPE_UI_PROBE
                    : TYPE_TOAST.equals(ty) ? TYPE_TOAST : TYPE_PROBE;
            if (f.size() > 4) p.name = f.get(4);
            if (f.size() > 5) p.cls = f.get(5).trim();
            if (f.size() > 6) p.method = f.get(6).trim();
            if (f.size() > 7) p.text = f.get(7);
            if (f.size() > 8) p.returnSpec = f.get(8); // 保真：string 值尾随空格不丢，kind 解析时再 trim
            if (f.size() > 9) p.logArgs = "1".equals(f.get(9).trim());
            if (f.size() > 10) p.signature = f.get(10).trim();
            out.add(p);
        }
        return out;
    }

    public static String serialize(List<Plugin> plugins) {
        StringBuilder sb = new StringBuilder();
        for (Plugin p : plugins) {
            sb.append(esc(p.id)).append('\t')
              .append(p.enabled ? "1" : "0").append('\t')
              .append(esc(p.target)).append('\t')
              .append(esc(p.type)).append('\t')
              .append(esc(p.name)).append('\t')
              .append(esc(p.cls)).append('\t')
              .append(esc(p.method)).append('\t')
              .append(esc(p.text)).append('\t')
              .append(esc(p.returnSpec)).append('\t')
              .append(p.logArgs ? "1" : "0").append('\t')
              .append(esc(p.signature)).append('\n');
        }
        return sb.toString();
    }

    /** 配置序号：首行 `#meta\t<seq>`；无/坏序号按 0（旧版配置）。 */
    public static long seqOf(String text) {
        if (text == null) return 0;
        int nl = text.indexOf('\n');
        String first = (nl < 0 ? text : text.substring(0, nl)).trim();
        if (!first.startsWith("#meta\t")) return 0;
        try {
            long v = Long.parseLong(first.substring(6).trim());
            return v > 0 ? v : 0;
        } catch (Exception e) { return 0; }
    }

    /** 给配置文本打序号（剥掉旧 #meta 行与 #warn 行后加新首行）。 */
    public static String withSeq(String text, long seq) {
        StringBuilder body = new StringBuilder();
        if (text != null) {
            for (String line : text.split("\n")) {
                String t = line.trim();
                if (t.startsWith("#meta\t") || t.startsWith("#warn\t"))
                    continue;
                if (line.isEmpty() && body.length() == 0) continue;
                body.append(line).append('\n');
            }
        }
        return "#meta\t" + seq + "\n" + body.toString();
    }

    /** 下一个序号：两边现有最大值+1（任一为 null 按 0）。 */
    public static long nextSeq(String a, String b) {
        return Math.max(seqOf(a), seqOf(b)) + 1;
    }

    /**
     * 首次落盘判定（纯逻辑）：配置文件不存在（existing==null 且
     * 文件确实不存在，由调用方确认，损坏文件不算不存在）时返回
     * 应落盘的默认探针文本（序号=prefs 现有序号+1，盖过任何旧
     * prefs 残留）；文件已存在（含空文件=删光插件）返回 null，
     * 不覆盖、不复活默认探针。
     */
    public static String firstPersistText(String existingFileText,
                                          String prefsText) {
        if (existingFileText != null) return null;
        return withSeq(defaultText(), nextSeq(null, prefsText));
    }

    /**
     * 注入端双通道取新（纯逻辑）：
     * - fileReachable=true 表示 Provider 查询成功拿到行（文件
     *   文本可为 null=文件不存在）：文件不存在一律 fail-closed
     *   返回 null，绝不拿 prefs 残留复活（正常路径 prefs 必有
     *   对应文件，文件没了说明配置已被清/删）；文件存在则按
     *   seq 取新者，同 seq（含旧版双 0）以文件为准。
     * - fileReachable=false 表示 Provider 查不到（包可见性/超时/
     *   异常，无法核对新鲜度）：退回 prefs 文本（可为 null=
     *   两路皆无，fail-closed）。这是 XSharedPreferences 主通道
     *   的存在意义，不能因 Provider 不可见就全关插件；prefs
     *   同步持续失败且 Provider 又不可见时旧配置可能残留，
     *   靠保存端同步失败警告+作废旧 prefs 兜底（见 MainActivity）。
     */
    public static String chooseConfig(String prefsText, String fileText,
                                      boolean fileReachable) {
        if (!fileReachable) return prefsText;
        if (fileText == null) return null;
        if (prefsText == null) return fileText;
        return seqOf(prefsText) > seqOf(fileText) ? prefsText : fileText;
    }

    /**
     * 工坊打开插件中心时双通道修复方向（纯逻辑）：
     * 0=两边一致不用修；1=文件较新/同序号，把文件同步到 prefs；
     * 2=prefs 序号更新，把 prefs 写回文件（显示与注入端取新一致，
     * 绝不拿旧文件覆盖较新 prefs 使已关插件复活）。
     * prefs 为 null（从未同步/同步失败被作废）按 1 修复。
     */
    public static int reconcileAction(String prefsText, String fileText) {
        if (fileText == null) return 0;
        if (fileText.equals(prefsText)) return 0;
        if (prefsText != null && seqOf(prefsText) > seqOf(fileText))
            return 2;
        return 1;
    }

    /** 屏幕提示文字：配置为空/纯空白时用默认「注入成功」，限长防刷屏。 */
    public static String toastText(Plugin p) {
        String t = p == null || p.text == null ? "" : p.text.trim();
        if (t.isEmpty()) return DEFAULT_TOAST_TEXT;
        return t.length() > 100 ? t.substring(0, 100) : t;
    }

    /**
     * 同步状态判定（纯逻辑，v3.9.1）：
     * fileOk=文件落盘回读校验通过；serviceConnected=libxposed service
     * 已绑定（模块已启用才有）；remoteOk=RemotePreferences 写入并回读
     * 一致；localOk=本地 prefs 镜像写入回读一致。
     * 返回 "ok"（主通道 RemotePreferences 已确认）/
     * "file_only"（文件已落盘但 service 未连接，靠 Provider 兜底+
     * 服务后到补同步，不能宣称已同步到注入主通道）/
     * "partial"（service 已连接但 RemotePreferences 同步失败）/
     * "failed"（文件都没落盘校验通过）。
     */
    public static String syncVerdict(boolean fileOk,
            boolean serviceConnected, boolean remoteOk, boolean localOk) {
        if (!fileOk) return "failed";
        if (!serviceConnected) return "file_only";
        return remoteOk ? "ok" : "partial";
    }

    /**
     * 插件身份键（去重/回调门控用，v3.9.3）：id 之外把类型、目标、
     * 类、方法、toast 文字都算进去。同一 id 改了类名/方法名/提示
     * 文字就是新身份：新 Hook 会重新装，旧 Hook 回调因身份不在
     * 当前配置里被门控跳过，不再靠 id 去重把改动吞掉。
     */
    public static String identityKey(Plugin p) {
        if (p == null) return "";
        String text = TYPE_TOAST.equals(p.type) ? toastText(p) : p.text;
        return esc(p.id) + "\t" + esc(p.type) + "\t" + esc(p.target)
                + "\t" + esc(p.cls) + "\t" + esc(p.method)
                + "\t" + esc(text == null ? "" : text)
                + "\t" + esc(p.returnSpec == null ? "" : p.returnSpec)
                + "\t" + (p.logArgs ? "1" : "0")
                + "\t" + esc(p.signature == null ? "" : p.signature);
    }

    /** 类型描述符（基本类型/类/数组，void 仅返回值由调用方限）。 */
    public static String typeDescriptor(Class<?> c) {
        if (c == null) return "";
        if (c.isArray()) return "[" + typeDescriptor(c.getComponentType());
        if (c == boolean.class) return "Z";
        if (c == byte.class) return "B";
        if (c == char.class) return "C";
        if (c == short.class) return "S";
        if (c == int.class) return "I";
        if (c == long.class) return "J";
        if (c == float.class) return "F";
        if (c == double.class) return "D";
        if (c == void.class) return "V";
        return "L" + c.getName().replace('.', '/') + ";";
    }

    /** 方法描述符签名 (参数)返回值，如 (Ljava/lang/String;I)Z。 */
    public static String methodSignature(java.lang.reflect.Method m) {
        if (m == null) return "";
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> pt : m.getParameterTypes())
            sb.append(typeDescriptor(pt));
        return sb.append(')').append(typeDescriptor(m.getReturnType()))
                .toString();
    }

    /** 签名规格校验：空=不过滤；否则须为 (参数描述符)返回描述符。 */
    public static String signatureError(String sig) {
        if (sig == null || sig.trim().isEmpty()) return null;
        String s = sig.trim();
        if (!s.startsWith("(")) return "signature 须形如 (Ljava/lang/String;I)Z";
        int close = s.indexOf(')');
        if (close < 0) return "signature 缺 )";
        int[] pos = {1};
        while (pos[0] < close) {
            String e = descriptorAt(s, pos, false);
            if (e != null) return "signature 参数: " + e;
        }
        if (pos[0] != close) return "signature 参数描述符不完整";
        pos[0] = close + 1;
        String e = descriptorAt(s, pos, true);
        if (e != null) return "signature 返回值: " + e;
        if (pos[0] != s.length()) return "signature 返回值后有多余字符";
        return null;
    }

    private static String descriptorAt(String s, int[] pos,
                                       boolean allowVoid) {
        if (pos[0] >= s.length()) return "缺描述符";
        char c = s.charAt(pos[0]);
        if ("ZBCSIJFD".indexOf(c) >= 0) { pos[0]++; return null; }
        if (c == 'V') {
            if (!allowVoid) return "void 不能作参数";
            pos[0]++; return null;
        }
        if (c == '[') {
            pos[0]++;
            return descriptorAt(s, pos, false);
        }
        if (c == 'L') {
            int semi = s.indexOf(';', pos[0]);
            if (semi <= pos[0] + 1) return "类描述符须形如 L包/类;";
            String name = s.substring(pos[0] + 1, semi);
            if (name.indexOf('.') >= 0 || name.indexOf('(') >= 0
                    || name.indexOf(')') >= 0)
                return "类描述符用 / 分隔包名: L" + name + ";";
            pos[0] = semi + 1;
            return null;
        }
        return "未知描述符字符 " + c;
    }

    /** 签名过滤：空规格全匹配；非法规格不匹配（不静默全 hook）。 */
    public static boolean signatureMatches(String sig,
                                           java.lang.reflect.Method m) {
        if (sig == null || sig.trim().isEmpty()) return true;
        if (signatureError(sig) != null) return false;
        return sig.trim().equals(methodSignature(m));
    }

    /**
     * 继承方法解析（v4.4.19）：插件填子类、方法实际声明在父类/
     * 接口时也能 Hook，不再只查 getDeclaredMethods 报无此方法。
     * 顺序：目标类→父类链→接口（类声明优先于接口 default，
     * 与 Java 派发一致）；同名同参数（不含返回值，协变重写）
     * 只取最近声明，防父子类双装拦截器重复触发。跳过
     * synthetic/bridge/abstract（无方法体）；继承来的 private
     * 不取（那不是子类成员，Hook 它会波及所有子类），包私有
     * 只在与目标类同包时取。签名过滤沿用 signatureMatches。
     * 某层 getDeclaredMethods 因参数类型缺失抛 LinkageError
     * 时跳过该层继续，不让一层坏掉全盘失败。
     */
    public static List<java.lang.reflect.Method> resolveHookMethods(
            Class<?> clazz, String name, String signature) {
        List<java.lang.reflect.Method> out =
                new ArrayList<java.lang.reflect.Method>();
        if (clazz == null || name == null || name.isEmpty()) return out;
        List<Class<?>> order = new ArrayList<Class<?>>();
        for (Class<?> c = clazz; c != null; c = c.getSuperclass())
            order.add(c);
        // 接口 BFS：类链各层接口及其父接口，排在类链之后
        java.util.Set<Class<?>> seenIface =
                new java.util.HashSet<Class<?>>();
        List<Class<?>> queue = new ArrayList<Class<?>>();
        for (Class<?> c : order)
            for (Class<?> i : c.getInterfaces())
                if (seenIface.add(i)) queue.add(i);
        for (int qi = 0; qi < queue.size(); qi++) {
            Class<?> i = queue.get(qi);
            order.add(i);
            for (Class<?> p : i.getInterfaces())
                if (seenIface.add(p)) queue.add(p);
        }
        java.util.Set<String> seenSig = new java.util.HashSet<String>();
        String targetPkg = packageOf(clazz);
        for (Class<?> decl : order) {
            java.lang.reflect.Method[] ms;
            try { ms = decl.getDeclaredMethods(); }
            catch (Throwable t) { continue; }
            for (java.lang.reflect.Method m : ms) {
                if (!name.equals(m.getName())) continue;
                if (m.isSynthetic() || m.isBridge()) continue;
                int mod = m.getModifiers();
                if (java.lang.reflect.Modifier.isAbstract(mod)) continue;
                if (decl != clazz) {
                    if (java.lang.reflect.Modifier.isPrivate(mod))
                        continue;
                    boolean pkgPrivate =
                            !java.lang.reflect.Modifier.isPublic(mod)
                            && !java.lang.reflect.Modifier.isProtected(mod);
                    if (pkgPrivate && !targetPkg.equals(packageOf(decl)))
                        continue;
                }
                if (!signatureMatches(signature, m)) continue;
                String sig = methodSignature(m);
                String key = name + sig.substring(0, sig.indexOf(')') + 1);
                if (!seenSig.add(key)) continue;
                out.add(m);
            }
        }
        return out;
    }

    private static String packageOf(Class<?> c) {
        String n = c.getName();
        int dot = n.lastIndexOf('.');
        return dot < 0 ? "" : n.substring(0, dot);
    }

    /**
     * 动态类有界重试间隔（v4.4.19）：目标类在 packageReady/
     * attach 时还没加载（动态 dex/懒加载）时，旧逻辑只靠
     * attach 兜底重试一次，之后永不生效。attempt 为已重试
     * 次数（0 起），返回下次延迟 ms；超限返回 -1 停止，
     * 不无限轮询目标进程。
     */
    public static long hookRetryDelayMs(int attempt) {
        long[] delays = {2000L, 5000L, 15000L, 30000L};
        if (attempt < 0 || attempt >= delays.length) return -1L;
        return delays[attempt];
    }

    /**
     * 回调门控（纯逻辑）：该插件身份是否仍在当前生效清单里。
     * 旧配置先装的 Hook 撤不掉，靠回调时查这里：插件被关掉、
     * 删除、改类/方法/文字后，旧回调直接放行原方法、不打日志、
     * 不弹 Toast（v3.9.3 评审：同步失败时远端旧配置先装 Hook，
     * Provider 新配置关掉的插件不能继续生效）。
     */
    public static boolean isCurrent(List<Plugin> current, Plugin p) {
        if (current == null || p == null) return false;
        String key = identityKey(p);
        for (Plugin q : current)
            if (q.enabled && key.equals(identityKey(q))) return true;
        return false;
    }

    /** 对某包生效的插件子集 */
    public static List<Plugin> applicable(List<Plugin> all, String pkg) {
        List<Plugin> out = new ArrayList<Plugin>();
        for (Plugin p : all) if (p.appliesTo(pkg)) out.add(p);
        return out;
    }

    /** 返回值规格 type:value（boolean/int/long/float/double/string/null/void）。 */
    public static Object convertReturn(String spec, Class<?> rt) {
        if (spec == null || spec.trim().isEmpty()) throw new IllegalArgumentException("empty returnSpec");
        String t=spec.trim(); int i=t.indexOf(':'); String kind=(i<0?t:t.substring(0,i)).trim().toLowerCase();
        String v=i<0?"":t.substring(i+1);
        if ("void".equals(kind)) { if(rt!=Void.TYPE) throw new IllegalArgumentException("return type not void"); return null; }
        if ("null".equals(kind)) { if(rt.isPrimitive()) throw new IllegalArgumentException("primitive cannot null"); return null; }
        if ("boolean".equals(kind)) { if(rt!=Boolean.TYPE&&rt!=Boolean.class) throw new IllegalArgumentException("return type not boolean"); String bv=v.trim();
        if(!"true".equalsIgnoreCase(bv)&&!"false".equalsIgnoreCase(bv))
            throw new IllegalArgumentException("boolean returnSpec only true/false: "+v);
        return Boolean.valueOf("true".equalsIgnoreCase(bv)); }
        if ("int".equals(kind)||"integer".equals(kind)) { if(rt!=Integer.TYPE&&rt!=Integer.class) throw new IllegalArgumentException("return type not int"); return Integer.valueOf(v.trim()); }
        if ("long".equals(kind)) { if(rt!=Long.TYPE&&rt!=Long.class) throw new IllegalArgumentException("return type not long"); return Long.valueOf(v.trim()); }
        if ("float".equals(kind)) { if(rt!=Float.TYPE&&rt!=Float.class) throw new IllegalArgumentException("return type not float"); return Float.valueOf(v.trim()); }
        if ("double".equals(kind)) { if(rt!=Double.TYPE&&rt!=Double.class) throw new IllegalArgumentException("return type not double"); return Double.valueOf(v.trim()); }
        if ("string".equals(kind)) { if(rt!=String.class&&rt!=CharSequence.class&&rt!=Object.class) throw new IllegalArgumentException("return type not String"); return v; }
        throw new IllegalArgumentException("unsupported returnSpec: "+kind);
    }
    public static String formatValue(Object v) {
        if (v==null) return "null";
        String t;
        try { t=v.getClass().isArray() ? java.util.Arrays.deepToString(new Object[]{v}) : String.valueOf(v); }
        catch(Throwable e){ t="<"+v.getClass().getName()+">"; }
        t=t.replace('\n',' ').replace('\r',' ');
        return t.length()>200?t.substring(0,200)+"…":t;
    }
    public static String formatArgs(Object[] args) {
        if(args==null||args.length==0)return "[]";
        StringBuilder sb=new StringBuilder("[");
        for(int i=0;i<args.length;i++){if(i>0)sb.append(", ");sb.append(formatValue(args[i]));}
        return sb.append(']').toString();
    }
    static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\t", "\\t")
                .replace("\n", "\\n").replace("\r", "\\r");
    }

    static List<String> splitEscaped(String line) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < line.length()) {
                char n = line.charAt(++i);
                cur.append(n == 't' ? '\t' : n == 'n' ? '\n'
                        : n == 'r' ? '\r' : n);
            } else if (c == '\t') {
                out.add(cur.toString());
                cur.setLength(0);
            } else cur.append(c);
        }
        out.add(cur.toString());
        return out;
    }
}
