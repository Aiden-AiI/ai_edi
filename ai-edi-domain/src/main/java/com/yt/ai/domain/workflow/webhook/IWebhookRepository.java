package com.yt.ai.domain.workflow.webhook;

import java.util.List;

/** Security belongs to a workflow's live entry node, never to partner communication settings. */
public interface IWebhookRepository {
    record Key(String partner, String workflow, String node) {}
    record Security(boolean authenticationRequired, boolean ipRestricted, List<String> allowedIps,
                    String tokenHash, boolean legacyToken, String publicBaseUrl) {
        public Security { allowedIps = List.copyOf(allowedIps); }
    }
    Security get(Key key);
    boolean hasOtherNode(Key key);
    void save(Key key, Security security);
}
