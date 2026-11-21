package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.translation.adapter.repository.IControlNumberRepository;
import com.yt.ai.infrastructure.dao.IEdiControlNumberDao;
import com.yt.ai.types.enums.EdiEnum;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class ControlNumberRepository implements IControlNumberRepository {

    private final IEdiControlNumberDao controlNumberDao;

    @Override
    @Transactional
    public long next(String partnerCode, EdiEnum.Direction direction, EdiEnum.ControlNumberType type) {
        String dir = direction.name();
        String numberType = type.name();
        int updated = controlNumberDao.increment(partnerCode, dir, numberType);
        if (updated == 0) {
            try {
                controlNumberDao.insert(partnerCode, dir, numberType);
            } catch (DuplicateKeyException ignored) {
                // 并发下已由其他事务插入
            }
            controlNumberDao.increment(partnerCode, dir, numberType);
        }
        Long allocated = controlNumberDao.selectAllocated(partnerCode, dir, numberType);
        if (allocated == null) {
            throw new IllegalStateException("控制号分配失败: " + partnerCode + "/" + dir + "/" + numberType);
        }
        return allocated;
    }
}
