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
     * @param info 나이스 조회로 확인한 학교 정보
     * @return 등록 또는 갱신 직후 DB의 학교 정보
     */
    public School saveSchool(SchoolInfo info) {
        return jdbc.queryForObject("""
                INSERT INTO schools (name, location, education_office_code, school_code)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (education_office_code, school_code)
                DO UPDATE SET name = excluded.name, location = excluded.location
                RETURNING %s
                """.formatted(SCHOOL_COLUMNS),
                MealRepository::mapSchool, info.name(), info.location(), info.educationOfficeCode(), info.schoolCode());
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

    /**
     * 같은 학교·날짜를 수집하는 다른 트랜잭션이 끝날 때까지 기다린 뒤 잠금을 얻는다.
     * 잠금은 호출한 트랜잭션이 커밋되거나 롤백될 때 PostgreSQL이 해제한다.
     *
     * @param schoolId SLBE 내부 학교 ID
     * @param date 수집할 급식 날짜
     */
    public void lockMealDate(long schoolId, LocalDate date) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", row -> {},
                "slbe:meals:" + schoolId + ":" + date);
    }

    /**
     * 한 학교의 하루 식단을 조식·중식·석식 순으로 읽고 각 끼니의 메뉴를 원래 순서대로 묶는다.
     *
     * @param schoolId SLBE 내부 학교 ID
     * @param date 조회할 급식 날짜
     * @return 끼니별 메뉴와 열량 목록. 저장된 끼니가 없으면 빈 목록이다.
     */
    public List<Meal> mealsOn(long schoolId, LocalDate date) {
        /**
         * 조인 결과에서 같은 끼니에 속한 메뉴를 모을 때 쓰는 키다.
         *
         * @param type 조식·중식·석식을 구분하는 값
         * @param calories 해당 끼니의 1인분 열량(kcal)
         */
        record Header(String type, BigDecimal calories) {}
        // SQL에서 정렬한 끼니 순서가 최종 응답에서도 유지되도록 삽입 순서대로 묶는다.
        Map<Header, List<MealItem>> menus = new LinkedHashMap<>();
        jdbc.query("""
                SELECT m.meal_type, m.calories_kcal, i.dish_name, i.allergen_codes
                FROM meals AS m
                LEFT JOIN meal_items AS i ON i.meal_id = m.id
                WHERE m.school_id = ? AND m.meal_date = ?
                ORDER BY CASE m.meal_type WHEN 'BREAKFAST' THEN 1 WHEN 'LUNCH' THEN 2 ELSE 3 END, i.position
                """, row -> {
            var header = new Header(row.getString("meal_type"), row.getBigDecimal("calories_kcal"));
            List<MealItem> items = menus.computeIfAbsent(header, ignored -> new ArrayList<>());
            String dishName = row.getString("dish_name");
            // LEFT JOIN으로 가져온 끼니에 메뉴가 없으면 메뉴 목록만 비워 둔다.
            if (dishName != null) {
                var codes = row.getArray("allergen_codes");
                try {
                    items.add(new MealItem(dishName,
                            Arrays.stream((Number[]) codes.getArray()).map(Number::intValue).toList()));
                } finally {
                    codes.free();
                }
            }
        }, schoolId, date);
        return menus.entrySet().stream().map(entry -> new Meal(entry.getKey().type(),
                entry.getKey().calories(), List.copyOf(entry.getValue()))).toList();
    }

    /**
     * 한 끼의 열량과 원본 JSON을 저장하고, 발급받은 끼니 ID에 개별 메뉴를 연결한다.
     *
     * @param schoolId 급식을 제공하는 학교의 SLBE ID
     * @param date 급식을 제공하는 날짜
     * @param meal 나이스에서 수집한 끼니 한 건과 원래 순서의 메뉴 목록
     */
    public void saveMeal(long schoolId, LocalDate date, FetchedMeal meal) {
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
