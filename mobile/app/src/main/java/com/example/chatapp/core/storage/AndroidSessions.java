package com.example.chatapp.core.storage;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.*;
import java.nio.file.*;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class AndroidSessions implements AuthSessionManager.Store {
    private static final String ALIAS = "qall.auth.session.v1";
    private static final String PROVIDER = "AndroidKeyStore";
    private static AuthSessionManager manager;
    private final Context app;

    private AndroidSessions(Context context) { app = context.getApplicationContext(); }

    public static synchronized AuthSessionManager get(Context context) {
        if (manager == null) manager = new AuthSessionManager(new AndroidSessions(context));
        return manager;
    }

    private Path path() { return new File(app.getNoBackupFilesDir(), ALIAS).toPath(); }

    private static KeyStore keys() throws GeneralSecurityException, IOException {
        KeyStore keys = KeyStore.getInstance(PROVIDER);
        keys.load(null);
        return keys;
    }

    private static SecretKey key(boolean create) throws GeneralSecurityException, IOException {
        SecretKey existing = (SecretKey) keys().getKey(ALIAS, null);
        if (existing != null) return existing;
        if (!create) throw new IOException("Missing session key");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER);
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return generator.generateKey();
    }

    @Override public void write(AuthSessionManager.Pair pair) throws IOException {
        Path target = path();
        Path temp = target.resolveSibling(ALIAS + ".tmp");
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            byte[] iv = cipher.getIV();
            if (iv.length != 12) throw new IOException("Invalid session IV");
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            try (DataOutputStream data = new DataOutputStream(buffer)) {
                data.writeLong(pair.accountId);
                data.writeUTF(pair.access);
                data.writeUTF(pair.refresh);
            }
            byte[] plaintext = buffer.toByteArray();
            byte[] encrypted;
            try {
                encrypted = cipher.doFinal(plaintext);
            } finally {
                Arrays.fill(plaintext, (byte) 0);
            }
            try (FileOutputStream out = new FileOutputStream(temp.toFile())) {
                out.write(iv);
                out.write(encrypted);
                out.getFD().sync();
            }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (GeneralSecurityException e) {
            throw new IOException("Session encryption failed", e);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Override public AuthSessionManager.Pair read() throws IOException {
        Path target = path();
        if (Files.notExists(target)) return null;
        if (Files.size(target) > 132000) throw new IOException("Invalid session size");
        byte[] bytes = Files.readAllBytes(target);
        if (bytes.length < 28) throw new IOException("Truncated session");
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, bytes, 0, 12));
            byte[] plaintext = cipher.doFinal(bytes, 12, bytes.length - 12);
            try (DataInputStream data = new DataInputStream(new ByteArrayInputStream(plaintext))) {
                AuthSessionManager.Pair pair = new AuthSessionManager.Pair(data.readLong(), data.readUTF(), data.readUTF());
                if (data.available() != 0) throw new IOException("Invalid session");
                return pair;
            } finally {
                Arrays.fill(plaintext, (byte) 0);
            }
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("Session unavailable", e);
        }
    }

    @Override public void clear() throws IOException {
        try {
            keys().deleteEntry(ALIAS);
        } catch (GeneralSecurityException e) {
            throw new IOException("Session key removal failed", e);
        } finally {
            Files.deleteIfExists(path());
            Files.deleteIfExists(path().resolveSibling(ALIAS + ".tmp"));
        }
    }
}
