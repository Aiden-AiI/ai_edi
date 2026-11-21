package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.workflow.webhook.IWebhookRepository;
import com.yt.ai.infrastructure.dao.WebhookMapper;
import org.springframework.stereotype.Repository;

@Repository
public class WebhookRepository implements IWebhookRepository {
    private final WebhookMapper mapper;
    public WebhookRepository(WebhookMapper mapper) { this.mapper = mapper; }
    public Security get(Key key) { return mapper.get(key); }
    public boolean hasOtherNode(Key key) { return mapper.hasOtherNode(key); }
    public void save(Key key, Security value) { mapper.save(key,value); }
}
