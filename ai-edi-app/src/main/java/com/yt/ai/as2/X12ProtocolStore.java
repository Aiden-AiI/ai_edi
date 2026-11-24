package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.X12Runtime.Configuration;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository;
import com.yt.ai.domain.x12.service.FunctionalAckPolicy;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Durable X12 policy and receipt registration; independent of the ACK sender. */
@Service
public class X12ProtocolStore {
 private final PartnerConfigurationService partners;
 private final IX12ProtocolRepository repository;
 private final ITranslationService translation;

 @Autowired
 public X12ProtocolStore(PartnerConfigurationService partners, IX12ProtocolRepository repository,
                         ITranslationService translation, Order850Database initialized) {
  this.partners=partners;
  this.repository=repository;
  this.translation=translation;
 }
    public Configuration configuration(String code) {
        partners.get(code);
        var value=repository.configuration(code);
        return value==null ? new Configuration(false,false,1440) : new Configuration(value.autoReply997(),value.require997(),value.ackTimeoutMinutes());
    }

    public Configuration configure(String code, Configuration configuration) {
        partners.get(code);
        if (configuration == null || configuration.autoReply997() == null
                || configuration.require997() == null || configuration.ackTimeoutMinutes() == null
                || configuration.ackTimeoutMinutes() < 1 || configuration.ackTimeoutMinutes() > 10080) {
            throw new IllegalArgumentException("Explicit ACK settings and timeout 1-10080 minutes are required");
        }
        repository.configure(code,new IX12ProtocolRepository.Configuration(configuration.autoReply997(),configuration.require997(),configuration.ackTimeoutMinutes()));
        return configuration;
    }

    private volatile PartnerGuideService partnerGuides;

    @Autowired(required = false)
    void attachPartnerGuides(PartnerGuideService partnerGuides) {
        this.partnerGuides = partnerGuides;
    }

    void inbound(String code, String source, byte[] payload) {
        var configuration = configuration(code);
        var docTypes = As2Runtime.classify(payload).docTypes();
        boolean hasInboundGuide =
                partnerGuides != null
                        && docTypes.stream()
                                .filter(dt -> !"997".equals(dt))
                                .anyMatch(dt -> partnerGuides.findActiveGuide(code, dt, "INBOUND").isPresent());
        if (!configuration.autoReply997() && !docTypes.contains("997") && !hasInboundGuide) {
            return;
        }
        repository.registerInbound(source, code, configuration.autoReply997(), System.currentTimeMillis());
    }

    public void outgoingEnvelope(String code,String event,X12Interchange interchange) {
        var configuration=configuration(code);
        for(var group:interchange.groups()) {
            boolean required=configuration.require997();
            String id=As2FileStore.hash((code+"\n"+event+"\n"+group.controlNumber()).getBytes(StandardCharsets.UTF_8));
            repository.registerExpected(id,code,event,group.functionalId(),group.controlNumber(),interchange.usageIndicator(),
                (required?"Awaiting 997; GS=":"997 not required; GS=")+group.controlNumber(),System.currentTimeMillis()+configuration.ackTimeoutMinutes()*60000L,System.currentTimeMillis(),
                new ObjectMapper().valueToTree(group.transactions().stream().map(t->new FunctionalAckPolicy.Transaction(t.transactionSetCode(),t.controlNumber())).toList()).toString(),required);
        }
    }
    void outgoing(String code, String event, byte[] payload) {
        var configuration = configuration(code);
        if (As2Runtime.classify(payload).docTypes().isEmpty()) {
            return;
        }
        var result = translation.parse(new ByteArrayInputStream(payload));
        if (result.hasErrors()) {
            throw new IllegalArgumentException("Cannot track ACK for invalid X12");
        }
        var interchange = result.interchange();
        for (var group : interchange.groups()) {
            boolean required=configuration.require997()&&!group.transactions().stream().allMatch(transaction -> "997".equals(transaction.transactionSetCode()));
            String id = As2FileStore.hash((code + "\n" + event + "\n" + group.controlNumber()).getBytes(StandardCharsets.UTF_8));
            repository.registerExpected(id,code,event,group.functionalId(),group.controlNumber(),interchange.usageIndicator(),
                    (required?"Awaiting 997; GS=":"997 not required; GS=")+group.controlNumber(),System.currentTimeMillis()+configuration.ackTimeoutMinutes()*60000L,System.currentTimeMillis(),
                    new ObjectMapper().valueToTree(group.transactions().stream().map(t->new FunctionalAckPolicy.Transaction(t.transactionSetCode(),t.controlNumber())).toList()).toString(),required);
        }
    }
}
