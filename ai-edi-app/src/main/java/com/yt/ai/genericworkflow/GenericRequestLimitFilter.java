package com.yt.ai.genericworkflow;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** Bound chunked and declared bodies before Jackson allocates a graph/schema tree. */
@Component
@Order(100)
@ConditionalOnProperty(name="edi.generic-workflow.enabled",havingValue="true")
public class GenericRequestLimitFilter extends OncePerRequestFilter {
    private static final int LIMIT=1024*1024;
    @Override protected boolean shouldNotFilter(HttpServletRequest r){return !r.getRequestURI().startsWith(r.getContextPath()+"/api/admin/generic-workflows/");}
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)throws IOException,ServletException {
        if(request.getContentLengthLong()>LIMIT){reject(response);return;}
        byte[] body=request.getInputStream().readNBytes(LIMIT+1);if(body.length>LIMIT){reject(response);return;}
        var wrapped=new HttpServletRequestWrapper(request){
            @Override public ServletInputStream getInputStream(){var input=new ByteArrayInputStream(body);return new ServletInputStream(){public int read(){return input.read();}public boolean isFinished(){return input.available()==0;}public boolean isReady(){return true;}public void setReadListener(ReadListener listener){throw new UnsupportedOperationException("Async request body reading unsupported");}};}
            @Override public BufferedReader getReader(){return new BufferedReader(new InputStreamReader(getInputStream(),StandardCharsets.UTF_8));}
        };
        chain.doFilter(wrapped,response);
    }
    private void reject(HttpServletResponse response)throws IOException{response.setStatus(413);response.setContentType("application/json;charset=UTF-8");response.getWriter().write("{\"code\":\"413\",\"info\":\"Generic workflow request exceeds 1 MiB\",\"data\":null}");}
}
