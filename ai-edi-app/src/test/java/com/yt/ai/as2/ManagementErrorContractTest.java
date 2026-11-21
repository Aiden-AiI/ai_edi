package com.yt.ai.as2;

import com.yt.ai.trigger.http.GlobalExceptionHandler;
import com.yt.ai.types.exception.AppException;
import com.yt.ai.types.enums.ResponseCode;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.io.IOException;
import java.util.NoSuchElementException;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ManagementErrorContractTest {
    @RestController static class Controller {
        @GetMapping("/failure") String failure() throws IOException {throw new IOException("credential=PRIVATE_FIXTURE");}
        @GetMapping("/parameter") String parameter(@RequestParam String required) {return required;}
        @GetMapping("/business") String business(){throw new AppException("fixture-code","fixture business message");}
        @GetMapping("/configuration") String configuration(){throw new IllegalStateException("请先配置测试参数");}
    }
    @Test void legacyAdviceKeepsHttp200WrapperAndKnownMessages() throws Exception {
        var mvc=MockMvcBuilders.standaloneSetup(new Controller()).setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(get("/business")).andExpect(status().isOk()).andExpect(jsonPath("$.code").value("fixture-code")).andExpect(jsonPath("$.info").value("fixture business message"));
        mvc.perform(get("/configuration")).andExpect(status().isOk()).andExpect(jsonPath("$.info").value("请先配置测试参数"));
        mvc.perform(get("/parameter")).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(ResponseCode.ILLEGAL_PARAMETER.getCode()));
    }
    @Test void unexpectedFailureDoesNotExposeRawExceptionText() throws Exception {
        var mvc=MockMvcBuilders.standaloneSetup(new Controller()).setControllerAdvice(new GlobalExceptionHandler()).build();
        // 服务端故障必须给出真实 5xx，否则探针与告警拿不到信号；信封与脱敏保持不变。
        mvc.perform(get("/failure")).andExpect(status().isInternalServerError()).andExpect(jsonPath("$.code").value(ResponseCode.UN_ERROR.getCode())).andExpect(jsonPath("$.info").value(ResponseCode.UN_ERROR.getInfo()));
    }
    @Test void callerFaultsKeepLegacyHttp200Envelope() throws Exception {
        var mvc=MockMvcBuilders.standaloneSetup(new Controller()).setControllerAdvice(new GlobalExceptionHandler()).build();
        for (String path : new String[]{"/business", "/configuration", "/parameter?required=x"})
            mvc.perform(get(path)).andExpect(status().isOk());
    }

    @Test void as2BoundaryKeepsStatusAndBodyContracts() {
        var advice=new As2Errors();
        Exception[] failures={new IllegalArgumentException("invalid"),new IllegalStateException("conflict"),new SecurityException("denied"),new NoSuchElementException("missing"),new IOException("private")};
        int[] statuses={400,409,403,404,400};
        for(int i=0;i<failures.length;i++){
            var response=advice.error(failures[i]);assertEquals(statuses[i],response.getStatusCode().value());assertEquals(String.valueOf(statuses[i]),response.getBody().getCode());
        }
        assertEquals("invalid",advice.error(failures[0]).getBody().getInfo());
        assertFalse(advice.error(failures[4]).getBody().getInfo().contains("private"));
    }
}
