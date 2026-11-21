package com.yt.ai.domain.workflow;
import com.yt.ai.domain.workflow.webhook.WebhookAccessPolicy;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class WebhookAccessPolicyTest {
    @Test void ipAndCidrSupportIpv4Ipv6AndRejectHostnames() {
        var rules=WebhookAccessPolicy.validateIps(List.of(" 192.168.1.0/24 ","2001:db8::/64","::1"));
        assertTrue(WebhookAccessPolicy.allowed("192.168.1.20",rules));
        assertFalse(WebhookAccessPolicy.allowed("192.168.2.20",rules));
        assertTrue(WebhookAccessPolicy.allowed("2001:db8::23",rules));
        assertFalse(WebhookAccessPolicy.allowed("2001:db9::23",rules));
        assertTrue(WebhookAccessPolicy.allowed("::1",rules));
        for(String bad:List.of("localhost","999.1.1.1","1.2.3.4/33","2001:db8::/129","1.2.3.4/-1","*"))
            assertThrows(IllegalArgumentException.class,()->WebhookAccessPolicy.validateIps(List.of(bad)));
    }
    @Test void ignoresSpoofedForwardedHeadersUnlessSocketPeerIsTrusted() {
        assertEquals("203.0.113.7",WebhookAccessPolicy.clientIp("203.0.113.7","192.168.1.20",List.of()));
        assertEquals("203.0.113.7",WebhookAccessPolicy.clientIp("203.0.113.7","192.168.1.20",List.of("127.0.0.1")));
        assertEquals("192.168.1.20",WebhookAccessPolicy.clientIp("127.0.0.1","203.0.113.99, 192.168.1.20",List.of("127.0.0.1")));
        assertEquals("203.0.113.7",WebhookAccessPolicy.clientIp("127.0.0.1","203.0.113.7, 10.0.0.2",List.of("127.0.0.1","10.0.0.0/24")));
    }
    @Test void validatesBaseUrlWithoutCredentialsOrQueryAndPreservesProxyPrefix() {
        assertEquals("https://edi.example.com/edi",WebhookAccessPolicy.baseUrl("https://edi.example.com/edi/"));
        assertEquals("",WebhookAccessPolicy.baseUrl(""));
        for(String bad:List.of("javascript:alert(1)","https://user:secret@example.com","https://edi.example.com?q=1","https://edi.example.com#x","not-a-url"))
            assertThrows(IllegalArgumentException.class,()->WebhookAccessPolicy.baseUrl(bad));
    }
}
