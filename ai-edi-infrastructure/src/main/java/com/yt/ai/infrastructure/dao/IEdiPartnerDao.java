package com.yt.ai.infrastructure.dao;

import com.yt.ai.infrastructure.dao.po.EdiPartnerPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface IEdiPartnerDao {

    int insert(EdiPartnerPO po);

    int updateById(EdiPartnerPO po);

    EdiPartnerPO selectByCode(@Param("partnerCode") String partnerCode);

    EdiPartnerPO selectByAs2Pair(@Param("as2Id") String as2Id, @Param("selfAs2Id") String selfAs2Id);

    EdiPartnerPO selectByIsaSender(@Param("isaQualifier") String isaQualifier, @Param("isaId") String isaId);

    List<EdiPartnerPO> selectAll();
}
