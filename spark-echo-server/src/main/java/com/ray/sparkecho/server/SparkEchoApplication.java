package com.ray.sparkecho.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class SparkEchoApplication {

    public static void main(String[] args) {
        SpringApplication.run(SparkEchoApplication.class, args);
    }
}
