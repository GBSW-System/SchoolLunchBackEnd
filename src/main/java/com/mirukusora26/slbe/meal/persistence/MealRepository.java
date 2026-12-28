package com.mirukusora26.slbe.meal.persistence;

import com.mirukusora26.slbe.meal.model.Meal;
import com.mirukusora26.slbe.meal.model.MealItem;
import com.mirukusora26.slbe.meal.model.School;
import com.mirukusora26.slbe.neis.FetchedMeal;
import com.mirukusora26.slbe.neis.SchoolInfo;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Repository;

/** PostgreSQL에서 학교를 식별하고, 하루치 급식과 메뉴를 저장하거나 다시 읽는다. */
@Repository
public class MealRepository {
    /** 학교 조회와 등록 결과를 같은 {@link School}로 변환하는 데 필요한 열 목록이다. */
    private static final String SCHOOL_COLUMNS = "id, name, location, education_office_code, school_code";
    /** 현재 트랜잭션의 DB 연결로 SQL을 실행한다. */
    private final JdbcTemplate jdbc;

    /**
     * 학교·급식 테이블을 읽고 쓸 JDBC 템플릿을 받는다.
     *
     * @param jdbc 스프링이 제공하는 JDBC 템플릿
     */
    MealRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 나이스의 교육청 코드와 학교 코드가 모두 일치하는 학교를 찾는다.
     *
     * @param office 시도교육청 코드
     * @param code 표준학교코드
     * @return 등록된 학교를 담은 값. 일치하는 학교가 없으면 비어 있다.
     */
    public Optional<School> schoolByCodes(String office, String code) {
        return jdbc.query("SELECT " + SCHOOL_COLUMNS + " FROM schools WHERE education_office_code = ? AND school_code = ?",
                MealRepository::mapSchool, office, code).stream().findFirst();
    }

    /**
     * SLBE가 등록 시 발급한 ID로 학교를 찾는다.
     *
     * @param id SLBE 내부 학교 ID
     * @return 해당하는 학교를 담은 값. 등록되지 않은 ID이면 비어 있다.
     */
    public Optional<School> schoolById(long id) {
        return jdbc.query("SELECT " + SCHOOL_COLUMNS + " FROM schools WHERE id = ?",
                MealRepository::mapSchool, id).stream().findFirst();
    }

    /**
     * 학교를 등록한다. 같은 나이스 코드 쌍이 있으면 기존 ID를 유지하면서 이름과 주소를 갱신한다.
     *
     * @param actor 위임 검사를 통과한 사용자 ID
     * @param info 나이스 조회로 확인한 학교 정보
     * @return 등록 또는 갱신 직후 DB의 학교 정보
     */
    @Transactional
    public School saveSchool(long actor, SchoolInfo info) {
        var inserted = jdbc.query("""
                INSERT INTO schools (name, location, education_office_code, school_code) VALUES (?, ?, ?, ?)
                ON CONFLICT (education_office_code, school_code) DO NOTHING RETURNING %s
                """.formatted(SCHOOL_COLUMNS), MealRepository::mapSchool,
                info.name(), info.location(), info.educationOfficeCode(), info.schoolCode());
        String action = "REGISTER";
        if (inserted.isEmpty()) {
            action = "UPDATE";
            inserted = jdbc.query("""
                    UPDATE schools SET name = ?, location = ?
                    WHERE education_office_code = ? AND school_code = ?
                        AND (name, location) IS DISTINCT FROM (?, ?) RETURNING %s
                    """.formatted(SCHOOL_COLUMNS), MealRepository::mapSchool, info.name(), info.location(),
                    info.educationOfficeCode(), info.schoolCode(), info.name(), info.location());
            if (inserted.isEmpty()) return schoolByCodes(info.educationOfficeCode(), info.schoolCode()).orElseThrow();
        }
        School school = inserted.getFirst();
        jdbc.update("INSERT INTO school_change_audit (school_id, actor_user_id, action) VALUES (?, ?, ?)",
                school.id(), actor, action);
        return school;
    }

    /**
     * 학교 조회 결과 한 행에서 API가 사용하는 학교 정보를 만든다.
     *
     * @param row 현재 학교 행에 위치한 결과 집합
     * @param index JDBC 템플릿이 전달하는 행 번호
     * @return 내부 ID와 나이스 코드가 포함된 학교 정보
     * @throws SQLException 결과 열을 읽을 수 없을 때
     */
    private static School mapSchool(ResultSet row, int index) throws SQLException {
        return new School(row.getLong("id"), row.getString("name"), row.getString("location"),
                row.getString("education_office_code"), row.getString("school_code"));
    }

    /** 다른 인스턴스와 수집권을 조정하되 원격 응답을 기다리는 동안에는 DB 잠금을 보유하지 않는다. */
    @Transactional
    public boolean claimFetch(long schoolId, LocalDate date, UUID owner) {
        jdbc.update("""
                DELETE FROM meal_fetch_state WHERE (school_id, meal_date) IN (
                    SELECT school_id, meal_date FROM meal_fetch_state WHERE expires_at <= clock_timestamp()
                    ORDER BY expires_at LIMIT 16 FOR UPDATE SKIP LOCKED)
                """);
        return jdbc.update("""
                INSERT INTO meal_fetch_state (school_id, meal_date, owner, expires_at)
                    VALUES (?, ?, ?, clock_timestamp() + interval '30 seconds')
                ON CONFLICT (school_id, meal_date) DO UPDATE
                    SET owner = excluded.owner, expires_at = excluded.expires_at
                    WHERE meal_fetch_state.expires_at <= clock_timestamp()
                """, schoolId, date, owner) == 1;
    }

