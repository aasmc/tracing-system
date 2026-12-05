package ru.aasmc.opentelemetrydemo.audit;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/audit")
public class AuditController {

    private final AuditService auditService;

    public AuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    @PostMapping("/login-events")
    public ResponseEntity<Void> loginEvent(@RequestBody AuditService.LoginEventRequest request) {
        auditService.recordLogin(request);
        return ResponseEntity.accepted().build();
    }

    @PostMapping("/token-events")
    public ResponseEntity<Void> tokenEvent(@RequestBody AuditService.TokenEventRequest request) {
        auditService.recordToken(request);
        return ResponseEntity.accepted().build();
    }
}
