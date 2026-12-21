package com.charles.interview.arena.memory.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 记忆模块 LLM 配置
 * <p>
 * 评分/抽取显式 defaultOptions 覆盖 model——不复用 fallbackChatClient
 * （已知缺陷：未覆盖 model，降级实际同主模型）。
 * <p>
 * 模型选择：实测本账号 qwen-turbo 无配额（单条请求也持续 429 limit_requests），
 * 故默认 qwen-plus；账号开通廉价模型配额后改 interview.memory.score-model 即可。
 */
@Configuration
public class MemoryLlmConfig {

    @Bean("memoryScoreChatClient")
    public ChatClient memoryScoreChatClient(ChatClient.Builder builder,
            @Value("${interview.memory.score-model:qwen-plus}") String scoreModel) {
        return builder
                .defaultOptions(OpenAiChatOptions.builder()
                        .model(scoreModel)
                        .temperature(0.1)
                        .build())
                .build();
    }
}
