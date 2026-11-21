package com.yt.ai.cases.inbound;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.yt.ai.domain.document.adapter.repository.IDocumentRepository;
import com.yt.ai.domain.document.model.entity.DocumentEntity;
import com.yt.ai.domain.document.model.entity.PurchaseOrder;
import com.yt.ai.domain.mapping.service.IPurchaseOrderMapping;
import com.yt.ai.domain.monitor.adapter.repository.IMessageRepository;
import com.yt.ai.domain.monitor.model.entity.InterchangeEntity;
import com.yt.ai.domain.monitor.model.entity.MessageEntity;
import com.yt.ai.domain.monitor.service.MessageNoGenerator;
import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.storage.adapter.port.IFileStoragePort;
import com.yt.ai.domain.task.adapter.repository.ITaskRepository;
import com.yt.ai.domain.translation.model.valobj.X12FunctionalGroup;
import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.model.valobj.X12Transaction;
import com.yt.ai.domain.translation.model.valobj.X12ValidationError;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.domain.translation.service.ack.FunctionalAck997Builder;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.exception.AppException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Slf4j
@Service
public class InboundMessageService implements IInboundMessageService {

    private static final int BUFFER_SIZE = 8192;

    private final IPartnerRepository partnerRepository;
    private final IMessageRepository messageRepository;
    private final IFileStoragePort fileStorage;
    private final ITranslationService translationService;
    private final IPurchaseOrderMapping mapping;
    private final MessageNoGenerator messageNoGenerator;
    private final ObjectMapper objectMapper;
    private final InboundPersistence persistence;

    record TransactionDraft(X12FunctionalGroup group, X12Transaction transaction, EdiEnum.DocType docType,
                            String poNumber, DocumentEntity document, String mappingError) { }
    record PreparedInbound(PartnerEntity partner, MessageEntity inbound, X12Interchange interchange,
                           List<TransactionDraft> transactions, boolean validationErrors, EdiEnum.AckStatus ackStatus,
                           EdiEnum.MessageStatus status, LocalDateTime now, MessageEntity ack,
                           List<String> validationMessages) { }


    public InboundMessageService(IPartnerRepository partnerRepository,
                                 IMessageRepository messageRepository,
                                 ITaskRepository taskRepository,
                                 IDocumentRepository documentRepository,
                                 IFileStoragePort fileStorage,
                                 ITranslationService translationService,
                                 IPurchaseOrderMapping mapping,
                                 MessageNoGenerator messageNoGenerator) {
        this(partnerRepository, messageRepository, taskRepository, documentRepository, fileStorage,
                translationService, mapping, messageNoGenerator,
                new InboundPersistence(messageRepository, taskRepository, documentRepository));
    }

