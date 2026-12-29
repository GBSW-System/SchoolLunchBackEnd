package com.mirukusora26.slbe.meal;

import com.mirukusora26.slbe.meal.model.Meal;
import com.mirukusora26.slbe.meal.model.MealItem;
import com.mirukusora26.slbe.meal.model.School;
import com.mirukusora26.slbe.neis.FetchedMeal;
import com.mirukusora26.slbe.neis.NeisClient;
import com.mirukusora26.slbe.neis.SchoolInfo;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.mirukusora26.slbe.IsolatedDatabaseTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import static org.mockito.Mockito.times;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 실제 PostgreSQL에서 급식을 저장하고, 재조회할 때 나이스 호출을 생략하는지 확인한다. */
@IsolatedDatabaseTest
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
        jdbc.update("DELETE FROM school_change_audit WHERE school_id IN (SELECT id FROM schools WHERE education_office_code = ? AND school_code = ?)",
                fixture.educationOfficeCode(), fixture.schoolCode());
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
        School school = service.register(23L, fixture.name(), fixture.educationOfficeCode(), null);
        assertThat(service.register(48L, null, fixture.educationOfficeCode(), fixture.schoolCode())).isEqualTo(school);
        var started = databaseNow();
        assertThat(service.getMeals(school.id(), date)).isEmpty();
        assertCacheLifetime(school.id(), date, started, Duration.ofMinutes(2));

        assertThat(service.getMeals(school.id(), date)).isEmpty();
        verify(neis, times(1)).fetchMeals(fixture.educationOfficeCode(), fixture.schoolCode(), date);
        jdbc.update("UPDATE meal_fetch_state SET expires_at = clock_timestamp() WHERE school_id = ? AND meal_date = ?",
                school.id(), date);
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

    /** 토요일의 미게시 결과를 6시간 동안 재사용하고, 만료 뒤 새로 게시된 중식을 읽는다. */
    @Test
    void weekendEmptyResultExpiresAfterSixHoursAndPicksUpPublishedLunch() {
        var saturday = LocalDate.of(2026, 4, 4);
        when(neis.findSchools(fixture.name(), fixture.educationOfficeCode(), null)).thenReturn(List.of(fixture));
        School school = service.register(23L, fixture.name(), fixture.educationOfficeCode(), null);
        var items = List.of(new MealItem("비빔밥", List.of(5)));
        var lunch = new FetchedMeal("LUNCH", null, items, "{}");
        when(neis.fetchMeals(fixture.educationOfficeCode(), fixture.schoolCode(), saturday))
                .thenReturn(List.of())
                .thenReturn(List.of(lunch));

        var started = databaseNow();
        assertThat(service.getMeals(school.id(), saturday)).isEmpty();
        assertCacheLifetime(school.id(), saturday, started, Duration.ofHours(6));
        // 만료 시각을 당겨 5시간 59분 경과와 6시간 만료를 차례로 재현한다.
        jdbc.update("""
                UPDATE meal_fetch_state SET expires_at = expires_at - interval '5 hours 59 minutes'
                WHERE school_id = ? AND meal_date = ?
                """, school.id(), saturday);
        assertThat(service.getMeals(school.id(), saturday)).isEmpty();
        verify(neis).fetchMeals(fixture.educationOfficeCode(), fixture.schoolCode(), saturday);

        jdbc.update("""
                UPDATE meal_fetch_state SET expires_at = expires_at - interval '1 minute'
                WHERE school_id = ? AND meal_date = ?
                """, school.id(), saturday);
        var refreshed = databaseNow();
        assertThat(service.getMeals(school.id(), saturday)).containsExactly(new Meal("LUNCH", null, items));
        assertCacheLifetime(school.id(), saturday, refreshed, Duration.ofMinutes(15));
        verify(neis, times(2)).fetchMeals(fixture.educationOfficeCode(), fixture.schoolCode(), saturday);
    }

    /** 일시적인 나이스 오류로 수집이 중단되면 같은 날짜를 즉시 다시 조회할 수 있어야 한다. */
    @Test
    void weekendFailureReleasesTheClaimAndAllowsImmediateRetry() {
        var sunday = LocalDate.of(2026, 4, 5);
        when(neis.findSchools(fixture.name(), fixture.educationOfficeCode(), null)).thenReturn(List.of(fixture));
        School school = service.register(23L, fixture.name(), fixture.educationOfficeCode(), null);
        var items = List.of(new MealItem("주먹밥", List.of()));
        when(neis.fetchMeals(fixture.educationOfficeCode(), fixture.schoolCode(), sunday))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY))
                .thenReturn(List.of(new FetchedMeal("LUNCH", null, items, "{}")));
        assertThatThrownBy(() -> service.getMeals(school.id(), sunday))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM meal_fetch_state WHERE school_id = ? AND meal_date = ?",
                Integer.class, school.id(), sunday)).isZero();
        assertThat(service.getMeals(school.id(), sunday)).containsExactly(new Meal("LUNCH", null, items));
        verify(neis, times(2)).fetchMeals(fixture.educationOfficeCode(), fixture.schoolCode(), sunday);
    }

    /** 캐시 만료 시각을 기록하는 PostgreSQL 서버의 시계를 사용한다. */
    private OffsetDateTime databaseNow() {
        return jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
    }

    /** 만료 시각에서 기대 수명을 뺀 값이 실제 수집 구간 안에 드는지 검사한다. */
    private void assertCacheLifetime(long schoolId, LocalDate date, OffsetDateTime started, Duration lifetime) {
        var expires = jdbc.queryForObject("""
                SELECT expires_at FROM meal_fetch_state WHERE school_id = ? AND meal_date = ? AND owner IS NULL
                """, OffsetDateTime.class, schoolId, date);
        assertThat(expires.minus(lifetime)).isBetween(started, databaseNow());
    }

    @Test
    void recordsOnlyCommittedSchoolChangesWithTheDelegatedActor() {
        when(neis.findSchools(fixture.name(), fixture.educationOfficeCode(), null)).thenReturn(List.of(fixture));
        School school = service.register(11L, fixture.name(), fixture.educationOfficeCode(), null);
        service.register(22L, fixture.name(), fixture.educationOfficeCode(), null);
        var updated = new SchoolInfo("새 이름", "새 주소", fixture.educationOfficeCode(), fixture.schoolCode());
        when(neis.findSchools(updated.name(), updated.educationOfficeCode(), updated.schoolCode())).thenReturn(List.of(updated));
        assertThat(service.register(33L, updated.name(), updated.educationOfficeCode(), updated.schoolCode()).id())
                .isEqualTo(school.id());
        assertThat(jdbc.queryForList("SELECT action || ':' || actor_user_id FROM school_change_audit WHERE school_id = ? ORDER BY id", String.class, school.id()))
                .containsExactly("REGISTER:11", "UPDATE:33");
    }

    @Test
    void concurrentRequestsShareTheFetchWithoutAnOpenDatabaseTransaction() throws Exception {
        LocalDate date = LocalDate.of(2026, 4, 5); // 일요일
        when(neis.findSchools(fixture.name(), fixture.educationOfficeCode(), null)).thenReturn(List.of(fixture));
        School school = service.register(23L, fixture.name(), fixture.educationOfficeCode(), null);
        var entered = new CountDownLatch(1);
        var complete = new CountDownLatch(1);
        when(neis.fetchMeals(fixture.educationOfficeCode(), fixture.schoolCode(), date)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            entered.countDown();
            assertThat(complete.await(5, TimeUnit.SECONDS)).isTrue();
            return List.of();
        });
        var started = databaseNow();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> service.getMeals(school.id(), date));
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                var second = executor.submit(() -> service.getMeals(school.id(), date));
                assertThat(jdbc.queryForObject("SELECT 1", Integer.class)).isOne();
                complete.countDown();
                assertThat(first.get(5, TimeUnit.SECONDS)).isEmpty();
                assertThat(second.get(5, TimeUnit.SECONDS)).isEmpty();
            } finally {
                complete.countDown();
            }
        }
        verify(neis).fetchMeals(fixture.educationOfficeCode(), fixture.schoolCode(), date);
        assertCacheLifetime(school.id(), date, started, Duration.ofHours(6));
    }

    @Test
    void servesArchivedMenusForLegacySchoolsAndRequiresCodesForNewDates() {
        long schoolId = jdbc.queryForObject("INSERT INTO schools (name, location) VALUES (?, ?) RETURNING id",
                Long.class, fixture.name(), fixture.location());
        try {
            var archive = LocalDate.of(2000, 1, 1);
            var future = LocalDate.now().plusDays(10);
            jdbc.update("INSERT INTO meals (school_id, meal_date) VALUES (?, ?), (?, ?)",
                    schoolId, archive, schoolId, future);
            jdbc.update("""
                    INSERT INTO meal_fetch_state (school_id, meal_date, expires_at)
                    VALUES (?, ?, clock_timestamp() + interval '15 minutes')
                    """, schoolId, future);
            assertThat(service.getMeals(schoolId, archive)).containsExactly(new Meal("LUNCH", null, List.of()));
            assertThatThrownBy(() -> service.getMeals(schoolId, future))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
            verifyNoInteractions(neis);
        } finally {
            jdbc.update("DELETE FROM meals WHERE school_id = ?", schoolId);
            jdbc.update("DELETE FROM schools WHERE id = ?", schoolId);
        }
    }

    @Test
    void refreshesFutureMenusAndAllergensWhenTheCachedDayExpires() {
        LocalDate date = LocalDate.now().plusDays(7);
        when(neis.findSchools(fixture.name(), fixture.educationOfficeCode(), null)).thenReturn(List.of(fixture));
        School school = service.register(23L, fixture.name(), fixture.educationOfficeCode(), null);
        var first = new MealItem("가", List.of(1));
        var second = new MealItem("나", List.of(2));
        when(neis.fetchMeals(fixture.educationOfficeCode(), fixture.schoolCode(), date))
                .thenReturn(List.of(new FetchedMeal("LUNCH", null, List.of(first), "{}")))
                .thenReturn(List.of(new FetchedMeal("LUNCH", null, List.of(second), "{}")));
        assertThat(service.getMeals(school.id(), date).getFirst().items()).containsExactly(first);
        assertThat(service.getMeals(school.id(), date).getFirst().items()).containsExactly(first);
        jdbc.update("UPDATE meal_fetch_state SET expires_at = clock_timestamp() WHERE school_id = ? AND meal_date = ?", school.id(), date);
        assertThat(service.getMeals(school.id(), date).getFirst().items()).containsExactly(second);
        verify(neis, times(2)).fetchMeals(fixture.educationOfficeCode(), fixture.schoolCode(), date);
    }
}
