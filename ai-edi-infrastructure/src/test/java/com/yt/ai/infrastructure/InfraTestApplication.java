package com.yt.ai.infrastructure;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;

/**
 * infrastructure 模块测试入口：只启用自动配置（H2 数据源 + MyBatis 扫描本包下的 @Mapper），不做组件扫描。
 * 需要的仓储实现等 Bean 在测试类里用 @Import 显式引入。
 */
@SpringBootConfiguration
@EnableAutoConfiguration
@MapperScan("com.yt.ai.infrastructure.dao")
public class InfraTestApplication {
}
