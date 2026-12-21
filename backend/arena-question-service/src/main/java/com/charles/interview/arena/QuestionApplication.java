package com.charles.interview.arena;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * 题库与资产服务启动类（智能平台）
 * 覆盖：题库 CRUD / RAG 检索问答 / 沙箱判题 / FSRS 复习记忆
 * classpath 上只有 common + 本题库域代码，根包扫描不会误加载面试域 Bean
 */
@SpringBootApplication
@MapperScan("com.charles.interview.arena.mapper")
@EnableDiscoveryClient
public class QuestionApplication {

    public static void main(String[] args) {
        SpringApplication.run(QuestionApplication.class, args);
    }
}
