package com.example.booking.controller;

import java.net.URI;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.example.booking.model.BookingCreateRequestDto;
import com.example.booking.model.BookingDto;
import com.example.booking.model.BookingPageDto;
import com.example.booking.security.CurrentUser;
import com.example.booking.service.BookingService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('USER','ADMIN')")
public class BookingController {

    private final BookingService bookingService;

    @PostMapping("/bookings")
    public ResponseEntity<BookingDto> create(
            @Valid @RequestBody BookingCreateRequestDto request,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader("X-Request-Id") String requestId) {
        BookingDto created = bookingService.create(CurrentUser.id(), request, authorization, requestId);
        return ResponseEntity.created(URI.create("/booking/" + created.getId())).body(created);
    }

    @GetMapping("/bookings")
    public BookingPageDto list(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return bookingService.listForUser(CurrentUser.id(), page, size);
    }

    @GetMapping("/booking/{id}")
    public BookingDto get(@PathVariable Long id) {
        return bookingService.get(id, CurrentUser.id(), CurrentUser.isAdmin());
    }

    @DeleteMapping("/booking/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(
            @PathVariable Long id,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader("X-Request-Id") String requestId) {
        bookingService.cancel(id, CurrentUser.id(), CurrentUser.isAdmin(), authorization, requestId);
    }
}
