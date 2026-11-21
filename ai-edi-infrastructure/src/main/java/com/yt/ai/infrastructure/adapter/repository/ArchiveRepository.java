package com.yt.ai.infrastructure.adapter.repository;
import com.yt.ai.domain.archive.adapter.repository.IArchiveRepository;
import com.yt.ai.infrastructure.dao.ArchiveMapper;
import org.springframework.stereotype.Repository;
import java.util.List;
@Repository
public class ArchiveRepository implements IArchiveRepository {
    private final ArchiveMapper mapper;
    public ArchiveRepository(ArchiveMapper mapper){this.mapper=mapper;}
    public Status status(long now){return mapper.status(now);}
    public Policy save(Policy policy){return mapper.save(policy);}
    public boolean claim(String owner,long now,boolean manual){return mapper.claim(owner,now,manual);}
    public Batch archive(String owner,long now){return mapper.archive(owner,now);}
    public void finish(String owner,long now,Batch result,String error){mapper.finish(owner,now,result,error);}
    public List<Preview> preview(long cutoff,int limit){return mapper.preview(cutoff,limit);}
}
