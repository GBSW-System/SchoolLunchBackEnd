package com.mirukusora26.slbe.neis;

import com.mirukusora26.slbe.meal.model.MealItem;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.HtmlUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 나이스 교육정보 개방 포털에서 학교 기본정보와 급식 식단을 조회한다.
 * 응답에 담긴 학교·날짜·끼니를 확인한 뒤 SLBE에서 사용하는 형식으로 변환한다.
 */
@Component
public class NeisClient {
    // 나이스 식단은 HTML 줄바꿈 태그 또는 실제 줄바꿈으로 메뉴를 구분한다.
    private static final Pattern DISH_BREAK = Pattern.compile("(?i)<br\\s*/?\\s*>|\\R");
    // ‘(5.6.)’과 같은 알레르기 표시는 읽되, ‘케이크(1)호’처럼 이름 중간에 들어간 숫자는 보존한다.
    private static final Pattern ALLERGEN_GROUP = Pattern.compile(
            "\\(\\s*([0-9]{1,2}(?:\\s*[.,]\\s*[0-9]{1,2})*)\\s*[.,]?\\s*\\)(?=\\s*(?:$|\\())");
    private static final Pattern CALORIES = Pattern.compile("(?i)([0-9]+(?:\\.[0-9]+)?)\\s*(?:kcal)?");

    private final RestClient client;
    private final ObjectMapper mapper;
    private final String apiKey;
    // 설정한 페이지 크기는 인증키를 쓰는 요청에만 적용한다. 샘플 조회 건수는 나이스가 정한다.
    private final int pageSize;

    /**
     * 나이스 접속 주소와 인증키로 클라이언트를 구성한다. 연결 대기와 응답 읽기에 각각 제한 시간을 둔다.
     *
     * @param builder HTTP 클라이언트를 만드는 빌더
     * @param mapper 나이스 응답을 JSON으로 읽는 변환기
     * @param baseUrl 나이스 API 서버의 기본 주소
     * @param apiKey 나이스 인증키. 빈 문자열이면 샘플을 조회한다.
     * @param connectTimeout 서버에 연결할 때의 대기 시간. 최소 1밀리초
     * @param readTimeout 응답을 읽을 때의 대기 시간. 최소 1밀리초
     * @param pageSize 인증키로 조회할 때 페이지당 요청할 건수
     */
    NeisClient(RestClient.Builder builder, ObjectMapper mapper,
               @Value("${neis.base-url}") String baseUrl,
               @Value("${neis.api-key}") String apiKey,
               @Value("${neis.connect-timeout}") Duration connectTimeout,
               @Value("${neis.read-timeout}") Duration readTimeout,
               @Value("${neis.page-size}") int pageSize) {
        if (connectTimeout.compareTo(Duration.ofMillis(1)) < 0 || readTimeout.compareTo(Duration.ofMillis(1)) < 0) {
            throw new IllegalArgumentException("neis.connect-timeout과 neis.read-timeout은 1밀리초 이상이어야 합니다.");
        }
        if (pageSize < 1) throw new IllegalArgumentException("neis.page-size는 1 이상이어야 합니다.");
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        this.client = builder.baseUrl(baseUrl).requestFactory(factory).build();
        this.mapper = mapper;
        this.apiKey = apiKey.strip();
        this.pageSize = pageSize;
    }

    /**
     * 주어진 조건에 맞는 학교를 모두 찾는다. 이름이 같은 학교가 여럿이면 각각 반환한다.
     *
     * @param exactName 전체가 일치해야 하는 학교명. 없으면 이름으로 제한하지 않는다.
     * @param officeCode 시도교육청 코드. 없으면 교육청으로 제한하지 않는다.
     * @param schoolCode 나이스 표준학교코드. 없으면 학교 코드로 제한하지 않는다.
     * @return 일치하는 학교 목록. 해당 학교가 없으면 빈 목록
     */
    public List<SchoolInfo> findSchools(String exactName, String officeCode, String schoolCode) {
        var filters = new LinkedHashMap<String, String>();
        if (exactName != null) filters.put("SCHUL_NM", exactName);
        if (officeCode != null) filters.put("ATPT_OFCDC_SC_CODE", officeCode);
        if (schoolCode != null) filters.put("SD_SCHUL_CODE", schoolCode);

        var schools = new ArrayList<SchoolInfo>();
        for (JsonNode row : rows("schoolInfo", filters)) {
            String name = field(row, "SCHUL_NM");
            String office = field(row, "ATPT_OFCDC_SC_CODE");
            String code = field(row, "SD_SCHUL_CODE");
            if ((officeCode != null && !officeCode.equals(office)) || (schoolCode != null && !schoolCode.equals(code))) {
                throw invalidResponse();
            }
            // 나이스는 검색어를 포함한 학교도 돌려주므로 등록 후보는 전체 학교명으로 다시 확인한다.
            if (exactName == null || exactName.equals(name)) {
                // 도로명 주소가 없는 학교는 나이스의 소재 시도명을 위치로 사용한다.
                String address = row.path("ORG_RDNMA").stringValue("").strip();
                schools.add(new SchoolInfo(name, address.isEmpty() ? field(row, "LCTN_SC_NM") : address, office, code));
            }
        }
        return List.copyOf(schools);
    }

