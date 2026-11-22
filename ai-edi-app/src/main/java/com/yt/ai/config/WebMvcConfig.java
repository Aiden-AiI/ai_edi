package com.yt.ai.config;

import com.yt.ai.governance.RbacInterceptor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    @Autowired
    private ThreadPoolExecutor threadPoolExecutor;

    @Autowired(required = false)
    private RbacInterceptor rbacInterceptor;

    @Override
    public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        ThreadPoolTaskExecutor taskExecutor = new ThreadPoolTaskExecutor();
        taskExecutor.setCorePoolSize(threadPoolExecutor.getCorePoolSize());
        taskExecutor.setMaxPoolSize(threadPoolExecutor.getMaximumPoolSize());
        taskExecutor.setKeepAliveSeconds((int) threadPoolExecutor.getKeepAliveTime(TimeUnit.SECONDS));
        taskExecutor.setQueueCapacity(5000);
        taskExecutor.setThreadNamePrefix("async-mvc-");
        taskExecutor.setRejectedExecutionHandler(threadPoolExecutor.getRejectedExecutionHandler());
        taskExecutor.initialize();

        configurer.setTaskExecutor(taskExecutor);
        configurer.setDefaultTimeout(30000L); // 30秒超时
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        if (rbacInterceptor != null) {
            registry.addInterceptor(rbacInterceptor)
                    .addPathPatterns("/api/admin/**")
                    .excludePathPatterns("/api/admin/auth/**");
        }
    }

}
