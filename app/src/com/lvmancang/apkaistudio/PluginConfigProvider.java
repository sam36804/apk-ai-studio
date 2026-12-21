package com.lvmancang.apkaistudio;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;

/**
 * 插件配置只读导出：目标进程（被注入应用）通过
 * content://com.lvmancang.apkaistudio.plugins/config 读取配置文本。
 * 目标进程读不了工坊私有目录、/sdcard 受分区存储限制，导出 Provider
 * 不需要目标应用任何权限即可读。只导出插件配置本身（名称/目标包/
 * 类名方法名），不含任何密钥与账目；写操作一律拒绝，配置只能在
 * 工坊界面里改。
 *
 * fail-closed：配置文件缺失/损坏/过大时 query 返回 null 行，
 * HookEntry 据此不启用任何探针，绝不回退默认探针使已禁用插件
 * 复活。默认探针只在工坊插件页首次展示时出现（readConfig），
 * 用户在界面保存一次后才对目标进程生效。
 */
public class PluginConfigProvider extends ContentProvider {
    public static final String AUTHORITY = "com.lvmancang.apkaistudio.plugins";
    public static final Uri CONFIG_URI =
            Uri.parse("content://" + AUTHORITY + "/config");
    static final String FILE_NAME = "lsposed_plugins.txt";
    /** 配置上限：异常大文件视为损坏，不整份读入内存。 */
    static final long MAX_CONFIG_BYTES = 256L * 1024L;

    static File configFile(android.content.Context ctx) {
        return new File(ctx.getFilesDir(), FILE_NAME);
    }

    /** 读配置原始文本；文件不存在返回 null，读失败/过大抛异常。 */
    private static String readRaw(android.content.Context ctx)
            throws Exception {
        File f = configFile(ctx);
        if (!f.isFile()) return null;
        if (f.length() > MAX_CONFIG_BYTES)
            throw new IllegalStateException(
                    "插件配置文件过大（" + f.length() + " 字节），视为损坏");
        InputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_CONFIG_BYTES)
                    throw new IllegalStateException(
                            "插件配置文件过大，视为损坏");
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), "UTF-8");
        } finally { in.close(); }
    }

    /**
     * 工坊界面读配置：文件不存在（从未保存）返回默认探针供展示；
     * 文件存在但读不到/过大抛 IllegalStateException，界面明示错误，
     * 不拿默认配置冒充现有配置（保存会覆盖旧配置）。
     */
    /** 是否已有落盘配置（文件存在即已保存，哪怕内容为空列表）。 */
    static boolean hasSavedConfig(android.content.Context ctx) {
        return configFile(ctx).isFile();
    }

    static String readConfig(android.content.Context ctx) {
        try {
            String text = readRaw(ctx);
            return text == null ? PluginConfig.defaultText() : text;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(
                    "插件配置文件读不到: " + e.getMessage(), e);
        }
    }

    /**
     * 目标进程读配置（fail-closed）：文件缺失/损坏/过大一律返回
     * null，HookEntry 不启用任何探针；空文件返回空串（无插件）。
     */
    static String readConfigForHook(android.content.Context ctx) {
        try {
            return readRaw(ctx);
        } catch (Exception e) {
            return null;
        }
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        MatrixCursor c = new MatrixCursor(new String[]{"config"});
        c.addRow(new Object[]{readConfigForHook(getContext())});
        return c;
    }

    @Override public String getType(Uri uri) { return "text/plain"; }
    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("只读");
    }
    @Override public int delete(Uri uri, String s, String[] a) {
        throw new UnsupportedOperationException("只读");
    }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) {
        throw new UnsupportedOperationException("只读");
    }
}