    /**
     * 한 학교의 하루 식단에서 끼니별 열량, 메뉴 순서, 알레르기 번호와 해당 끼니의 원본 JSON을 읽는다.
     *
     * @param officeCode 학교가 속한 시도교육청 코드
     * @param schoolCode 나이스 표준학교코드
     * @param date 조회할 급식 날짜
     * @return 해당 날짜의 끼니 목록. 등록된 급식이 없으면 빈 목록
     * @throws ResponseStatusException 나이스 응답을 읽을 수 없거나 조회 조건과 맞지 않는 경우
     */
    public List<FetchedMeal> fetchMeals(String officeCode, String schoolCode, LocalDate date) {
        String day = date.format(DateTimeFormatter.BASIC_ISO_DATE);
        var filters = Map.of("ATPT_OFCDC_SC_CODE", officeCode, "SD_SCHUL_CODE", schoolCode, "MLSV_YMD", day);
        var meals = new ArrayList<FetchedMeal>();
        var types = new HashSet<String>();
        for (JsonNode row : rows("mealServiceDietInfo", filters)) {
            if (!officeCode.equals(field(row, "ATPT_OFCDC_SC_CODE")) || !schoolCode.equals(field(row, "SD_SCHUL_CODE"))
                    || !day.equals(field(row, "MLSV_YMD"))) {
                throw invalidResponse();
            }
            String type = switch (field(row, "MMEAL_SC_CODE")) {
                case "1" -> "BREAKFAST";
                case "2" -> "LUNCH";
                case "3" -> "DINNER";
                default -> throw invalidResponse();
            };
            // 같은 학교·날짜에 같은 끼니가 두 번 오면 어느 쪽을 저장할지 정할 수 없다.
            if (!types.add(type)) throw invalidResponse();
            meals.add(new FetchedMeal(type, calories(row.path("CAL_INFO")), dishes(field(row, "DDISH_NM")), row.toString()));
        }
        return List.copyOf(meals);
    }

