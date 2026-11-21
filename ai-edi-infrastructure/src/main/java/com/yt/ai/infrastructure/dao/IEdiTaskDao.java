package com.yt.ai.infrastructure.dao;

import com.yt.ai.infrastructure.dao.po.EdiTaskPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

@Mapper
public interface IEdiTaskDao {

    int insert(EdiTaskPO po);

    EdiTaskPO selectById(@Param("id") Long id);

    EdiTaskPO selectByTypeAndBizKey(@Param("taskType") String taskType, @Param("bizKey") String bizKey);

    EdiTaskPO selectClaimCandidate();

    int claim(@Param("id") Long id, @Param("owner") String owner, @Param("leaseUntil") LocalDateTime leaseUntil);

    Long lockOwnedTask(@Param("id") Long id, @Param("owner") String owner);

    int markSuccess(@Param("id") Long id, @Param("owner") String owner);

    int markFailed(@Param("id") Long id,
                   @Param("owner") String owner,
                   @Param("status") String status,
                   @Param("lastError") String lastError,
                   @Param("nextRunAt") LocalDateTime nextRunAt);
}
