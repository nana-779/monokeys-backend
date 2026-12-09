package com.green.keyboard_project;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.util.TimeZone;

@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
public class KeyboardProjectApplication {
	public static void main(String[] args) {
		TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
		SpringApplication.run(KeyboardProjectApplication.class, args);
	}
}