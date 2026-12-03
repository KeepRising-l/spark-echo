package com.ray.sparkecho.server.config;

import org.apache.ibatis.annotations.Mapper;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;

/**
 * 独立 MyBatis 扫描配置（与 @SpringBootApplication 隔离，避免 @WebMvcTest 切片测试误加载 Mapper）。
 */
@Configuration
@MapperScan(basePackages = "com.ray.sparkecho.server", annotationClass = Mapper.class)
public class MyBatisConfig {
}
