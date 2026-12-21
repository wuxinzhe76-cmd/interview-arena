package com.charles.interview.arena;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * 智能面试服务启动类
 * 覆盖：面试状态机 / Harness / ReAct / 报告与记忆整合
 * 选题与知识检索通过 OpenFeign 调 arena-question-service 内部接口
 */
@SpringBootApplication
@MapperScan("com.charles.interview.arena.mapper")
@EnableDiscoveryClient
@EnableFeignClients(basePackages = "com.charles.interview.arena.agent.client")
public class InterviewApplication {

    public static void main(String[] args) {
        SpringApplication.run(InterviewApplication.class, args);
    }
}
