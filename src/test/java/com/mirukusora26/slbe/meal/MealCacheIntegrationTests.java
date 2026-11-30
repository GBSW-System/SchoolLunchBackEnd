package com.mirukusora26.slbe.meal;

import com.mirukusora26.slbe.meal.model.Meal;
import com.mirukusora26.slbe.meal.model.MealItem;
import com.mirukusora26.slbe.meal.model.School;
import com.mirukusora26.slbe.neis.FetchedMeal;
import com.mirukusora26.slbe.neis.NeisClient;
import com.mirukusora26.slbe.neis.SchoolInfo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 실제 PostgreSQL에서 급식을 저장하고, 재조회할 때 나이스 호출을 생략하는지 확인한다. */
@SpringBootTest
class MealCacheIntegrationTests {
    /** 실행마다 새 학교 코드를 사용해 이번 테스트가 만든 데이터만 식별한다. */
    private final SchoolInfo fixture = new SchoolInfo(
            "급식 연동 테스트학교", "테스트시", "TEST", UUID.randomUUID().toString());

    /** 테스트 대상인 학교 등록과 급식 조회를 제공한다. */
    @Autowired MealService service;
    /** 서비스 응답과 별도로 저장 내용을 직접 확인하고 테스트 데이터를 정리한다. */
    @Autowired JdbcTemplate jdbc;
    /** 식단 게시 전후의 나이스 응답을 재현하고 외부 조회 횟수를 검증하는 테스트 대역이다. */
    @MockitoBean NeisClient neis;

    /** 테스트 학교의 급식을 먼저 삭제한 후 학교를 삭제한다. 연결된 메뉴는 외래 키 설정으로 함께 삭제된다. */
    @AfterEach
    void removeFixture() {
        jdbc.update("""
                DELETE FROM meals WHERE school_id IN (
                    SELECT id FROM schools WHERE education_office_code = ? AND school_code = ?
                )
                """, fixture.educationOfficeCode(), fixture.schoolCode());
        jdbc.update("DELETE FROM schools WHERE education_office_code = ? AND school_code = ?",
                fixture.educationOfficeCode(), fixture.schoolCode());
    }

    /**
     * 미게시 날짜를 다시 조회해 새 식단을 저장하고, 그다음 조회는 DB만 사용함을 확인한다.
     * 메뉴 표시 순서와 원본 식사 코드도 PostgreSQL에서 직접 확인한다.
     */
    @Test
    void unpublishedDateCanBeRetriedAndPublishedMealsAreReadFromPostgres() {
        LocalDate date = LocalDate.of(2026, 4, 6);
        var items = List.of(new MealItem("쌀밥", List.of()), new MealItem("두부국", List.of(5, 6)));
        var calories = new BigDecimal("630.50");
        var lunch = new FetchedMeal("LUNCH", calories, items, "{\"MMEAL_SC_CODE\":\"2\"}");
        when(neis.findSchools(fixture.name(), fixture.educationOfficeCode(), null)).thenReturn(List.of(fixture));
        // 같은 날 첫 응답은 비워 두고 두 번째 호출에서 중식을 게시한다. 세 번째 호출은 테스트 실패다.
        when(neis.fetchMeals(fixture.educationOfficeCode(), fixture.schoolCode(), date))
                .thenReturn(List.of())
                .thenReturn(List.of(lunch))
                .thenThrow(new AssertionError("저장된 급식을 조회할 때 나이스를 호출했습니다."));

        // 이름으로 등록한 뒤 같은 학교를 코드로 등록해도 기존 학교 ID가 유지되어야 한다.
        School school = service.register(fixture.name(), fixture.educationOfficeCode(), null);
        assertThat(service.register(null, fixture.educationOfficeCode(), fixture.schoolCode())).isEqualTo(school);
        assertThat(service.getMeals(school.id(), date)).isEmpty();

        var expected = new Meal("LUNCH", calories, items);
        assertThat(service.getMeals(school.id(), date)).containsExactly(expected);
        assertThat(service.getMeals(school.id(), date)).containsExactly(expected);
        verify(neis, times(2)).fetchMeals(fixture.educationOfficeCode(), fixture.schoolCode(), date);
        assertThat(jdbc.queryForList("""
                SELECT i.dish_name FROM meal_items i JOIN meals m ON m.id = i.meal_id
                WHERE m.school_id = ? AND m.meal_date = ?
                ORDER BY i.position
                """, String.class, school.id(), date)).containsExactly("쌀밥", "두부국");
        assertThat(jdbc.queryForObject("""
                SELECT source_data->>'MMEAL_SC_CODE' FROM meals WHERE school_id = ? AND meal_date = ?
                """, String.class, school.id(), date)).isEqualTo("2");
    }
}
