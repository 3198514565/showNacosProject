package com.shownacos.novel;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "com.shownacos")
@MapperScan("com.shownacos.novel.mapper")
public class NovelServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(NovelServiceApplication.class, args);
    }
}
