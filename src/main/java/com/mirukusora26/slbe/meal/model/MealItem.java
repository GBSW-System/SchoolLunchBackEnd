package com.mirukusora26.slbe.meal.model;

import java.util.List;

/**
 * 식단에 적힌 메뉴 하나와 그 메뉴에 표시된 알레르기 정보.
 *
 * @param name 식단에 표시할 메뉴명
 * @param allergenCodes 나이스 원본에 표시된 알레르기 번호. 표시된 번호가 없으면 빈 목록
 */
public record MealItem(String name, List<Integer> allergenCodes) {
}
