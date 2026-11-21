package com.yt.ai.as2;
import com.yt.ai.api.response.Response;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api/admin/ai/model")
public class AiModelController {
    private final AiModelService models;public AiModelController(AiModelService models){this.models=models;}
    @GetMapping public Response<AiModelService.View> view()throws Exception{return new Response<>("0000","成功",models.view());}
    @PutMapping public Response<AiModelService.View> save(@RequestBody AiModelService.Config config)throws Exception{return new Response<>("0000","已保存并生效",models.save(config));}
    @PostMapping("/test") public Response<AiModelService.TestResult> test()throws Exception{return new Response<>("0000","连接成功",models.test());}
    @GetMapping("/providers") public Response<AiModelService.ProvidersView> providers()throws Exception{return new Response<>("0000","成功",models.providers());}
    @PutMapping("/providers") public Response<AiModelService.ProvidersView> saveProviders(@RequestBody AiModelService.Providers providers)throws Exception{return new Response<>("0000","已保存",models.saveProviders(providers));}
    @PostMapping("/providers/{id}/test") public Response<AiModelService.TestResult> testProvider(@PathVariable String id)throws Exception{return new Response<>("0000","连接成功",models.testProvider(id));}
    @PostMapping("/providers/{id}/discover") public Response<AiModelService.ModelDiscovery> discoverModels(@PathVariable String id,@RequestBody(required=false) AiModelService.DiscoveryRequest draft)throws Exception{return new Response<>("0000","模型列表已获取",models.discoverModels(id,draft));}
}
