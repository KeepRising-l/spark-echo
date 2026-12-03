package com.ray.sparkecho.server.common.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SysUserMapper {

    @Select("SELECT daily_token_limit FROM sys_user WHERE id = #{userId} AND status = 1")
    Integer findDailyTokenLimit(@Param("userId") Long userId);
}
