package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SecretCipherCompatibilityTest {
    private static final String PASSWORD = "compat-test-password-17";
    private static final String PLAIN = "compat-secret-中文";
    // Fixed-IV fixtures created independently of the refactored implementation.
    private static final List<String> FIXTURES = List.of(
            "AAECAwQFBgcICQoL:kw2dTCZVWiWXQrEKq334XNeikihwf0GxNiMgVvp4bonI3Jwc",
            "AAECAwQFBgcICQoL:4cMEzRgOByeZQPmujCiNHY3/PPCRQJsfffBSQjiBFv69iy+4",
            "AAECAwQFBgcICQoL:ey5t7+URH7EZcYqnOtmwsWaM5vaqcLdfxEWiN7hAzRBAEN47");
    @TempDir Path directory;
    final Order850RuntimeTest helper = new Order850RuntimeTest();
    Order850Runtime orders;
    AiModelService model;
    AiSecretVault vault;

    @BeforeEach void setup() throws Exception {
        orders = helper.runtime(helper.partners(helper.partner()), new ObjectMapper(), directory.toString(), PASSWORD,
                (configuration, body, key) -> new Order850Runtime.Delivery(true, "local test"));
        model = new AiModelService(new ObjectMapper(), directory.toString(), PASSWORD, "", "https://example.com",
                "/v1/chat/completions", "", "test-model");
        vault = new AiSecretVault(PASSWORD);
    }
    @AfterEach void close() { helper.close(); }
    String decrypt(int domain, String value) {
        return switch (domain) {
            case 0 -> ReflectionTestUtils.invokeMethod(orders, "decrypt", value);
            case 1 -> ReflectionTestUtils.invokeMethod(model, "decrypt", value);
            default -> vault.open(value);
        };
    }
    String encrypt(int domain, String value) {
        return switch (domain) {
            case 0 -> ReflectionTestUtils.invokeMethod(orders, "encrypt", value);
            case 1 -> ReflectionTestUtils.invokeMethod(model, "encrypt", value);
            default -> vault.seal(value);
        };
    }
    @Test void allThreeLegacyDomainsDecryptExistingFixtures() {
        for (int i = 0; i < 3; i++) assertEquals(PLAIN, decrypt(i, FIXTURES.get(i)));
    }
    @Test void keyDomainsRemainIsolated() {
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) if (i != j) {
            int domain = i; String fixture = FIXTURES.get(j);
            assertThrows(Exception.class, () -> decrypt(domain, fixture));
        }
    }
    @Test void newCiphertextsUseVersionedV2FormatWithRandomSaltAndIv() {
        for (int i = 0; i < 3; i++) {
            String first = encrypt(i, PLAIN), second = encrypt(i, PLAIN);
            assertNotEquals(first, second);
            String[] parts = first.split(":", -1);
            assertEquals(4, parts.length);
            assertEquals("v2", parts[0]);
            assertEquals(16, Base64.getDecoder().decode(parts[1]).length);
            assertEquals(12, Base64.getDecoder().decode(parts[2]).length);
            assertEquals(PLAIN, decrypt(i, first));
            assertFalse(first.contains(PLAIN));
        }
    }
    @Test void emptyAndTrailingSeparatorBehaviorRemainsDomainSpecific() {
        assertEquals("", decrypt(1, null)); assertEquals("", decrypt(1, " "));
        assertThrows(Exception.class, () -> decrypt(0, ""));
        assertThrows(IllegalStateException.class, () -> decrypt(2, ""));
        assertEquals(PLAIN, decrypt(0, FIXTURES.get(0) + ":unused"));
        assertEquals(PLAIN, decrypt(1, FIXTURES.get(1) + ":unused"));
        assertThrows(IllegalStateException.class, () -> decrypt(2, FIXTURES.get(2) + ":unused"));
    }
    @Test void tamperedAndMalformedCiphertextsFailClosed() {
        for (int i = 0; i < 3; i++) {
            int domain = i;
            String[] parts = FIXTURES.get(i).split(":");
            byte[] damaged = Base64.getDecoder().decode(parts[1]); damaged[0] ^= 1;
            String tampered = parts[0] + ":" + Base64.getEncoder().encodeToString(damaged);
            assertThrows(Exception.class, () -> decrypt(domain, tampered));
            for (String malformed : List.of("missing-separator", "not-base64:invalid", "AA==:AA==")) {
                assertThrows(Exception.class, () -> decrypt(domain, malformed));
            }
        }
    }
    @Test void publicValidationIsPreserved() {
        assertThrows(IllegalArgumentException.class, () -> encrypt(0, "line\nbreak"));
        assertThrows(IllegalStateException.class, () -> new AiSecretVault("short").seal(PLAIN));
    }
}
