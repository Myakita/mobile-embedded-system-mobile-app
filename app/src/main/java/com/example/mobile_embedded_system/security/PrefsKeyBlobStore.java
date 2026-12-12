package com.example.mobile_embedded_system.security;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Base64;

/**
 * {@link KeyBlobStore} на отдельном файле SharedPreferences. Значения — Base64 обёрнутых blob,
 * открытых ключей в файле нет; запись через commit(), чтобы ключ не потерялся при убийстве процесса.
 */
public class PrefsKeyBlobStore implements KeyBlobStore {

    private static final String PREFS_NAME = "mes_network_key_blobs";

    private final SharedPreferences prefs;

    public PrefsKeyBlobStore(Context context) {
        this(context, PREFS_NAME);
    }

    /** Тот же формат в другом файле настроек (например, {@link WipeSecretStore#PREFS_NAME}). */
    public PrefsKeyBlobStore(Context context, String prefsName) {
        this.prefs = context.getApplicationContext().getSharedPreferences(prefsName, Context.MODE_PRIVATE);
    }

    /** Длина networkId в имени записи исключает совпадения вида ("a#1", 2) и ("a", ...). */
    private static String prefKey(String networkId, long keyId) {
        String id = networkId == null ? "" : networkId;
        return id.length() + ":" + id + "#" + keyId;
    }

    @Override
    public boolean put(String networkId, long keyId, byte[] blob) {
        return prefs.edit().putString(prefKey(networkId, keyId), Base64.getEncoder().encodeToString(blob)).commit();
    }

    @Override
    public byte[] get(String networkId, long keyId) {
        String value = prefs.getString(prefKey(networkId, keyId), null);
        if (value == null) {
            return null;
        }
        try {
            return Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @Override
    public void remove(String networkId, long keyId) {
        prefs.edit().remove(prefKey(networkId, keyId)).commit();
    }

    @Override
    public void clear() {
        prefs.edit().clear().commit();
    }
}
