package com.yt.ai.as2;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.UnknownHostException;
import java.nio.file.*;
import java.util.concurrent.ExecutionException;
import javax.net.ssl.SSLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
class AiModelServiceTest {
 @TempDir Path directory;
 AiModelService service(){return new AiModelService(new ObjectMapper(),directory.toString(),"a-long-test-password-123","","https://example.com","/v1/chat/completions","test-secret-not-real","model-a");}
 AiModelService.Config config(int revision,String base,String key){return new AiModelService.Config(revision,true,"Custom",base,"/v1/chat/completions","model-b",32768,4096,0.2,1,60000,key);}
 @Test void secretsAreEncryptedAndBlankRetainsOnlySameEndpoint()throws Exception{var s=service();assertTrue(s.view().keyConfigured());assertEquals("ENVIRONMENT",s.view().source());var saved=s.save(config(0,"https://example.com",""));assertEquals(1,saved.revision());assertEquals("model-b",saved.model());assertFalse(Files.readString(directory.resolve("ai/model.json")).contains("test-secret-not-real"));assertTrue(service().view().keyConfigured());assertThrows(IllegalArgumentException.class,()->s.save(config(1,"https://another.com","")));assertEquals(2,s.save(config(1,"https://example.com","new-test-key")).revision());assertThrows(IllegalStateException.class,()->s.save(config(1,"https://example.com","")));}
 @Test void invalidBudgetsAndUnsafeEndpointRejected(){assertThrows(IllegalArgumentException.class,()->AiModelService.validate(new AiModelService.Config(0,true,"Custom","https://example.com","/v1/chat/completions","m",2048,4096,0,1,60000,"")));assertThrows(IllegalArgumentException.class,()->AiModelService.validate(config(0,"http://example.com","")));}
 @Test void connectionFailuresAreActionableWithoutLeakingOriginalDetails(){assertTrue(AiModelService.connectionFailure(new ExecutionException(new SSLException("secret-token"))).contains("TLS"));assertFalse(AiModelService.connectionFailure(new UnknownHostException("private-host")).contains("private-host"));assertTrue(AiModelService.connectionFailure(new IOException("GOAWAY private-url?api_key=secret")).contains("HTTP/2"));assertFalse(AiModelService.connectionFailure(new IOException("secret")).contains("secret"));}

 @Test void taskBudgetsNeverExceedConfiguredMaximum(){assertEquals(2048,AiModelService.taskOutputLimit(65536,2048));assertEquals(512,AiModelService.taskOutputLimit(512,2048));assertEquals(65536,AiModelService.taskOutputLimit(65536,null));assertEquals(128,AiModelService.taskOutputLimit(512,1));}
 // auto（0）配置表示不在请求中下发 max_tokens、由服务端默认决定：
 @Test void autoOutputOmitsMaxTokensUnlessExplicitLimitRequested(){
  assertEquals(AiModelService.MAX_OUTPUT_AUTO,AiModelService.taskOutputLimit(0,null));
  assertEquals(AiModelService.MAX_OUTPUT_AUTO,AiModelService.taskOutputLimit(0,0));
  assertEquals(2048,AiModelService.taskOutputLimit(0,2048));
  // auto 不参与“小于上下文”校验，也不要求 >=128
  assertDoesNotThrow(()->AiModelService.validate(new AiModelService.Config(0,true,"Custom","https://example.com","/v1/chat/completions","m",32768,0,0,1,60000,"")));
  // auto 之外仍需 >=128 且 < context
  assertThrows(IllegalArgumentException.class,()->AiModelService.validate(new AiModelService.Config(0,true,"Custom","https://example.com","/v1/chat/completions","m",32768,64,0,1,60000,"")));
 }
 @Test void agnesFullBudgetsCanBeSavedAndErrorIdentifiesIncorrectField()throws Exception{
  var model=service();var saved=model.save(new AiModelService.Config(0,true,"Agnes","https://example.com","/v1/chat/completions","agnes-2.5-flash",524288,65536,0,1,60000,""));assertEquals(524288,saved.contextTokens());assertEquals(65536,saved.maxOutputTokens());
  // 上限已放宽到 MAX_OUTPUT_TOKENS=384,000（见 AiModelService:52-53）；此处校验真实边界。
  var tooLarge=assertThrows(IllegalArgumentException.class,()->AiModelService.validate(new AiModelService.Config(0,true,"Agnes","https://example.com","/v1/chat/completions","agnes-2.5-flash",524288,384001,0,1,60000,"")));assertTrue(tooLarge.getMessage().contains("384,000"));
  var abbreviated=assertThrows(IllegalArgumentException.class,()->AiModelService.validate(new AiModelService.Config(0,true,"Agnes","https://example.com","/v1/chat/completions","agnes-2.5-flash",512,65536,0,1,60000,"")));assertTrue(abbreviated.getMessage().contains("524288"));assertTrue(AiModelService.responseLimit(65536)>65536*16);
 }

}
