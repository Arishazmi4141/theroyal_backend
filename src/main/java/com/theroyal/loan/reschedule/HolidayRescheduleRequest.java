package com.theroyal.loan.reschedule;

import jakarta.validation.constraints.Size;

/** POST /holidays/{id}/reschedule: an optional note for the new schedule versions. */
public record HolidayRescheduleRequest(@Size(max = 300) String note) {}
