package com.yt.ai;

import org.springframework.beans.factory.annotation.Configurable;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@MapperScan("com.yt.ai.infrastructure.dao")
@SpringBootApplication
@EnableScheduling
@Configurable
public class Application {

    public static void main(String[] args){
        SpringApplication.run(Application.class, args);
    }

}
