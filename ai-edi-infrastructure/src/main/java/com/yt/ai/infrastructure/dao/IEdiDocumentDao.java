package com.yt.ai.infrastructure.dao;

import com.yt.ai.infrastructure.dao.po.EdiDocumentPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface IEdiDocumentDao {

    int insert(EdiDocumentPO po);

    int updateById(EdiDocumentPO po);

    EdiDocumentPO selectByPartnerPoDocType(@Param("partnerCode") String partnerCode,
                                           @Param("poNumber") String poNumber,
                                           @Param("docType") String docType);

    List<EdiDocumentPO> selectByPartnerPo(@Param("partnerCode") String partnerCode,
                                          @Param("poNumber") String poNumber);
}
