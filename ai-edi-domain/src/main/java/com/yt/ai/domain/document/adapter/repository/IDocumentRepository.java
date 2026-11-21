package com.yt.ai.domain.document.adapter.repository;

import com.yt.ai.domain.document.model.entity.DocumentEntity;
import com.yt.ai.types.enums.EdiEnum;

import java.util.List;
import java.util.Optional;

public interface IDocumentRepository {

    Long save(DocumentEntity document);

    Optional<DocumentEntity> find(String partnerCode, String poNumber, EdiEnum.DocType docType);

    List<DocumentEntity> listByPo(String partnerCode, String poNumber);
}
