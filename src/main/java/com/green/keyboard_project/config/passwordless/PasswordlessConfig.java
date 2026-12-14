package com.green.keyboard_project.config.passwordless;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

// PasswordlessProperties를 스프링에 등록 (서버가 켜질 때 passwordless.* 값을 읽어 채워 줌)
@Configuration
@EnableConfigurationProperties(PasswordlessProperties.class)
public class PasswordlessConfig {
}
