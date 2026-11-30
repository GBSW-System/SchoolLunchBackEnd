package com.mirukusora26.slbe.neis;

/**
 * 나이스에서 조회한 학교 후보. 같은 이름이 여러 건이면 주소와 코드를 함께 반환한다.
 *
 * @param name 나이스에 등록된 학교명
 * @param location 도로명주소. 주소가 비어 있으면 나이스의 소재 지역명
 * @param educationOfficeCode 학교가 속한 시도교육청 코드
 * @param schoolCode 해당 교육청의 표준학교코드
 */
public record SchoolInfo(String name, String location, String educationOfficeCode, String schoolCode) {
}
