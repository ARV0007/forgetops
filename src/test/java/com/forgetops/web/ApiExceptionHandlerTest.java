package com.forgetops.web;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.ResourceAccessException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** Day 11: found live: with the model down, asking Counsel answered a bare 500. */
class ApiExceptionHandlerTest {

    @RestController
    static class ModelDown {
        @GetMapping("/ask")
        String ask() {
            throw new ResourceAccessException("I/O error on POST request for \"http://10.0.0.7:11434/api/chat\": Connection refused");
        }
    }

    @Test
    void anUnreachableDependencyIsARetryable503ThatDoesNotNameTheHost() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new ModelDown()).setControllerAdvice(new ApiExceptionHandler()).build();
        MvcResult r = mvc.perform(get("/ask")).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(503);
        assertThat(r.getResponse().getHeader("Retry-After")).isEqualTo("30");
        assertThat(r.getResponse().getContentAsString()).contains("not reachable right now")
                .doesNotContain("10.0.0.7").doesNotContain("11434");
    }

    @RestController
    static class TemporalIsBusy {
        @GetMapping("/status")
        String status() {
            throw new com.forgetops.saga.SagaExceptions.Busy(new IllegalStateException("DEADLINE_EXCEEDED at 10.0.0.9:7233"));
        }
    }

    /** Day 19: 67 of these were a 500 in the load test, and nine people were told that their request had failed. */
    @Test
    void aBusyTemporalMeansAskAgainNotBroken() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new TemporalIsBusy()).setControllerAdvice(new ApiExceptionHandler()).build();
        MvcResult r = mvc.perform(get("/status")).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(503);
        assertThat(r.getResponse().getHeader("Retry-After")).isEqualTo("5");
        assertThat(r.getResponse().getContentAsString()).contains("Ask again").doesNotContain("10.0.0.9");
    }
}
