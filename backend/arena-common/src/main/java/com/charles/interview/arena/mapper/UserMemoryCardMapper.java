package com.charles.interview.arena.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.charles.interview.arena.model.entity.UserMemoryCard;

public interface UserMemoryCardMapper extends BaseMapper<UserMemoryCard> {

    /**
     * 乐观锁条件 UPDATE：version 匹配才更新，防并发复习竞态
     *
     * @return 影响行数（0 表示版本冲突，调用方需重读重试）
     */
    @Update("UPDATE user_memory_card SET "
            + "state=#{card.state}, stability=#{card.stability}, difficulty=#{card.difficulty}, "
            + "reps=#{card.reps}, lapses=#{card.lapses}, last_rating=#{card.lastRating}, "
            + "last_review_at=#{card.lastReviewAt}, next_review_at=#{card.nextReviewAt}, "
            + "total_review_seconds=total_review_seconds+#{addSeconds}, version=version+1 "
            + "WHERE id=#{card.id} AND version=#{expectedVersion}")
    int updateByVersion(@Param("card") UserMemoryCard card,
                        @Param("expectedVersion") int expectedVersion,
                        @Param("addSeconds") int addSeconds);
}
