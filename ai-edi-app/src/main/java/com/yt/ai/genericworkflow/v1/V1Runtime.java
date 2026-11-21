package com.yt.ai.genericworkflow.v1;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.genericworkflow.*;
import com.yt.ai.domain.genericworkflow.CanonicalJson;
import com.yt.ai.domain.genericworkflow.WorkflowRepository;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.infrastructure.dao.genericworkflow.JdbcWorkflowRepository;
import java.nio.file.Path;
import java.util.*;
import javax.sql.DataSource;

/** Explicit composition root. Not registered unless a trusted registry and V1 flag are supplied. */
public final class V1Runtime implements AutoCloseable {
    public record Registry(List<HttpConnector.Target> http,List<As2Connector.Target> as2,HttpConnector.Secrets secrets,As2Connector.SecurityMaterial security) {
        public Registry{http=List.copyOf(http);as2=List.copyOf(as2);Objects.requireNonNull(secrets);Objects.requireNonNull(security);}
    }
    private final WorkflowRepository repository;private final DurableArtifacts artifacts;private final ReliableWorkflowRunner runner;private final HttpConnector http;
    public V1Runtime(DataSource isolatedSource,Path root,Registry registry,ITranslationService translation,ObjectMapper json)throws Exception {
        repository=new JdbcWorkflowRepository(isolatedSource,json); // Tables must be explicitly migrated first.
        artifacts=new DurableArtifacts(root,repository);
        try{
            runner=new ReliableWorkflowRunner(repository,artifacts,json);http=new HttpConnector(registry.http(),registry.secrets(),runner.audit(),json);
            var as2=new As2Connector(registry.as2(),registry.security(),artifacts,translation,runner.audit(),json);
            var handlers=new ArrayList<>(new BuiltinNodes(repository,artifacts,translation,repository::nextControl,BuiltinNodes.mockConnectors(),json).handlers());handlers.add(http);handlers.add(as2);runner.register(new WorkflowEngine(handlers));
        }catch(Exception e){artifacts.close();throw e;}
    }
    public WorkflowRepository repository(){return repository;}
    public ReliableWorkflowRunner runner(){return runner;}
    public DurableArtifacts artifacts(){return artifacts;}
    public void close()throws Exception{http.close();artifacts.close();}
}
