package com.mirukusora26.slbe.config;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

/** 학교 등록과 급식 조회 요청이 컨트롤러에 도달할 수 있도록 HTTP 접근 규칙을 설정한다. */
@Configuration(proxyBeanMethods = false)
class SchoolApiSecurity {
    /**
     * 급식 조회는 공개하고, 학교 등록 권한 확인은 컨트롤러의 코어 위임 토큰 검사에 맡긴다.
     * 오류 응답을 만드는 내부 디스패치를 허용하며 그 밖의 요청은 거부한다.
     *
     * @param http 서블릿 요청의 보안 규칙을 구성하는 빌더
     * @param docsToken 코어가 API 명세를 가져올 때 사용하는 토큰. 비어 있으면 접근을 닫는다.
     * @return SLBE에 적용할 보안 필터 체인
     * @throws Exception 필터 체인을 구성하지 못한 경우
     */
    @Bean
    SecurityFilterChain applicationSecurity(HttpSecurity http,
            @Value("${SBE_DOCS_SOURCE_TOKEN:}") String docsToken) throws Exception {
        // 보안 경로는 컨텍스트 경로(/api/slbe)를 제외한 애플리케이션 내부 경로를 기준으로 비교한다.
        var registration = pathPattern(HttpMethod.POST, "/schools");
        var dailyMeals = pathPattern(HttpMethod.GET, "/schools/{schoolId}/meals");
        // 급식 조회와 학교 등록을 한 화면에서 쓰는 정적 페이지(static/index.html)는 같은 출처로 제공한다.
        var page = pathPattern(HttpMethod.GET, "/");
        var pageFile = pathPattern(HttpMethod.GET, "/index.html");
        byte[] expectedDocsToken = docsToken.isBlank() ? new byte[0] : docsToken.getBytes(StandardCharsets.UTF_8);

        // 등록은 Authorization 헤더의 위임 토큰을 사용하므로 이 POST 경로만 CSRF 토큰 검사를 생략한다.
        return http
                .csrf(csrf -> csrf.ignoringRequestMatchers(registration))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(pathPattern(HttpMethod.GET, "/v3/api-docs"))
                        .access((authentication, context) -> new AuthorizationDecision(
                                hasDocsToken(context.getRequest(), expectedDocsToken)))
                        .requestMatchers(registration, dailyMeals, page, pageFile).permitAll()
                        .anyRequest().denyAll())
                .build();
    }

    /** 코어와 공유한 토큰이 하나만 전달된 경우에 공개 문서 수집을 허용한다. */
    private static boolean hasDocsToken(HttpServletRequest request, byte[] expected) {
        if (expected.length == 0) return false;
        var headers = request.getHeaders("X-SBE-Docs-Token");
        if (!headers.hasMoreElements()) return false;
        String token = headers.nextElement();
        return !headers.hasMoreElements() && !token.contains(",")
                && MessageDigest.isEqual(expected, token.getBytes(StandardCharsets.UTF_8));
    }
}
