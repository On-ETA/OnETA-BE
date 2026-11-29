package com.OnETA.common.exception;

import com.OnETA.controller.RootController;
import com.OnETA.controller.TransitController;
import com.OnETA.service.TransitApiService;
import com.OnETA.service.TransitRouteOptimizationService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new RootController(),
            new TransitController(mock(TransitApiService.class),
                    mock(TransitRouteOptimizationService.class)),
            new NotFoundTriggerController())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @RestController
    static class NotFoundTriggerController {
        @GetMapping("/test/no-resource")
        void throwNoResourceFound() throws NoResourceFoundException {
            throw new NoResourceFoundException(HttpMethod.GET, "/missing-resource", "missing-resource");
        }

        @GetMapping("/test/no-handler")
        void throwNoHandlerFound() throws NoHandlerFoundException {
            throw new NoHandlerFoundException("GET", "/missing-handler", HttpHeaders.EMPTY);
        }
    }

    @Test
    void rootEndpointReturnsServiceStatusWith200() throws Exception {
        mvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.service").value("OnETA"))
                .andExpect(jsonPath("$.data.status").value("UP"));
    }

    @Test
    void postOnRootReturns405WithC003() throws Exception {
        mvc.perform(post("/"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("C003"));
    }

    @Test
    void noResourceFoundExceptionReturns404WithC008InsteadOf500() throws Exception {
        mvc.perform(get("/test/no-resource"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("C008"));
    }

    @Test
    void noHandlerFoundExceptionReturns404WithC008InsteadOf500() throws Exception {
        mvc.perform(get("/test/no-handler"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("C008"));
    }

    @Test
    void firstLastSearchReportsMissingOriginXWithC006() throws Exception {
        mvc.perform(get("/api/transit/routes/first-last/search")
                .param("originAddress", "서울 마포구 와우산로 94")
                .param("destAddress", "서울 구로구 공원로6길 25")
                .param("scheduleType", "LAST_TRANSIT"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C006"))
                .andExpect(jsonPath("$.message").value(containsString("originX")));
    }

    @Test
    void firstLastSearchReportsMissingOriginYWithC006() throws Exception {
        mvc.perform(get("/api/transit/routes/first-last/search")
                .param("originX", "126.9246")
                .param("originAddress", "서울 마포구 와우산로 94")
                .param("scheduleType", "FIRST_TRANSIT"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C006"))
                .andExpect(jsonPath("$.message").value(containsString("originY")));
    }

    @Test
    void firstLastSearchReportsMissingScheduleTypeWithC006() throws Exception {
        mvc.perform(get("/api/transit/routes/first-last/search")
                .param("originX", "126.9246")
                .param("originY", "37.5501"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C006"))
                .andExpect(jsonPath("$.message").value(containsString("scheduleType")));
    }

    @Test
    void ordinaryTransitSearchAlsoNamesTheMissingParameter() throws Exception {
        mvc.perform(get("/api/transit/routes/search")
                .param("originY", "37.5501"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C006"))
                .andExpect(jsonPath("$.message").value(containsString("originX")));
    }
}
