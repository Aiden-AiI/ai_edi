package com.yt.ai.infrastructure.security;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/** Legacy AES-GCM codec. Each caller retains its own key domain and input policy. */
public final class CredentialCipher {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final SecretKeySpec key;

    public CredentialCipher(String domain, String password) {
        try {
            byte[] derived = MessageDigest.getInstance("SHA-256")
                    .digest((domain + "\n" + password).getBytes(StandardCharsets.UTF_8));
            key = new SecretKeySpec(derived, "AES");
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Credential key derivation unavailable", failure);
        }
    }

    public String encrypt(String plain) throws GeneralSecurityException {
        byte[] iv = new byte[12];
        RANDOM.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
        return Base64.getEncoder().encodeToString(iv) + ":"
                + Base64.getEncoder().encodeToString(cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8)));
    }

    public String decrypt(String encodedIv, String encodedCiphertext) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Base64.getDecoder().decode(encodedIv)));
        return new String(cipher.doFinal(Base64.getDecoder().decode(encodedCiphertext)), StandardCharsets.UTF_8);
    }
}
