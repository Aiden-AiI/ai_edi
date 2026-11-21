package com.yt.ai.as2;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.mapping.service.GenericXmlMappingEngine;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;

import static org.junit.jupiter.api.Assertions.*;
class GenericXmlMappingEngineTest {
    final ObjectMapper json=new ObjectMapper();
    OrderMappingEngine.Rule r(String scope,String source,String target,String transform){return new OrderMappingEngine.Rule(scope,source,target,transform,"",true);}
    @Test void arbitraryNamespacedXmlMapsAttributesAndRepeatedItemsDirectlyToJson()throws Exception{
        var xml="<Invoice xmlns='https://example.org/invoice' id='INV-42'><Date>20261004</Date><Lines><Line sku='A'><Qty>2</Qty></Line><Line sku='B'><Qty>3</Qty></Line></Lines></Invoice>";
        String date="*[local-name()='Date' and namespace-uri()='https://example.org/invoice']",loop="*[local-name()='Lines' and namespace-uri()='https://example.org/invoice']/*[local-name()='Line' and namespace-uri()='https://example.org/invoice']",qty="*[local-name()='Qty' and namespace-uri()='https://example.org/invoice']";
        var c=new OrderMappingEngine.Config(0,List.of(r("ORDER","@id","document.number","COPY"),r("ORDER",date,"document.date","DATE"),r("DETAIL","@sku","sku","COPY"),r("DETAIL",qty,"qty","NUMBER")),json.readTree("{\"document\":{\"number\":\"\",\"date\":\"\",\"items\":[{\"sku\":\"\",\"qty\":0}]}}"),"document.items",null,null,null,loop,"JSON",null);
        var result=GenericXmlMappingEngine.apply(xml,c);assertEquals("INV-42",result.json().at("/document/number").asText());assertEquals("2026-10-04",result.json().at("/document/date").asText());assertEquals(2,result.json().at("/document/items").size());assertEquals(3,result.json().at("/document/items/1/qty").asInt());assertEquals("B",result.json().at("/document/items/1/sku").asText());assertEquals(result.json().toString(),json.readTree(result.output()).toString());
    }
    @Test void xmlOutputPreservesTargetRootNamespaceAttributesAndRepeatedElements()throws Exception{
        String target="<t:Dispatch xmlns:t='urn:dispatch' mode='test'><t:Item code=''><t:Quantity>0</t:Quantity></t:Item></t:Dispatch>";
        var c=new OrderMappingEngine.Config(0,List.of(r("DETAIL","@sku","_attributes.code","COPY"),r("DETAIL","Qty","t:Quantity","NUMBER")),json.readTree("{\"t:Dispatch\":{\"t:Item\":[{\"_attributes\":{\"code\":\"\"},\"t:Quantity\":0}]}}"),"t:Dispatch.t:Item",null,null,null,"Line","XML",target);
        var result=GenericXmlMappingEngine.apply("<Inventory><Line sku='A'><Qty>2</Qty></Line><Line sku='B'><Qty>4</Qty></Line></Inventory>",c);
        var doc=GenericXmlMappingEngine.document(result.output());assertEquals("urn:dispatch",doc.getDocumentElement().getNamespaceURI());assertEquals("test",doc.getDocumentElement().getAttribute("mode"));assertEquals(2,doc.getElementsByTagNameNS("urn:dispatch","Item").getLength());assertEquals("B",((Element)doc.getElementsByTagNameNS("urn:dispatch","Item").item(1)).getAttribute("code"));assertEquals("4",doc.getElementsByTagNameNS("urn:dispatch","Quantity").item(1).getTextContent());
    }
    @Test void requiredFieldsUnsafeXpathAndXmlEntitiesFailInsteadOfSilentlyMapping()throws Exception{
        var c=new OrderMappingEngine.Config(0,List.of(r("ORDER","missing","id","COPY")),json.readTree("{\"id\":\"\"}"),null);
        assertThrows(IllegalArgumentException.class,()->GenericXmlMappingEngine.apply("<Any><id>1</id></Any>",c));
        assertThrows(Exception.class,()->GenericXmlMappingEngine.document("<!DOCTYPE Any [<!ENTITY e SYSTEM 'file:///etc/passwd'>]><Any>&e;</Any>"));
        assertThrows(IllegalArgumentException.class,()->OrderMappingEngine.validateXPath("document('file')"));
        assertThrows(IllegalArgumentException.class,()->OrderMappingEngine.validateXPath("../id"));
    }
    @Test void rootValuesLoopValuesAndScalarArraysCanMapAcrossScopes()throws Exception{
        var rules=List.of(new OrderMappingEngine.Rule("DETAIL","@id","orderId","COPY","",true,"ROOT"),new OrderMappingEngine.Rule("DETAIL","@sku","sku","COPY","",true,"LOOP"),new OrderMappingEngine.Rule("ORDER","Line/@sku","firstSku","COPY","",true,"ROOT"),new OrderMappingEngine.Rule("ORDER","Line/Qty","quantities","ARRAY_NUMBER","",true,"ROOT"));
        var c=new OrderMappingEngine.Config(0,rules,json.readTree("{\"lines\":[{\"orderId\":\"\",\"sku\":\"\"}],\"firstSku\":\"\",\"quantities\":[]}"),"lines",null,null,null,"Line","JSON",null);
        var out=GenericXmlMappingEngine.apply("<Order id='O-1'><Line sku='A'><Qty>2</Qty></Line><Line sku='B'><Qty>4</Qty></Line></Order>",c).json();
        assertEquals("O-1",out.at("/lines/0/orderId").asText());assertEquals("O-1",out.at("/lines/1/orderId").asText());assertEquals("B",out.at("/lines/1/sku").asText());assertEquals("A",out.path("firstSku").asText());assertEquals(2,out.path("quantities").size());assertEquals(4,out.at("/quantities/1").asInt());assertTrue(out.at("/quantities/1").isNumber());
    }

