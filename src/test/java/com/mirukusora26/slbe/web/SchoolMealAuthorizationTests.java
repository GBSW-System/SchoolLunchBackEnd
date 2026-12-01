package com.mirukusora26.slbe.web;

import com.mirukusora26.sbe.starter.CoreDelegationClient;
import com.mirukusora26.slbe.meal.MealService;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 학교 등록 컨트롤러가 코어의 권한 판정에 따라 등록을 중단하거나 진행하는지 확인한다. */
class SchoolMealAuthorizationTests {
    /**
     * 등록 요청이 고정된 {@code meals.manage} 범위를 요구하며, 검사를 통과해야 학교 서비스를 호출하는지 검증한다.
     *
     * @throws Exception 모의 HTTP 요청 처리 또는 응답 검증에 실패한 경우
     */
    @Test
    void checksFixedMealScopeBeforeRegisteringSchool() throws Exception {
        var core = mock(CoreDelegationClient.class);
        var meals = mock(MealService.class);
        // 코어 응답을 대역으로 재현해 컨트롤러의 권한 검사 순서만 확인한다.
        var mvc = MockMvcBuilders.standaloneSetup(new SchoolMealController(meals, core, JsonMapper.builder().build())).build();
        var registration = post("/api/slbe/schools").contextPath("/api/slbe")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"테스트 학교\"}");
        when(core.requireUser(null, "meals.manage")).thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        when(core.requireUser("Bearer delegated", "meals.manage"))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).thenReturn(42L);

        // 헤더 누락은 401, 권한 부족은 403이며 두 경우 모두 등록 서비스 호출 전에 끝나야 한다.
        mvc.perform(registration).andExpect(status().isUnauthorized());
        registration.header(HttpHeaders.AUTHORIZATION, "Bearer delegated");
        mvc.perform(registration).andExpect(status().isForbidden());
        verifyNoInteractions(meals);
        mvc.perform(registration).andExpect(status().isOk());
        verify(meals).register(42L, "테스트 학교", null, null);
    }

    @Test
    void validDelegationAppliesAnActualBodyLimit() throws Exception {
        var core = mock(CoreDelegationClient.class);
        var meals = mock(MealService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new SchoolMealController(meals, core, JsonMapper.builder().build())).build();
        when(core.requireUser("Bearer delegated", "meals.manage")).thenReturn(42L);
        mvc.perform(post("/schools").header(HttpHeaders.AUTHORIZATION, "Bearer delegated")
                .contentType(MediaType.APPLICATION_JSON).content(" ".repeat(16 * 1024) + "{}"))
                .andExpect(status().is(413));
        verifyNoInteractions(meals);
    }
}
