package com.yt.ai.as2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.yt.ai.config.As2Settings;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class QuickTunnelServiceTest {
    @Test
    void extractsTheLatestTryCloudflareOrigin() {
        String log = """
                INF Requesting new quick Tunnel on trycloudflare.com...
                |  https://old-name.trycloudflare.com  |
                https://terminal-publishing-initially-ethics.trycloudflare.com
                """;
        assertEquals("https://terminal-publishing-initially-ethics.trycloudflare.com", QuickTunnelService.extractUrl(log));
        assertNull(QuickTunnelService.extractUrl("no tunnel yet"));
    }

    @Test
    void writesTheNewOriginIntoTheSelfIdentity() throws Exception {
        As2Settings settings = new As2Settings();
        settings.setTunnelOrigin("http://127.0.0.1:18092");
        settings.setTunnelNginxConfig("docs/as2-interop/nginx-as2-tunnel.conf");
        As2Runtime runtime = mock(As2Runtime.class);
        QuickTunnelService.Host host = new QuickTunnelService.Host() {
            @Override
            public void ensureProxy(Path nginxConfig, int port) {
                assertEquals(18092, port);
            }

            @Override
            public String restartTunnel(String origin) {
                return "log https://fresh-tunnel.trycloudflare.com ready";
            }
        };
        new QuickTunnelService(settings, runtime, host).restartAndApply();
        verify(runtime).updatePublicAddress("https://fresh-tunnel.trycloudflare.com");
    }
}
