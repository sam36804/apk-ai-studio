package com.lvmancang.apkaistudio;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** 网关凭证存储：AES-GCM，密钥在 Android Keystore 内，不可导出。 */
final class SecretStore {
    private static final String ALIAS = "apkstudio_secrets";
    private static final String TRANSFORM = "AES/GCM/NoPadding";
    private final SharedPreferences prefs;

    SecretStore(Context ctx) {
        prefs = ctx.getSharedPreferences("secrets", Context.MODE_PRIVATE);
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        SecretKey k = (SecretKey) ks.getKey(ALIAS, null);
        if (k != null || !create) return k;
        KeyGenerator g = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return g.generateKey();
    }

    synchronized void put(String name, String value) throws Exception {
        Cipher c = Cipher.getInstance(TRANSFORM);
        c.init(Cipher.ENCRYPT_MODE, key(true));
        byte[] body = c.doFinal(value.getBytes("UTF-8"));
        String rec = Base64.encodeToString(c.getIV(), Base64.NO_WRAP) + ":"
                + Base64.encodeToString(body, Base64.NO_WRAP);
        if (!prefs.edit().putString(name, rec).commit())
            throw new java.io.IOException("凭证落盘失败");
    }

    /** 没有该条目返回空串；密文损坏或密钥丢失则抛错，不当作未配置。 */
    synchronized String get(String name) throws Exception {
        String rec = prefs.getString(name, "");
        if (rec.isEmpty()) return "";
        String[] p = rec.split(":");
        Cipher c = Cipher.getInstance(TRANSFORM);
        c.init(Cipher.DECRYPT_MODE, key(false),
                new GCMParameterSpec(128, Base64.decode(p[0], Base64.NO_WRAP)));
        return new String(c.doFinal(Base64.decode(p[1], Base64.NO_WRAP)),
                "UTF-8");
    }

    synchronized void remove(String name) {
        prefs.edit().remove(name).commit();
    }
}
