package com.charles.interview.arena.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.charles.interview.arena.model.entity.ReviewAttemptLog;

public interface ReviewAttemptLogMapper extends BaseMapper<ReviewAttemptLog> {

    /**
     * 条件置位抽取标记：仅 0→1，MQ 重投时第二次更新影响行数为 0（幂等）
     */
    @Update("UPDATE review_attempt_log SET extracted_flag=1 "
            + "WHERE attempt_id=#{attemptId} AND extracted_flag=0")
    int markExtracted(@Param("attemptId") String attemptId);
}
