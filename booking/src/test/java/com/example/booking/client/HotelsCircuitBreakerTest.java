package com.example.booking.client;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.example.booking.exception.ApiException;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

@SpringBootTest
@ActiveProfiles("test")
class HotelsCircuitBreakerTest {

    @Autowired
    private HotelsGateway hotelsGateway;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @MockitoBean
    private HotelsFeignClient hotelsFeignClient;

    @Test
    void usesFallbackWithoutCallingFeignWhenCircuitIsOpen() {
        CircuitBreaker circuitBreaker = circuitBreakerRegistry.circuitBreaker("hotelsService");
        circuitBreaker.transitionToOpenState();

        assertThatThrownBy(() -> hotelsGateway.recommend(
                "Bearer token", "request-1", LocalDate.now().plusDays(1), LocalDate.now().plusDays(2)))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("circuit breaker");

        verifyNoInteractions(hotelsFeignClient);
    }
}
