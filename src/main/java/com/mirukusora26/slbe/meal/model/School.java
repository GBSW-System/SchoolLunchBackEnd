package com.mirukusora26.slbe.meal.model;

/**
 * SLBE에 등록된 학교. 급식 조회에는 내부 ID를, 나이스 호출에는 두 외부 코드를 사용한다.
 *
 * @param id 학교 등록 응답에 포함되는 SLBE 내부 ID
 * @param name 학교의 정식 명칭
 * @param location 동명 학교를 구분할 수 있는 주소 또는 지역명
 * @param educationOfficeCode 나이스 시도교육청 코드
 * @param schoolCode 나이스 표준학교코드. 앞자리 0을 보존하기 위해 문자열로 다룬다.
 */
public record School(long id, String name, String location, String educationOfficeCode, String schoolCode) {
}
