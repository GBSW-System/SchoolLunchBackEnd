package com.mirukusora26.slbe.web;

import com.mirukusora26.slbe.meal.MealService;
import com.mirukusora26.slbe.meal.model.Meal;
import com.mirukusora26.slbe.meal.model.School;

import com.mirukusora26.sbe.starter.CoreDelegationClient;

import java.time.LocalDate;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import tools.jackson.databind.ObjectMapper;
import com.mirukusora26.sbe.starter.DelegatedJson;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학교 등록과 학교별 급식 조회 요청을 받는다.
 * 공통 스타터가 설정하는 기본 컨텍스트 경로를 포함한 주소는 {@code /api/slbe/schools}다.
 */
@RestController
@RequestMapping("/schools")
public class SchoolMealController {
    /** 나이스에서 학교를 확인하고, 학교별 식단을 저장하거나 조회하는 서비스다. */
    private final MealService meals;
    /** 등록 요청에 담긴 위임 토큰으로 코어의 급식 관리 권한을 확인한다. */
    private final CoreDelegationClient core;
    private final ObjectMapper mapper;

    /**
     * 컨트롤러가 사용할 급식 서비스와 위임 토큰 검증 클라이언트를 받는다.
     *
     * @param meals 학교 등록과 식단 조회를 처리할 서비스
     * @param core 코어에 사용자 권한 확인을 요청할 클라이언트
     */
    public SchoolMealController(MealService meals, CoreDelegationClient core, ObjectMapper mapper) {
        this.meals = meals;
        this.core = core;
        this.mapper = mapper;
    }

    /**
     * 등록할 학교를 정확한 학교명 또는 나이스 코드 쌍으로 지정하는 요청 본문이다.
     *
     * @param name 학교의 정확한 이름. 교육청 코드와 학교 코드를 함께 보내면 생략할 수 있다.
     * @param educationOfficeCode 학교명 검색 범위를 좁힐 교육청 코드. 학교 코드로 등록할 때는 필수다.
     * @param schoolCode 나이스 표준학교코드
     */
    public record Registration(String name, String educationOfficeCode, String schoolCode) {
    }

    /**
     * 급식 관리 권한을 확인한 뒤 학교를 등록하고, 재등록 요청에는 기존 학교 ID를 반환한다.
     *
     * @param authorization 위임 토큰을 담은 HTTP Authorization 헤더. 헤더가 없으면 권한 확인 단계에서 거절된다.
     * @param http 권한 확인 후 등록할 학교 이름 또는 나이스 코드 쌍을 읽을 요청
     * @return 학교 ID, 이름, 주소, 나이스 코드가 담긴 등록 결과
     */
    @PostMapping(consumes = {"application/json", "application/*+json"})
    public School register(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            HttpServletRequest http) throws IOException {
        // 학교 데이터가 바뀌기 전에 이 엔드포인트에 지정된 급식 관리 범위를 확인한다.
        long actor = core.requireUser(authorization, "meals.manage");
        Registration request = DelegatedJson.read(mapper, http.getInputStream(), Registration.class);
        return meals.register(actor, request.name(), request.educationOfficeCode(), request.schoolCode());
    }

    /**
     * 등록된 학교의 하루 식단을 공개 조회한다.
     *
     * @param schoolId 학교 등록 결과로 받은 SLBE 내부 학교 ID
     * @param date 조회할 급식 날짜. 요청에는 {@code 2026-04-06}처럼 연-월-일 형식으로 보낸다.
     * @return 조식·중식·석식 순서의 끼니별 메뉴 목록. 게시된 급식이 없으면 빈 목록이다.
     */
    @GetMapping("/{schoolId}/meals")
    public List<Meal> getMeals(
            @PathVariable long schoolId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return meals.getMeals(schoolId, date);
    }
}
