package com.yt.ai.infrastructure.dao;

import com.yt.ai.infrastructure.dao.po.EdiMessagePO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface IEdiMessageDao {

    int insert(EdiMessagePO po);

    int updateById(EdiMessagePO po);

    EdiMessagePO selectById(@Param("id") Long id);

    EdiMessagePO selectByMessageNo(@Param("messageNo") String messageNo);

    EdiMessagePO selectByAs2MessageId(@Param("partnerCode") String partnerCode,
                                      @Param("direction") String direction,
                                      @Param("as2MessageId") String as2MessageId);

    List<EdiMessagePO> list(@Param("partnerCode") String partnerCode,
                            @Param("docType") String docType,
                            @Param("status") String status,
                            @Param("limit") int limit);

    List<EdiMessagePO> listScoped(@Param("partnerCode") String partnerCode,
                                  @Param("allowedPartners") java.util.Set<String> allowedPartners,
                                  @Param("limit") int limit);
}
