package com.mirukusora26.slbe;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;

/** 개발 설정과 독립된 로컬 테스트 DB와 모의 서블릿 컨텍스트를 사용한다. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:${SLBE_TEST_PG_PORT}/slbe_test",
        "spring.datasource.username=slbe_test",
        "spring.datasource.password=${SLBE_TEST_PG_PASSWORD}",
        "spring.docker.compose.enabled=false",
        "spring.datasource.hikari.maximum-pool-size=1",
        "sbe.core.allow-loopback-http=true",
        "server.address=127.0.0.1",
        "sbe.core.service-token=",
        "sbe.core.service-id=0",
        "neis.api-key="
})
public @interface IsolatedDatabaseTest {}
