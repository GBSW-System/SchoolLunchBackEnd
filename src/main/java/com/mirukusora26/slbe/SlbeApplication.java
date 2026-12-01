package com.mirukusora26.slbe;

import com.mirukusora26.sbe.starter.SubBackend;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import com.mirukusora26.sbe.starter.LoopbackHttpPolicy;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/** 급식 API의 진입점. 학교 등록 권한은 공용 스타터의 위임 토큰 검사로 확인한다. */
@Import(LoopbackHttpPolicy.class)
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class SlbeApplication {

    /**
     * 레지스트리에 등록한 코드로 공용 스타터가 API의 기본 경로를 결정한다.
     *
     * @param serviceCode 배포에 지정한 서비스 코드. 기본값은 {@code slbe}
     * @return 이 서비스의 API 경로를 정의하는 정보
     */
    @Bean
    SubBackend subBackend(@Value("${slbe.service-code}") String serviceCode) {
        return new SubBackend(serviceCode);
    }

    public static void main(String[] args) {
        // Spring과 외부 연결을 초기화하기 전에 배포 JDK의 최소 보안 패치를 확인한다.
        if (Runtime.version().feature() != 25 || Runtime.version().compareToIgnoreOptional(Runtime.Version.parse("25.0.5")) < 0) {
            throw new IllegalStateException("이 서비스에는 JDK 25.0.5 이상의 보안 패치가 필요합니다.");
        }
        SpringApplication.run(SlbeApplication.class, args);
    }

}
