package com.yt.ai.genericworkflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import com.yt.ai.as2.AdminAccessFilter;
import com.yt.ai.api.response.Response;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.mybatis.spring.boot.autoconfigure.MybatisAutoConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.web.bind.annotation.*;
import java.util.*;

/** Local QA harness ONLY. Loads no application scan, database, scheduler, or real AS2 runtime. */
public final class GenericWorkflowTestServer {
    public static void main(String[] args){var app=new SpringApplication(QaConfiguration.class);app.setDefaultProperties(Map.of("server.address","127.0.0.1","server.port","18092","spring.config.location","optional:classpath:/generic-workflow/qa-not-present.yml","edi.generic-workflow.enabled","true","edi.generic-workflow.qa-harness","true","edi.generic-workflow.test-store",System.getProperty("generic.qa.store","/tmp/ai-edi-generic-workflow-qa")));app.run(args);}
    @TestConfiguration
    @ConditionalOnProperty(name="edi.generic-workflow.qa-harness",havingValue="true")
    @EnableAutoConfiguration(exclude={DataSourceAutoConfiguration.class,MybatisAutoConfiguration.class})
    @Import({GenericWorkflowConfiguration.class,GenericWorkflowController.class,GenericRequestLimitFilter.class,QaCatalog.class})
    public static class QaConfiguration {
        @Bean ITranslationService translation(){return new StaediTranslationService((partner,direction,type)->{throw new IllegalStateException("Production controls disabled in QA server");});}
        @Bean AdminAccessFilter access(){return new AdminAccessFilter("");}
    }
    @RestController @ConditionalOnProperty(name="edi.generic-workflow.qa-harness",havingValue="true") public static class QaCatalog {
        @GetMapping({"/api/admin/as2/partners", "/api/admin/partners"}) public Response<List<Map<String,String>>> partners(){return new Response<>("0000","成功",List.of(Map.of("partnerCode","test","partnerName","隔离测试伙伴")));}
        @GetMapping("/api/admin/workflows/partners/{partner}") public Response<List<Object>> workflows(){return new Response<>("0000","成功",List.of());}
    }
}
