package com.portfolio.billingreconciliation.web;

import com.portfolio.billingreconciliation.events.InvestigationActivity;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
class InvestigationActivityController {
    private final InvestigationActivity activity;
    InvestigationActivityController(InvestigationActivity activity) { this.activity = activity; }

    @GetMapping("/api/cases/{id}/activity")
    List<InvestigationActivity.Entry> list(@PathVariable UUID id, @RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size) {
        return activity.list(id, page, size);
    }
}
