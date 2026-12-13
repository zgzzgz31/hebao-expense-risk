package com.hebao;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class HebaoApplication {

    public static void main(String[] args) {
        SpringApplication.run(HebaoApplication.class, args);
    }
}
