package com.mirukusora26.slbe.meal;

import com.mirukusora26.slbe.meal.model.Meal;
import com.mirukusora26.slbe.meal.model.School;
import com.mirukusora26.slbe.meal.persistence.MealRepository;
import com.mirukusora26.slbe.neis.FetchedMeal;
import com.mirukusora26.slbe.neis.NeisClient;
import com.mirukusora26.slbe.neis.SchoolInfo;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** 학교를 등록하고, 등록된 학교의 날짜별 급식을 PostgreSQL과 나이스에서 조회한다. */
@Service
public class MealService {
    /** 학교와 급식을 저장하고, 같은 학교·날짜의 동시 수집을 조정하는 저장소다. */
    private final MealRepository repository;
    /** 등록할 학교의 정보를 확인하거나 아직 저장되지 않은 식단을 가져오는 나이스 클라이언트다. */
    private final NeisClient neis;

    private record MealDate(long schoolId, LocalDate date) {}
    private final Map<MealDate, CompletableFuture<List<Meal>>> pending = new HashMap<>();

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
     * @param actor 코어에서 확인한 학교 관리자의 사용자 ID
     * @param name 정확한 학교 이름. 교육청 코드와 학교 코드를 함께 보내면 생략할 수 있다.
     * @param educationOfficeCode 이름 검색 범위를 좁힐 교육청 코드. 학교 코드를 보내면 필수다.
     * @param schoolCode 교육청 안에서 학교를 식별하는 나이스 표준학교코드
     * @return SLBE 내부 ID가 포함된 학교 정보
     */
    public School register(long actor, String name, String educationOfficeCode, String schoolCode) {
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
        return repository.saveSchool(actor, matches.getFirst());
    }

    /**
     * 저장된 식단을 먼저 조회한다. 식단이 없으면 나이스에서 받아 하루치 끼니와 메뉴를 한 트랜잭션에 저장한다.
     * 한 끼라도 저장에 실패하면 해당 트랜잭션의 변경은 모두 롤백된다.
     *
     * @param schoolId 등록 시 발급된 SLBE 학교 ID
     * @param date 조회할 급식 날짜
     * @return 조식·중식·석식 순으로 정렬된 식단. 나이스에 급식이 없으면 빈 목록이다.
     */
    public List<Meal> getMeals(long schoolId, LocalDate date) {
        boolean historical = date.isBefore(LocalDate.now(ZoneId.of("Asia/Seoul")));
        var saved = repository.cachedMeals(schoolId, date, historical);
        if (saved.isPresent()) return saved.get();
        School school = repository.schoolById(schoolId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "등록되지 않은 학교입니다."));
        if (school.educationOfficeCode() == null || school.schoolCode() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이 학교에 나이스 코드가 등록되지 않았습니다.");
        }

        var key = new MealDate(schoolId, date);
        var result = new CompletableFuture<List<Meal>>();
        CompletableFuture<List<Meal>> existing;
        synchronized (pending) {
            existing = pending.get(key);
            if (existing == null) {
                if (pending.size() >= 8) throw collectionBusy();
                pending.put(key, result);
            }
        }
        if (existing != null) {
            try {
                return existing.get(16, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw collectionBusy();
            } catch (TimeoutException timeout) {
                throw collectionBusy();
            } catch (ExecutionException failed) {
                if (failed.getCause() instanceof RuntimeException cause) throw cause;
                throw collectionBusy();
            }
        }
        try {
            var meals = collect(school, date);
            result.complete(meals);
            return meals;
        } catch (RuntimeException | Error error) {
            result.completeExceptionally(error);
            throw error;
        } finally {
            synchronized (pending) {
                pending.remove(key);
            }
        }
    }

    /** 여러 인스턴스에서 같은 날짜를 조회해도 수집권을 획득한 하나만 나이스를 호출한다. */
    private List<Meal> collect(School school, LocalDate date) {
        long schoolId = school.id();
        UUID owner = UUID.randomUUID();
        long started = System.nanoTime();
        while (System.nanoTime() - started < Duration.ofSeconds(16).toNanos()) {
            if (repository.claimFetch(schoolId, date, owner)) {
                try {
                    List<FetchedMeal> fetched = neis.fetchMeals(school.educationOfficeCode(), school.schoolCode(), date);
                    if (repository.finishFetch(schoolId, date, owner, fetched)) {
                        return fetched.isEmpty() ? List.of() : repository.cachedMeals(schoolId, date, true).orElseGet(List::of);
                    }
                } finally {
                    repository.releaseFetch(schoolId, date, owner);
                }
            }
            // 수집권은 만료된 행만 갱신한다. 확보하지 못했으면 다른 인스턴스가 게시한 결과를 확인한다.
            var published = repository.cachedMeals(schoolId, date, false);
            if (published.isPresent()) return published.get();
            // 다른 수집자의 완료를 기다릴 때는 DB 연결을 보유하지 않는다.
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw collectionBusy();
    }

    private static ResponseStatusException collectionBusy() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "급식을 수집 중입니다. 잠시 후 다시 조회하세요.");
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
