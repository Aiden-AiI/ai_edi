package com.yt.ai.domain.translation.service;

import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.model.valobj.X12ValidationError;
import com.yt.ai.types.enums.EdiEnum;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/**
 * X12 解析与生成。实现必须流式读写，不允许把整份文件读入字节数组。
 * 850/855/997 等小报文解析为 {@link X12Interchange}；846 走 {@link #writeBusinessXml} 流式写出。
 */
public interface ITranslationService {

    ParseResult parse(InputStream x12);

    /** Schema validation without retaining a second business model; adapters may optimize this pass. */
    default List<X12ValidationError> validate(InputStream x12) { return parse(x12).errors(); }

    void writeTo(X12Interchange interchange, OutputStream out);

    /** Streams a single transaction's business XML without building its segment list. */
    default void writeBusinessXml(X12Interchange envelope, InputStream businessXml, OutputStream out) {
        throw new UnsupportedOperationException("Streaming business XML encoder is not configured");
    }

    /** 为出站事务集分配 ISA/GS/ST 控制号并组装信封。 */
    X12Interchange wrapOutbound(PartnerEntity partner, EdiEnum.DocType docType,
                                List<X12Segment> businessSegments);

    /** 基于伙伴实施指南的流式校验（包含基础语法错误与指南约束）。 */
    default List<X12ValidationError> validate(
            InputStream x12,
            com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec guide) {
        return validate(x12);
    }

    /** 流式生成带中文段/元素释义与指南违规定位的可读化 X12 文档（按 maxSegments 截断）。 */
    default com.yt.ai.domain.translation.model.valobj.X12ReadableDocument renderReadable(
            InputStream x12,
            com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec guide,
            int maxSegments) {
        throw new UnsupportedOperationException("Readable X12 renderer is not configured");
    }

    record ParseResult(X12Interchange interchange, List<X12ValidationError> errors) {
        public boolean hasErrors() {
            return errors != null && !errors.isEmpty();
        }
    }
}
