package com.contractreview;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 智审合同后端服务入口。 */
@SpringBootApplication
@EnableScheduling
public class ContractReviewApplication {

    public static void main(String[] args) {
        SpringApplication.run(ContractReviewApplication.class, args);
    }
}
