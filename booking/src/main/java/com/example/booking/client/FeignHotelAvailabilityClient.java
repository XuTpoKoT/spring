package com.example.booking.client;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

import org.springframework.stereotype.Component;

import com.example.booking.exception.ApiException;

import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@RequiredArgsConstructor
public class FeignHotelAvailabilityClient implements HotelAvailabilityClient {

    private final HotelsGateway hotelsGateway;

    @Override
    public List<Long> recommendRooms(String authorization, LocalDate startDate, LocalDate endDate,
                                     String requestId) {
        try {
            List<HotelRoom> rooms = hotelsGateway.recommend(authorization, requestId, startDate, endDate);
            if (rooms == null || rooms.isEmpty()) {
                throw ApiException.conflict("No available room for the requested period");
            }
            List<Long> roomIds = rooms.stream()
                    .map(HotelRoom::id)
                    .filter(Objects::nonNull)
                    .toList();
            if (roomIds.isEmpty()) {
                throw ApiException.conflict("No available room for the requested period");
            }
            return roomIds;
        } catch (FeignException ex) {
            throw mapError("recommend-room", ex);
        }
    }

    @Override
    public void confirmAvailability(String authorization, Long roomId, Long bookingId,
                                    LocalDate startDate, LocalDate endDate, String requestId) {
        try {
            hotelsGateway.confirm(authorization, roomId, bookingId, startDate, endDate, requestId);
        } catch (FeignException ex) {
            throw mapError("confirm-availability", ex);
        }
    }

    @Override
    public void releaseRoom(String authorization, Long roomId, Long bookingId, String requestId) {
        try {
            hotelsGateway.release(authorization, roomId, bookingId, requestId);
        } catch (FeignException ex) {
            throw mapError("release-room", ex);
        }
    }

    private ApiException mapError(String operation, FeignException exception) {
        int status = exception.status();
        log.warn("hotels-service {} failed with status {}", operation, status);

        return switch (status) {
            case 400 -> ApiException.badRequest("hotels-service rejected request: " + exception.contentUTF8());
            case 404 -> ApiException.notFound("Room or hotel resource not found");
            case 409 -> ApiException.conflict("Room is not available for the requested period");
            case 401, 403 -> ApiException.serviceUnavailable(
                    "hotels-service rejected the forwarded credentials: status " + status);
            case 429 -> ApiException.serviceUnavailable(
                    "hotels-service rate limit exceeded after retries");
            default -> ApiException.serviceUnavailable(
                    "hotels-service " + operation + " failed after retries: status " + status);
        };
    }
}
