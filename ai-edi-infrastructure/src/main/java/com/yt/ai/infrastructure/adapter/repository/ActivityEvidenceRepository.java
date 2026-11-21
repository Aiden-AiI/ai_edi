package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.evidence.adapter.repository.IActivityEvidenceRepository;
import com.yt.ai.infrastructure.dao.ActivityEvidenceMapper;
import org.springframework.stereotype.Repository;

@Repository
public class ActivityEvidenceRepository implements IActivityEvidenceRepository {
    private final ActivityEvidenceMapper mapper;
    public ActivityEvidenceRepository(ActivityEvidenceMapper mapper) {
        this.mapper = mapper;
    }
    @Override
    public Snapshot activity(Scope scope) {
        return mapper.activity(scope);
    }
}
