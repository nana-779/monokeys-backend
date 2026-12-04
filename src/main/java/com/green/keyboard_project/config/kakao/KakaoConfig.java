package com.green.keyboard_project.config.kakao;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

// KakaoProperties를 스프링에 등록 (서버가 켜질 때 kakao.* 값을 읽어 채워 줌)
@Configuration
@EnableConfigurationProperties(KakaoProperties.class)
public class KakaoConfig {
}
