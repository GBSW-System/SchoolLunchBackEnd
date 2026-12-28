package com.mirukusora26.slbe.neis;

import com.mirukusora26.slbe.meal.model.MealItem;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 로컬 HTTP 서버로 나이스 응답을 재현해 클라이언트의 요청 주소, 식단 해석, 오류 처리를 검증한다.
 */
class NeisClientTests {
    private static final LocalDate DAY = LocalDate.of(2026, 4, 6);
    // 줄바꿈 표현과 알레르기 표기가 서로 다른 요리, 이름 자체에 숫자가 들어간 요리를 한 끼에 담는다.
    private static final String LUNCH = """
            {"ATPT_OFCDC_SC_CODE":"J10","SD_SCHUL_CODE":"7530174","MLSV_YMD":"20260406",
             "MMEAL_SC_CODE":"2","DDISH_NM":"밥<BR />국(매운맛) (5.6.13.)<br>과일 &amp; 요거트 (2)<br>케이크(1)호&nbsp;(1.2)","CAL_INFO":"866.0 Kcal"}
            """;

    private HttpServer server;
    private final List<NeisClient> clients = new ArrayList<>();
    private final NeisRequestBudget budget = org.mockito.Mockito.mock(NeisRequestBudget.class);
    private final ConcurrentLinkedQueue<String> responses = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<URI> requests = new ConcurrentLinkedQueue<>();

