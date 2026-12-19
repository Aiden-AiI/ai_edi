package com.yt.ai.infrastructure.security;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CredentialCipherTest {

    @Test
    void encryptProducesV2WithRandomSaltAndRoundTrips() throws Exception {
        CredentialCipher cipher = new CredentialCipher("edi-connectors", "master-secret-key-0123456789");
        String first = cipher.encrypt("super-sensitive-api-key");
        String second = cipher.encrypt("super-sensitive-api-key");

        assertTrue(first.startsWith("v2:"), "New ciphertexts must carry v2 version prefix");
        assertEquals(4, first.split(":", -1).length);
        assertNotEquals(first, second, "Per-encryption random salt/IV must avoid identical ciphertexts");
        assertEquals("super-sensitive-api-key", cipher.decrypt(first));
        assertEquals("super-sensitive-api-key", cipher.decrypt(second));
        assertFalse(cipher.needsReencrypt(first));
    }

    @Test
    void crossDomainCiphertextRejectedByAad() throws Exception {
        String key = "shared-master-key-0123456789abcdef";
        CredentialCipher connectors = new CredentialCipher("edi-connectors", key);
        CredentialCipher models = new CredentialCipher("edi-ai-model", key);

        String ct = connectors.encrypt("token-abc");
        assertThrows(GeneralSecurityException.class, () -> models.decrypt(ct));
    }

    @Test
    void zeroDowntimeKeyRotationDecryptsV2AndLegacyV1() throws Exception {
        String oldKey = "old-keystore-password-1234567890";
        String newKey = "new-dedicated-master-key-9876543210";
        String domain = "edi-846-imap";

        // 1. Legacy v1 ciphertext (single-round unsalted SHA-256, iv:ct)
        String legacyV1 = encryptLegacyV1(domain, oldKey, "imap-legacy-pass");
        // 2. v2 ciphertext encrypted under oldKey
        CredentialCipher oldCipher = new CredentialCipher(domain, oldKey);
        String oldV2 = oldCipher.encrypt("imap-v2-old-pass");

        // 3. Rotation window: primary = newKey, previous = oldKey
        CredentialCipher rotatingCipher = new CredentialCipher(domain, newKey, oldKey);
        assertEquals("imap-legacy-pass", rotatingCipher.decrypt(legacyV1));
        assertTrue(rotatingCipher.needsReencrypt(legacyV1));
        assertEquals("imap-v2-old-pass", rotatingCipher.decrypt(oldV2));
        assertTrue(rotatingCipher.needsReencrypt(oldV2));

        // 4. Re-encrypt under newKey and drop previous key
        String reencrypted = rotatingCipher.encrypt("imap-v2-old-pass");
        assertFalse(rotatingCipher.needsReencrypt(reencrypted));
        CredentialCipher newOnlyCipher = new CredentialCipher(domain, newKey);
        assertEquals("imap-v2-old-pass", newOnlyCipher.decrypt(reencrypted));
        assertFalse(newOnlyCipher.needsReencrypt(reencrypted));
        assertThrows(GeneralSecurityException.class, () -> newOnlyCipher.decrypt(oldV2));
        assertThrows(GeneralSecurityException.class, () -> newOnlyCipher.decrypt(legacyV1));
    }

    @Test
    void malformedPayloadsRejectedWithCheckedException() {
        CredentialCipher cipher = new CredentialCipher("edi-connectors", "master-secret-key-0123456789");
        assertThrows(GeneralSecurityException.class, () -> cipher.decrypt(""));
        assertThrows(GeneralSecurityException.class, () -> cipher.decrypt("v2:only-two"));
        assertThrows(GeneralSecurityException.class, () -> cipher.decrypt("v2:!!!:!!!:!!!"));
        assertThrows(GeneralSecurityException.class, () -> cipher.decrypt("v2:::"));
        assertThrows(GeneralSecurityException.class, () -> cipher.decrypt("v2:AA==:AA==:AA=="));
        assertThrows(GeneralSecurityException.class, () -> cipher.decrypt("not-valid-colon-payload"));
        assertThrows(GeneralSecurityException.class, () -> cipher.decrypt("!!!:!!!"));
        assertTrue(cipher.needsReencrypt("v2:!!!:!!!:!!!"));
        assertTrue(cipher.needsReencrypt("v2:::"));
    }

    private static String encryptLegacyV1(String domain, String password, String plain) throws Exception {
        byte[] keyBytes = MessageDigest.getInstance("SHA-256")
                .digest((domain + "\n" + password).getBytes(StandardCharsets.UTF_8));
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keyBytes, "AES"), new GCMParameterSpec(128, iv));
        byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(iv) + ":" + Base64.getEncoder().encodeToString(ct);
    }
}
