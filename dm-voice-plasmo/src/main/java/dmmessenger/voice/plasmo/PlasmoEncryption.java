package dmmessenger.voice.plasmo;

import su.plo.voice.proto.data.encryption.EncryptionInfo;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.SecureRandom;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;

/** JCA implementation of the supported client's existing encryption format. */
final class PlasmoEncryption {
    private static final String AUDIO_CIPHER = "AES/CBC/PKCS5Padding";
    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    PlasmoEncryption() throws GeneralSecurityException {
        var generator = KeyGenerator.getInstance("AES");
        generator.init(128);
        key = generator.generateKey();
    }

    EncryptionInfo forPlayer(byte[] publicKey) throws GeneralSecurityException {
        var parsed = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(publicKey));
        if (!(parsed instanceof RSAPublicKey rsa) || rsa.getModulus().bitLength() < 2048
                || rsa.getModulus().bitLength() > 4096) throw new GeneralSecurityException("Unsupported client key");
        var wrapper = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        wrapper.init(Cipher.ENCRYPT_MODE, parsed);
        return new EncryptionInfo(AUDIO_CIPHER, wrapper.doFinal(key.getEncoded()));
    }

    byte[] decrypt(byte[] frame) throws GeneralSecurityException {
        if (frame.length < 32 || (frame.length & 15) != 0)
            throw new GeneralSecurityException("Invalid audio frame length");
        var cipher = Cipher.getInstance(AUDIO_CIPHER);
        cipher.init(Cipher.DECRYPT_MODE, key, new IvParameterSpec(frame, 0, 16));
        return cipher.doFinal(frame, 16, frame.length - 16);
    }

    byte[] encrypt(byte[] opus) throws GeneralSecurityException {
        byte[] iv = new byte[16];
        random.nextBytes(iv);
        var cipher = Cipher.getInstance(AUDIO_CIPHER);
        cipher.init(Cipher.ENCRYPT_MODE, key, new IvParameterSpec(iv));
        byte[] encrypted = cipher.doFinal(opus);
        byte[] result = Arrays.copyOf(iv, iv.length + encrypted.length);
        System.arraycopy(encrypted, 0, result, iv.length, encrypted.length);
        return result;
    }
}