    public void releaseFetch(long schoolId, LocalDate date, UUID owner) {
        jdbc.update("DELETE FROM meal_fetch_state WHERE school_id = ? AND meal_date = ? AND owner = ?", schoolId, date, owner);
    }

    /** 수집 소유자를 확인한 뒤 식단과 캐시 만료 시각을 함께 저장한다. */
    @Transactional
    public boolean finishFetch(long schoolId, LocalDate date, UUID owner, List<FetchedMeal> fetched) {
        int owned = jdbc.update("""
                UPDATE meal_fetch_state SET owner = NULL, expires_at = clock_timestamp()
                    + CASE
                        WHEN ? THEN interval '15 minutes'
                        WHEN EXTRACT(ISODOW FROM meal_date) IN (6, 7) THEN interval '6 hours'
                        ELSE interval '2 minutes'
                    END
                WHERE school_id = ? AND meal_date = ? AND owner = ? AND expires_at > clock_timestamp()
                """, !fetched.isEmpty(), schoolId, date, owner);
        if (owned == 0) return false;
        // 한 날짜의 식단과 알레르기 목록을 같은 트랜잭션에서 교체한다.
        jdbc.update("DELETE FROM meals WHERE school_id = ? AND meal_date = ?", schoolId, date);
        for (FetchedMeal meal : fetched) saveMeal(schoolId, date, meal);
        return true;
    }

    /**
     * 한 번의 조회로 캐시 유효성과 같은 시점의 메뉴를 읽는다.
     * Optional.empty()는 수집이 필요하고, 빈 목록은 확인했지만 게시된 메뉴가 없다는 뜻이다.
     * 과거 날짜의 저장된 끼니는 나이스 코드나 갱신 시각이 없어도 사용할 수 있다.
     */
    public Optional<List<Meal>> cachedMeals(long schoolId, LocalDate date, boolean useStoredMeals) {
        return jdbc.query("""
                SELECT m.meal_type, m.calories_kcal, i.dish_name, i.allergen_codes
                FROM (VALUES (?::bigint, ?::date)) AS day(school_id, meal_date)
                LEFT JOIN meals m ON m.school_id = day.school_id AND m.meal_date = day.meal_date
                LEFT JOIN meal_items i ON i.meal_id = m.id
                WHERE (? AND m.id IS NOT NULL) OR EXISTS (
                    SELECT 1 FROM meal_fetch_state f JOIN schools s ON s.id = f.school_id
                    WHERE f.school_id = day.school_id AND f.meal_date = day.meal_date
                        AND f.owner IS NULL AND f.expires_at > statement_timestamp()
                        AND s.education_office_code IS NOT NULL AND s.school_code IS NOT NULL)
                ORDER BY CASE m.meal_type WHEN 'BREAKFAST' THEN 1 WHEN 'LUNCH' THEN 2 ELSE 3 END, i.position
                """, rows -> {
            if (!rows.next()) return Optional.empty();
            if (rows.getString("meal_type") == null) return Optional.of(List.of());

            record Header(String type, BigDecimal calories) {}
            Map<Header, List<MealItem>> menus = new LinkedHashMap<>();
            do {
                var header = new Header(rows.getString("meal_type"), rows.getBigDecimal("calories_kcal"));
                List<MealItem> items = menus.computeIfAbsent(header, ignored -> new ArrayList<>());
                String dishName = rows.getString("dish_name");
                if (dishName != null) {
                    var codes = rows.getArray("allergen_codes");
                    try {
                        items.add(new MealItem(dishName,
                                Arrays.stream((Number[]) codes.getArray()).map(Number::intValue).toList()));
                    } finally {
                        codes.free();
                    }
                }
            } while (rows.next());
            return Optional.of(menus.entrySet().stream().map(entry -> new Meal(entry.getKey().type(),
                    entry.getKey().calories(), List.copyOf(entry.getValue()))).toList());
        }, schoolId, date, useStoredMeals);
    }

    /**
     * 한 끼의 열량과 원본 JSON을 저장하고, 발급받은 끼니 ID에 개별 메뉴를 연결한다.
     *
     * @param schoolId 급식을 제공하는 학교의 SLBE ID
     * @param date 급식을 제공하는 날짜
     * @param meal 나이스에서 수집한 끼니 한 건과 원래 순서의 메뉴 목록
     */
    private void saveMeal(long schoolId, LocalDate date, FetchedMeal meal) {
        long mealId = jdbc.queryForObject("""
                INSERT INTO meals (school_id, meal_date, meal_type, calories_kcal, source_data)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb)) RETURNING id
                """, Long.class, schoolId, date, meal.mealType(), meal.caloriesKcal(), meal.sourceJson());
        // 메뉴 순번은 DB에서 1부터 시작하며, 나이스에서 받은 메뉴의 표시 순서를 보존한다.
        for (int index = 0; index < meal.items().size(); index++) {
            MealItem item = meal.items().get(index);
            jdbc.update("""
                    INSERT INTO meal_items (meal_id, position, dish_name, allergen_codes)
                    VALUES (?, ?, ?, ?)
                    """, mealId, index + 1, item.name(), new SqlArrayValue("smallint", item.allergenCodes().toArray()));
        }
    }
}
