package com.sean.code_review.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;

/**
 * Locks data before it is stored, with AES-256-GCM: without the key it can't be read, and a changed value is noticed.
 * New data always uses DATA_ENCRYPTION_KEY. Keys in DATA_ENCRYPTION_OLD_KEYS only open what they locked before.
 */
@Component
public class DataCipher {

    /** Locked text looks like {@code locked:v1:<key id>:<base64>}. The id says which key opens it. */
    public static final String PREFIX = "locked:v1:";
    public static final int KEY_ID_LENGTH = 8;
    private static final int NONCE = 12;

    private static final SecureRandom RANDOM = new SecureRandom();

    /** The first is the current one. */
    private final Map<String, byte[]> keys = new LinkedHashMap<>();

    public DataCipher(@Value("${app.data-key:}") String current, @Value("${app.old-data-keys:}") String old) {
        if (current.isBlank() && !old.isBlank()) {
            throw new IllegalStateException("DATA_ENCRYPTION_OLD_KEYS is set without DATA_ENCRYPTION_KEY");
        }
        if (!current.isBlank()) {
            add(current, "DATA_ENCRYPTION_KEY");
            Arrays.stream(old.split(",")).filter(k -> !k.isBlank()).forEach(k -> add(k, "DATA_ENCRYPTION_OLD_KEYS"));
        }
    }

    private void add(String base64, String setting) {
        byte[] key;
        try {
            key = Base64.getDecoder().decode(base64.strip());
        } catch (IllegalArgumentException e) {
            key = new byte[0];
        }
        if (key.length != 32) {
            // the value itself must never reach a log
            throw new IllegalStateException(setting + " must be 32 random bytes in base64. Make one with: openssl rand -base64 32");
        }
        keys.putIfAbsent(HexFormat.of().formatHex(derive(key, "id")).substring(0, KEY_ID_LENGTH), key);
    }

    /** False when no key is set. Text is then stored as it is. */
    public boolean isOn() {
        return !keys.isEmpty();
    }

    public boolean hasKey(String id) {
        return keys.containsKey(id);
    }

    /** What text locked with the current key starts with. */
    public String currentPrefix() {
        return PREFIX + currentId() + ":";
    }

    /** @param place where it is stored, such as "reviews.summary"; it only opens again for the same place */
    public String lock(String text, String place) {
        if (text == null || !isOn()) {
            return text;
        }
        return currentPrefix() + Base64.getEncoder().encodeToString(
                seal(keys.get(currentId()), text.getBytes(StandardCharsets.UTF_8), place));
    }

    /** Text that was stored before there was a key comes back unchanged. */
    public String open(String stored, String place) {
        if (stored == null || !stored.startsWith(PREFIX)) {
            return stored;
        }
        String[] parts = stored.substring(PREFIX.length()).split(":", 2);
        return new String(unseal(keyFor(parts[0]), Base64.getDecoder().decode(parts[1]), place), StandardCharsets.UTF_8);
    }

    public byte[] lock(byte[] data, String place) {
        byte[] sealed = seal(keys.get(currentId()), data, place);
        byte[] id = currentId().getBytes(StandardCharsets.US_ASCII);
        return ByteBuffer.allocate(id.length + sealed.length).put(id).put(sealed).array();
    }

    public byte[] open(byte[] stored, String place) {
        String id = new String(stored, 0, KEY_ID_LENGTH, StandardCharsets.US_ASCII);
        return unseal(keyFor(id), Arrays.copyOfRange(stored, KEY_ID_LENGTH, stored.length), place);
    }

    /** A short code that only this server can make for a value. */
    public String sign(String value) {
        return sign(keys.get(currentId()), value);
    }

    public boolean isSigned(String value, String code) {
        return keys.values().stream().anyMatch(key -> MessageDigest.isEqual(
                sign(key, value).getBytes(StandardCharsets.US_ASCII), code.getBytes(StandardCharsets.UTF_8)));
    }

    private static String sign(byte[] key, String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(derive(derive(key, "sign"), value));
    }

    private String currentId() {
        return keys.keySet().iterator().next();
    }

    private byte[] keyFor(String id) {
        byte[] key = keys.get(id);
        if (key == null) {
            throw new IllegalStateException("The key that locked this is not in DATA_ENCRYPTION_KEY or DATA_ENCRYPTION_OLD_KEYS");
        }
        return key;
    }

    /** The nonce goes in front. Each use of a key gets a key of its own, so one can't be used to attack another. */
    private static byte[] seal(byte[] key, byte[] data, String place) {
        byte[] nonce = new byte[NONCE];
        RANDOM.nextBytes(nonce);
        byte[] sealed = run(Cipher.ENCRYPT_MODE, key, nonce, data, 0, data.length, place);
        return ByteBuffer.allocate(NONCE + sealed.length).put(nonce).put(sealed).array();
    }

    private static byte[] unseal(byte[] key, byte[] stored, String place) {
        return run(Cipher.DECRYPT_MODE, key, Arrays.copyOf(stored, NONCE), stored, NONCE, stored.length - NONCE, place);
    }

    private static byte[] run(int mode, byte[] key, byte[] nonce, byte[] data, int from, int length, String place) {
        try {
            Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(mode, new SecretKeySpec(derive(key, "lock"), "AES"), new GCMParameterSpec(128, nonce));
            aes.updateAAD(place.getBytes(StandardCharsets.UTF_8));
            return aes.doFinal(data, from, length);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Stored data for " + place + " could not be " + (mode == Cipher.ENCRYPT_MODE ? "locked" : "opened"), e);
        }
    }

    private static byte[] derive(byte[] key, String purpose) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(purpose.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
