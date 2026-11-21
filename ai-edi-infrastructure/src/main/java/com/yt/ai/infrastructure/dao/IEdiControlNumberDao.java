package com.yt.ai.infrastructure.dao;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface IEdiControlNumberDao {

    int increment(@Param("partnerCode") String partnerCode,
                  @Param("direction") String direction,
                  @Param("numberType") String numberType);

    int insert(@Param("partnerCode") String partnerCode,
               @Param("direction") String direction,
               @Param("numberType") String numberType);

    Long selectAllocated(@Param("partnerCode") String partnerCode,
                         @Param("direction") String direction,
                         @Param("numberType") String numberType);
}
