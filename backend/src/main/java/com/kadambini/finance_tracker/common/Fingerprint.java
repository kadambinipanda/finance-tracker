package com.kadambini.finance_tracker.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class Fingerprint {
    private Fingerprint() {}

    public static String of(Object... fields) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (Object field : fields) {
                byte[] value = field.toString().getBytes(StandardCharsets.UTF_8);
                digest.update(Integer.toString(value.length).getBytes(StandardCharsets.UTF_8));
                digest.update((byte) ':');
                digest.update(value);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
