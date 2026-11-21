package com.yt.ai.infrastructure.dao;

import com.yt.ai.infrastructure.dao.po.EdiInterchangePO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface IEdiInterchangeDao {

    int insert(EdiInterchangePO po);

    List<EdiInterchangePO> selectByMessageId(@Param("messageId") Long messageId);

    EdiInterchangePO selectByControls(@Param("partnerCode") String partnerCode,
                                      @Param("direction") String direction,
                                      @Param("isaControl") String isaControl,
                                      @Param("gsControl") String gsControl,
                                      @Param("stControl") String stControl);
}
