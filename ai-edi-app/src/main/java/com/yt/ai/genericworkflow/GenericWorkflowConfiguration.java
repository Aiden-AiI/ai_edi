package com.yt.ai.genericworkflow;

import com.fasterxml.jackson.databind.*;
import com.yt.ai.domain.genericworkflow.*;
import com.yt.ai.domain.translation.service.ITranslationService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.beans.factory.annotation.Value;
import java.io.*;
import java.nio.file.Path;

@Configuration
@ConditionalOnProperty(name="edi.generic-workflow.enabled",havingValue="true")
public class GenericWorkflowConfiguration {
    @Bean(destroyMethod="close") GenericFileStore genericFileStore(ObjectMapper json,@Value("${edi.generic-workflow.test-store:./data/generic-workflow-test}") String path)throws IOException {
        var store=new GenericFileStore(Path.of(path),json);
        try{for(String id:new String[]{"invoice-json-test","invoice-x12-test"})try(var input=getClass().getResourceAsStream("/generic-workflow/"+id+".json")){if(input==null)throw new IOException("Missing test schema");store.register(id,1,json.readTree(input));}return store;}catch(IOException|RuntimeException failure){store.close();throw failure;}
    }
    @Bean WorkflowEngine genericWorkflowEngine(GenericFileStore store,ITranslationService translation,ObjectMapper json){return new WorkflowEngine(new BuiltinNodes(store,store,translation,store::nextControl,BuiltinNodes.mockConnectors(),json).handlers());}
    @Bean GenericWorkflowService genericWorkflowService(GenericFileStore store,WorkflowEngine engine,ObjectMapper json){return new GenericWorkflowService(store,engine,json);}
}
