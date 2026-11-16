package com.portfolio.billingreconciliation.web.dto;

import java.util.List;

public record ExceptionPageResponse(
        List<ExceptionResponse> items,
        int page,
        int size,
        long totalElements,
        int totalPages) {
}
