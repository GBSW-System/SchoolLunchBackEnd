package com.mirukusora26.slbe.meal.model;

import java.math.BigDecimal;
import java.util.List;

/**
 * 하루 식단 조회 응답에서 한 끼를 나타낸다.
 *
 * @param mealType 식사 구분. 조식은 {@code BREAKFAST}, 중식은 {@code LUNCH}, 석식은 {@code DINNER}
 * @param caloriesKcal 한 끼의 1인분 열량(kcal). 나이스가 열량을 제공하지 않으면 {@code null}
 * @param items 원본 식단의 표시 순서로 정렬한 메뉴 목록
 */
public record Meal(String mealType, BigDecimal caloriesKcal, List<MealItem> items) {
}
