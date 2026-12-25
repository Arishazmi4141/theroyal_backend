package com.theroyal.collection.dto;

import com.theroyal.topup.dto.TopupResponse;
import java.util.List;

/** E-15 "My requests": the caller's top-up and reversal requests, newest first. */
public record MyRequestsResponse(
    List<TopupResponse> topups, List<ReversalRequestResponse> reversals) {}
