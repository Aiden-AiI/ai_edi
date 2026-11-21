package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.document.adapter.repository.IDocumentRepository;
import com.yt.ai.domain.document.model.entity.DocumentEntity;
import com.yt.ai.infrastructure.dao.IEdiDocumentDao;
import com.yt.ai.infrastructure.dao.po.EdiDocumentPO;
import com.yt.ai.types.enums.EdiEnum;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@Repository
@RequiredArgsConstructor
public class DocumentRepository implements IDocumentRepository {

    private final IEdiDocumentDao documentDao;

    @Override
    public Long save(DocumentEntity document) {
        EdiDocumentPO po = toPO(document);
        if (document.getId() == null) {
            documentDao.insert(po);
            document.setId(po.getId());
        } else {
            documentDao.updateById(po);
        }
        return document.getId();
    }

    @Override
    public Optional<DocumentEntity> find(String partnerCode, String poNumber, EdiEnum.DocType docType) {
        return Optional.ofNullable(toEntity(
                documentDao.selectByPartnerPoDocType(partnerCode, poNumber, docType.getCode())));
    }

    @Override
    public List<DocumentEntity> listByPo(String partnerCode, String poNumber) {
        return documentDao.selectByPartnerPo(partnerCode, poNumber).stream()
                .map(this::toEntity)
                .collect(Collectors.toList());
    }

    private EdiDocumentPO toPO(DocumentEntity e) {
        EdiDocumentPO po = new EdiDocumentPO();
        po.setId(e.getId());
        po.setPartnerCode(e.getPartnerCode());
        po.setPoNumber(e.getPoNumber());
        po.setDocType(e.getDocType() == null ? null : e.getDocType().getCode());
        po.setDirection(e.getDirection() == null ? null : e.getDirection().name());
        po.setInterchangeId(e.getInterchangeId());
        po.setPlatformRef(e.getPlatformRef());
        po.setStatus(e.getStatus() == null ? null : e.getStatus().name());
        po.setLineCount(e.getLineCount());
        po.setTotalQty(e.getTotalQty());
        po.setTotalAmount(e.getTotalAmount());
        po.setContentJson(e.getContentJson());
        return po;
    }

    private DocumentEntity toEntity(EdiDocumentPO po) {
        if (po == null) {
            return null;
        }
        return DocumentEntity.builder()
                .id(po.getId())
                .partnerCode(po.getPartnerCode())
                .poNumber(po.getPoNumber())
                .docType(po.getDocType() == null ? null : EdiEnum.DocType.ofCode(po.getDocType()))
                .direction(enumValue(EdiEnum.Direction.class, po.getDirection()))
                .interchangeId(po.getInterchangeId())
                .platformRef(po.getPlatformRef())
                .status(enumValue(EdiEnum.DocumentStatus.class, po.getStatus()))
                .lineCount(po.getLineCount() == null ? 0 : po.getLineCount())
                .totalQty(po.getTotalQty())
                .totalAmount(po.getTotalAmount())
                .contentJson(po.getContentJson())
                .createTime(po.getCreateTime())
                .updateTime(po.getUpdateTime())
                .build();
    }

    private static <T extends Enum<T>> T enumValue(Class<T> type, String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        return Enum.valueOf(type, name);
    }
}
