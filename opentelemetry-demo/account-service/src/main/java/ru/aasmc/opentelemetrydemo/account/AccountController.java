package ru.aasmc.opentelemetrydemo.account;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/accounts")
public class AccountController {

    private final AccountService accountService;

    public AccountController(AccountService accountService) {
        this.accountService = accountService;
    }

    @PostMapping("/password-verifications")
    public AccountService.VerificationResult verifyPassword(
            @RequestBody AccountService.PasswordVerificationRequest request) {
        return accountService.verifyPassword(request);
    }

    @PostMapping("/otp-verifications")
    public AccountService.VerificationResult verifyOtp(@RequestBody AccountService.OtpVerificationRequest request) {
        return accountService.verifyOtp(request);
    }

    @ExceptionHandler(DownstreamCallException.class)
    public ResponseEntity<ErrorResponse> downstreamFailure(DownstreamCallException exception) {
        HttpStatus status = exception.timeout() ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.BAD_GATEWAY;
        return ResponseEntity.status(status).body(new ErrorResponse("DOWNSTREAM_CALL_FAILED", exception.service()));
    }

    public record ErrorResponse(String code, String service) {}
}
