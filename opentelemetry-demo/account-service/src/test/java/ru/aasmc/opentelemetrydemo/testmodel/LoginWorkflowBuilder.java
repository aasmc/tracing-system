package ru.aasmc.opentelemetrydemo.testmodel;

import java.util.List;
import java.util.Map;

public final class LoginWorkflowBuilder {

    private final SyntheticUsers users;

    public LoginWorkflowBuilder(SyntheticUsers users) {
        this.users = users;
    }

    public LoginWorkflow existingScenario() {
        return workflow(users.existingScenario());
    }

    public LoginWorkflow workflow(int userIndex) {
        List<SyntheticUsers.SyntheticUser> available = users.users();
        return workflow(available.get(Math.floorMod(userIndex, available.size())));
    }

    private LoginWorkflow workflow(SyntheticUsers.SyntheticUser user) {
        return new LoginWorkflow("bookstore-web", user, 1);
    }

    public record LoginWorkflow(String clientId, SyntheticUsers.SyntheticUser user, int otpAttempt) {

        public Map<String, Object> firstFactorRequest() {
            return Map.of("clientId", clientId, "username", user.username(), "password", user.password());
        }

        public Map<String, Object> secondFactorRequest(String sessionId) {
            return Map.of("sessionId", sessionId, "otp", user.otp(), "attempt", otpAttempt);
        }

        public Map<String, Object> tokenRequest(String code) {
            return Map.of("clientId", clientId, "code", code);
        }
    }
}
