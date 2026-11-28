package com.example.booking.service;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.booking.client.HotelAvailabilityClient;
import com.example.booking.entity.Booking;
import com.example.booking.entity.BookingStatus;
import com.example.booking.entity.User;
import com.example.booking.exception.ApiException;
import com.example.booking.mapper.BookingMapper;
import com.example.booking.model.AdminBookingCreateRequestDto;
import com.example.booking.model.BookingCreateRequestDto;
import com.example.booking.model.BookingDto;
import com.example.booking.model.BookingPageDto;
import com.example.booking.repository.BookingRepository;
import com.example.booking.repository.UserRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
@RequiredArgsConstructor
public class BookingService {

    private static final int MAX_PAGE_SIZE = 100;

    private final BookingRepository bookings;
    private final UserRepository users;
    private final BookingTxService bookingTxService;
    private final HotelAvailabilityClient hotelClient;
    private final BookingMapper bookingMapper;

    public BookingDto create(Long userId, BookingCreateRequestDto request,
                             String authorization, String requestId) {
        validateDates(request.getStartDate(), request.getEndDate());

        Optional<Booking> existing = findExisting(requestId);
        if (existing.isPresent()) {
            Booking booking = existing.get();
            if (booking.getStatus() == BookingStatus.PENDING) {
                log.info("Resuming PENDING booking {} for requestId={}", booking.getId(), requestId);
                return confirmWithFallback(booking, List.of(booking.getRoomId()), authorization, requestId);
            }
            return bookingMapper.toDto(booking);
        }

        List<Long> roomIds;
        if (Boolean.TRUE.equals(request.getAutoSelect())) {
            roomIds = hotelClient.recommendRooms(authorization,
                    request.getStartDate(), request.getEndDate(),
                    correlation(requestId, null, "recommend"));
        } else {
            if (request.getRoomId() == null) {
                throw ApiException.badRequest("roomId is required when autoSelect is false");
            }
            roomIds = List.of(request.getRoomId());
        }

        return doCreate(userId, roomIds, request.getStartDate(), request.getEndDate(),
                authorization, requestId);
    }

    public BookingDto createForUser(AdminBookingCreateRequestDto request,
                                    String authorization, String requestId) {
        validateDates(request.getStartDate(), request.getEndDate());

        User targetUser = users.findByUsername(request.getUsername())
                .orElseThrow(() -> ApiException.notFound("User not found: " + request.getUsername()));

        BookingCreateRequestDto mapped = new BookingCreateRequestDto();
        mapped.setAutoSelect(request.getAutoSelect());
        mapped.setRoomId(request.getRoomId());
        mapped.setStartDate(request.getStartDate());
        mapped.setEndDate(request.getEndDate());

        return create(targetUser.getId(), mapped, authorization, requestId);
    }

    @Transactional(readOnly = true)
    public BookingPageDto listForUser(Long userId, int page, int size) {
        if (page < 0) {
            throw ApiException.badRequest("page must be greater than or equal to 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw ApiException.badRequest("size must be between 1 and " + MAX_PAGE_SIZE);
        }

        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));
        Page<Booking> result = bookings.findByUserId(userId, pageable);

        return new BookingPageDto(
                result.getContent().stream().map(bookingMapper::toDto).toList(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements(),
                result.getTotalPages()
        );
    }

    @Transactional(readOnly = true)
    public BookingDto get(Long bookingId, Long userId, boolean admin) {
        Booking booking = bookings.findById(bookingId)
                .orElseThrow(() -> ApiException.notFound("Booking not found: " + bookingId));

        if (!admin && !booking.getUserId().equals(userId)) {
            throw ApiException.forbidden("Booking belongs to another user");
        }

        return bookingMapper.toDto(booking);
    }

    public void cancel(Long bookingId, Long userId, boolean admin,
                       String authorization, String requestId) {
        Booking booking = bookings.findById(bookingId)
                .orElseThrow(() -> ApiException.notFound("Booking not found: " + bookingId));

        if (!admin && !booking.getUserId().equals(userId)) {
            throw ApiException.forbidden("Booking belongs to another user");
        }

        if (booking.getStatus() == BookingStatus.CANCELLED) {
            log.info("Booking {} is already CANCELLED, idempotent no-op (requestId={})",
                    bookingId, requestId);
            return;
        }

        Long roomId = booking.getRoomId();
        bookingTxService.markCancelled(bookingId);
        log.info("Booking {} moved to CANCELLED (requestId={})", bookingId, requestId);

        try {
            hotelClient.releaseRoom(authorization, roomId, bookingId,
                    correlation(requestId, bookingId, "release"));
        } catch (RuntimeException ex) {
            log.error("Booking {} compensation release failed: {}", bookingId, ex.getMessage(), ex);
        }
    }

