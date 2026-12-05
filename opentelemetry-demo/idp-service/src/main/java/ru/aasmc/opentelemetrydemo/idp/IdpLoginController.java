package ru.aasmc.opentelemetrydemo.idp;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/demo/login")
public class IdpLoginController {

    private final IdpLoginService loginService;

    public IdpLoginController(IdpLoginService loginService) {
        this.loginService = loginService;
    }

    public record FirstFactorRequest(String clientId, String username, String password) {
        public FirstFactorRequest {
            clientId = required(clientId, "clientId");
            username = required(username, "username");
            password = required(password, "password");
        }
    }

    public record SecondFactorRequest(String sessionId, String otp, int attempt) {
        public SecondFactorRequest {
            sessionId = required(sessionId, "sessionId");
            otp = required(otp, "otp");
            if (attempt < 1) {
                throw new IllegalArgumentException("attempt must be positive");
            }
        }
    }

    public record TokenRequest(String clientId, String code) {
        public TokenRequest {
            clientId = required(clientId, "clientId");
            code = required(code, "code");
        }
    }

    @PostMapping("/first-factor")
    public ResponseEntity<IdpLoginService.FirstFactorResult> firstFactor(@RequestBody FirstFactorRequest request) {
        IdpLoginService.FirstFactorResult result =
                loginService.firstFactor(request.clientId(), request.username(), request.password());
        if (result.status() == IdpLoginService.FirstFactorStatus.INVALID_CREDENTIALS) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(result);
        }
        return ResponseEntity.ok(result);
    }

    @PostMapping("/second-factor")
    public ResponseEntity<IdpLoginService.SecondFactorResult> secondFactor(@RequestBody SecondFactorRequest request) {
        IdpLoginService.SecondFactorResult result =
                loginService.secondFactor(request.sessionId(), request.otp(), request.attempt());
        if (result.status() == IdpLoginService.SecondFactorStatus.INVALID_SESSION) {
            return ResponseEntity.badRequest().body(result);
        }
        if (result.status() == IdpLoginService.SecondFactorStatus.INVALID_OTP) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(result);
        }
        return ResponseEntity.ok(result);
    }

    @PostMapping("/token")
    public ResponseEntity<IdpLoginService.TokenResult> token(@RequestBody TokenRequest request) {
        IdpLoginService.TokenResult result = loginService.token(request.clientId(), request.code());
        if (result.status() == IdpLoginService.TokenStatus.INVALID_AUTHORIZATION_CODE) {
            return ResponseEntity.badRequest().body(result);
        }
        return ResponseEntity.ok(result);
    }

    @ExceptionHandler(DownstreamCallException.class)
    public ResponseEntity<ErrorResponse> downstreamFailure(DownstreamCallException exception) {
        HttpStatus status = exception.timeout() ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.BAD_GATEWAY;
        return ResponseEntity.status(status).body(new ErrorResponse("DOWNSTREAM_CALL_FAILED", exception.service()));
    }

    public record ErrorResponse(String code, String service) {}

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
