package com.yt.ai.domain.translation.service;

import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.translation.model.valobj.X12Delimiters;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.types.enums.EdiEnum;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;

/** Shared X12 transport envelope only. Business segments are supplied by the document MAP node. */
public final class OutboundX12Envelope {
    private final ITranslationService translation;
    public OutboundX12Envelope(ITranslationService translation) { this.translation = translation; }
    public byte[] generateXml(PartnerEntity partner,EdiEnum.DocType documentType,String businessXml) {
        try {
            var delimiters=new X12Delimiters(partner.getElementSeparator(),partner.getSegmentTerminator(),partner.getComponentSeparator(),null);
            return generate(partner,documentType,X12BusinessXmlCodec.read(businessXml,delimiters));
        } catch (IllegalArgumentException e) { throw e; } catch (Exception e) { throw new IllegalArgumentException("X12段模型XML读取失败",e); }
    }
    public byte[] generate(PartnerEntity partner, EdiEnum.DocType documentType, List<X12Segment> segments) {
        var envelope = translation.wrapOutbound(partner, documentType, segments);
        var bytes = new ByteArrayOutputStream();
        translation.writeTo(envelope, bytes);
        byte[] result = bytes.toByteArray();
        if (!translation.validate(new ByteArrayInputStream(result)).isEmpty()) throw new IllegalArgumentException("生成报文未通过X12信封校验");
        return result;
    }
}
