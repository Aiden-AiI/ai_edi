package com.yt.ai.infrastructure.dao;

import com.yt.ai.infrastructure.dao.po.EdiCertificatePO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface IEdiCertificateDao {

    int insert(EdiCertificatePO po);

    List<EdiCertificatePO> selectUsablePartnerCerts(@Param("partnerCode") String partnerCode);

    EdiCertificatePO selectActiveSelf();
}
