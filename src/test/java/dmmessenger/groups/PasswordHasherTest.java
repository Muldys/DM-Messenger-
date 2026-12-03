package dmmessenger.groups;

import dmmessenger.config.PasswordPolicy;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PasswordHasherTest {
    static final String OLD_HASH = "000102030405060708090a0b0c0d0e0f:"
            + "eb581f1a9a2011d2e99168e5483fc2c14c71a6df712c9403c6f8d0a21bed3a17";

    @Test
    void hashesUseRandomSaltsAndVerifyOnlyTheCorrectPassword() {
        String first = PasswordHasher.hash("пароль", PasswordPolicy.DEFAULTS.iterations());
        String second = PasswordHasher.hash("пароль", PasswordPolicy.DEFAULTS.iterations());
        assertNotEquals(first, second);
        assertTrue(PasswordHasher.verify("пароль", first));
        assertTrue(PasswordHasher.verify("пароль", second));
        assertFalse(PasswordHasher.verify("неверный пароль", first));
    }

    @Test
    void verifiesPbkdf2VectorAndRejectsLegacyOrMalformedEncodings() {
        String vector = "pbkdf2-sha256$v1$600000$000102030405060708090a0b0c0d0e0f$"
                + "e62a9945452bd65074706ded4c9cacb32d59ed2f85a196166b676b6a77a04dda";
        assertTrue(PasswordHasher.verify("пароль", vector));
        assertFalse(PasswordHasher.verify("pw", OLD_HASH));
        assertFalse(PasswordHasher.verify("пароль", null));
        assertFalse(PasswordHasher.verify("пароль", vector.replace("$v1$", "$v2$")));
        assertFalse(PasswordHasher.hasSupportedFormat(vector.replace("$600000$", "$99999$")));
        assertFalse(PasswordHasher.hasSupportedFormat(vector.replace("$600000$", "$2000001$")));
        assertFalse(PasswordHasher.hasSupportedFormat(vector.replace("$600000$", "$9999999999$")));
        assertFalse(PasswordHasher.verify("пароль", vector.replace("$600000$", "$100000$")));
        assertFalse(PasswordHasher.verify("пароль", vector.replace("000102", "Z00102")));
        assertFalse(PasswordHasher.verify("пароль", vector.substring(0, vector.length() - 1)));
    }
}