    /**
     * 나이스가 알려 준 전체 건수만큼 페이지를 읽고 각 페이지의 행을 합친다.
     *
     * @param dataset 학교 기본정보 또는 급식 식단정보의 API 이름
     * @param filters 나이스에 전달할 조회 조건
     * @return 모든 페이지에서 읽은 행 목록
     * @throws ResponseStatusException 응답 형식이 잘못됐거나 전체 결과를 확인할 수 없는 경우
     */
    private List<JsonNode> rows(String dataset, Map<String, String> filters) {
        var all = new ArrayList<JsonNode>();
        int total = -1;
        for (int index = 1; ; index++) {
            JsonNode response = request(dataset, filters, index);
            if (response.has("RESULT")) {
                // 첫 페이지의 INFO-200은 검색 결과가 없다는 뜻이다. 이후 페이지에서 오면 전체 건수와 맞지 않는다.
                if (index == 1 && "INFO-200".equals(response.path("RESULT").path("CODE").stringValue(""))) return List.of();
                throw invalidResponse();
            }
            JsonNode data = response.path(dataset);
            // 정상 응답은 첫 요소의 head에 전체 건수와 처리 상태를, 둘째 요소의 row에 실제 데이터를 담는다.
            JsonNode head = data.path(0).path("head");
            JsonNode count = head.path(0).path("list_total_count");
            JsonNode page = data.path(1).path("row");
            if (!"INFO-000".equals(head.path(1).path("RESULT").path("CODE").stringValue(""))
                    || !count.isIntegralNumber() || !count.canConvertToInt() || count.intValue() < 0 || !page.isArray()) {
                throw invalidResponse();
            }
            if (index > 1 && total != count.intValue()) throw invalidResponse();
            total = count.intValue();
            all.addAll(page.values());
            if (all.size() == total) return all;
            if (all.size() > total || page.isEmpty()) throw invalidResponse();
            if (apiKey.isEmpty()) {
                // 샘플은 첫 페이지만 제공하므로 표시된 행이 전부인지 확인되지 않으면 조회를 중단한다.
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "나이스 샘플 조회 한도를 넘었습니다. 나이스 인증키를 설정하거나 학교 코드를 지정해 주세요.");
            }
        }
    }

    /**
     * 나이스에 한 페이지를 요청하고 응답 본문을 JSON 객체로 읽는다.
     *
     * @param dataset 호출할 나이스 API 이름
     * @param filters 학교명, 코드, 날짜 등 요청에 포함할 조건
     * @param index 1부터 시작하는 페이지 번호
     * @return 해당 페이지의 나이스 응답 객체
     */
    private JsonNode request(String dataset, Map<String, String> filters, int index) {
        try {
            byte[] body = client.get().uri(uri -> {
                uri.pathSegment("hub", dataset).queryParam("Type", "json");
                if (!apiKey.isEmpty()) uri.queryParam("KEY", apiKey).queryParam("pIndex", index).queryParam("pSize", pageSize);
                filters.forEach((key, value) -> uri.queryParam(key, "{" + key + "}"));
                return uri.build(filters);
            }).retrieve().body(byte[].class);
            if (body == null || body.length == 0) throw invalidResponse();
            JsonNode response = mapper.readTree(body);
            if (response == null || !response.isObject()) throw invalidResponse();
            return response;
        } catch (RestClientException | JacksonException e) {
            // 통신 오류에는 인증키가 담긴 요청 주소가 포함될 수 있어 호출자에게 공통 오류를 전달한다.
            throw invalidResponse();
        }
    }

    /**
     * 응답 행에서 필수 문자열을 꺼내 앞뒤 공백을 제거한다.
     *
     * @param row 나이스 응답 한 행
     * @param key 필수 항목의 이름
     * @return 공백을 제거한 문자열
     * @throws ResponseStatusException 항목이 없거나 유효한 문자열이 아닌 경우
     */
    private static String field(JsonNode row, String key) {
        String value = row.path(key).stringValue("").strip();
        if (value.isEmpty()) throw invalidResponse();
        return value;
    }

    /**
     * 나이스의 열량 표기에서 숫자 부분을 읽고 저장할 수 있는 범위인지 확인한다.
     *
     * @param node 나이스의 열량 항목({@code CAL_INFO})
     * @return 킬로칼로리 단위의 열량. 열량이 제공되지 않았으면 {@code null}
     */
    private static BigDecimal calories(JsonNode node) {
        if (node.isMissingNode() || node.isNull()) return null;
        String raw = node.asString("").strip();
        if (node.isString() && raw.isEmpty()) return null;
        var match = CALORIES.matcher(raw);
        if (!match.matches()) throw invalidResponse();
        BigDecimal value = new BigDecimal(match.group(1));
        if (value.compareTo(new BigDecimal("999999.99")) > 0) throw invalidResponse();
        return value;
    }

    /**
     * 끼니의 식단 문자열을 나이스에 표시된 순서대로 나누고 각 메뉴에 표시된 알레르기 번호를 추출한다.
     *
     * @param raw 요리명 항목({@code DDISH_NM})의 원문
     * @return 요리명과 알레르기 번호를 짝지은 목록
     */
    private static List<MealItem> dishes(String raw) {
        var items = new ArrayList<MealItem>();
        for (String line : DISH_BREAK.split(HtmlUtils.htmlUnescape(raw).replace('\u00a0', ' '))) {
            if (line.isBlank()) continue;
            // 한 요리에 같은 번호가 반복되면 처음 표시된 순서대로 한 번씩만 남긴다.
            var codes = new LinkedHashSet<Integer>();
            var groups = ALLERGEN_GROUP.matcher(line);
            String name = groups.replaceAll(match -> {
                var numbers = new ArrayList<Integer>();
                for (String token : match.group(1).split("[.,]")) {
                    int number = Integer.parseInt(token.strip());
                    // 공식 번호(1~19) 밖의 값이 섞이면 괄호 전체를 요리명에 남긴다.
                    if (number < 1 || number > 19) return match.group();
                    numbers.add(number);
                }
                codes.addAll(numbers);
                return "";
            }).strip();
            if (name.isEmpty()) throw invalidResponse();
            items.add(new MealItem(name, List.copyOf(codes)));
        }
        if (items.isEmpty()) throw invalidResponse();
        return List.copyOf(items);
    }

    /**
     * 나이스 요청에 실패하거나 응답을 해석할 수 없을 때 사용할 HTTP 오류를 만든다.
     *
     * @return 외부 서비스 조회 실패를 나타내는 502 오류
     */
    private static ResponseStatusException invalidResponse() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "나이스에서 정상적인 조회 결과를 받지 못했습니다.");
    }
}
