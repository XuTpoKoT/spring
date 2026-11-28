package com.example.booking.client;

import java.time.LocalDate;
import java.util.List;

import org.springframework.stereotype.Component;

import com.example.booking.exception.ApiException;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class HotelsGateway {

    private static final String INSTANCE = "hotelsService";

    private final HotelsFeignClient client;

    @CircuitBreaker(name = INSTANCE, fallbackMethod = "recommendFallback")
    public List<HotelRoom> recommend(String authorization, String requestId,
                                     LocalDate startDate, LocalDate endDate) {
        return client.recommendRooms(authorization, requestId, toParam(startDate), toParam(endDate));
    }

    @CircuitBreaker(name = INSTANCE, fallbackMethod = "confirmFallback")
    public void confirm(String authorization, Long roomId, Long bookingId,
                        LocalDate startDate, LocalDate endDate, String requestId) {
        client.confirmAvailability(roomId, authorization, requestId,
                new AvailabilityRequest(bookingId, startDate, endDate));
    }

    @CircuitBreaker(name = INSTANCE, fallbackMethod = "releaseFallback")
    public void release(String authorization, Long roomId, Long bookingId, String requestId) {
        client.releaseRoom(roomId, authorization, requestId, new ReleaseRequest(bookingId));
    }

    private List<HotelRoom> recommendFallback(String authorization, String requestId,
                                              LocalDate startDate, LocalDate endDate,
                                              Throwable exception) {
        throw unavailable(exception);
    }

    private void confirmFallback(String authorization, Long roomId, Long bookingId,
                                 LocalDate startDate, LocalDate endDate, String requestId,
                                 Throwable exception) {
        throw unavailable(exception);
    }

    private void releaseFallback(String authorization, Long roomId, Long bookingId,
                                 String requestId, Throwable exception) {
        throw unavailable(exception);
    }

    private ApiException unavailable(Throwable exception) {
        return ApiException.serviceUnavailable(
                "hotels-service is temporarily unavailable (circuit breaker): " + exception.getMessage());
    }

    private String toParam(LocalDate date) {
        return date == null ? null : date.toString();
    }
}
