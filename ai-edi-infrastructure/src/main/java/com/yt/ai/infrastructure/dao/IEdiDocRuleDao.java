package com.yt.ai.infrastructure.dao;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface IEdiDocRuleDao {

    String selectValue(@Param("partnerCode") String partnerCode,
                       @Param("docType") String docType,
                       @Param("ruleKey") String ruleKey);
}
