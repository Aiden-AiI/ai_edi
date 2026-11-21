package com.yt.ai.infrastructure.dao;

import com.yt.ai.infrastructure.dao.po.EdiProcessLogPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface IEdiProcessLogDao {

    int insert(EdiProcessLogPO po);

    List<EdiProcessLogPO> selectByMessageId(@Param("messageId") Long messageId);
}