    @Test void eachRepeatedItemEvaluatesStringAndNumericConditionsAndCanSelectOtherFields()throws Exception{
        var textCondition=new OrderMappingEngine.Condition("Code","EQ","SA",new OrderMappingEngine.Branch(null,"A",null),new OrderMappingEngine.Branch(null,"B",null),"LOOP");
        var numberCondition=new OrderMappingEngine.Condition("Qty","GT","10",new OrderMappingEngine.Branch("@id",null,"ROOT"),new OrderMappingEngine.Branch("Code",null,"LOOP"),"LOOP");
        var rules=List.of(new OrderMappingEngine.Rule("DETAIL","Code","type","COPY","",true,"ROOT",textCondition),new OrderMappingEngine.Rule("DETAIL","Qty","chosen","COPY","",true,"ROOT",numberCondition));
        var c=new OrderMappingEngine.Config(0,rules,json.readTree("{\"items\":[{\"type\":\"\",\"chosen\":\"\"}]}"),"items",null,null,null,"PO1","JSON",null);
        OrderMappingEngine.validate(c);
        var output=GenericXmlMappingEngine.apply("<Order id='ROOT'><PO1><Code>SA</Code><Qty>2</Qty></PO1><PO1><Code>ZZ</Code><Qty>11</Qty></PO1></Order>",c).json();
        assertEquals(2,output.path("items").size());assertEquals("A",output.at("/items/0/type").asText());assertEquals("B",output.at("/items/1/type").asText());assertEquals("SA",output.at("/items/0/chosen").asText());assertEquals("ROOT",output.at("/items/1/chosen").asText());
        var restored=json.readValue(json.writeValueAsString(c),OrderMappingEngine.Config.class);
        assertEquals(c,restored);assertEquals(output,GenericXmlMappingEngine.apply("<Order id='ROOT'><PO1><Code>SA</Code><Qty>2</Qty></PO1><PO1><Code>ZZ</Code><Qty>11</Qty></PO1></Order>",restored).json());
    }
    @Test void invalidNumericInputAndUnselectedFieldBranchAreRejected()throws Exception{
        var predicate=new OrderMappingEngine.Condition("Qty","GT","10",new OrderMappingEngine.Branch(null,"1",null),new OrderMappingEngine.Branch(null,"0",null),null);
        var c=new OrderMappingEngine.Config(0,List.of(new OrderMappingEngine.Rule("ORDER","Qty","quantity","NUMBER","",true,null,predicate)),json.readTree("{\"quantity\":0}"),null);
        assertEquals(1,GenericXmlMappingEngine.apply("<Order><Qty>11</Qty></Order>",c).json().path("quantity").asInt());
        assertThrows(IllegalArgumentException.class,()->GenericXmlMappingEngine.apply("<Order><Qty>invalid</Qty></Order>",c));
        var invalid=new OrderMappingEngine.Condition("Qty","EQ","1",new OrderMappingEngine.Branch("",null,"LOOP"),new OrderMappingEngine.Branch(null,"B",null),null);
        assertThrows(IllegalArgumentException.class,()->OrderMappingEngine.validate(new OrderMappingEngine.Config(0,List.of(new OrderMappingEngine.Rule("ORDER","Qty","id","COPY","",false,null,invalid)))));
    }

    @Test void conditionalOperatorsHandleBoundariesEmptyValuesAndTextLists(){
        assertTrue(OrderMappingEngine.matches("2","LT","10"));assertTrue(OrderMappingEngine.matches("10","GTE","10"));assertTrue(OrderMappingEngine.matches("10","LTE","10"));assertFalse(OrderMappingEngine.matches("10","GT","10"));
        assertTrue(OrderMappingEngine.matches("","EMPTY",""));assertTrue(OrderMappingEngine.matches("SA","NOT_EMPTY",""));assertFalse(OrderMappingEngine.matches("","GT","10"));
        assertTrue(OrderMappingEngine.matches("SA","NE","ZZ"));assertTrue(OrderMappingEngine.matches("SA","IN","ZZ, SA"));assertTrue(OrderMappingEngine.matches("SA-1","STARTS_WITH","SA"));assertTrue(OrderMappingEngine.matches("SA-1","ENDS_WITH","1"));assertTrue(OrderMappingEngine.matches("SA-1","CONTAINS","A-"));
    }
}
