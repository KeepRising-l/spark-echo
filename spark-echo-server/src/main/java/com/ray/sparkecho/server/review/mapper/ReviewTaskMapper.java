package com.ray.sparkecho.server.review.mapper;

import com.ray.sparkecho.server.review.entity.ReviewTask;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.util.List;

@Mapper
public interface ReviewTaskMapper {

    // 靠 uk_idempotent_key 唯一索引防重；冲突时返回影响行数 0
    @Insert("""
            INSERT INTO review_task (user_id, biz_date, trigger_type, idempotent_key, status, retry_count)
            VALUES (#{userId}, #{bizDate}, #{triggerType}, #{idempotentKey}, #{status}, #{retryCount})
            ON CONFLICT (idempotent_key) DO NOTHING
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertIgnoreConflict(ReviewTask task);

    @Select("""
            SELECT id, user_id, biz_date, trigger_type, idempotent_key, status, retry_count, error_msg, created_at, updated_at
            FROM review_task
            WHERE idempotent_key = #{idempotentKey}
            """)
    ReviewTask findByIdempotentKey(@Param("idempotentKey") String idempotentKey);

    @Select("""
            SELECT id, user_id, biz_date, trigger_type, idempotent_key, status, retry_count, error_msg, created_at, updated_at
            FROM review_task
            WHERE id = #{taskId} AND user_id = #{userId}
            """)
    ReviewTask findByIdAndUserId(@Param("taskId") Long taskId, @Param("userId") Long userId);

    @Select("""
            SELECT id, user_id, biz_date, trigger_type, idempotent_key, status, retry_count, error_msg, created_at, updated_at
            FROM review_task
            WHERE id = #{taskId}
            """)
    ReviewTask findById(@Param("taskId") Long taskId);

    @Select("""
            SELECT id, user_id, biz_date, trigger_type, idempotent_key, status, retry_count, error_msg, created_at, updated_at
            FROM review_task
            WHERE user_id = #{userId} AND biz_date = #{bizDate} AND status IN ('PENDING', 'RUNNING')
            ORDER BY id DESC
            LIMIT 1
            """)
    ReviewTask findActiveByUserAndDate(@Param("userId") Long userId, @Param("bizDate") LocalDate bizDate);

    @Select("""
            SELECT id, user_id, biz_date, trigger_type, idempotent_key, status, retry_count, error_msg, created_at, updated_at
            FROM review_task
            WHERE user_id = #{userId}
            ORDER BY id DESC
            LIMIT #{limit}
            """)
    List<ReviewTask> listRecentByUser(@Param("userId") Long userId, @Param("limit") int limit);

    @Update("""
            UPDATE review_task
            SET status = #{status},
                retry_count = #{retryCount},
                error_msg = #{errorMsg},
                updated_at = NOW()
            WHERE id = #{taskId}
            """)
    int updateStatus(
            @Param("taskId") Long taskId,
            @Param("status") String status,
            @Param("retryCount") int retryCount,
            @Param("errorMsg") String errorMsg
    );
}
