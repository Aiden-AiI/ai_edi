package com.yt.ai.domain.translation.adapter.repository;

import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec;
import java.util.List;
import java.util.Optional;

/** 伙伴级 X12 实施指南规范仓储端口（严禁直接暴露 SQL/Mapper 给上层）。 */
public interface IPartnerGuideRepository {

    List<PartnerGuideSpec> listByPartner(String orgId, String partnerCode);

    Optional<PartnerGuideSpec> find(
            String orgId, String partnerCode, String docType, String direction);

    boolean save(PartnerGuideSpec spec, int expectedVersion);
}
