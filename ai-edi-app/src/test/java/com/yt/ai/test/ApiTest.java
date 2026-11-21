package com.yt.ai.test;

import com.yt.ai.Application;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import org.junit.jupiter.api.Test;

/** 不启动依赖数据库的完整容器，只校验应用入口存在。 */
public class ApiTest {

    @Test
    public void applicationEntryPointIsAvailable() throws Exception {
        assertNotNull(Application.class.getDeclaredMethod("main", String[].class));
    }
}
