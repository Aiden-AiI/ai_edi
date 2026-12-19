package com.yt.ai.infrastructure.translation;

import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.translation.adapter.repository.IControlNumberRepository;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec;
import com.yt.ai.domain.translation.model.valobj.X12Delimiters;
import com.yt.ai.domain.translation.model.valobj.X12FunctionalGroup;
import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.model.valobj.X12Transaction;
import com.yt.ai.domain.translation.model.valobj.X12ValidationError;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.domain.translation.service.PartnerGuideEvaluator;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.exception.AppException;
import io.xlate.edi.schema.EDISchemaException;
import io.xlate.edi.schema.Schema;
import io.xlate.edi.schema.SchemaFactory;
import io.xlate.edi.stream.EDIInputFactory;
import io.xlate.edi.stream.EDIOutputFactory;
import io.xlate.edi.stream.EDIStreamConstants;
import io.xlate.edi.stream.EDIStreamEvent;
import io.xlate.edi.stream.EDIStreamException;
import io.xlate.edi.stream.EDIStreamReader;
import io.xlate.edi.stream.EDIStreamValidationError;
import io.xlate.edi.stream.EDIStreamWriter;
import io.xlate.edi.stream.EDIValidationException;
import io.xlate.edi.stream.Location;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.springframework.stereotype.Service;

/**
 * StAEDI 流式 X12 解析与生成。不把整份报文读入字节数组。
 */
@Service
public class StaediTranslationService implements ITranslationService {

    private static final String DEFAULT_ISA_VERSION = "00401";
    private static final String DEFAULT_GS_VERSION = "004010";
    private static final String DEFAULT_USAGE = "P";
    private static final String ISA_INFO = "          ";
    private static final DateTimeFormatter ISA_DATE = DateTimeFormatter.ofPattern("yyMMdd");
    private static final DateTimeFormatter ISA_TIME = DateTimeFormatter.ofPattern("HHmm");
    private static final DateTimeFormatter GS_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final IControlNumberRepository controlNumbers;
    private final ConcurrentHashMap<String, Schema> controlSchemas = new ConcurrentHashMap<>();

    public StaediTranslationService(IControlNumberRepository controlNumbers) {
        this.controlNumbers = controlNumbers;
    }

    @Override
    public ParseResult parse(InputStream x12) { return read(x12,true); }

    @Override
    public List<X12ValidationError> validate(InputStream x12) { return read(x12,false).errors(); }

    @Override
    public List<X12ValidationError> validate(
            InputStream x12,
            com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec guide) {
        if (guide == null) {
            return validate(x12);
        }
        return readStream(x12, false, guide, 0).errors();
    }

    @Override
    public com.yt.ai.domain.translation.model.valobj.X12ReadableDocument renderReadable(
            InputStream x12,
            com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec guide,
            int maxSegments) {
        int limit = maxSegments <= 0 ? 2000 : Math.min(maxSegments, 5000);
        return readStream(x12, false, guide, limit).readableDocument(guide);
    }

