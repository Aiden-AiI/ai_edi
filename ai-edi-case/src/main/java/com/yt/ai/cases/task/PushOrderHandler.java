package com.yt.ai.cases.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.yt.ai.domain.document.adapter.repository.IDocumentRepository;
import com.yt.ai.domain.document.model.entity.DocumentEntity;
import com.yt.ai.domain.document.model.entity.PurchaseOrder;
import com.yt.ai.domain.monitor.adapter.repository.IMessageRepository;
import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.platform.adapter.port.IDistributionPlatformPort;
import com.yt.ai.domain.task.model.entity.TaskEntity;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.exception.AppException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;

@Slf4j
@Service
public class PushOrderHandler implements ITaskHandler {

    private final IPartnerRepository partnerRepository;
    private final IDocumentRepository documentRepository;
    private final IDistributionPlatformPort distributionPlatformPort;
    private final ObjectMapper objectMapper;
    private final PushOrderPersistence persistence;

    public PushOrderHandler(IPartnerRepository partnerRepository,
                            IDocumentRepository documentRepository,
                            IMessageRepository messageRepository,
                            IDistributionPlatformPort distributionPlatformPort) {
        this(partnerRepository, documentRepository, messageRepository, distributionPlatformPort,
                new PushOrderPersistence(documentRepository, messageRepository));
    }

    @Autowired
    public PushOrderHandler(IPartnerRepository partnerRepository,
                            IDocumentRepository documentRepository,
                            IMessageRepository messageRepository,
                            IDistributionPlatformPort distributionPlatformPort,
                            PushOrderPersistence persistence) {
        this.persistence = persistence;
        this.partnerRepository = partnerRepository;
        this.documentRepository = documentRepository;
        this.distributionPlatformPort = distributionPlatformPort;
        this.objectMapper = new ObjectMapper();
        this.objectMapper.findAndRegisterModules();
        this.objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @Override
    public EdiEnum.TaskType type() {
        return EdiEnum.TaskType.PUSH_ORDER;
    }

    @Override
    public void handle(TaskEntity task) throws Exception {
        JsonNode payload = objectMapper.readTree(task.getPayload() == null ? "{}" : task.getPayload());
        String poNumber = text(payload, "poNumber");
        if (poNumber.isBlank()) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "任务缺少 poNumber");
        }
        Long messageId = payload.path("messageId").isNumber() ? payload.path("messageId").asLong() : null;
        String partnerCode = partnerCodeOf(task.getBizKey(), payload);

        PartnerEntity partner = partnerRepository.findByCode(partnerCode)
                .orElseThrow(() -> new AppException(ResponseCode.PARTNER_NOT_FOUND.getCode(),
                        ResponseCode.PARTNER_NOT_FOUND.getInfo()));
        DocumentEntity document = documentRepository.find(partnerCode, poNumber, EdiEnum.DocType.PO_850)
                .orElseThrow(() -> new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(),
                        "未找到采购订单 " + poNumber));

        if (document.getStatus() == EdiEnum.DocumentStatus.PUSHED) {
            log.info("order already pushed partner={} po={} ref={}", partnerCode, poNumber, document.getPlatformRef());
            return;
        }

        PurchaseOrder order = document.getContentJson() == null || document.getContentJson().isBlank()
                ? new PurchaseOrder()
                : objectMapper.readValue(document.getContentJson(), PurchaseOrder.class);
        if (order.getPoNumber() == null) {
            order.setPoNumber(poNumber);
        }

        String idempotencyKey = partnerCode + "+" + poNumber + "+" + text(payload, "stControl");
        IDistributionPlatformPort.CreateOrderResult result = distributionPlatformPort.createOrder(
                partnerCode, partner.getPlatformChannel(), idempotencyKey, order);

        if (result == null || result.skipped()
                || result.platformRef() == null || result.platformRef().isBlank()) {
            log.warn("platform push unconfirmed partner={} po={} reason=missing_delivery_confirmation",
                    partnerCode, poNumber);
            throw new AppException(ResponseCode.PLATFORM_ERROR.getCode(),
                    "分销平台未确认创建订单（调用被跳过或缺少平台单号），订单未标记为已推送");
        }

        try {
            persistence.commit(task, document, messageId, result.platformRef());
        } catch (RuntimeException persistenceFailure) {
            log.warn("legacy platform reply requires review task={} owner={} reference={} cause={}",
                    task.getId(), task.getOwner(), result.platformRef(), persistenceFailure.getClass().getSimpleName());
            // A confirmed external delivery must not be retried just because local persistence failed.
            throw new AppException(ResponseCode.TASK_ERROR.getCode(),
                    "平台已确认订单 " + result.platformRef() + "，本地写回未完成；请人工核对，禁止自动重发", persistenceFailure);
        }
    }

    private static String partnerCodeOf(String bizKey, JsonNode payload) {
        String fromPayload = text(payload, "partnerCode");
        if (!fromPayload.isBlank()) {
            return fromPayload;
        }
        if (bizKey == null) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "任务缺少 partnerCode");
        }
        int plus = bizKey.indexOf('+');
        if (plus <= 0) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "无法从 bizKey 解析 partnerCode");
        }
        return bizKey.substring(0, plus);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? "" : value.asText();
    }
}
