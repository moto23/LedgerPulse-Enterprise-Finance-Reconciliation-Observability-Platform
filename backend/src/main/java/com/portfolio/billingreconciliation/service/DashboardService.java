package com.portfolio.billingreconciliation.service;

import com.portfolio.billingreconciliation.domain.ExceptionWorkflowEventEntity;
import com.portfolio.billingreconciliation.domain.OperationalStatus;
import com.portfolio.billingreconciliation.domain.ReconciliationResultEntity;
import com.portfolio.billingreconciliation.domain.ReconciliationRunEntity;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.repository.ExceptionWorkflowEventRepository;
import com.portfolio.billingreconciliation.repository.OrderRepository;
import com.portfolio.billingreconciliation.repository.InvestigationCaseRepository;
import com.portfolio.billingreconciliation.repository.PaymentRepository;
import com.portfolio.billingreconciliation.repository.ReconciliationResultRepository;
import com.portfolio.billingreconciliation.repository.ReconciliationRunRepository;
import com.portfolio.billingreconciliation.web.dto.DashboardSummaryResponse;
import com.portfolio.billingreconciliation.web.dto.ExceptionPageResponse;
import com.portfolio.billingreconciliation.web.dto.ExceptionResponse;
import com.portfolio.billingreconciliation.web.dto.ExceptionWorkflowEventResponse;
import com.portfolio.billingreconciliation.web.dto.UpdateExceptionRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DashboardService {
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final ReconciliationRunRepository runRepository;
    private final ReconciliationResultRepository resultRepository;
    private final ExceptionWorkflowEventRepository workflowEventRepository;
    private final AuditService auditService;
    private final InvestigationCaseRepository cases;
    private final CaseAssignees assignees;

    public DashboardService(
            OrderRepository orderRepository,
            PaymentRepository paymentRepository,
            ReconciliationRunRepository runRepository,
            ReconciliationResultRepository resultRepository,
            ExceptionWorkflowEventRepository workflowEventRepository,
            AuditService auditService, InvestigationCaseRepository cases, CaseAssignees assignees) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.runRepository = runRepository;
        this.resultRepository = resultRepository;
        this.workflowEventRepository = workflowEventRepository;
        this.auditService = auditService;
        this.cases = cases;
        this.assignees = assignees;
    }

    public DashboardSummaryResponse summary(Long requestedRunId) {
        ReconciliationRunEntity run = resolveRun(requestedRunId);
        if (run == null) {
            return new DashboardSummaryResponse(
                    null,
                    orderRepository.count(),
                    0,
                    0,
                    orderRepository.sumAmount(),
                    paymentRepository.sumAmount(),
                    BigDecimal.ZERO.setScale(2),
                    emptyBreakdown());
        }

        Map<String, Long> statusBreakdown = emptyBreakdown();
        for (Object[] row : resultRepository.statusBreakdown(run.getId())) {
            statusBreakdown.put(((ReconciliationStatus) row[0]).name(), (Long) row[1]);
        }

        return new DashboardSummaryResponse(
                run.getId(),
                orderRepository.count(),
                run.getMatchedCount(),
                run.getExceptionCount(),
                orderRepository.sumAmount(),
                paymentRepository.sumAmount(),
                resultRepository.sumMismatchAmount(run.getId(), ReconciliationStatus.MATCHED),
                statusBreakdown);
    }

    public ExceptionPageResponse exceptions(
            Long requestedRunId,
            ReconciliationStatus status,
            OperationalStatus operationalStatus,
            String search,
            int page,
            int size) {
        ReconciliationRunEntity run = resolveRun(requestedRunId);
        if (run == null) {
            return new ExceptionPageResponse(List.of(), page, size, 0, 0);
        }
        PageRequest pageRequest = PageRequest.of(
                Math.max(page, 0),
                clamp(size, 1, 200),
                Sort.by(Sort.Direction.DESC, "id"));
        Page<ReconciliationResultEntity> results =
                resultRepository.searchExceptions(
                        run.getId(),
                        ReconciliationStatus.MATCHED,
                        status,
                        operationalStatus,
                        normalizeSearch(search),
                        pageRequest);
        return new ExceptionPageResponse(
                results.stream().map(this::toResponse).toList(),
                results.getNumber(),
                results.getSize(),
                results.getTotalElements(),
                results.getTotalPages());
    }

    public String exportExceptions(Long requestedRunId, ReconciliationStatus status, OperationalStatus operationalStatus, String search) {
        ByteArrayOutputStream csv = new ByteArrayOutputStream();
        try {
            streamExceptions(requestedRunId, status, operationalStatus, search, csv);
        } catch (IOException ex) {
            throw new IllegalStateException("Could not render CSV export.", ex);
        }
        return csv.toString(StandardCharsets.UTF_8);
    }

    public void streamExceptions(
            Long requestedRunId,
            ReconciliationStatus status,
            OperationalStatus operationalStatus,
            String search,
            OutputStream outputStream) throws IOException {
        ReconciliationRunEntity run = resolveRun(requestedRunId);
        try (Writer writer = new OutputStreamWriter(outputStream, StandardCharsets.UTF_8)) {
            writer.write("id,status,operational_status,assignee,order_id,payment_id,reason,order_amount,paid_amount,refunded_amount,mismatch_amount,currency,expected_settlement_date,actual_settlement_at,resolved_at\n");
            if (run == null) {
                return;
            }
            int page = 0;
            Page<ReconciliationResultEntity> rows;
            do {
                rows = resultRepository.searchExceptions(
                        run.getId(),
                        ReconciliationStatus.MATCHED,
                        status,
                        operationalStatus,
                        normalizeSearch(search),
                        PageRequest.of(page, 1000, Sort.by(Sort.Direction.ASC, "id")));
                for (ReconciliationResultEntity row : rows) {
                    writer.write(row.getId().toString());
                    writer.write(',');
                    writer.write(row.getStatus().name());
                    writer.write(',');
                    writer.write(row.getOperationalStatus().name());
                    writer.write(',');
                    writer.write(csv(row.getAssignee()));
                    writer.write(',');
                    writer.write(csv(row.getOrderId()));
                    writer.write(',');
                    writer.write(csv(row.getPaymentId()));
                    writer.write(',');
                    writer.write(csv(row.getReason()));
                    writer.write(',');
                    writer.write(csv(row.getOrderAmount()));
                    writer.write(',');
                    writer.write(csv(row.getPaidAmount()));
                    writer.write(',');
                    writer.write(csv(row.getRefundedAmount()));
                    writer.write(',');
                    writer.write(csv(row.getMismatchAmount()));
                    writer.write(',');
                    writer.write(csv(row.getCurrency()));
                    writer.write(',');
                    writer.write(csv(row.getExpectedSettlementDate()));
                    writer.write(',');
                    writer.write(csv(row.getActualSettlementAt()));
                    writer.write(',');
                    writer.write(csv(row.getResolvedAt()));
                    writer.write('\n');
                }
                writer.flush();
                page++;
            } while (rows.hasNext());
        }
    }

    @Transactional
    public ExceptionResponse updateException(Long resultId, UpdateExceptionRequest request, boolean manager) {
        return updateException(resultId, request, manager, false);
    }

    void recordVerifiedCorrection(ReconciliationResultEntity source, java.util.UUID requestId) {
        updateException(source.getId(), new UpdateExceptionRequest(OperationalStatus.RESOLVED, source.getAssignee(),
                source.getOperationsNote(), "Verified synthetic correction " + requestId), true, true);
    }

    private ExceptionResponse updateException(Long resultId, UpdateExceptionRequest request, boolean manager, boolean verified) {
        ReconciliationResultEntity result = resultRepository.lockById(resultId)
                .orElseThrow(() -> new ResourceNotFoundException("Unknown reconciliation result: " + resultId));
        if (result.getStatus() == ReconciliationStatus.MATCHED) {
            throw new IllegalArgumentException("Matched rows cannot be moved through the exception workflow.");
        }
        OperationalStatus nextStatus = request.operationalStatus() == null
                ? result.getOperationalStatus()
                : request.operationalStatus();
        OperationalStatus previousStatus = result.getOperationalStatus();
        if (!manager && (isTerminal(previousStatus) || isTerminal(nextStatus))) {
            throw new AccessDeniedException("A manager is required to change a resolved or waived exception.");
        }
        if (!verified && nextStatus == OperationalStatus.RESOLVED && previousStatus != OperationalStatus.RESOLVED
                && cases.existsBySourceIdAndScenarioIdIsNotNull(resultId)) {
            throw new ConflictException("Use an approved correction for financial resolution, or WAIVED for administrative closure.");
        }
        String previousAssignee = result.getAssignee();
        if ((nextStatus == OperationalStatus.RESOLVED || nextStatus == OperationalStatus.WAIVED)
                && isBlank(request.resolutionReason())) {
            throw new IllegalArgumentException("resolutionReason is required when resolving or waiving an exception.");
        }
        if (!verified && cases.existsBySourceId(resultId)) {
            assignees.requireMember(optional(request.assignee()));
        }
        result.setOperationalStatus(nextStatus);
        result.setAssignee(limit(optional(request.assignee()), 128));
        result.setOperationsNote(limit(optional(request.operationsNote()), 1000));
        result.setResolutionReason(limit(optional(request.resolutionReason()), 1000));
        if (nextStatus == OperationalStatus.RESOLVED || nextStatus == OperationalStatus.WAIVED) {
            result.setResolvedAt(java.time.OffsetDateTime.now());
        } else {
            result.setResolvedAt(null);
            if (nextStatus == OperationalStatus.OPEN || nextStatus == OperationalStatus.INVESTIGATING) {
                result.setResolutionReason(null);
            }
        }
        ReconciliationResultEntity saved = resultRepository.save(result);
        workflowEventRepository.save(workflowEvent(saved, previousStatus, nextStatus, previousAssignee));
        auditService.record(
                "EXCEPTION_UPDATED",
                "RECONCILIATION_RESULT",
                saved.getId().toString(),
                "Exception moved to " + saved.getOperationalStatus());
        return toResponse(saved);
    }

    public List<ExceptionWorkflowEventResponse> workflowEvents(Long resultId) {
        if (!resultRepository.existsById(resultId)) {
            throw new ResourceNotFoundException("Unknown reconciliation result: " + resultId);
        }
        return workflowEventRepository.findTop50ByResultIdOrderByCreatedAtDesc(resultId).stream()
                .map(event -> new ExceptionWorkflowEventResponse(
                        event.getId(),
                        event.getResult().getId(),
                        event.getFromStatus() == null ? null : event.getFromStatus().name(),
                        event.getToStatus().name(),
                        event.getAssigneeBefore(),
                        event.getAssigneeAfter(),
                        event.getNote(),
                        event.getResolutionReason(),
                        event.getActor(),
                        event.getCreatedAt()))
                .toList();
    }

    private ExceptionWorkflowEventEntity workflowEvent(
            ReconciliationResultEntity result,
            OperationalStatus previousStatus,
            OperationalStatus nextStatus,
            String previousAssignee) {
        ExceptionWorkflowEventEntity event = new ExceptionWorkflowEventEntity();
        event.setResult(result);
        event.setFromStatus(previousStatus);
        event.setToStatus(nextStatus);
        event.setAssigneeBefore(previousAssignee);
        event.setAssigneeAfter(result.getAssignee());
        event.setNote(result.getOperationsNote());
        event.setResolutionReason(result.getResolutionReason());
        event.setActor(OperatorContext.actor());
        return event;
    }

    public void requireRunIfSpecified(Long runId) {
        if (runId != null) {
            resolveRun(runId);
        }
    }

    private boolean isTerminal(OperationalStatus status) {
        return status == OperationalStatus.RESOLVED || status == OperationalStatus.WAIVED;
    }

    private ReconciliationRunEntity resolveRun(Long requestedRunId) {
        if (requestedRunId != null) {
            return runRepository.findById(requestedRunId)
                    .orElseThrow(() -> new ResourceNotFoundException("Unknown reconciliation run: " + requestedRunId));
        }
        return runRepository.findTopByOrderByStartedAtDesc().orElse(null);
    }

    private ExceptionResponse toResponse(ReconciliationResultEntity result) {
        return new ExceptionResponse(
                result.getId(),
                result.getStatus().name(),
                result.getOrderId(),
                result.getPaymentId(),
                result.getReason(),
                result.getOrderAmount(),
                result.getPaidAmount(),
                result.getRefundedAmount(),
                result.getMismatchAmount(),
                result.getCurrency(),
                result.getExpectedSettlementDate(),
                result.getActualSettlementAt(),
                result.getOperationalStatus().name(),
                result.getAssignee(),
                result.getOperationsNote(),
                result.getResolutionReason(),
                result.getResolvedAt(),
                result.getCreatedAt());
    }

    private Map<String, Long> emptyBreakdown() {
        Map<String, Long> breakdown = new LinkedHashMap<>();
        for (ReconciliationStatus status : ReconciliationStatus.values()) {
            breakdown.put(status.name(), 0L);
        }
        return breakdown;
    }

    private String normalizeSearch(String search) {
        if (search == null || search.isBlank()) {
            return null;
        }
        return search.trim();
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private String csv(Object value) {
        if (value == null) {
            return "";
        }
        String text = sanitizeSpreadsheetFormula(value.toString());
        if (text.contains(",") || text.contains("\"") || text.contains("\n") || text.contains("\r")) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }

    private String sanitizeSpreadsheetFormula(String text) {
        if (text.isBlank()) {
            return text;
        }
        char first = text.charAt(0);
        if (first == '=' || first == '+' || first == '@' || first == '\t' || first == '\r') {
            return "'" + text;
        }
        if (first == '-' && !looksNumeric(text)) {
            return "'" + text;
        }
        return text;
    }

    private boolean looksNumeric(String text) {
        try {
            new BigDecimal(text);
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private String optional(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private String limit(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() > maxLength ? value.substring(0, maxLength) : value;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

}
