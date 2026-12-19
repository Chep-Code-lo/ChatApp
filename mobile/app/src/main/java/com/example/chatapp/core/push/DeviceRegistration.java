package com.example.chatapp.core.push;

import com.example.chatapp.core.storage.AuthSessionManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.json.JSONException;

/** Serializes PUTs for the same installation, even across login and token changes. */
final class DeviceRegistration {
    private final Path file;
    private final PushApi api;
    private AuthSessionManager.Handle registered;
    private String registeredToken;

    DeviceRegistration(Path directory, PushApi api) {
        this.file = directory.resolve("push-device-id");
        this.api = api;
    }

    synchronized void forget() {
        registered = null;
        registeredToken = null;
    }

    synchronized void sync(AuthSessionManager.Handle owner, String token, BooleanSupplier current)
            throws IOException, JSONException {
        if (!current.getAsBoolean() || owner.get() == null
                || (owner == registered && registeredToken.equals(token))) return;
        UUID id = installationId();
        if (!current.getAsBoolean()) return;
        api.register(owner, id, token);
        if (current.getAsBoolean() && owner.get() != null) {
            registered = owner;
            registeredToken = token;
        }
    }

    private UUID installationId() throws IOException {
        if (Files.exists(file) && Files.size(file) == 36) {
            try {
                return UUID.fromString(new String(Files.readAllBytes(file), StandardCharsets.US_ASCII));
            } catch (IllegalArgumentException corrupt) {
                // Recreate a malformed installation ID, never a user or session ID.
            }
        }
        UUID id = UUID.randomUUID();
        Path temp = Files.createTempFile(file.getParent(), "push-id-", ".tmp");
        try {
            Files.write(temp, id.toString().getBytes(StandardCharsets.US_ASCII));
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
        return id;
    }
}
