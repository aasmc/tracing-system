package ru.aasmc.tracing.starter;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Annotated beans that mirror the Identity Provider login services, one per way of declaring attributes. The types
 * are public so CGLIB can subclass them when the context uses a class loader of its own.
 */
public final class IdpServiceFixture {

    private IdpServiceFixture() {}

    public enum Factor {
        PASSWORD,
        SMS
    }

    public record FirstFactorResult(String userId, String sessionId) {}

    public record SecondFactorResult(String userId, Factor factor, String authorizationCode) {}

    /** Value types the interceptor maps to typed span attributes. */
    public record TypedValues(
            String text,
            Factor factor,
            boolean flag,
            int smallNumber,
            long bigNumber,
            float smallFraction,
            double fraction,
            List<String> other) {}

    /** The single-annotation form. */
    public static class FirstFactorService {

        @TraceAttribute(key = "user_id", value = "#result.userId")
        public FirstFactorResult authenticate(String clientId) {
            return new FirstFactorResult("u-42", "as-777");
        }
    }

    /** The container form. */
    public static class SecondFactorService {

        @TraceAttributes({
            @TraceAttribute(key = "user_id", value = "userId"),
            @TraceAttribute(key = "auth.factor", value = "factor"),
            @TraceAttribute(key = "idp.auth_session_id", value = "#sessionId"),
            @TraceAttribute(key = "oauth.authorization_code", value = "authorizationCode"),
            @TraceAttribute(key = "otp.attempt", value = "#attempt", searchable = false)
        })
        public SecondFactorResult verify(String sessionId, String otp, int attempt) {
            return new SecondFactorResult("u-42", Factor.SMS, "c0de");
        }
    }

    /** The repeated form, equivalent to {@link SecondFactorService}. */
    public static class RepeatedSecondFactorService {

        @TraceAttribute(key = "user_id", value = "userId")
        @TraceAttribute(key = "auth.factor", value = "factor")
        @TraceAttribute(key = "idp.auth_session_id", value = "#sessionId")
        @TraceAttribute(key = "oauth.authorization_code", value = "authorizationCode")
        @TraceAttribute(key = "otp.attempt", value = "#attempt", searchable = false)
        public SecondFactorResult verify(String sessionId, String otp, int attempt) {
            return new SecondFactorResult("u-42", Factor.SMS, "c0de");
        }
    }

    /** Every way an expression can refer to arguments, the result, and the outcome of the method. */
    public static class TokenService {

        /** How often {@link #withUnparsableExpression()} ran. */
        int unparsableCalls;

        @TraceAttributes({
            @TraceAttribute(key = "by_name", value = "#clientId"),
            @TraceAttribute(key = "by_p", value = "#p1"),
            @TraceAttribute(key = "by_a", value = "#a0"),
            @TraceAttribute(key = "by_args", value = "#args[1]"),
            @TraceAttribute(key = "by_result", value = "#result"),
            @TraceAttribute(key = "by_root", value = "length()")
        })
        public String exchange(String clientId, String code) {
            return "token-" + code;
        }

        @TraceAttributes({
            @TraceAttribute(key = "client_id", value = "#clientId"),
            @TraceAttribute(key = "token", value = "#result"),
            @TraceAttribute(key = "token_length", value = "length()")
        })
        public String revoke(String clientId) {
            return null;
        }

        @TraceAttribute(key = "client_id", value = "#clientId")
        public void audit(String clientId) {}

        @TraceAttributes({
            @TraceAttribute(key = "broken", value = "userid"),
            @TraceAttribute(key = "user_id", value = "userId")
        })
        public FirstFactorResult withBrokenExpression() {
            return new FirstFactorResult("u-42", "as-777");
        }

        @TraceAttributes({
            @TraceAttribute(key = "unparsable", value = "#{broken"),
            @TraceAttribute(key = "user_id", value = "userId")
        })
        public FirstFactorResult withUnparsableExpression() {
            unparsableCalls++;
            return new FirstFactorResult("u-42", "as-777");
        }

        @TraceAttribute(key = "client_id", value = "#clientId")
        public String failing(String clientId) {
            throw new IllegalStateException("token endpoint unavailable");
        }

        @TraceAttributes({
            @TraceAttribute(key = "text", value = "text"),
            @TraceAttribute(key = "factor", value = "factor"),
            @TraceAttribute(key = "flag", value = "flag"),
            @TraceAttribute(key = "small_number", value = "smallNumber"),
            @TraceAttribute(key = "big_number", value = "bigNumber"),
            @TraceAttribute(key = "small_fraction", value = "smallFraction"),
            @TraceAttribute(key = "fraction", value = "fraction"),
            @TraceAttribute(key = "other", value = "other")
        })
        public TypedValues typed() {
            return new TypedValues("v", Factor.SMS, true, 7, Long.MAX_VALUE, 0.5f, 2.5, List.of("a", "b"));
        }
    }

    /** Annotations declared on the interface only. */
    public interface SessionLookup {

        @TraceAttribute(key = "idp.auth_session_id", value = "#sessionId")
        @TraceAttribute(key = "user_id", value = "userId")
        FirstFactorResult find(String sessionId);
    }

    public static class SessionLookupService implements SessionLookup {

        @Override
        public FirstFactorResult find(String sessionId) {
            return new FirstFactorResult("u-42", sessionId);
        }
    }

    @Configuration(proxyBeanMethods = false)
    public static class Beans {

        @Bean
        FirstFactorService firstFactorService() {
            return new FirstFactorService();
        }

        @Bean
        SecondFactorService secondFactorService() {
            return new SecondFactorService();
        }

        @Bean
        RepeatedSecondFactorService repeatedSecondFactorService() {
            return new RepeatedSecondFactorService();
        }

        @Bean
        TokenService tokenService() {
            return new TokenService();
        }

        @Bean
        SessionLookup sessionLookup() {
            return new SessionLookupService();
        }
    }
}
