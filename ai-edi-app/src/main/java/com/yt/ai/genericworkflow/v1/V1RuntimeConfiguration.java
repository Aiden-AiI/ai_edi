package com.yt.ai.genericworkflow.v1;
import com.yt.ai.domain.genericworkflow.WorkflowRepository;
import com.yt.ai.domain.genericworkflow.CanonicalJson;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.translation.service.ITranslationService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.nio.file.Path;

@Configuration
@ConditionalOnProperty(name="edi.generic-workflow.v1.enabled",havingValue="true")
public class V1RuntimeConfiguration {
    @Bean(destroyMethod="close") V1Runtime genericWorkflowV1Runtime(ObjectMapper json,ITranslationService translation,V1Runtime.Registry registry,
        @Value("${edi.generic-workflow.v1.jdbc-url}") String url,@Value("${edi.generic-workflow.v1.jdbc-user}") String user,
        @Value("${edi.generic-workflow.v1.jdbc-password}") String password,@Value("${edi.generic-workflow.v1.artifacts}") String artifacts)throws Exception {
        if(!"jdbc:mysql://127.0.0.1:13316/gw_v1_test".equals(url)||!"gw_v1".equals(user))throw new IllegalArgumentException("V1 development runtime requires a dedicated isolated local schema");
        // Never expose this DataSource as a Spring bean: legacy MyBatis/transaction wiring stays unchanged.
        return new V1Runtime(new DriverManagerDataSource(url,user,password),Path.of(artifacts),registry,translation,json);
    }
}
