package com.charles.interview.arena;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * 登录认证服务启动类
 * 只扫描用户域 + 共享基础包；不引入 AI/ES/Kafka，保持轻量
 */
@SpringBootApplication(scanBasePackages = {
        "com.charles.interview.arena.common",
        "com.charles.interview.arena.config",
        "com.charles.interview.arena.exception",
        "com.charles.interview.arena.admin"
})
@MapperScan("com.charles.interview.arena.mapper")
@EnableDiscoveryClient
public class AuthApplication {

    public static void main(String[] args) {
        SpringApplication.run(AuthApplication.class, args);
    }
}