    private BookingDto doCreate(Long userId, List<Long> roomIds, LocalDate startDate,
                                LocalDate endDate, String authorization, String requestId) {
        Booking pending;
        try {
            pending = bookingTxService.createPending(
                    userId, roomIds.getFirst(), startDate, endDate, requestId);
        } catch (DataIntegrityViolationException ex) {
            Optional<Booking> existing = findExisting(requestId);
            if (existing.isPresent()) {
                Booking booking = existing.get();
                if (booking.getStatus() == BookingStatus.PENDING) {
                    return confirmWithFallback(booking, List.of(booking.getRoomId()),
                            authorization, requestId);
                }
                return bookingMapper.toDto(booking);
            }
            throw ApiException.conflict("Booking request conflicts with an existing record");
        }

        log.info("Booking {} created in PENDING (userId={}, roomId={}, requestId={})",
                pending.getId(), userId, pending.getRoomId(), requestId);

        return confirmWithFallback(pending, roomIds, authorization, requestId);
    }

    private BookingDto confirmWithFallback(Booking pending, List<Long> roomIds,
                                           String authorization, String requestId) {
        Long bookingId = pending.getId();
        LocalDate startDate = pending.getStartDate();
        LocalDate endDate = pending.getEndDate();
        Long currentRoomId = pending.getRoomId();

        for (int attempt = 0; attempt < roomIds.size(); attempt++) {
            Long roomId = roomIds.get(attempt);

            if (!roomId.equals(currentRoomId)) {
                bookingTxService.changeRoom(bookingId, roomId);
                currentRoomId = roomId;
                log.info("Booking {} switched to fallback room {} (requestId={})",
                        bookingId, roomId, requestId);
            }

            try {
                hotelClient.confirmAvailability(authorization, roomId, bookingId,
                        startDate, endDate,
                        correlation(requestId, bookingId, "confirm-" + (attempt + 1)));
                bookingTxService.markConfirmed(bookingId);
                log.info("Booking {} moved to CONFIRMED (roomId={}, requestId={})",
                        bookingId, roomId, requestId);
                return bookingMapper.toDto(bookingTxService.get(bookingId));
            } catch (ApiException ex) {
                if (ex.getStatus() == HttpStatus.CONFLICT && attempt < roomIds.size() - 1) {
                    log.info("Room {} is unavailable for booking {}, trying next recommended room",
                            roomId, bookingId);
                    continue;
                }
                compensate(bookingId, currentRoomId, authorization, requestId);
                throw ex;
            } catch (RuntimeException ex) {
                compensate(bookingId, currentRoomId, authorization, requestId);
                if (ex instanceof ApiException apiException) {
                    throw apiException;
                }
                throw ApiException.serviceUnavailable("Failed to confirm booking availability");
            }
        }

        compensate(bookingId, currentRoomId, authorization, requestId);
        throw ApiException.conflict("No available room for the requested period");
    }

    private void compensate(Long bookingId, Long roomId, String authorization, String requestId) {
        bookingTxService.markCancelled(bookingId);
        log.info("Booking {} moved to CANCELLED after failed confirmation (requestId={})",
                bookingId, requestId);

        try {
            hotelClient.releaseRoom(authorization, roomId, bookingId,
                    correlation(requestId, bookingId, "release"));
        } catch (RuntimeException releaseEx) {
            log.error("Booking {} compensation release failed: {}",
                    bookingId, releaseEx.getMessage(), releaseEx);
        }
    }

    private Optional<Booking> findExisting(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return Optional.empty();
        }
        return bookings.findByRequestId(requestId);
    }

    private void validateDates(LocalDate startDate, LocalDate endDate) {
        if (startDate == null || endDate == null) {
            throw ApiException.badRequest("startDate and endDate are required");
        }
        if (!endDate.isAfter(startDate)) {
            throw ApiException.badRequest("endDate must be after startDate");
        }
    }

    private String correlation(String requestId, Long bookingId, String stage) {
        String prefix;
        if (requestId != null && !requestId.isBlank()) {
            prefix = requestId;
        } else if (bookingId != null) {
            prefix = "booking-" + bookingId;
        } else {
            prefix = "request";
        }

        String suffix = ":" + stage;
        int maxPrefixLength = Math.max(0, 64 - suffix.length());
        if (prefix.length() > maxPrefixLength) {
            prefix = prefix.substring(0, maxPrefixLength);
        }
        return prefix + suffix;
    }
}
