package com.charles.interview.arena.admin.service;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * HKUDS/DeepTutor 统一网关 SSO 票据响应
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DeepTutorSsoVO {

    /** 一次性短时 SSO 票据（由 arena-gateway /dt-sso/callback 消费并换取 HttpOnly Cookie） */
    private String ticket;

    /** 在 HKUDS/DeepTutor 内自动映射的隔离账号名（arena_u_{userId}） */
    private String username;

    /** 票据有效期（秒） */
    private long expiresInSeconds;
}
