package com.protopool.analytics.controller;

import com.protopool.analytics.dto.AnalyticsDtos.OwnerAnalyticsReport;
import com.protopool.analytics.service.OwnerAnalyticsService;
import com.protopool.common.api.ApiResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;
import java.security.Principal;

/**
 * Owner / Club Admin endpoints for Pandas/NumPy-powered operational analytics and CSV export.
 */
@RestController
@RequestMapping("/api/v1/owner/analytics")
@PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
public class OwnerAnalyticsController {

    private final OwnerAnalyticsService analyticsService;

    public OwnerAnalyticsController(OwnerAnalyticsService analyticsService) {
        this.analyticsService = analyticsService;
    }

    @GetMapping("/report")
    public ApiResponse<OwnerAnalyticsReport> getOwnerReport(Principal principal) {
        return ApiResponse.ok("Owner analytics and demand report retrieved.",
                analyticsService.generateOwnerReport(principal.getName()));
    }

    @GetMapping(value = "/export", produces = "text/csv")
    public ResponseEntity<StreamingResponseBody> exportReport(Principal principal) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("protopool-analytics-report.csv", StandardCharsets.UTF_8)
                .build());
        headers.setCacheControl(CacheControl.noStore());
        headers.setContentType(new MediaType("text", "csv", StandardCharsets.UTF_8));
        StreamingResponseBody body = out -> analyticsService.streamAnalyticsCsv(principal.getName(), out);
        return ResponseEntity.ok().headers(headers).body(body);
    }
}
