package com.yt.ai.genericworkflow.v1;
import com.yt.ai.domain.genericworkflow.WorkflowRepository;
import com.yt.ai.domain.genericworkflow.CanonicalJson;
import com.yt.ai.genericworkflow.GenericRequestLimitFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.core.annotation.Order;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
@Component
@Order(100)
@ConditionalOnProperty(name="edi.generic-workflow.v1.enabled",havingValue="true")
public class V1RequestLimitFilter extends GenericRequestLimitFilter {
    @Override protected boolean shouldNotFilter(HttpServletRequest request){return !request.getRequestURI().startsWith(request.getContextPath()+"/api/admin/generic-workflows/v1/");}
}
