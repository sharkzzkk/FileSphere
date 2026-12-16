package io.github.abdurazaaqmohammed.feature.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Encrypts provider credentials with a non-exportable Android Keystore AES key. */
final class AiCredentialStore {
    private static final String ALIAS = "xfilemanager.ai.credentials.v1";
    private final SharedPreferences prefs;
    AiCredentialStore(Context context) { prefs = context.getSharedPreferences("ai_assistant_private", Context.MODE_PRIVATE); }

    String get(String key) {
        try {
            String encoded = prefs.getString(key, ""); if (encoded.isEmpty()) return "";
            byte[] packed = Base64.decode(encoded, Base64.NO_WRAP);
            byte[] iv = new byte[12]; System.arraycopy(packed, 0, iv, 0, iv.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, loadKey(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(packed, iv.length, packed.length - iv.length), StandardCharsets.UTF_8);
        } catch (Exception failure) { return ""; }
    }

    void put(String key, String value) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, loadKey());
            byte[] iv = cipher.getIV(), encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] packed = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, packed, 0, iv.length); System.arraycopy(encrypted, 0, packed, iv.length, encrypted.length);
            prefs.edit().putString(key, Base64.encodeToString(packed, Base64.NO_WRAP)).apply();
        } catch (Exception failure) { throw new IllegalStateException("Não foi possível proteger a chave de API", failure); }
    }

    private SecretKey loadKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
        java.security.Key existing = store.getKey(ALIAS, null);
        if (existing instanceof SecretKey) return (SecretKey) existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }
}
