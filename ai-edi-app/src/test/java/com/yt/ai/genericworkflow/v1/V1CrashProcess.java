package com.yt.ai.genericworkflow.v1;
import com.yt.ai.infrastructure.dao.genericworkflow.JdbcWorkflowRepository;
import com.yt.ai.domain.genericworkflow.CanonicalJson;
import com.fasterxml.jackson.databind.*;
import com.yt.ai.domain.genericworkflow.*;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.nio.file.Path;
import java.net.*;
import java.util.*;
import static com.yt.ai.domain.genericworkflow.WorkflowModel.*;
/** Actual abruptly terminated JVM, not a caught simulated exception. */
public final class V1CrashProcess {
    public static void main(String[] args)throws Exception {
        var json=new ObjectMapper();var source=new DriverManagerDataSource(System.getenv("GW_V1_MYSQL_URL"),System.getenv("GW_V1_MYSQL_USER"),System.getenv("GW_V1_MYSQL_PASSWORD"));
        var repo=new JdbcWorkflowRepository(source,json);
        try(var artifacts=new DurableArtifacts(Path.of(args[0]),repo)) {
            var runner=new ReliableWorkflowRunner(repo,artifacts,json);
            String mode=args[1];var handlers=new ArrayList<NodeHandler>();
            handlers.add(new NodeHandler(){public String type(){return "WEBHOOK";}public void validate(Node n){}public Result execute(Context c,Node n){return Result.success(c.input());}});
            handlers.add(new NodeHandler(){public String type(){return "MAP";}public void validate(Node n){}public Result execute(Context c,Node n){if(mode.equals("pure"))Runtime.getRuntime().halt(91);return Result.success(c.input());}});
            handlers.add(new NodeHandler(){public String type(){return "HTTP";}public void validate(Node n){}public Result execute(Context c,Node n){
                if(mode.equals("external"))try {
                    var connection=(HttpURLConnection)URI.create("http://127.0.0.1:"+args[2]+"/commit").toURL().openConnection(Proxy.NO_PROXY);connection.setRequestMethod("POST");connection.setDoOutput(true);connection.setFixedLengthStreamingMode(2);connection.setRequestProperty("Idempotency-Key",JdbcWorkflowRepository.digest(c.executionId()+"/"+c.nodeId()));connection.setConnectTimeout(1000);connection.setReadTimeout(1000);try(var out=connection.getOutputStream()){out.write("{}".getBytes());}if(connection.getResponseCode()!=200)throw new IllegalStateException("Mock did not commit");Runtime.getRuntime().halt(92);
                }catch(Exception e){throw new IllegalStateException(e);}return Result.success(c.input());}});
            runner.register(new WorkflowEngine(handlers));runner.run("test","invoice",1,"crash",json.createObjectNode().put("amount",1));
        }
    }
}
