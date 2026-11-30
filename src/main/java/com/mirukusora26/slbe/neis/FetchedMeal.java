package com.mirukusora26.slbe.neis;

import com.mirukusora26.slbe.meal.model.MealItem;

import java.math.BigDecimal;
import java.util.List;

/**
 * 나이스 응답에서 읽은 한 끼. DB에 저장할 때 메뉴와 함께 원본 데이터도 보관한다.
 *
 * @param mealType 나이스 식사 코드를 변환한 조식·중식·석식 구분값
 * @param caloriesKcal 1인분 열량(kcal). 원본에 열량이 없으면 {@code null}
 * @param items 나이스에 표시된 순서대로 읽은 메뉴와 알레르기 번호
 * @param sourceJson 이 끼니에 해당하는 나이스 응답 한 행을 JSON으로 직렬화한 값
 */
public record FetchedMeal(String mealType, BigDecimal caloriesKcal, List<MealItem> items, String sourceJson) {
}
