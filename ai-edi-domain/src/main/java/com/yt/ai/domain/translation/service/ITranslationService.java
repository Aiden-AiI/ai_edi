package com.yt.ai.domain.translation.service;

import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec;
import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.model.valobj.X12ValidationError;
import com.yt.ai.types.enums.EdiEnum;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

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

    /**
     * 单趟流式入站信封校验、伙伴身份核验与实施指南评估。
     * 普通业务事务不保留业务段（保持 O(1) 堆内存），仅 997 事务保留 AK1/AK2/AK5/AK9 段供回执核对。
     */
    default InboundInspection inspectInbound(
            InputStream x12,
            PartnerEntity partner,
            Function<String, Optional<PartnerGuideSpec>> guideLookup) {
        ParseResult parsed = parse(x12);
        return new InboundInspection(
                parsed.interchange(),
                Map.of(),
                parsed.errors() == null ? List.of() : parsed.errors(),
                Map.of());
    }

    /** O(1) 堆内存流式探测报文中出现的所有事务类型（ST01）。 */
    default Set<String> detectDocTypes(InputStream x12) {
        ParseResult parsed = parse(x12);
        Set<String> types = new LinkedHashSet<>();
        if (parsed.interchange() != null) {
            parsed.interchange().groups().forEach(g ->
                    g.transactions().forEach(t -> {
                        if (t.transactionSetCode() != null && !t.transactionSetCode().isBlank()) {
                            types.add(t.transactionSetCode().trim());
                        }
                    }));
        }
        return Set.copyOf(types);
    }

    static String txKey(String groupControl, String txControl) {
        String g = groupControl == null ? "" : groupControl.trim();
        String t = txControl == null ? "" : txControl.trim();
        return g + ":" + t;
    }

    record InboundInspection(
            X12Interchange envelopeInterchange,
            Map<String, List<X12ValidationError>> guideErrorsByTxKey,
            List<X12ValidationError> syntaxErrors,
            Map<String, PartnerGuideSpec.ViolationAction> violationActionByGroup) {
    }

    record ParseResult(X12Interchange interchange, List<X12ValidationError> errors) {
        public boolean hasErrors() {
            return errors != null && !errors.isEmpty();
        }
    }
}
