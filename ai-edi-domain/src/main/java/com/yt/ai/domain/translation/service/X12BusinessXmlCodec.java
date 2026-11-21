package com.yt.ai.domain.translation.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.mapping.service.GenericXmlMappingEngine;
import com.yt.ai.domain.mapping.service.MappingFormats;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import com.yt.ai.domain.translation.model.valobj.*;
import java.util.*;
import org.w3c.dom.Element;

/** Explicit segment-model XML adapter; arbitrary ASN/business XML is not an X12 segment model. */
public final class X12BusinessXmlCodec {
    private X12BusinessXmlCodec() {}
    public static String write(List<X12Segment> segments) throws Exception {
        var document=GenericXmlMappingEngine.document("<X12Business/>");
        var root=document.getDocumentElement();
        for(var segment:segments) {
            var node=document.createElement(segment.tag());root.appendChild(node);
            for(int i=0;i<segment.elements().size();i++){
                var cell=document.createElement(segment.tag()+String.format(Locale.ROOT,"%02d",i+1));
                cell.setTextContent(segment.elements().get(i));node.appendChild(cell);
            }
        }
        return OrderMappingEngine.serialize(document);
    }
    public static List<X12Segment> read(String xml,X12Delimiters delimiters) throws Exception {
        var root=GenericXmlMappingEngine.document(xml).getDocumentElement();
        if(!root.getTagName().equals("X12Business") || root.hasAttributes())throw new IllegalArgumentException("X12发送输入必须为X12Business段模型XML");
        var result=new ArrayList<X12Segment>();var json=new ObjectMapper();
        for(var child=root.getFirstChild();child!=null;child=child.getNextSibling())if(child instanceof Element segment){
            if(segment.hasAttributes())throw new IllegalArgumentException("段模型不支持属性");
            var values=json.createObjectNode();
            for(var cell=segment.getFirstChild();cell!=null;cell=cell.getNextSibling())if(cell instanceof Element element){
                if(element.hasAttributes() || element.getElementsByTagName("*").getLength()>0 || values.has(element.getTagName()))throw new IllegalArgumentException("段元素必须是唯一叶子字段");
                values.put(element.getTagName(),element.getTextContent());
            }
            var wrapper=json.createObjectNode();wrapper.set(segment.getTagName(),values);
            result.addAll(MappingFormats.segments(wrapper,delimiters));
        }
        if(result.isEmpty())throw new IllegalArgumentException("业务段不能为空");
        return List.copyOf(result);
    }
}
