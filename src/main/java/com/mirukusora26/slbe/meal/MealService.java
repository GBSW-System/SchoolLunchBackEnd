package com.mirukusora26.slbe.meal;

import com.mirukusora26.slbe.meal.model.Meal;
import com.mirukusora26.slbe.meal.model.School;
import com.mirukusora26.slbe.meal.persistence.MealRepository;
import com.mirukusora26.slbe.neis.FetchedMeal;
import com.mirukusora26.slbe.neis.NeisClient;
import com.mirukusora26.slbe.neis.SchoolInfo;

import java.time.LocalDate;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** 학교를 등록하고, 등록된 학교의 날짜별 급식을 PostgreSQL과 나이스에서 조회한다. */
@Service
public class MealService {
    /** 학교와 급식을 저장하고, 같은 학교·날짜의 동시 수집을 조정하는 저장소다. */
    private final MealRepository repository;
    /** 등록할 학교의 정보를 확인하거나 아직 저장되지 않은 식단을 가져오는 나이스 클라이언트다. */
    private final NeisClient neis;

    /**
     * 학교 등록과 급식 조회에 필요한 의존성을 받는다.
     *
     * @param repository 학교와 급식을 관리하는 저장소
     * @param neis 나이스 학교·급식 API 클라이언트
     */
    public MealService(MealRepository repository, NeisClient neis) {
        this.repository = repository;
        this.neis = neis;
    }

    /**
     * 학교 이름이나 나이스 코드로 학교를 확인하고 등록한다.
     * 동명 학교가 여러 곳이면 후보 목록을 담은 HTTP 409 응답으로 선택을 요청한다.
     *
     * @param name 정확한 학교 이름. 교육청 코드와 학교 코드를 함께 보내면 생략할 수 있다.
     * @param educationOfficeCode 이름 검색 범위를 좁힐 교육청 코드. 학교 코드를 보내면 필수다.
     * @param schoolCode 교육청 안에서 학교를 식별하는 나이스 표준학교코드
     * @return SLBE 내부 ID가 포함된 학교 정보
     */
    public School register(String name, String educationOfficeCode, String schoolCode) {
        String exactName = trimmed(name);
        String office = trimmed(educationOfficeCode);
        String code = trimmed(schoolCode);
        if ((code != null && office == null) || (code == null && exactName == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "학교 이름 또는 교육청 코드와 학교 코드를 함께 입력해 주세요.");
        }
        if (code != null) {
            // 코드 쌍으로 등록된 학교는 요청에 이름이 있으면 이름까지 확인한 뒤 반환한다.
            var existing = repository.schoolByCodes(office, code);
            if (existing.isPresent() && (exactName == null || existing.get().name().equals(exactName))) {
                return existing.get();
            }
        }

        List<SchoolInfo> matches = neis.findSchools(exactName, office, code);
        if (matches.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "일치하는 학교가 없습니다.");
        }
        if (matches.size() > 1) {
            var conflict = new ResponseStatusException(HttpStatus.CONFLICT,
                    "동명 학교가 있습니다. 주소를 확인한 뒤 educationOfficeCode와 schoolCode로 등록해 주세요.");
            conflict.getBody().setProperty("candidates", matches);
            throw conflict;
        }
        return repository.saveSchool(matches.getFirst());
    }

    /**
     * 저장된 식단을 먼저 조회한다. 식단이 없으면 나이스에서 받아 하루치 끼니와 메뉴를 한 트랜잭션에 저장한다.
     * 한 끼라도 저장에 실패하면 해당 트랜잭션의 변경은 모두 롤백된다.
     *
     * @param schoolId 등록 시 발급된 SLBE 학교 ID
     * @param date 조회할 급식 날짜
     * @return 조식·중식·석식 순으로 정렬된 식단. 나이스에 급식이 없으면 빈 목록이다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<Meal> getMeals(long schoolId, LocalDate date) {
        List<Meal> cached = repository.mealsOn(schoolId, date);
        if (!cached.isEmpty()) {
            return cached;
        }
        School school = repository.schoolById(schoolId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "등록되지 않은 학교입니다."));
        if (school.educationOfficeCode() == null || school.schoolCode() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이 학교에 나이스 코드가 등록되지 않았습니다.");
        }

        // 다른 서버의 요청이 먼저 저장했을 수 있으므로 잠금을 얻은 뒤 다시 읽는다.
        repository.lockMealDate(schoolId, date);
        cached = repository.mealsOn(schoolId, date);
        if (!cached.isEmpty()) {
            return cached;
        }

        List<FetchedMeal> fetched = neis.fetchMeals(school.educationOfficeCode(), school.schoolCode(), date);
        if (fetched.isEmpty()) {
            // 이후에 식단이 게시될 수 있으므로 빈 결과는 저장하지 않는다.
            return List.of();
        }
        for (FetchedMeal meal : fetched) {
            repository.saveMeal(schoolId, date, meal);
        }
        // 최초 조회도 이후 조회와 같은 DB 정렬 순서와 열량 정밀도로 응답한다.
        return repository.mealsOn(schoolId, date);
    }

    /**
     * 선택 입력값의 앞뒤 공백을 제거하고, 공백만 있는 값은 미입력으로 처리한다.
     *
     * @param value 등록 요청에서 받은 문자열
     * @return 공백을 제거한 문자열 또는 입력값이 없으면 {@code null}
     */
    private static String trimmed(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
