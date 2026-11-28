package com.example.booking.client;

import java.time.LocalDate;
import java.util.List;

public interface HotelAvailabilityClient {

    List<Long> recommendRooms(String authorization, LocalDate startDate, LocalDate endDate,
                              String requestId);

    void confirmAvailability(String authorization, Long roomId, Long bookingId,
                             LocalDate startDate, LocalDate endDate, String requestId);

    void releaseRoom(String authorization, Long roomId, Long bookingId, String requestId);
}