    @Autowired
    public InboundMessageService(IPartnerRepository partnerRepository,
                                 IMessageRepository messageRepository,
                                 ITaskRepository taskRepository,
                                 IDocumentRepository documentRepository,
                                 IFileStoragePort fileStorage,
                                 ITranslationService translationService,
                                 IPurchaseOrderMapping mapping,
                                 MessageNoGenerator messageNoGenerator,
                                 InboundPersistence persistence) {
        this.persistence = persistence;
        this.partnerRepository = partnerRepository;
        this.messageRepository = messageRepository;
        this.fileStorage = fileStorage;
        this.translationService = translationService;
        this.mapping = mapping;
        this.messageNoGenerator = messageNoGenerator;
        this.objectMapper = new ObjectMapper();
        this.objectMapper.findAndRegisterModules();
        this.objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @Override
    public InboundResult ingestX12(String partnerCode, InputStream x12, String as2MessageId) {
        if (partnerCode == null || partnerCode.isBlank()) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "partnerCode 不能为空");
        }
        if (x12 == null) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "X12 报文不能为空");
        }

        PartnerEntity partner = partnerRepository.findByCode(partnerCode)
                .orElseThrow(() -> new AppException(ResponseCode.PARTNER_NOT_FOUND.getCode(),
                        ResponseCode.PARTNER_NOT_FOUND.getInfo()));
        if (!partner.isEnabled()) {
            throw new AppException(ResponseCode.PARTNER_DISABLED.getCode(),
                    ResponseCode.PARTNER_DISABLED.getInfo());
        }

        var existing = as2MessageId == null || as2MessageId.isBlank()
                ? Optional.<MessageEntity>empty()
                : messageRepository.findByAs2MessageId(partnerCode, EdiEnum.Direction.INBOUND, as2MessageId);

        MessageEntity inbound = messageNoGenerator.newMessage(partnerCode, EdiEnum.Direction.INBOUND, partner.isShadow());
        inbound.setAs2MessageId(blankToNull(as2MessageId));
        inbound.setMdnStatus(EdiEnum.MdnStatus.NONE);

        Path inboundTemp = null;
        boolean inboundCommitted = false;
        try {
            inboundTemp = fileStorage.createTempFile("x12-in");
            CopyDigest copy = copyWithDigest(x12, inboundTemp);
            if (existing.isPresent()) return replay(existing.get(), partnerCode, inbound.getAs2MessageId(), copy);

            ITranslationService.ParseResult parseResult;
            try (InputStream parseIn = Files.newInputStream(inboundTemp)) {
                parseResult = translationService.parse(parseIn);
            } catch (AppException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                throw new AppException(ResponseCode.X12_PARSE_ERROR.getCode(),
                        ResponseCode.X12_PARSE_ERROR.getInfo(), ex);
            }
            if (parseResult == null || parseResult.interchange() == null) {
                throw new AppException(ResponseCode.X12_PARSE_ERROR.getCode(),
                        ResponseCode.X12_PARSE_ERROR.getInfo());
            }

            // Each preparation owns its files even if a generated message number later collides.
            String payloadPath = fileStorage.commit("x12/in", inbound.getMessageNo() + "-" + UUID.randomUUID() + ".x12", inboundTemp);
            inboundCommitted = true;

            List<X12ValidationError> errors = parseResult.errors() == null ? List.of() : parseResult.errors();
            EdiEnum.AckStatus ackStatus = FunctionalAck997Builder.overallStatus(errors);
            EdiEnum.MessageStatus messageStatus = parseResult.hasErrors()
                    ? EdiEnum.MessageStatus.REJECTED
                    : EdiEnum.MessageStatus.PARSED;
            LocalDateTime now = LocalDateTime.now();

            inbound.setPayloadPath(payloadPath);
            inbound.setPayloadSize(copy.size());
            inbound.setPayloadSha256(copy.sha256());
            inbound.setStatus(messageStatus);
            inbound.setCreateTime(now);
            inbound.setUpdateTime(now);
            if (parseResult.hasErrors()) {
                inbound.setErrorCode(ResponseCode.X12_VALIDATION_ERROR.getCode());
                inbound.setErrorMessage(joinErrorMessages(errors));
            }
            X12Interchange interchange = parseResult.interchange();
            var transactions = prepareTransactions(partner, interchange, parseResult.hasErrors(), now);
            MessageEntity ack = prepareFunctionalAck(partner, inbound, interchange, errors, now);
            try {
                return persistence.commit(new PreparedInbound(partner, inbound, interchange, transactions,
                        parseResult.hasErrors(), ackStatus, messageStatus, now, ack, errorMessages(errors)));
            } catch (InboundPersistence.DuplicateInboundIdentity collision) {
                // Do not try to recover inside a failed/ambient transaction or from a missing winner.
                if (TransactionSynchronizationManager.isActualTransactionActive()) throw collision;
                var winner = messageRepository.findByAs2MessageId(partnerCode, EdiEnum.Direction.INBOUND, inbound.getAs2MessageId());
                if (winner.isEmpty()) throw collision;
                return replay(winner.get(), partnerCode, inbound.getAs2MessageId(), copy);
            }
        } catch (AppException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new AppException(ResponseCode.STORAGE_ERROR.getCode(),
                    ResponseCode.STORAGE_ERROR.getInfo(), ex);
        } finally {
            if (inboundTemp != null && !inboundCommitted) {
                deleteQuietly(inboundTemp);
            }
        }
    }

    private List<TransactionDraft> prepareTransactions(PartnerEntity partner, X12Interchange interchange,
                                                       boolean validationErrors, LocalDateTime now) {
        List<TransactionDraft> drafts = new ArrayList<>();
        if (interchange.groups() == null) return List.of();
        for (X12FunctionalGroup group : interchange.groups()) {
            if (group.transactions() == null) continue;
            for (X12Transaction transaction : group.transactions()) {
                EdiEnum.DocType docType = EdiEnum.DocType.ofCode(transaction.transactionSetCode());
                String poNumber = extractPoNumber(docType, transaction);
                DocumentEntity document = null;
                String mappingError = null;
                if (docType == EdiEnum.DocType.PO_850 && !validationErrors) {
                    try {
                        PurchaseOrder order = mapping.toOrder(transaction);
                        String resolvedPo = order.getPoNumber() != null && !order.getPoNumber().isBlank()
                                ? order.getPoNumber() : poNumber;
                        document = DocumentEntity.builder()
                                .partnerCode(partner.getPartnerCode()).poNumber(resolvedPo)
                                .docType(EdiEnum.DocType.PO_850).direction(EdiEnum.Direction.INBOUND)
                                .status(EdiEnum.DocumentStatus.RECEIVED).lineCount(order.lineCount())
                                .totalQty(order.totalQty()).totalAmount(order.totalAmount()).contentJson(toJson(order))
                                .createTime(now).updateTime(now).build();
                    } catch (RuntimeException failure) {
                        log.warn("850 mapping failed partner={} po={}", partner.getPartnerCode(), poNumber, failure);
                        mappingError = (poNumber == null ? transaction.controlNumber() : poNumber) + ": " + failure.getMessage();
                    }
                }
                drafts.add(new TransactionDraft(group, transaction, docType, poNumber, document, mappingError));
            }
        }
        return List.copyOf(drafts);
    }

    private MessageEntity prepareFunctionalAck(PartnerEntity partner, MessageEntity inbound, X12Interchange interchange,
                                      List<X12ValidationError> errors, LocalDateTime now) throws IOException {
        List<X12Segment> ackSegments = FunctionalAck997Builder.build(interchange, errors);
        X12Interchange outboundX12;
        try {
            outboundX12 = translationService.wrapOutbound(partner, EdiEnum.DocType.FUNCTIONAL_ACK_997, ackSegments);
        } catch (AppException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new AppException(ResponseCode.X12_GENERATE_ERROR.getCode(),
                    ResponseCode.X12_GENERATE_ERROR.getInfo(), ex);
        }

        Path outboundTemp = null;
        boolean outboundCommitted = false;
        try {
            outboundTemp = fileStorage.createTempFile("x12-out");
            try (OutputStream out = Files.newOutputStream(outboundTemp)) {
                translationService.writeTo(outboundX12, out);
            }
            long outSize = Files.size(outboundTemp);
            String outSha = sha256File(outboundTemp);
            String outPath = fileStorage.commit("x12/out", inbound.getMessageNo() + "-997-" + UUID.randomUUID() + ".x12", outboundTemp);
            outboundCommitted = true;

            MessageEntity outbound = newAckMessage(partner, inbound.getMessageNo());
            outbound.setPayloadPath(outPath);
            outbound.setPayloadSize(outSize);
            outbound.setPayloadSha256(outSha);
            outbound.setStatus(EdiEnum.MessageStatus.PARSED);
            outbound.setMdnStatus(EdiEnum.MdnStatus.NONE);
            outbound.setShadow(false);
            outbound.setCreateTime(now);
            outbound.setUpdateTime(now);
            return outbound;
        } finally {
            if (outboundTemp != null && !outboundCommitted) {
                deleteQuietly(outboundTemp);
            }
        }
    }

    private MessageEntity newAckMessage(PartnerEntity partner, String inboundNumber) {
        // The inbound row is not committed yet, so repository uniqueness checks cannot see its reserved number.
        for (int attempt = 0; attempt < 8; attempt++) {
            var outbound = messageNoGenerator.newMessage(partner.getPartnerCode(), EdiEnum.Direction.OUTBOUND, partner.isShadow());
            if (!Objects.equals(inboundNumber, outbound.getMessageNo())) return outbound;
        }
        throw new IllegalStateException("Unable to reserve an independent ACK message number");
    }

    private InboundResult toResult(MessageEntity existing) {
        List<InterchangeEntity> interchanges = existing.getId() == null
                ? List.of()
                : messageRepository.listInterchanges(existing.getId());
        List<String> poNumbers = interchanges.stream()
                .map(InterchangeEntity::getPoNumber)
                .filter(po -> po != null && !po.isBlank())
                .toList();
        String ack = interchanges.stream()
                .map(InterchangeEntity::getAckStatus)
                .filter(status -> status != null)
                .findFirst()
                .map(Enum::name)
                .orElse(null);
        List<String> errors = existing.getErrorMessage() == null || existing.getErrorMessage().isBlank()
                ? List.of()
                : List.of(existing.getErrorMessage());
        return new InboundResult(existing.getMessageNo(), poNumbers, ack, errors);
    }

    private InboundResult replay(MessageEntity existing, String partner, String messageId, CopyDigest incoming) throws IOException {
        if (messageId == null || !Objects.equals(partner, existing.getPartnerCode())
                || existing.getDirection() != EdiEnum.Direction.INBOUND || !messageId.equals(existing.getAs2MessageId()))
            throw new AppException(ResponseCode.AS2_RECEIVE_ERROR.getCode(), "AS2 Message-ID 业务身份冲突");
        if (existing.getId() == null || existing.getPayloadPath() == null || existing.getPayloadPath().isBlank()
                || existing.getPayloadSha256() == null || !existing.getPayloadSha256().matches("[0-9a-fA-F]{64}"))
            throw new AppException(ResponseCode.STORAGE_ERROR.getCode(), "已有入站报文缺少可核验的冻结证据");
        if (existing.getPayloadSize() != incoming.size() || !existing.getPayloadSha256().equalsIgnoreCase(incoming.sha256()))
            throw new AppException(ResponseCode.AS2_RECEIVE_ERROR.getCode(), "相同 AS2 Message-ID 的报文内容冲突");
        MessageDigest digest = sha256();
        long frozenSize;
        try (InputStream frozen = fileStorage.open(existing.getPayloadPath());
             DigestInputStream checked = new DigestInputStream(frozen, digest)) {
            frozenSize = checked.transferTo(OutputStream.nullOutputStream());
        }
        if (frozenSize != incoming.size() || !HexFormat.of().formatHex(digest.digest()).equals(incoming.sha256()))
            throw new AppException(ResponseCode.STORAGE_ERROR.getCode(), "已有入站报文冻结证据与持久化摘要不一致");
        log.info("verified AS2 replay partner={} messageNo={}", partner, existing.getMessageNo());
        return toResult(existing);
    }

    private static String extractPoNumber(EdiEnum.DocType docType, X12Transaction tx) {
        if (docType != EdiEnum.DocType.PO_850) {
            return null;
        }
        X12Segment beg = tx.firstSegment("BEG");
        if (beg == null) {
            return null;
        }
        String po = beg.getElement(3);
        return po == null || po.isBlank() ? null : po;
    }

    private CopyDigest copyWithDigest(InputStream in, Path dest) throws IOException {
        MessageDigest digest = sha256();
        long size = 0;
        DigestInputStream din = new DigestInputStream(in, digest);
        try (OutputStream out = Files.newOutputStream(dest)) {
            byte[] buf = new byte[BUFFER_SIZE];
            int n;
            while ((n = din.read(buf)) >= 0) {
                out.write(buf, 0, n);
                size += n;
            }
        }
        return new CopyDigest(size, HexFormat.of().formatHex(digest.digest()));
    }

    private String sha256File(Path file) throws IOException {
        MessageDigest digest = sha256();
        try (InputStream in = Files.newInputStream(file);
             DigestInputStream din = new DigestInputStream(in, digest)) {
            byte[] buf = new byte[BUFFER_SIZE];
            while (din.read(buf) >= 0) {
                // drain
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new AppException(ResponseCode.MAPPING_ERROR.getCode(), "序列化单据失败", ex);
        }
    }

    private static List<String> errorMessages(List<X12ValidationError> errors) {
        if (errors == null || errors.isEmpty()) {
            return List.of();
        }
        List<String> messages = new ArrayList<>(errors.size());
        for (X12ValidationError error : errors) {
            if (error.message() != null && !error.message().isBlank()) {
                messages.add(error.message());
            } else {
                messages.add(error.code());
            }
        }
        return messages;
    }

    private static String joinErrorMessages(List<X12ValidationError> errors) {
        return String.join("; ", errorMessages(errors));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // temp cleanup is best-effort
        }
    }

    private record CopyDigest(long size, String sha256) {
    }
}
