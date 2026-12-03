package dmmessenger.groups;

import dmmessenger.config.PasswordPolicy;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;

final class PasswordHasher {
    private static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final int SALT_BYTES = 16;
    private static final int KEY_BYTES = 32;
    private static final String PREFIX = "pbkdf2-sha256$v1$";
    private static final int MAX_ITERATION_DIGITS = Integer.toString(PasswordPolicy.MAX_ITERATIONS).length();
    private static final int SALT_AND_KEY_LENGTH = SALT_BYTES * 2 + KEY_BYTES * 2 + 2;
    private static final HexFormat HEX = HexFormat.of();
    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordHasher() {
    }

    static String hash(String password, int iterations) {
        if (!PasswordPolicy.supportsIterations(iterations)) {
            throw new IllegalArgumentException("Unsupported PBKDF2 iteration count");
        }
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        return PREFIX + iterations + "$" + HEX.formatHex(salt) + "$" + HEX.formatHex(deriveKey(password, salt, iterations));
    }

    static boolean hasSupportedFormat(String encoded) {
        return storedIterations(encoded) > 0;
    }

    private static int storedIterations(String encoded) {
        if (encoded == null || !encoded.startsWith(PREFIX)) return 0;
        int iterationEnd = encoded.length() - SALT_AND_KEY_LENGTH;
        int digits = iterationEnd - PREFIX.length();
        if (digits < 1 || digits > MAX_ITERATION_DIGITS || encoded.charAt(PREFIX.length()) == '0'
                || encoded.charAt(iterationEnd) != '$' || encoded.charAt(iterationEnd + 1 + SALT_BYTES * 2) != '$') {
            return 0;
        }
        int iterations = 0;
        for (int i = PREFIX.length(); i < iterationEnd; i++) {
            char digit = encoded.charAt(i);
            if (digit < '0' || digit > '9') return 0;
            iterations = iterations * 10 + digit - '0';
        }
        return PasswordPolicy.supportsIterations(iterations) ? iterations : 0;
    }

    static boolean verify(String password, String encoded) {
        if (password == null) return false;
        int iterations = storedIterations(encoded);
        if (iterations == 0) return false;
        int saltStart = encoded.length() - SALT_AND_KEY_LENGTH + 1;
        int saltEnd = saltStart + SALT_BYTES * 2;
        byte[] salt;
        byte[] expected;
        try {
            salt = HEX.parseHex(encoded, saltStart, saltEnd);
            expected = HEX.parseHex(encoded, saltEnd + 1, encoded.length());
        } catch (IllegalArgumentException malformed) {
            return false;
        }
        return MessageDigest.isEqual(expected, deriveKey(password, salt, iterations));
    }

    private static byte[] deriveKey(String password, byte[] salt, int iterations) {
        char[] chars = password.toCharArray();
        PBEKeySpec spec = new PBEKeySpec(chars, salt, iterations, KEY_BYTES * 8);
        Arrays.fill(chars, '\0');
        try {
            return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("PBKDF2WithHmacSHA256 is unavailable", error);
        } finally {
            spec.clearPassword();
        }
    }
}