    @Override
    public InboundInspection inspectInbound(
            InputStream x12,
            PartnerEntity partner,
            Function<String, Optional<PartnerGuideSpec>> guideLookup) {
        if (x12 == null) {
            throw new IllegalArgumentException("X12 输入流为空");
        }
        if (partner == null) {
            throw new IllegalArgumentException("交易伙伴为空");
        }
        ControlCharValidatingStream guarded = new ControlCharValidatingStream(x12);
        EDIInputFactory factory = EDIInputFactory.newFactory();
        EDIStreamReader reader = factory.createEDIStreamReader(guarded);
        InboundInspectState state = new InboundInspectState(partner, guideLookup);
        try {
            while (reader.hasNext()) {
                EDIStreamEvent event = reader.next();
                switch (event) {
                    case START_INTERCHANGE -> {
                        guarded.verifyIsaHeaderPrefix();
                        String[] ver = reader.getVersion();
                        String isaVer = ver != null && ver.length > 0 ? ver[0] : DEFAULT_ISA_VERSION;
                        reader.setControlSchema(controlSchema(isaVer));
                        state.delimiters = delimitersOf(reader, isaVer);
                        state.componentSeparator = state.delimiters.component();
                    }
                    case START_SEGMENT -> state.beginSegment(reader.getText());
                    case START_COMPOSITE -> state.beginComposite();
                    case ELEMENT_DATA -> state.addElementData(reader.getText());
                    case END_COMPOSITE -> state.endComposite();
                    case END_SEGMENT -> state.endSegment();
                    case SEGMENT_ERROR, ELEMENT_DATA_ERROR -> state.addSyntaxError(reader, event);
                    default -> {
                    }
                }
            }
            guarded.verifyIsaHeaderPrefix();
            return state.finish();
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (EDIStreamException | IllegalStateException ex) {
            throw new IllegalArgumentException(ex.getMessage(), ex);
        } finally {
            closeQuietly(reader);
        }
    }

    @Override
    public Set<String> detectDocTypes(InputStream x12) {
        if (x12 == null) {
            return Set.of();
        }
        EDIInputFactory factory = EDIInputFactory.newFactory();
        EDIStreamReader reader = factory.createEDIStreamReader(x12);
        Set<String> docTypes = new LinkedHashSet<>();
        boolean inSt = false;
        int stElemIndex = 0;
        try {
            while (reader.hasNext()) {
                EDIStreamEvent event = reader.next();
                switch (event) {
                    case START_SEGMENT -> {
                        inSt = "ST".equals(reader.getText());
                        stElemIndex = 0;
                    }
                    case ELEMENT_DATA -> {
                        if (inSt) {
                            stElemIndex++;
                            if (stElemIndex == 1) {
                                String code = reader.getText();
                                if (code != null && !code.isBlank()) {
                                    String clean = code.trim();
                                    if (!clean.matches("[0-9]{3}")) {
                                        throw new IllegalArgumentException("ST01事务类型无效");
                                    }
                                    if (docTypes.size() >= 64 && !docTypes.contains(clean)) {
                                        throw new IllegalArgumentException("报文事务类型种类超过安全上限");
                                    }
                                    docTypes.add(clean);
                                }
                                inSt = false;
                            }
                        }
                    }
                    case END_SEGMENT -> inSt = false;
                    default -> {
                    }
                }
            }
            return Set.copyOf(docTypes);
        } catch (EDIStreamException | IllegalStateException ex) {
            throw new IllegalArgumentException("无法流式识别 X12 事务类型: " + ex.getMessage(), ex);
        } finally {
            closeQuietly(reader);
        }
    }

    private ParseResult read(InputStream x12,boolean retainModel) {
        return readStream(x12, retainModel, null, 0).parseResult(retainModel);
    }

    private ParseState readStream(
            InputStream x12,
            boolean retainModel,
            com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec guide,
            int readableLimit) {
        if (x12 == null) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "X12 输入流为空");
        }
        EDIInputFactory factory = EDIInputFactory.newFactory();
        EDIStreamReader reader = factory.createEDIStreamReader(x12);
        ParseState state = new ParseState(retainModel, guide, readableLimit);
        try {
            while (reader.hasNext()) {
                EDIStreamEvent event = reader.next();
                switch (event) {
                    case START_INTERCHANGE -> onStartInterchange(reader, state);
                    case START_SEGMENT -> state.beginSegment(reader.getText());
                    case START_COMPOSITE -> state.beginComposite();
                    case ELEMENT_DATA -> state.addElementData(reader.getText());
                    case END_COMPOSITE -> state.endComposite();
                    case END_SEGMENT -> state.endSegment();
                    case SEGMENT_ERROR, ELEMENT_DATA_ERROR -> state.addError(reader, event);
                    default -> {
                        // START/END group/transaction/loop 由段标签驱动结构，忽略派生事件
                    }
                }
            }
            state.flushOpen();
            if (state.senderId == null) {
                throw new AppException(ResponseCode.X12_PARSE_ERROR.getCode(), "未解析到 ISA 交换头");
            }
            return state;
        } catch (AppException ex) {
            throw ex;
        } catch (EDIStreamException | IllegalStateException ex) {
            throw new AppException(ResponseCode.X12_PARSE_ERROR.getCode(), ex.getMessage(), ex);
        } finally {
            closeQuietly(reader);
        }
    }

    @Override
    public void writeTo(X12Interchange interchange, OutputStream out) {
        if (interchange == null) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "交换对象为空");
        }
        if (out == null) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "输出流为空");
        }
        X12Delimiters delimiters = interchange.delimiters() == null
                ? X12Delimiters.DEFAULT
                : interchange.delimiters();
        EDIOutputFactory factory = EDIOutputFactory.newFactory();
        factory.setProperty(EDIStreamConstants.Delimiters.DATA_ELEMENT, delimiters.element());
        factory.setProperty(EDIStreamConstants.Delimiters.SEGMENT, delimiters.segment());
        factory.setProperty(EDIStreamConstants.Delimiters.COMPONENT_ELEMENT, delimiters.component());
        if (delimiters.repetition() != null) {
            factory.setProperty(EDIStreamConstants.Delimiters.REPETITION, delimiters.repetition());
        }
        factory.setProperty(EDIOutputFactory.FORMAT_ELEMENTS, Boolean.TRUE);
        factory.setProperty(EDIOutputFactory.TRUNCATE_EMPTY_ELEMENTS, Boolean.TRUE);

        EDIStreamWriter writer = factory.createEDIStreamWriter(out);
        try {
            writer.setControlSchema(controlSchema(interchange.version()));
            writer.startInterchange();
            writeIsa(writer, interchange, delimiters);
            for (X12FunctionalGroup group : interchange.groups()) {
                writeGs(writer, group);
                for (X12Transaction tx : group.transactions()) {
                    writeSt(writer, tx);
                    for (X12Segment segment : tx.segments()) {
                        writeBusinessSegment(writer, segment, delimiters);
                    }
                    writeSe(writer, tx);
                }
                writeGe(writer, group);
            }
            writeIea(writer, interchange);
            writer.endInterchange();
        } catch (AppException ex) {
            throw ex;
        } catch (EDIStreamException | EDIValidationException | IllegalStateException ex) {
            throw new AppException(ResponseCode.X12_GENERATE_ERROR.getCode(), ex.getMessage(), ex);
        } finally {
            closeQuietly(writer);
        }
    }

    @Override
    public void writeBusinessXml(X12Interchange envelope, InputStream input, OutputStream output) {
        if(envelope.groups().size()!=1 || envelope.groups().get(0).transactions().size()!=1)
            throw new IllegalArgumentException("Streaming encoder requires one complete transaction");
        var delimiters=envelope.delimiters();var group=envelope.groups().get(0);var tx=group.transactions().get(0);
        var factory=EDIOutputFactory.newFactory();
        factory.setProperty(EDIStreamConstants.Delimiters.DATA_ELEMENT,delimiters.element());
        factory.setProperty(EDIStreamConstants.Delimiters.SEGMENT,delimiters.segment());
        factory.setProperty(EDIStreamConstants.Delimiters.COMPONENT_ELEMENT,delimiters.component());
        factory.setProperty(EDIOutputFactory.FORMAT_ELEMENTS,Boolean.TRUE);
        factory.setProperty(EDIOutputFactory.TRUNCATE_EMPTY_ELEMENTS,Boolean.TRUE);
        var writer=factory.createEDIStreamWriter(output);
        XMLStreamReader xml=null;
        try {
            var xmlFactory=XMLInputFactory.newFactory();
            xmlFactory.setProperty(XMLInputFactory.SUPPORT_DTD,false);
            xmlFactory.setProperty("javax.xml.stream.isSupportingExternalEntities",false);
            xml=xmlFactory.createXMLStreamReader(input,"UTF-8");
            writer.setControlSchema(controlSchema(envelope.version()));writer.startInterchange();
            writeIsa(writer,envelope,delimiters);writeGs(writer,group);writeSt(writer,tx);
            long count=2;boolean root=false,ended=false;String tag=null;var values=new ArrayList<String>();
            while(xml.hasNext()) {
                int event=xml.next();
                if(event==XMLStreamConstants.DTD)throw new IllegalArgumentException("Business XML must not contain DTD");
                if(event==XMLStreamConstants.START_ELEMENT) {
                    String name=xml.getLocalName();
                    if(xml.getAttributeCount()!=0 || xml.getNamespaceCount()!=0)throw new IllegalArgumentException("Business XML attributes are not supported");
                    if(!root) {if(!name.equals("X12Business"))throw new IllegalArgumentException("Expected X12Business XML");root=true;}
                    else if(tag==null) {
                        if(ended || !name.matches("[A-Z][A-Z0-9]{1,2}") || Set.of("ISA","GS","ST","SE","GE","IEA").contains(name))
                            throw new IllegalArgumentException("Invalid business segment: "+name);
                        tag=name;values.clear();
                    } else {
                        if(values.size()>=99 || !name.equals(tag+(values.size()<9?"0":"")+(values.size()+1)))throw new IllegalArgumentException("Business elements must be sequential");
                        String value=xml.getElementText();
                        if(value.length()>1024*1024 || value.indexOf(delimiters.element())>=0 || value.indexOf(delimiters.segment())>=0 || value.indexOf(delimiters.component())>=0)
                            throw new IllegalArgumentException("Business value contains X12 delimiter or exceeds field limit");
                        for(int i=0;i<value.length();i++)if(value.charAt(i)>126 || value.charAt(i)<32)throw new IllegalArgumentException("X12 business values must be printable ASCII");
                        values.add(value);
                    }
                } else if(event==XMLStreamConstants.END_ELEMENT) {
                    if(tag!=null && xml.getLocalName().equals(tag)) {writeBusinessSegment(writer,new X12Segment(tag,values),delimiters);count++;tag=null;}
                    else if(xml.getLocalName().equals("X12Business"))ended=true;
                }
            }
            if(!root || !ended || count==2)throw new IllegalArgumentException("Business XML is empty or incomplete");
            writer.writeStartSegment("SE");writeSimple(writer,Long.toString(count));writeSimple(writer,padControl(tx.controlNumber(),4));writer.writeEndSegment();
            writeGe(writer,group);writeIea(writer,envelope);writer.endInterchange();
        } catch(Exception e) {throw new AppException(ResponseCode.X12_GENERATE_ERROR.getCode(),e.getMessage(),e);}
        finally {closeQuietly(writer);if(xml!=null)try {xml.close();}catch(XMLStreamException ignored){}}
    }

    @Override
    public X12Interchange wrapOutbound(PartnerEntity partner, EdiEnum.DocType docType,
                                       List<X12Segment> businessSegments) {
        if (partner == null) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "交易伙伴为空");
        }
        if (docType == null) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "单据类型为空");
        }
        LocalDateTime now = LocalDateTime.now();
        String partnerCode = partner.getPartnerCode();
        long isaNum = controlNumbers.next(partnerCode, EdiEnum.Direction.OUTBOUND, EdiEnum.ControlNumberType.ISA);
        long gsNum = controlNumbers.next(partnerCode, EdiEnum.Direction.OUTBOUND, EdiEnum.ControlNumberType.GS);
        long stNum = controlNumbers.next(partnerCode, EdiEnum.Direction.OUTBOUND, EdiEnum.ControlNumberType.ST);

        char element = partner.getElementSeparator() == 0 ? '*' : partner.getElementSeparator();
        char segment = partner.getSegmentTerminator() == 0 ? '~' : partner.getSegmentTerminator();
        char component = partner.getComponentSeparator() == 0 ? '>' : partner.getComponentSeparator();
        X12Delimiters delimiters = new X12Delimiters(element, segment, component, null);

        String isaVersion = firstNonBlank(partner.getX12Version(), DEFAULT_ISA_VERSION);
        List<X12Segment> segments = businessSegments == null ? List.of() : List.copyOf(businessSegments);
        X12Transaction transaction = new X12Transaction(
                docType.getCode(),
                padControl(stNum, 4),
                segments);
        X12FunctionalGroup group = new X12FunctionalGroup(
                docType.getFunctionalId(),
                firstNonBlank(partner.getSelfGsId(), partner.getSelfIsaId()),
                firstNonBlank(partner.getGsId(), partner.getIsaId()),
                now.format(GS_DATE),
                now.format(ISA_TIME),
                padControl(gsNum, 4),
                firstNonBlank(partner.getGsVersion(), DEFAULT_GS_VERSION),
                List.of(transaction));
        return new X12Interchange(
                delimiters,
                firstNonBlank(partner.getSelfIsaQualifier(), "ZZ"),
                nullToEmpty(partner.getSelfIsaId()),
                firstNonBlank(partner.getIsaQualifier(), "ZZ"),
                nullToEmpty(partner.getIsaId()),
                now.format(ISA_DATE),
                now.format(ISA_TIME),
                isaVersion,
                padControl(isaNum, 9),
                false,
                firstNonBlank(partner.getUsageIndicator(), DEFAULT_USAGE),
                List.of(group));
    }

    private void onStartInterchange(EDIStreamReader reader, ParseState state) {
        String[] version = reader.getVersion();
        String isaVersion = version != null && version.length > 0 ? version[0] : DEFAULT_ISA_VERSION;
        reader.setControlSchema(controlSchema(isaVersion));
        state.delimiters = delimitersOf(reader, isaVersion);
        state.componentSeparator = state.delimiters.component();
    }

    private Schema controlSchema(String version) {
        String key = firstNonBlank(version, DEFAULT_ISA_VERSION);
        return controlSchemas.computeIfAbsent(key, v -> {
            try {
                return SchemaFactory.newFactory()
                        .getControlSchema(EDIStreamConstants.Standards.X12, new String[]{v});
            } catch (EDISchemaException ex) {
                throw new AppException(ResponseCode.X12_PARSE_ERROR.getCode(),
                        "无法加载 X12 控制模式 " + v, ex);
            }
        });
    }

    private static X12Delimiters delimitersOf(EDIStreamReader reader, String isaVersion) {
        Map<String, Character> map = reader.getDelimiters();
        char element = map.getOrDefault(EDIStreamConstants.Delimiters.DATA_ELEMENT, '*');
        char segment = map.getOrDefault(EDIStreamConstants.Delimiters.SEGMENT, '~');
        char component = map.getOrDefault(EDIStreamConstants.Delimiters.COMPONENT_ELEMENT, '>');
        Character repetition = map.get(EDIStreamConstants.Delimiters.REPETITION);
        if (isaVersion != null && isaVersion.startsWith("004")) {
            repetition = null;
        }
        return new X12Delimiters(element, segment, component, repetition);
    }

    private static void writeIsa(EDIStreamWriter writer, X12Interchange interchange, X12Delimiters delimiters)
            throws EDIStreamException {
        String isa11 = isa11(interchange.version(), delimiters);
        writer.writeStartSegment("ISA");
        writeSimple(writer, "00");
        writeSimple(writer, ISA_INFO);
        writeSimple(writer, "00");
        writeSimple(writer, ISA_INFO);
        writeSimple(writer, nullToEmpty(interchange.senderQualifier()));
        writeSimple(writer, padRight(interchange.senderId(), 15));
        writeSimple(writer, nullToEmpty(interchange.receiverQualifier()));
        writeSimple(writer, padRight(interchange.receiverId(), 15));
        writeSimple(writer, nullToEmpty(interchange.date()));
        writeSimple(writer, nullToEmpty(interchange.time()));
        writeSimple(writer, isa11);
        writeSimple(writer, firstNonBlank(interchange.version(), DEFAULT_ISA_VERSION));
        writeSimple(writer, padControl(interchange.controlNumber(), 9));
        writeSimple(writer, interchange.ackRequested() ? "1" : "0");
        writeSimple(writer, firstNonBlank(interchange.usageIndicator(), DEFAULT_USAGE));
        writeSimple(writer, String.valueOf(delimiters.component()));
        writer.writeEndSegment();
    }

    private static void writeGs(EDIStreamWriter writer, X12FunctionalGroup group) throws EDIStreamException {
        writer.writeStartSegment("GS");
        writeSimple(writer, nullToEmpty(group.functionalId()));
        writeSimple(writer, nullToEmpty(group.senderCode()));
        writeSimple(writer, nullToEmpty(group.receiverCode()));
        writeSimple(writer, nullToEmpty(group.date()));
        writeSimple(writer, nullToEmpty(group.time()));
        writeSimple(writer, padControl(group.controlNumber(), 4));
        writeSimple(writer, "X");
        writeSimple(writer, firstNonBlank(group.version(), DEFAULT_GS_VERSION));
        writer.writeEndSegment();
    }

    private static void writeSt(EDIStreamWriter writer, X12Transaction tx) throws EDIStreamException {
        writer.writeStartSegment("ST");
        writeSimple(writer, nullToEmpty(tx.transactionSetCode()));
        writeSimple(writer, padControl(tx.controlNumber(), 4));
        writer.writeEndSegment();
    }

    private static void writeSe(EDIStreamWriter writer, X12Transaction tx) throws EDIStreamException {
        writer.writeStartSegment("SE");
        writeSimple(writer, String.valueOf(tx.segments().size() + 2));
        writeSimple(writer, padControl(tx.controlNumber(), 4));
        writer.writeEndSegment();
    }

    private static void writeGe(EDIStreamWriter writer, X12FunctionalGroup group) throws EDIStreamException {
        writer.writeStartSegment("GE");
        writeSimple(writer, String.valueOf(group.transactions().size()));
        writeSimple(writer, padControl(group.controlNumber(), 4));
        writer.writeEndSegment();
    }

    private static void writeIea(EDIStreamWriter writer, X12Interchange interchange) throws EDIStreamException {
        writer.writeStartSegment("IEA");
        writeSimple(writer, String.valueOf(interchange.groups().size()));
        writeSimple(writer, padControl(interchange.controlNumber(), 9));
        writer.writeEndSegment();
    }

    private static void writeBusinessSegment(EDIStreamWriter writer, X12Segment segment, X12Delimiters delimiters)
            throws EDIStreamException {
        writer.writeStartSegment(segment.tag());
        for (String element : segment.elements()) {
            writeElement(writer, element, delimiters);
        }
        writer.writeEndSegment();
    }

    private static void writeElement(EDIStreamWriter writer, String element, X12Delimiters delimiters)
            throws EDIStreamException {
        if (element == null || element.isEmpty()) {
            writer.writeEmptyElement();
            return;
        }
        // 严禁业务元素值携带出站元素/段分隔符或控制字符，防止 997/业务报文分隔符注入
        for (int i = 0; i < element.length(); i++) {
            char ch = element.charAt(i);
            if (ch == delimiters.element() || ch == delimiters.segment() || ch < 32 || ch > 126) {
                throw new IllegalArgumentException("X12 元素值包含非法分隔符或非可打印 ASCII 字符");
            }
        }
        char componentSeparator = delimiters.component();
        if (element.indexOf(componentSeparator) >= 0) {
            writer.writeStartElement();
            String[] parts = element.split(Pattern.quote(String.valueOf(componentSeparator)), -1);
            for (String part : parts) {
                if (part.isEmpty()) {
                    writer.writeEmptyComponent();
                } else {
                    writer.writeComponent(part);
                }
            }
            writer.endElement();
            return;
        }
        writer.writeElement(element);
    }

    private static void writeSimple(EDIStreamWriter writer, String value) throws EDIStreamException {
        if (value == null || value.isEmpty()) {
            writer.writeEmptyElement();
        } else {
            writer.writeElement(value);
        }
    }

    private static String isa11(String version, X12Delimiters delimiters) {
        if (version != null && version.startsWith("004")) {
            return "U";
        }
        if (delimiters.repetition() != null) {
            return String.valueOf(delimiters.repetition());
        }
        return "^";
    }

    private static String padControl(long value, int minWidth) {
        return padControl(Long.toString(value), minWidth);
    }

    private static String padControl(String value, int minWidth) {
        String digits = value == null ? "0" : value.trim();
        if (digits.isEmpty()) {
            digits = "0";
        }
        if (digits.length() >= minWidth) {
            return digits;
        }
        return "0".repeat(minWidth - digits.length()) + digits;
    }

    private static String padRight(String value, int width) {
        String v = value == null ? "" : value;
        if (v.length() == width) {
            return v;
        }
        if (v.length() > width) {
            return v.substring(0, width);
        }
        return v + " ".repeat(width - v.length());
    }

    private static String firstNonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static void closeQuietly(EDIStreamReader reader) {
        try {
            reader.close();
        } catch (IOException ignored) {
            // 不关闭调用方的 InputStream
        }
    }

    private static void closeQuietly(EDIStreamWriter writer) {
        try {
            writer.close();
        } catch (EDIStreamException ignored) {
            // 不关闭调用方的 OutputStream
        }
    }

    private static final class ParseState {
        private final boolean retainModel;
        private final boolean captureElements;
        private final int readableLimit;
        private final com.yt.ai.domain.translation.service.PartnerGuideEvaluator.Session guideSession;
        private final boolean limitErrors;

        private ParseState(boolean retainModel) {
            this(retainModel, null, 0);
        }

        private ParseState(
                boolean retainModel,
                com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec guide,
                int readableLimit) {
            this.retainModel = retainModel;
            this.readableLimit = Math.max(0, readableLimit);
            this.captureElements = retainModel || guide != null || this.readableLimit > 0;
            this.guideSession = guide == null
                    ? null
                    : com.yt.ai.domain.translation.service.PartnerGuideEvaluator.newSession(guide);
            this.limitErrors = !retainModel;
        }

        private X12Delimiters delimiters = X12Delimiters.DEFAULT;
        private char componentSeparator = '>';
        private String senderQualifier = "";
        private String senderId;
        private String receiverQualifier = "";
        private String receiverId = "";
        private String date = "";
        private String time = "";
        private String version = DEFAULT_ISA_VERSION;
        private String controlNumber = "";
        private boolean ackRequested;
        private String usageIndicator = DEFAULT_USAGE;
        private final List<X12FunctionalGroup> groups = new ArrayList<>();
        private final List<X12ValidationError> errors = new ArrayList<>();
        private final List<com.yt.ai.domain.translation.model.valobj.X12ReadableDocument.ReadableSegment> readableSegments =
                new ArrayList<>();
        private final List<X12ValidationError> currentSegmentErrors = new ArrayList<>();

        private GroupDraft currentGroup;
        private TxDraft currentTx;
        private String currentTag;
        private String currentDocType = "";
        private String currentTxControl = "";
        private String firstBusinessDocType = "";
        private String firstAnyDocType = "";
        private final List<String> currentElements = new ArrayList<>();
        private List<String> compositeParts;
        private int segmentCount;
        private boolean readableTruncated;

        private void beginSegment(String tag) {
            currentTag = tag;
            currentElements.clear();
            currentSegmentErrors.clear();
            compositeParts = null;
            segmentCount++;
        }

        private void beginComposite() {
            compositeParts = new ArrayList<>();
        }

        private void addElementData(String text) {
            if (!captureElements && !"ISA".equals(currentTag)) return;
            if (compositeParts != null) {
                compositeParts.add(text == null ? "" : text);
            } else {
                currentElements.add(text == null ? "" : text);
            }
        }

        private void endComposite() {
            if (!captureElements && !"ISA".equals(currentTag)) return;
            if (compositeParts == null) {
                currentElements.add("");
            } else {
                currentElements.add(String.join(String.valueOf(componentSeparator), compositeParts));
            }
            compositeParts = null;
        }

        private void endSegment() {
            if (!captureElements && !"ISA".equals(currentTag)) return;
            List<String> elements = List.copyOf(currentElements);
            X12Segment segment = new X12Segment(currentTag, elements);
            if ("ISA".equals(currentTag)) {
                applyIsa(segment);
            }
            if ("ST".equals(currentTag)) {
                if (guideSession != null && !currentDocType.isEmpty()) {
                    recordGuideErrors(guideSession.onEndTransaction(segmentCount));
                }
                String txDoc = segment.getElement(1).trim();
                String txCtrl = segment.getElement(2).trim();
                currentDocType = txDoc;
                currentTxControl = txCtrl;
                if (firstAnyDocType.isEmpty() && !txDoc.isEmpty()) {
                    firstAnyDocType = txDoc;
                }
                if (firstBusinessDocType.isEmpty() && !txDoc.isEmpty() && !"997".equals(txDoc)) {
                    firstBusinessDocType = txDoc;
                }
                if (guideSession != null) {
                    guideSession.onStartTransaction(txDoc, txCtrl, segmentCount);
                }
            } else if ("SE".equals(currentTag)) {
                if (guideSession != null) {
                    recordGuideErrors(guideSession.onEndTransaction(segmentCount));
                }
            } else if (guideSession != null) {
                recordGuideErrors(guideSession.onSegment(segmentCount, currentTag, elements));
            }

            if (readableLimit > 0) {
                appendReadableSegment(elements);
            }
            if ("SE".equals(currentTag)) {
                currentDocType = "";
                currentTxControl = "";
            }

            if (!retainModel) {
                return;
            }
            switch (currentTag) {
                case "ISA" -> { }
                case "GS" -> {
                    flushTransaction();
                    flushGroup();
                    currentGroup = GroupDraft.from(segment);
                }
                case "ST" -> {
                    flushTransaction();
                    currentTx = TxDraft.from(segment);
                }
                case "SE" -> flushTransaction();
                case "GE" -> {
                    flushTransaction();
                    flushGroup();
                }
                case "IEA" -> {
                    flushTransaction();
                    flushGroup();
                }
                default -> {
                    if (currentTx != null) {
                        currentTx.segments.add(segment);
                    }
                }
            }
        }

        private void recordGuideErrors(List<X12ValidationError> guideErrors) {
            if (guideErrors == null || guideErrors.isEmpty()) {
                return;
            }
            for (X12ValidationError err : guideErrors) {
                if (!limitErrors || errors.size() < 500) {
                    errors.add(err);
                }
                if (readableLimit > 0 && currentSegmentErrors.size() < 64) {
                    currentSegmentErrors.add(err);
                }
            }
        }

        private void appendReadableSegment(List<String> elements) {
            if (readableSegments.size() >= readableLimit) {
                readableTruncated = true;
                return;
            }
            int maxErrPos = 0;
            for (X12ValidationError err : currentSegmentErrors) {
                maxErrPos = Math.max(maxErrPos, parseElementPos(err.location()));
            }
            int totalElements = Math.max(elements.size(), maxErrPos);
            var readableElements =
                    new ArrayList<com.yt.ai.domain.translation.model.valobj.X12ReadableDocument.ReadableElement>(
                            totalElements);
            for (int pos = 1; pos <= totalElements; pos++) {
                String rawVal = pos <= elements.size() ? nullToEmpty(elements.get(pos - 1)) : "";
                String elemCode = com.yt.ai.domain.translation.service.X12DictionaryCatalog.elementCode(currentTag, pos);
                String elemName = com.yt.ai.domain.translation.service.X12DictionaryCatalog.elementName(currentTag, pos);
                String meaning = com.yt.ai.domain.translation.service.X12DictionaryCatalog.valueMeaning(currentTag, pos, rawVal);
                String errMsg = "";
                for (X12ValidationError err : currentSegmentErrors) {
                    if (matchesElement(err, pos, elemCode)) {
                        errMsg = err.message();
                        break;
                    }
                }
                readableElements.add(
                        new com.yt.ai.domain.translation.model.valobj.X12ReadableDocument.ReadableElement(
                                pos, elemCode, elemName, rawVal, meaning, !errMsg.isEmpty(), errMsg));
            }
            readableSegments.add(
                    new com.yt.ai.domain.translation.model.valobj.X12ReadableDocument.ReadableSegment(
                            segmentCount,
                            currentDocType,
                            currentTxControl,
                            currentTag,
                            com.yt.ai.domain.translation.service.X12DictionaryCatalog.segmentName(currentTag),
                            readableElements,
                            List.copyOf(currentSegmentErrors)));
        }

        private static int parseElementPos(String location) {
            if (location == null || location.isBlank()) {
                return 0;
            }
            String trimmed = location.trim();
            if (trimmed.matches("[0-9]{1,2}")) {
                return Integer.parseInt(trimmed);
            }
            var m = Pattern.compile("([0-9]{2})(?:-[0-9]{2})?$").matcher(trimmed);
            if (m.find()) {
                return Integer.parseInt(m.group(1));
            }
            return 0;
        }

        private static boolean matchesElement(X12ValidationError err, int pos, String elemCode) {
            if (err == null || err.location() == null || err.location().isBlank()) {
                return false;
            }
            String loc = err.location().trim();
            if (String.valueOf(pos).equals(loc) || elemCode.equalsIgnoreCase(loc)) {
                return true;
            }
            return loc.toUpperCase(java.util.Locale.ROOT)
                    .startsWith(elemCode.toUpperCase(java.util.Locale.ROOT) + "-");
        }

        private void applyIsa(X12Segment isa) {
            senderQualifier = isa.getElement(5);
            senderId = isa.getElement(6).trim();
            receiverQualifier = isa.getElement(7);
            receiverId = isa.getElement(8).trim();
            date = isa.getElement(9);
            time = isa.getElement(10);
            version = firstNonBlank(isa.getElement(12), DEFAULT_ISA_VERSION);
            controlNumber = isa.getElement(13);
            ackRequested = "1".equals(isa.getElement(14));
            usageIndicator = isa.getElement(15);
        }

        private void addError(EDIStreamReader reader, EDIStreamEvent event) {
            Location location = reader.getLocation();
            int position = location.getSegmentPosition() > 0 ? location.getSegmentPosition() : segmentCount;
            String tag = location.getSegmentTag();
            if (tag == null || tag.isBlank()) {
                tag = reader.hasText() ? reader.getText() : currentTag;
            }
            String code = "";
            try {
                EDIStreamValidationError errorType = reader.getErrorType();
                if (errorType != null) {
                    code = errorType.name();
                }
            } catch (IllegalStateException ignored) {
                code = event.name();
            }
            String message = reader.hasText() ? reader.getText() : "";
            if (message == null || message.isBlank()) {
                message = code;
            }
            var err = new X12ValidationError(position, tag == null ? "" : tag, elementRef(reader), code, message);
            if (!limitErrors || errors.size() < 500) {
                errors.add(err);
            }
            if (readableLimit > 0 && currentSegmentErrors.size() < 64) {
                currentSegmentErrors.add(err);
            }
        }

        private static String elementRef(EDIStreamReader reader) {
            try {
                String ref = reader.getReferenceCode();
                if (ref != null && !ref.isBlank()) {
                    return ref;
                }
            } catch (IllegalStateException ignored) {
                // 无模式引用时按位置拼元素号
            }
            Location location = reader.getLocation();
            int pos = location.getElementPosition();
            if (pos < 1) {
                return "";
            }
            String tag = location.getSegmentTag() == null ? "" : location.getSegmentTag();
            StringBuilder ref = new StringBuilder(tag).append(String.format("%02d", pos));
            if (location.getComponentPosition() > 0) {
                ref.append('-').append(String.format("%02d", location.getComponentPosition()));
            }
            return ref.toString();
        }

        private void flushTransaction() {
            if (currentTx == null || currentGroup == null) {
                currentTx = null;
                return;
            }
            currentGroup.transactions.add(currentTx.toTransaction());
            currentTx = null;
        }

        private void flushGroup() {
            if (currentGroup == null) {
                return;
            }
            groups.add(currentGroup.toGroup());
            currentGroup = null;
        }

        private void flushOpen() {
            if (guideSession != null && !currentDocType.isEmpty()) {
                recordGuideErrors(guideSession.onEndTransaction(segmentCount));
                currentDocType = "";
                currentTxControl = "";
            }
            flushTransaction();
            flushGroup();
        }

        private ParseResult parseResult(boolean retain) {
            return new ParseResult(retain ? toInterchange() : null, List.copyOf(errors));
        }

        private List<X12ValidationError> errors() {
            return List.copyOf(errors);
        }

        private com.yt.ai.domain.translation.model.valobj.X12ReadableDocument readableDocument(
                com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec guide) {
            String detectedDoc = !firstBusinessDocType.isEmpty() ? firstBusinessDocType : firstAnyDocType;
            boolean applied = guide != null;
            String summary = guide == null
                    ? "未配置伙伴实施指南（仅执行 X12 基础语法解析与字典渲染）"
                    : "已应用实施指南 "
                            + guide.partnerCode()
                            + "/"
                            + guide.docType()
                            + " ("
                            + guide.direction()
                            + ") v"
                            + guide.version()
                            + " · 违规动作: "
                            + guide.onViolation();
            return new com.yt.ai.domain.translation.model.valobj.X12ReadableDocument(
                    detectedDoc,
                    controlNumber,
                    senderId,
                    receiverId,
                    segmentCount,
                    readableSegments.size(),
                    readableTruncated,
                    applied,
                    summary,
                    readableSegments,
                    errors);
        }

        private X12Interchange toInterchange() {
            return new X12Interchange(
                    delimiters,
                    senderQualifier,
                    senderId,
                    receiverQualifier,
                    receiverId,
                    date,
                    time,
                    version,
                    controlNumber,
                    ackRequested,
                    usageIndicator,
                    groups);
        }
    }

    private static final class GroupDraft {
        private final String functionalId;
        private final String senderCode;
        private final String receiverCode;
        private final String date;
        private final String time;
        private final String controlNumber;
        private final String version;
        private final List<X12Transaction> transactions = new ArrayList<>();

        private GroupDraft(X12Segment gs) {
            this.functionalId = gs.getElement(1);
            this.senderCode = gs.getElement(2);
            this.receiverCode = gs.getElement(3);
            this.date = gs.getElement(4);
            this.time = gs.getElement(5);
            this.controlNumber = gs.getElement(6);
            this.version = gs.getElement(8);
        }

        private static GroupDraft from(X12Segment gs) {
            return new GroupDraft(gs);
        }

        private X12FunctionalGroup toGroup() {
            return new X12FunctionalGroup(
                    functionalId, senderCode, receiverCode, date, time, controlNumber, version, transactions);
        }
    }

    private static final class TxDraft {
        private final String code;
        private final String controlNumber;
        private final List<X12Segment> segments = new ArrayList<>();

        private TxDraft(X12Segment st) {
            this.code = st.getElement(1);
            this.controlNumber = st.getElement(2);
        }

        private static TxDraft from(X12Segment st) {
            return new TxDraft(st);
        }

        private X12Transaction toTransaction() {
            return new X12Transaction(code, controlNumber, segments);
        }
    }

    /** 流式校验控制字符并采样前 106 字节核验 ISA 定长头与分隔符不冲突，保持 O(1) 内存。 */
    private static final class ControlCharValidatingStream extends FilterInputStream {
        private final byte[] header = new byte[106];
        private int headerLen = 0;
        private boolean headerChecked = false;

        private ControlCharValidatingStream(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                inspectByte(b);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) {
                for (int i = off; i < off + n; i++) {
                    inspectByte(b[i] & 0xFF);
                }
            }
            return n;
        }

        private void inspectByte(int b) {
            if (b < 32 && b != '\r' && b != '\n' && b != '\t') {
                throw new IllegalArgumentException("报文包含不允许的控制字符");
            }
            if (headerLen < header.length) {
                header[headerLen++] = (byte) b;
            }
        }

        private void verifyIsaHeaderPrefix() {
            if (headerChecked) {
                return;
            }
            headerChecked = true;
            if (headerLen < 106 || header[0] != 'I' || header[1] != 'S' || header[2] != 'A') {
                throw new IllegalArgumentException("必须提供完整 ISA…IEA 报文");
            }
            char e = (char) (header[3] & 0xFF);
            char c = (char) (header[104] & 0xFF);
            char t = (char) (header[105] & 0xFF);
            if (e == t || e == c || c == t) {
                throw new IllegalArgumentException("报文分隔符冲突");
            }
        }
    }

    /**
     * 入站单趟流式信封与实施指南状态机：
     * - 校验与 Order850Translator.parseEnvelope 对齐（无 8MiB/100k 段硬限制）；
     * - 普通业务事务不缓存段内容，仅 997 保留 AK 段，保证 187MB+ 文件 O(1) 堆内存；
     * - 按 groupControl:txControl 精确归属每个事务集的实施指南错误。
     */
    private static final class InboundInspectState {
        private static final int[] ISA_LENGTHS = {2, 10, 2, 10, 2, 15, 2, 15, 6, 4, 1, 5, 9, 1, 1, 1};
        private static final int MAX_GROUPS = 1_000;
        private static final int MAX_TOTAL_TRANSACTIONS = 50_000;
        private static final int MAX_SYNTAX_ERRORS = 200;
        private static final int MAX_GUIDE_ERRORS_PER_TX = 200;
        private static final int MAX_TOTAL_GUIDE_ERRORS = 1_000;
        private static final int MAX_SEGMENT_ELEMENTS = 256;
        private static final int MAX_SEGMENT_BYTES = 64 * 1024;
        private static final int MAX_997_SEGMENTS = 10_000;
        private static final int MAX_997_RETAINED_BYTES = 4 * 1024 * 1024;

        private final PartnerEntity partner;
        private final Function<String, Optional<PartnerGuideSpec>> guideLookup;
        private final Map<String, Optional<PartnerGuideSpec>> guideCache = new HashMap<>();
        private final Map<String, List<X12ValidationError>> guideErrorsByTxKey = new LinkedHashMap<>();
        private final Map<String, PartnerGuideSpec.ViolationAction> violationActionByGroup = new LinkedHashMap<>();
        private final List<X12ValidationError> syntaxErrors = new ArrayList<>();
        private final List<X12FunctionalGroup> groups = new ArrayList<>();
        private final Set<String> seenTxIds = new HashSet<>();

        private X12Delimiters delimiters = X12Delimiters.DEFAULT;
        private char componentSeparator = '>';
        private String senderQualifier = "";
        private String senderId;
        private String receiverQualifier = "";
        private String receiverId = "";
        private String date = "";
        private String time = "";
        private String version = DEFAULT_ISA_VERSION;
        private String controlNumber = "";
        private boolean ackRequested;
        private String usageIndicator = DEFAULT_USAGE;

        private boolean isaSeen;
        private boolean ieaSeen;
        private GroupDraft currentGroup;
        private TxDraft currentTx;
        private boolean retainCurrentTxSegments;
        private int groupCount;
        private int totalTransactions;
        private int totalGuideErrors;
        private int retained997Bytes;
        private int currentGroupTxCount;
        private int currentTxSegmentCount;
        private int currentSegmentBytes;
        private String currentTxKey = "";
        private PartnerGuideEvaluator.Session activeGuideSession;

        private String currentTag;
        private final List<String> currentElements = new ArrayList<>();
        private List<String> compositeParts;
        private int totalSegmentCount;

        private InboundInspectState(
                PartnerEntity partner,
                Function<String, Optional<PartnerGuideSpec>> guideLookup) {
            this.partner = partner;
            this.guideLookup = guideLookup;
        }

        private boolean shouldCaptureCurrentElements() {
            if (currentTag == null) {
                return false;
            }
            if (retainCurrentTxSegments || activeGuideSession != null) {
                return true;
            }
            return switch (currentTag) {
                case "ISA", "GS", "ST", "SE", "GE", "IEA" -> true;
                default -> false;
            };
        }

        private void beginSegment(String tag) {
            if (ieaSeen) {
                throw new IllegalArgumentException("交换缺少IEA或存在额外数据");
            }
            if (tag == null || !tag.matches("[A-Z][A-Z0-9]{1,2}")) {
                throw new IllegalArgumentException("X12段标识符无效");
            }
            currentTag = tag;
            currentElements.clear();
            currentSegmentBytes = 0;
            compositeParts = null;
            totalSegmentCount++;
        }

        private void beginComposite() {
            if (!shouldCaptureCurrentElements()) {
                return;
            }
            compositeParts = new ArrayList<>();
        }

        private void addElementData(String text) {
            if (!shouldCaptureCurrentElements()) {
                return;
            }
            String safe = text == null ? "" : text;
            currentSegmentBytes += safe.length();
            if (currentSegmentBytes > MAX_SEGMENT_BYTES) {
                throw new IllegalArgumentException("单个X12段超过64KiB安全上限");
            }
            if (compositeParts != null) {
                if (compositeParts.size() >= MAX_SEGMENT_ELEMENTS) {
                    throw new IllegalArgumentException("复合元素子项数量超过安全上限");
                }
                compositeParts.add(safe);
            } else {
                if (currentElements.size() >= MAX_SEGMENT_ELEMENTS) {
                    throw new IllegalArgumentException("单个X12段元素数量超过安全上限");
                }
                currentElements.add(safe);
            }
        }

        private void endComposite() {
            if (!shouldCaptureCurrentElements()) {
                return;
            }
            if (compositeParts == null) {
                currentElements.add("");
            } else {
                currentElements.add(String.join(String.valueOf(componentSeparator), compositeParts));
            }
            compositeParts = null;
        }

        private void endSegment() {
            switch (currentTag) {
                case "ISA" -> handleIsa(new X12Segment("ISA", List.copyOf(currentElements)));
                case "GS" -> handleGs(new X12Segment("GS", List.copyOf(currentElements)));
                case "ST" -> handleSt(new X12Segment("ST", List.copyOf(currentElements)));
                case "SE" -> handleSe(new X12Segment("SE", List.copyOf(currentElements)));
                case "GE" -> handleGe(new X12Segment("GE", List.copyOf(currentElements)));
                case "IEA" -> handleIea(new X12Segment("IEA", List.copyOf(currentElements)));
                default -> handleBusinessSegment();
            }
        }

        private void handleIsa(X12Segment isa) {
            if (isaSeen) {
                throw new IllegalArgumentException("事务缺少SE或信封结构错误");
            }
            if (isa.size() != 16) {
                throw new IllegalArgumentException("ISA 元素数不正确");
            }
            for (int i = 0; i < 16; i++) {
                if (isa.getElement(i + 1).length() != ISA_LENGTHS[i]) {
                    throw new IllegalArgumentException("ISA" + (i + 1) + " 定长不正确");
                }
            }
            if (!"00401".equals(isa.getElement(12)) || !"U".equals(isa.getElement(11))) {
                throw new IllegalArgumentException("当前仅支持 X12 004010");
            }
            expect(isa.getElement(5), partner.getIsaQualifier(), "伙伴 ISA 限定符");
            expect(isa.getElement(6).trim(), partner.getIsaId(), "伙伴 ISA ID");
            expect(isa.getElement(7), partner.getSelfIsaQualifier(), "本方 ISA 限定符");
            expect(isa.getElement(8).trim(), partner.getSelfIsaId(), "本方 ISA ID");
            expect(isa.getElement(15), partner.getUsageIndicator(), "测试/生产标识");
            if (!isa.getElement(13).matches("[0-9]{9}")) {
                throw new IllegalArgumentException("ISA13 控制号无效");
            }
            isaSeen = true;
            senderQualifier = isa.getElement(5);
            senderId = isa.getElement(6).trim();
            receiverQualifier = isa.getElement(7);
            receiverId = isa.getElement(8).trim();
            date = isa.getElement(9);
            time = isa.getElement(10);
            version = isa.getElement(12);
            controlNumber = isa.getElement(13);
            ackRequested = "1".equals(isa.getElement(14));
            usageIndicator = isa.getElement(15);
        }

        private void handleGs(X12Segment gs) {
            if (!isaSeen || currentGroup != null || currentTx != null) {
                throw new IllegalArgumentException("事务缺少SE或信封结构错误");
            }
            if (groupCount >= MAX_GROUPS) {
                throw new IllegalArgumentException("功能组数量超过安全上限");
            }
            if (!gs.getElement(1).matches("[A-Z0-9]{2}")) {
                throw new IllegalArgumentException("GS01功能组标识无效");
            }
            if (!gs.getElement(6).matches("[A-Za-z0-9]{1,9}")) {
                throw new IllegalArgumentException("GS06组控制号无效");
            }
            if (!"004010".equals(gs.getElement(8))) {
                throw new IllegalArgumentException("当前仅支持 GS08=004010");
            }
            expect(gs.getElement(2), partner.getGsId(), "伙伴 GS ID");
            expect(gs.getElement(3), partner.getSelfGsId(), "本方 GS ID");
            currentGroup = GroupDraft.from(gs);
            currentGroupTxCount = 0;
            groupCount++;
        }

        private void handleSt(X12Segment st) {
            if (currentGroup == null || currentTx != null) {
                throw new IllegalArgumentException("事务缺少SE或信封结构错误");
            }
            if (totalTransactions >= MAX_TOTAL_TRANSACTIONS) {
                throw new IllegalArgumentException("单次交换事务集总数超过安全上限");
            }
            String docType = st.getElement(1);
            String stCtrl = st.getElement(2);
            if (!docType.matches("[0-9]{3}")) {
                throw new IllegalArgumentException("ST01事务类型无效");
            }
            if (!stCtrl.matches("[A-Za-z0-9]{4,9}")) {
                throw new IllegalArgumentException("ST02事务控制号无效");
            }
            if ("850".equals(docType) && !"PO".equals(currentGroup.functionalId)) {
                throw new IllegalArgumentException("850要求 GS01=PO");
            }
            if (!seenTxIds.add(currentGroup.controlNumber + "/" + stCtrl)) {
                throw new IllegalArgumentException("事务控制号缺失或重复");
            }
            currentTx = TxDraft.from(st);
            currentGroupTxCount++;
            totalTransactions++;
            currentTxSegmentCount = 1; // ST 本身计 1
            retainCurrentTxSegments = "997".equals(docType);
            currentTxKey = ITranslationService.txKey(currentGroup.controlNumber, stCtrl);
            activeGuideSession = null;
            if (!retainCurrentTxSegments && guideLookup != null) {
                Optional<PartnerGuideSpec> guideOpt =
                        guideCache.computeIfAbsent(docType, dt -> {
                            Optional<PartnerGuideSpec> found = guideLookup.apply(dt);
                            return found == null ? Optional.empty() : found;
                        });
                if (guideOpt.isPresent()) {
                    PartnerGuideSpec spec = guideOpt.get();
                    violationActionByGroup.merge(
                            currentGroup.controlNumber,
                            spec.onViolation(),
                            (a, b) -> a == PartnerGuideSpec.ViolationAction.REJECT
                                            || b == PartnerGuideSpec.ViolationAction.REJECT
                                    ? PartnerGuideSpec.ViolationAction.REJECT
                                    : b);
                    activeGuideSession = PartnerGuideEvaluator.newSession(spec, MAX_GUIDE_ERRORS_PER_TX);
                    activeGuideSession.onStartTransaction(docType, stCtrl, currentTxSegmentCount);
                }
            }
        }

        private void handleBusinessSegment() {
            if (currentTx == null) {
                throw new IllegalArgumentException("事务缺少SE或信封结构错误");
            }
            currentTxSegmentCount++;
            if (retainCurrentTxSegments) {
                if (currentTx.segments.size() >= MAX_997_SEGMENTS
                        || retained997Bytes + currentSegmentBytes > MAX_997_RETAINED_BYTES) {
                    throw new IllegalArgumentException("997回执报文超过安全留存上限");
                }
                retained997Bytes += currentSegmentBytes;
                currentTx.segments.add(new X12Segment(currentTag, List.copyOf(currentElements)));
            } else if (activeGuideSession != null) {
                appendTxGuideErrors(activeGuideSession.onSegment(currentTxSegmentCount, currentTag, currentElements));
            }
        }

        private void handleSe(X12Segment se) {
            if (currentTx == null || currentGroup == null) {
                throw new IllegalArgumentException("事务缺少SE");
            }
            currentTxSegmentCount++; // SE 本身计 1
            expect(se.getElement(2), currentTx.controlNumber, "ST/SE 控制号");
            checkCount(se.getElement(1), currentTxSegmentCount, "SE 段数");
            if (activeGuideSession != null) {
                appendTxGuideErrors(activeGuideSession.onEndTransaction(currentTxSegmentCount));
                activeGuideSession = null;
            }
            currentGroup.transactions.add(currentTx.toTransaction());
            currentTx = null;
            retainCurrentTxSegments = false;
            currentTxKey = "";
        }

        private void handleGe(X12Segment ge) {
            if (currentGroup == null || currentTx != null || currentGroupTxCount == 0) {
                throw new IllegalArgumentException("功能组缺少事务或GE");
            }
            checkCount(ge.getElement(1), currentGroupTxCount, "GE 事务数");
            expect(ge.getElement(2), currentGroup.controlNumber, "GS/GE 控制号");
            groups.add(currentGroup.toGroup());
            currentGroup = null;
            currentGroupTxCount = 0;
        }

        private void handleIea(X12Segment iea) {
            if (!isaSeen || currentGroup != null || currentTx != null || groupCount == 0) {
                throw new IllegalArgumentException("交换缺少IEA或存在额外数据");
            }
            checkCount(iea.getElement(1), groupCount, "IEA 功能组数");
            expect(iea.getElement(2), controlNumber, "ISA/IEA 控制号");
            ieaSeen = true;
        }

        private void appendTxGuideErrors(List<X12ValidationError> errs) {
            if (errs == null || errs.isEmpty() || currentTxKey.isEmpty() || totalGuideErrors >= MAX_TOTAL_GUIDE_ERRORS) {
                return;
            }
            List<X12ValidationError> bucket =
                    guideErrorsByTxKey.computeIfAbsent(currentTxKey, k -> new ArrayList<>());
            for (X12ValidationError err : errs) {
                if (bucket.size() >= MAX_GUIDE_ERRORS_PER_TX || totalGuideErrors >= MAX_TOTAL_GUIDE_ERRORS) {
                    break;
                }
                bucket.add(err);
                totalGuideErrors++;
            }
        }

        private void addSyntaxError(EDIStreamReader reader, EDIStreamEvent event) {
            if (syntaxErrors.size() >= MAX_SYNTAX_ERRORS) {
                return;
            }
            Location location = reader.getLocation();
            int position = location.getSegmentPosition() > 0 ? location.getSegmentPosition() : totalSegmentCount;
            String tag = location.getSegmentTag();
            if (tag == null || tag.isBlank()) {
                tag = reader.hasText() ? reader.getText() : currentTag;
            }
            String code = "";
            try {
                EDIStreamValidationError errorType = reader.getErrorType();
                if (errorType != null) {
                    code = errorType.name();
                }
            } catch (IllegalStateException ignored) {
                code = event.name();
            }
            String message = reader.hasText() ? reader.getText() : code;
            syntaxErrors.add(new X12ValidationError(
                    position,
                    tag == null ? "" : tag,
                    ParseState.elementRef(reader),
                    code,
                    message == null || message.isBlank() ? code : message));
        }

        private InboundInspection finish() {
            if (!isaSeen || !ieaSeen || currentGroup != null || currentTx != null || groupCount == 0) {
                throw new IllegalArgumentException("交换缺少IEA或存在额外数据");
            }
            X12Interchange interchange = new X12Interchange(
                    delimiters,
                    senderQualifier,
                    senderId,
                    receiverQualifier,
                    receiverId,
                    date,
                    time,
                    version,
                    controlNumber,
                    ackRequested,
                    usageIndicator,
                    List.copyOf(groups));
            Map<String, List<X12ValidationError>> frozenGuide = new LinkedHashMap<>();
            guideErrorsByTxKey.forEach((k, v) -> frozenGuide.put(k, List.copyOf(v)));
            return new InboundInspection(
                    interchange,
                    Map.copyOf(frozenGuide),
                    List.copyOf(syntaxErrors),
                    Map.copyOf(violationActionByGroup));
        }

        private static void expect(String actual, String expected, String label) {
            if (!Objects.equals(actual, expected)) {
                throw new IllegalArgumentException(label + "不匹配");
            }
        }

        private static void checkCount(String value, int expected, String label) {
            // 与 Order850Translator.count 保持一致：按数字解析，兼容合法前导零（如 SE*0006*0001 / GE*01*1001）
            if (value == null || !value.matches("[0-9]{1,9}") || Integer.parseInt(value) != expected) {
                throw new IllegalArgumentException(label + "不一致");
            }
        }
    }
}
