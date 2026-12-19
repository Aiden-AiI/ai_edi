package com.yt.ai.infrastructure.security;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 凭据 AES-256-GCM 编解码器（v2 支持 PBKDF2WithHmacSHA256 随机盐 + 域 AAD 绑定 + 双密钥零停机轮换）：
 * - 新密文格式：{@code v2:<base64(16B salt)>:<base64(12B iv)>:<base64(ciphertext)>}
 * - 解密自动兼容旧密文格式 {@code <base64(iv)>:<base64(ciphertext)>}（单轮 SHA-256），并支持主密钥与旧密钥平滑回退。
 */
public final class CredentialCipher {

    public static final String VERSION_V2 = "v2";
    private static final int PBKDF2_ITERATIONS = 120_000;
    private static final int KEY_BITS = 256;
    private static final int SALT_BYTES = 16;
    private static final int IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final int MAX_CACHED_KEYS = 256;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final String domain;
    private final byte[] domainAad;
    private final String primaryPassword;
    private final String previousPassword;
    private final SecretKeySpec legacyPrimaryKey;
    private final SecretKeySpec legacyPreviousKey;
    private final Map<String, SecretKeySpec> derivedKeyCache = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, SecretKeySpec> eldest) {
                    return size() > MAX_CACHED_KEYS;
                }
            });

    public CredentialCipher(String domain, String password) {
        this(domain, password, null);
    }

    public CredentialCipher(String domain, String primaryPassword, String previousPassword) {
        this.domain = Objects.toString(domain, "");
        this.domainAad = this.domain.getBytes(StandardCharsets.UTF_8);
        this.primaryPassword = Objects.toString(primaryPassword, "");
        String cleanPrev = previousPassword == null ? "" : previousPassword;
        this.previousPassword = (cleanPrev.isBlank() || cleanPrev.equals(this.primaryPassword)) ? null : cleanPrev;
        this.legacyPrimaryKey = deriveLegacyKey(this.domain, this.primaryPassword);
        this.legacyPreviousKey = this.previousPassword == null ? null : deriveLegacyKey(this.domain, this.previousPassword);
    }

    public String encrypt(String plain) throws GeneralSecurityException {
        byte[] salt = new byte[SALT_BYTES];
        byte[] iv = new byte[IV_BYTES];
        RANDOM.nextBytes(salt);
        RANDOM.nextBytes(iv);
        String saltB64 = Base64.getEncoder().encodeToString(salt);
        SecretKeySpec key = deriveV2Key("P", primaryPassword, saltB64, salt, true);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        cipher.updateAAD(domainAad);
        byte[] ciphertext = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        return VERSION_V2 + ":" + saltB64 + ":"
                + Base64.getEncoder().encodeToString(iv) + ":"
                + Base64.getEncoder().encodeToString(ciphertext);
    }

    /** 统一解密入口：兼容 v2（主/旧密钥）与历史 v1（主/旧密钥）。 */
    public String decrypt(String encoded) throws GeneralSecurityException {
        if (encoded == null || encoded.isBlank()) {
            throw new GeneralSecurityException("Encrypted credential is blank");
        }
        if (encoded.startsWith(VERSION_V2 + ":")) {
            String[] parts = encoded.split(":", -1);
            if (parts.length != 4) {
                throw new GeneralSecurityException("Malformed v2 credential payload");
            }
            return decryptV2(parts[1], parts[2], parts[3]);
        }
        String[] parts = encoded.split(":", -1);
        if (parts.length != 2) {
            throw new GeneralSecurityException("Malformed legacy credential payload");
        }
        return decryptV1(parts[0], parts[1]);
    }

    /** 兼容既有 2 参调用方（若首位为 "v2" 则自动转发至 v2 解密）。 */
    public String decrypt(String encodedIv, String encodedCiphertext) throws GeneralSecurityException {
        if (VERSION_V2.equals(encodedIv)) {
            return decrypt(VERSION_V2 + ":" + Objects.toString(encodedCiphertext, ""));
        }
        return decryptV1(encodedIv, encodedCiphertext);
    }

    /** 若密文仍为历史 v1 格式，或仅能通过旧主密钥解密，则返回 true 提示可平滑重加密。 */
    public boolean needsReencrypt(String encoded) {
        if (encoded == null || !encoded.startsWith(VERSION_V2 + ":")) {
            return true;
        }
        String[] parts = encoded.split(":", -1);
        if (parts.length != 4) {
            return true;
        }
        try {
            decryptV2WithPassword("P", primaryPassword, parts[1], parts[2], parts[3]);
            return false;
        } catch (GeneralSecurityException ex) {
            return true;
        }
    }

    private String decryptV2(String saltB64, String ivB64, String ctB64) throws GeneralSecurityException {
        try {
            return decryptV2WithPassword("P", primaryPassword, saltB64, ivB64, ctB64);
        } catch (GeneralSecurityException primaryFailure) {
            if (previousPassword == null) {
                throw primaryFailure;
            }
            return decryptV2WithPassword("O", previousPassword, saltB64, ivB64, ctB64);
        }
    }

    private String decryptV2WithPassword(
            String keySlot, String password, String saltB64, String ivB64, String ctB64)
            throws GeneralSecurityException {
        byte[] salt;
        byte[] iv;
        byte[] ct;
        try {
            salt = Base64.getDecoder().decode(saltB64);
            iv = Base64.getDecoder().decode(ivB64);
            ct = Base64.getDecoder().decode(ctB64);
        } catch (IllegalArgumentException badBase64) {
            throw new GeneralSecurityException("Malformed base64 in v2 credential payload", badBase64);
        }
        if (salt.length != SALT_BYTES || iv.length != IV_BYTES || ct.length == 0) {
            throw new GeneralSecurityException("Invalid salt/IV length in v2 credential payload");
        }
        // 先验证 GCM 认证标签成功后再写入缓存，避免未认证/伪造密文驱逐合法缓存条目
        SecretKeySpec key = deriveV2Key(keySlot, password, saltB64, salt, false);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        try {
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        } catch (IllegalArgumentException badSpec) {
            throw new GeneralSecurityException("Invalid GCM parameters in v2 credential payload", badSpec);
        }
        cipher.updateAAD(domainAad);
        String plaintext = new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
        derivedKeyCache.put(keySlot + ":" + saltB64, key);
        return plaintext;
    }

    private String decryptV1(String encodedIv, String encodedCiphertext) throws GeneralSecurityException {
        byte[] iv;
        byte[] ct;
        try {
            iv = Base64.getDecoder().decode(encodedIv);
            ct = Base64.getDecoder().decode(encodedCiphertext);
        } catch (IllegalArgumentException badBase64) {
            throw new GeneralSecurityException("Malformed base64 in legacy credential payload", badBase64);
        }
        if (iv.length == 0 || ct.length == 0) {
            throw new GeneralSecurityException("Empty IV or ciphertext in legacy credential payload");
        }
        try {
            return decryptRawGcm(legacyPrimaryKey, iv, ct);
        } catch (GeneralSecurityException primaryFailure) {
            if (legacyPreviousKey == null) {
                throw primaryFailure;
            }
            return decryptRawGcm(legacyPreviousKey, iv, ct);
        }
    }

    private static String decryptRawGcm(SecretKeySpec key, byte[] iv, byte[] ct) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        try {
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        } catch (IllegalArgumentException badSpec) {
            throw new GeneralSecurityException("Invalid GCM parameters in legacy credential payload", badSpec);
        }
        return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
    }

    private SecretKeySpec deriveV2Key(String keySlot, String password, String saltB64, byte[] salt, boolean cacheOnDerive)
            throws GeneralSecurityException {
        String cacheKey = keySlot + ":" + saltB64;
        SecretKeySpec cached = derivedKeyCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        sha256.update(domainAad);
        sha256.update((byte) 0);
        sha256.update(salt);
        byte[] domainSalt = sha256.digest();
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), domainSalt, PBKDF2_ITERATIONS, KEY_BITS);
        byte[] encodedKey = null;
        try {
            encodedKey = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec)
                    .getEncoded();
            SecretKeySpec derived = new SecretKeySpec(encodedKey, "AES");
            if (cacheOnDerive) {
                derivedKeyCache.put(cacheKey, derived);
            }
            return derived;
        } finally {
            spec.clearPassword();
            if (encodedKey != null) {
                Arrays.fill(encodedKey, (byte) 0);
            }
        }
    }

    private static SecretKeySpec deriveLegacyKey(String domain, String password) {
        try {
            byte[] derived = MessageDigest.getInstance("SHA-256")
                    .digest((domain + "\n" + password).getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(derived, "AES");
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Credential key derivation unavailable", failure);
        }
    }
}