    /**
     * 각 테스트를 시작할 때 빈 포트에 서버를 띄운다. 받은 요청 주소를 기록하고 준비한 응답을 순서대로 보낸다.
     *
     * @throws IOException 로컬 테스트 서버를 열 수 없는 경우
     */
    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestURI());
            String json = responses.poll();
            if (json == null) json = "{}";
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            try (exchange) {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, 0); // Content-Length 없는 chunked 응답으로 검증한다.
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
    }

    /** 각 테스트가 끝나면 서버를 종료하고 사용하던 포트를 반환한다. */
    @AfterEach
    void stopServer() {
        clients.forEach(NeisClient::close);
        server.stop(0);
    }

    /** 하루 중식 응답에서 메뉴 순서, 알레르기 번호, 열량, 원본 필드를 읽고 올바른 학교와 날짜를 요청하는지 검증한다. */
    @Test
    void extractsOrderedMenuAllergensCaloriesAndSource() {
        responses.add(page("mealServiceDietInfo", 1, LUNCH));
        var meals = client("").fetchMeals("J10", "7530174", DAY);

        assertThat(meals).hasSize(1);
        var meal = meals.getFirst();
        assertThat(meal.mealType()).isEqualTo("LUNCH");
        assertThat(meal.caloriesKcal()).isEqualByComparingTo("866.0");
        assertThat(meal.items()).containsExactly(new MealItem("밥", List.of()), new MealItem("국(매운맛)", List.of(5, 6, 13)),
                new MealItem("과일 & 요거트", List.of(2)), new MealItem("케이크(1)호", List.of(1, 2)));
        assertThat(meal.sourceJson()).contains("MLSV_YMD", "DDISH_NM");
        var request = requests.element();
        assertThat(request.getPath()).isEqualTo("/hub/mealServiceDietInfo");
        assertThat(request.getQuery()).contains("ATPT_OFCDC_SC_CODE=J10", "SD_SCHUL_CODE=7530174", "MLSV_YMD=20260406")
                .doesNotContain("KEY=", "pIndex=", "pSize=");
    }

    /** 조회 결과가 없으면 빈 목록을 반환하고 오류 응답, 날짜 불일치, 끼니 중복은 502로 처리하는지 검증한다. */
    @Test
    void onlyNoDataMeansEmpty() {
        responses.add("{\"RESULT\":{\"CODE\":\"INFO-200\"}}");
        assertThat(client("").fetchMeals("J10", "7530174", DAY)).isEmpty();
        String conflictingResult = "{\"RESULT\":{\"CODE\":\"INFO-200\"}," + page("mealServiceDietInfo", 1, LUNCH).substring(1);
        for (String invalid : List.of("{\"RESULT\":{\"CODE\":\"ERROR-290\"}}", "garbage", "{}",
                conflictingResult,
                page("mealServiceDietInfo", 1, LUNCH.replace("20260406", "20260407")),
                page("mealServiceDietInfo", 2, LUNCH + "," + LUNCH))) {
            responses.add(invalid);
            var error = assertThrows(ResponseStatusException.class, () -> client("").fetchMeals("J10", "7530174", DAY));
            assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        }
    }

    /** 검색어를 포함한 학교가 먼저 나오더라도 다음 페이지에서 이름이 정확히 일치하는 학교를 찾는지 검증한다. */
    @Test
    void checksEveryPageBeforeSelectingExactSchoolName() {
        String prefixMatch = school("첫새봄초", "1");
        responses.add(page("schoolInfo", 2, prefixMatch));
        responses.add(page("schoolInfo", 2, school("새봄초", "2")));
        var matches = client("example").findSchools("새봄초", null, null);
        assertThat(matches).containsExactly(new SchoolInfo("새봄초", "경기도", "J10", "2"));
        var calls = new ArrayList<>(requests);
        assertThat(calls).hasSize(2);
        assertThat(calls.get(0).getQuery().split("&")).contains("pIndex=1", "pSize=1", "KEY=example", "SCHUL_NM=새봄초");
        assertThat(calls.get(1).getQuery().split("&")).contains("pIndex=2", "pSize=1");
    }

    /** 샘플의 일부만 보고 동명 학교의 존재를 판단할 수 없을 때 조회를 중단하는지 검증한다. */
    @Test
    void incompleteSampleDoesNotSelectPotentiallyAmbiguousMatch() {
        responses.add(page("schoolInfo", 8, school("새봄초", "2")));
        var error = assertThrows(ResponseStatusException.class, () -> client("").findSchools("새봄초", null, null));
        assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(requests).hasSize(1);
    }

    @Test
    void onlyExplicitLoopbackDevelopmentCanUseHttp() {
        var mapper = JsonMapper.builder().build();
        for (String url : List.of("http://open.neis.go.kr", "http://127.0.0.1")) {
            assertThrows(IllegalArgumentException.class, () -> new NeisClient(mapper, budget, url, "",
                    Duration.ofSeconds(1), Duration.ofSeconds(2), 1, false));
        }
        assertThrows(IllegalArgumentException.class, () -> new NeisClient(mapper, budget, "http://example.org", "",
                Duration.ofSeconds(1), Duration.ofSeconds(2), 1, true));
        new NeisClient(mapper, budget, "https://open.neis.go.kr", "", Duration.ofSeconds(1), Duration.ofSeconds(2), 1, false).close();
    }

    @Test
    void appliesThePageByteLimitToChunkedResponses() {
        String empty = "{\"RESULT\":{\"CODE\":\"INFO-200\"}}";
        String boundary = empty + " ".repeat(512 * 1024 - empty.length());
        responses.add(boundary);
        responses.add(boundary + " ");
        var neis = client("");
        assertThat(neis.fetchMeals("J10", "7530174", DAY)).isEmpty();
        assertThat(assertThrows(ResponseStatusException.class, () -> neis.fetchMeals("J10", "7530174", DAY))
                .getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
    }

    @Test
    void limitsDailyMealTotalsBeforeFollowingPages() {
        responses.add(page("mealServiceDietInfo", 4, LUNCH));
        assertThat(assertThrows(ResponseStatusException.class, () -> client("test").fetchMeals("J10", "7530174", DAY))
                .getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(requests).hasSize(1);
    }

    /**
     * 테스트 서버에 학교 또는 급식 정보를 요청할 클라이언트를 만든다.
     *
     * @param key 테스트용 인증키. 빈 문자열이면 샘플 조회를 재현한다.
     * @return 로컬 서버 주소로 설정된 클라이언트
     */
    private NeisClient client(String key) {
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        var client = new NeisClient(JsonMapper.builder().build(), budget, origin, key,
                Duration.ofSeconds(1), Duration.ofSeconds(2), 1, true);
        clients.add(client);
        return client;
    }

    /**
     * 학교 검색 결과에 넣을 학교 한 곳의 JSON을 만든다.
     *
     * @param name 예시 학교명
     * @param code 예시 학교 코드
     * @return 학교 기본정보 한 행의 JSON 문자열
     */
    private static String school(String name, String code) {
        return "{\"SCHUL_NM\":\"%s\",\"SD_SCHUL_CODE\":\"%s\",\"ATPT_OFCDC_SC_CODE\":\"J10\",\"LCTN_SC_NM\":\"경기도\"}".formatted(name, code);
    }

    /**
     * 전체 건수와 현재 페이지의 행을 담은 나이스 정상 응답을 만든다.
     *
     * @param dataset 학교 기본정보 또는 급식 식단정보의 API 이름
     * @param count 모든 페이지를 합친 결과 건수
     * @param rows 현재 페이지에 넣을 JSON 행. 여러 건은 쉼표로 구분한다.
     * @return 한 페이지의 JSON 응답 문자열
     */
    private static String page(String dataset, int count, String rows) {
        return "{\"%s\":[{\"head\":[{\"list_total_count\":%d},{\"RESULT\":{\"CODE\":\"INFO-000\"}}]},{\"row\":[%s]}]}".formatted(dataset, count, rows);
    }
}
