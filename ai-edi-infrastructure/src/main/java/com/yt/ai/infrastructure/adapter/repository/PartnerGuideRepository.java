package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.translation.adapter.repository.IPartnerGuideRepository;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec;
import com.yt.ai.infrastructure.dao.PartnerGuideMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** 伙伴级 X12 实施指南持久化适配器。 */
@Repository
public class PartnerGuideRepository implements IPartnerGuideRepository {

    private final PartnerGuideMapper mapper;

    public PartnerGuideRepository(PartnerGuideMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<PartnerGuideSpec> listByPartner(String orgId, String partnerCode) {
        return mapper.listByPartner(orgId, partnerCode);
    }

    @Override
    public Optional<PartnerGuideSpec> find(
            String orgId, String partnerCode, String docType, String direction) {
        return mapper.find(orgId, partnerCode, docType, direction);
    }

    @Override
    public boolean save(PartnerGuideSpec spec, int expectedVersion) {
        return mapper.save(spec, expectedVersion);
    }
}
