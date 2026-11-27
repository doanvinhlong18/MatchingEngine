package vn.softdreams.materialmatchingservice.habit;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

final class HabitKey {
    static final int VERSION = 1;

    private HabitKey() {}

    static String fromLexical(String lexicalKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(lexicalKey.getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder(64);
            for (byte value : digest) {
                key.append(Character.forDigit((value >>> 4) & 0xf, 16));
                key.append(Character.forDigit(value & 0xf, 16));
            }
            return key.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
