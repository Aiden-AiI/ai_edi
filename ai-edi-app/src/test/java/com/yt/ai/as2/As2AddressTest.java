package com.yt.ai.as2;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class As2AddressTest {
    @Test void buildsReceiveUrlFromDeploymentOrigin() {
        assertEquals("https://edi.example.com/api/as2/receive",As2Runtime.receiveUrlFromPublicBase(" https://edi.example.com/ "));
        assertEquals("http://192.0.2.10:8091/api/as2/receive",As2Runtime.receiveUrlFromPublicBase("http://192.0.2.10:8091"));
        assertEquals("http://[::1]:8091/api/as2/receive",As2Runtime.receiveUrlFromPublicBase("http://[::1]:8091/"));
    }
    @Test void rejectsFullEndpointOrMalformedDeploymentOrigins() {
        for(String value:new String[]{"https://edi.example.com/api/as2/receive","https://edi.example.com/prefix/","https://user:secret@edi.example.com",
                "https://edi.example.com?x=1","https://edi.example.com#section","https://edi.example.com?","https://edi.example.com#",
                "ftp://edi.example.com","edi.example.com","https://edi.example.com:0","https://edi.example.com:65536","https://edi.example.com:","", "https:///"})
            assertThrows(IllegalArgumentException.class,()->As2Runtime.receiveUrlFromPublicBase(value),value);
    }
}
