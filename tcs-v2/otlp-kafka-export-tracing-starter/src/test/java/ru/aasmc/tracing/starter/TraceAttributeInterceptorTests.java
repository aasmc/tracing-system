package ru.aasmc.tracing.starter;

import static io.opentelemetry.api.common.AttributeKey.booleanKey;
import static io.opentelemetry.api.common.AttributeKey.doubleKey;
import static io.opentelemetry.api.common.AttributeKey.longKey;
import static io.opentelemetry.api.common.AttributeKey.stringKey;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import ru.aasmc.tracing.starter.IdpServiceFixture.FirstFactorResult;
import ru.aasmc.tracing.starter.IdpServiceFixture.FirstFactorService;
import ru.aasmc.tracing.starter.IdpServiceFixture.RepeatedSecondFactorService;
import ru.aasmc.tracing.starter.IdpServiceFixture.SecondFactorService;
import ru.aasmc.tracing.starter.IdpServiceFixture.SessionLookup;
import ru.aasmc.tracing.starter.IdpServiceFixture.TokenService;

@ExtendWith(OutputCaptureExtension.class)
class TraceAttributeInterceptorTests {

    private static final ApplicationContextRunner CONTEXT = new ApplicationContextRunner()
            .withConfiguration(
                    AutoConfigurations.of(AopAutoConfiguration.class, OtlpKafkaTracingAutoConfiguration.class))
            .withPropertyValues("tcs.tracing.enabled=false")
            .withUserConfiguration(IdpServiceFixture.Beans.class);

    private final InMemorySpanExporter finishedSpans = InMemorySpanExporter.create();
    private final SdkTracerProvider tracerProvider = SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(finishedSpans))
            .build();
    private final Tracer tracer = tracerProvider.get("test");

    @AfterEach
    void closeTracer() {
        tracerProvider.close();
    }

    @Test
    @DisplayName("одна аннотация ставит атрибут из возвращаемого значения")
    void given_singleAnnotation_when_methodReturns_then_attributeFromResult() {
        CONTEXT.run(context -> {
            Attributes attributes = attributesSetDuring(
                    () -> context.getBean(FirstFactorService.class).authenticate("bookstore-web"));

            assertThat(attributes.get(stringKey("user_id"))).isEqualTo("u-42");
            assertThat(attributes.size()).isEqualTo(1);
        });
    }

    @Test
    @DisplayName("каждый вызов вычисляет выражения по своим аргументам и возвращаемому значению")
    void given_twoCallsWithDifferentValues_when_methodsReturn_then_eachSpanGetsItsOwnValues() {
        CONTEXT.run(context -> {
            SecondFactorService secondFactor = context.getBean(SecondFactorService.class);
            TokenService tokens = context.getBean(TokenService.class);

            Attributes firstVerify = attributesSetDuring(() -> secondFactor.verify("as-777", "123456", 1));
            Attributes secondVerify = attributesSetDuring(() -> secondFactor.verify("as-888", "654321", 2));
            Attributes firstExchange = attributesSetDuring(() -> tokens.exchange("bookstore-web", "c0de"));
            Attributes secondExchange = attributesSetDuring(() -> tokens.exchange("mobile-app", "c0de-2"));

            assertThat(firstVerify.get(stringKey("idp.auth_session_id"))).isEqualTo("as-777");
            assertThat(firstVerify.get(longKey("otp.attempt"))).isEqualTo(1L);
            assertThat(secondVerify.get(stringKey("idp.auth_session_id"))).isEqualTo("as-888");
            assertThat(secondVerify.get(longKey("otp.attempt"))).isEqualTo(2L);
            assertThat(firstExchange.get(stringKey("by_name"))).isEqualTo("bookstore-web");
            assertThat(firstExchange.get(stringKey("by_result"))).isEqualTo("token-c0de");
            assertThat(firstExchange.get(longKey("by_root"))).isEqualTo(10L);
            assertThat(secondExchange.get(stringKey("by_name"))).isEqualTo("mobile-app");
            assertThat(secondExchange.get(stringKey("by_result"))).isEqualTo("token-c0de-2");
            assertThat(secondExchange.get(longKey("by_root"))).isEqualTo(12L);
        });
    }

    @Test
    @DisplayName("контейнер и повторная форма ставят одни атрибуты из результата и аргументов")
    void given_containerAndRepeatedForms_when_methodsReturn_then_sameAttributes() {
        CONTEXT.run(context -> {
            Attributes container = attributesSetDuring(
                    () -> context.getBean(SecondFactorService.class).verify("as-777", "123456", 2));
            Attributes repeated = attributesSetDuring(
                    () -> context.getBean(RepeatedSecondFactorService.class).verify("as-777", "123456", 2));

            assertThat(container.get(stringKey("user_id"))).isEqualTo("u-42");
            assertThat(container.get(stringKey("auth.factor"))).isEqualTo("SMS");
            assertThat(container.get(stringKey("idp.auth_session_id"))).isEqualTo("as-777");
            assertThat(container.get(stringKey("oauth.authorization_code"))).isEqualTo("c0de");
            assertThat(container.get(longKey("otp.attempt"))).isEqualTo(2L);
            assertThat(container.size()).isEqualTo(5);
            assertThat(repeated.asMap()).isEqualTo(container.asMap());
        });
    }

    @Test
    @DisplayName("аргументы доступны по имени, по позиции как #p и #a и как #args; результат — как #result и корень")
    void given_everyKindOfReference_when_methodReturns_then_eachResolved() {
        CONTEXT.run(context -> {
            Attributes attributes = attributesSetDuring(
                    () -> context.getBean(TokenService.class).exchange("bookstore-web", "c0de"));

            assertThat(attributes.get(stringKey("by_name"))).isEqualTo("bookstore-web");
            assertThat(attributes.get(stringKey("by_p"))).isEqualTo("c0de");
            assertThat(attributes.get(stringKey("by_a"))).isEqualTo("bookstore-web");
            assertThat(attributes.get(stringKey("by_args"))).isEqualTo("c0de");
            assertThat(attributes.get(stringKey("by_result"))).isEqualTo("token-c0de");
            assertThat(attributes.get(longKey("by_root"))).isEqualTo(10L);
        });
    }

    @Test
    @DisplayName("с null- или void-результатом выражения аргументов работают, а выражения результата тихо пропускаются")
    void given_nullAndVoidResults_when_methodsReturn_then_argumentAttributesOnlyAndNoWarning(CapturedOutput output) {
        CONTEXT.run(context -> {
            TokenService tokens = context.getBean(TokenService.class);

            Attributes revoked = attributesSetDuring(() -> tokens.revoke("bookstore-web"));
            Attributes audited = attributesSetDuring(() -> tokens.audit("bookstore-web"));

            assertThat(revoked.asMap()).containsOnlyKeys(stringKey("client_id"));
            assertThat(revoked.get(stringKey("client_id"))).isEqualTo("bookstore-web");
            assertThat(audited.get(stringKey("client_id"))).isEqualTo("bookstore-web");
            assertThat(output.getAll().lines().filter(line -> line.contains("WARN")))
                    .noneMatch(line -> line.contains("token_length"));
        });
    }

    @Test
    @DisplayName("строки, перечисления, булевы и числа сохраняют тип; прочие значения становятся текстом")
    void given_valuesOfEveryType_when_methodReturns_then_typedAttributes() {
        CONTEXT.run(context -> {
            Attributes attributes = attributesSetDuring(
                    () -> context.getBean(TokenService.class).typed());

            assertThat(attributes.get(stringKey("text"))).isEqualTo("v");
            assertThat(attributes.get(stringKey("factor"))).isEqualTo("SMS");
            assertThat(attributes.get(booleanKey("flag"))).isTrue();
            assertThat(attributes.get(longKey("small_number"))).isEqualTo(7L);
            assertThat(attributes.get(longKey("big_number"))).isEqualTo(Long.MAX_VALUE);
            assertThat(attributes.get(doubleKey("small_fraction"))).isEqualTo(0.5);
            assertThat(attributes.get(doubleKey("fraction"))).isEqualTo(2.5);
            assertThat(attributes.get(stringKey("other"))).isEqualTo("[a, b]");
        });
    }

    @Test
    @DisplayName(
            "падающее выражение логируется с ключом, выражением и методом, а остальные атрибуты всё равно ставятся")
    void given_brokenExpression_when_methodReturns_then_warningAndOtherAttributesAndResult(CapturedOutput output) {
        CONTEXT.run(context -> {
            FirstFactorResult[] result = new FirstFactorResult[1];

            Attributes attributes = attributesSetDuring(
                    () -> result[0] = context.getBean(TokenService.class).withBrokenExpression());

            assertThat(result[0]).isEqualTo(new FirstFactorResult("u-42", "as-777"));
            assertThat(attributes.asMap()).containsOnlyKeys(stringKey("user_id"));
            assertThat(output.getAll().lines().filter(line -> line.contains("WARN")))
                    .anyMatch(line -> line.contains("broken")
                            && line.contains("userid")
                            && line.contains("withBrokenExpression"));
        });
    }

    @Test
    @DisplayName("непарсящееся выражение логируется один раз и пропускается; метод выполняется по разу на вызов")
    void given_unparsableExpression_when_calledTwice_then_skippedLoggedOnceAndResultReturned(CapturedOutput output) {
        CONTEXT.run(context -> {
            TokenService tokens = context.getBean(TokenService.class);

            Attributes first = attributesSetDuring(tokens::withUnparsableExpression);
            Attributes second = attributesSetDuring(tokens::withUnparsableExpression);

            assertThat(((TokenService) AopProxyUtils.getSingletonTarget(tokens)).unparsableCalls)
                    .isEqualTo(2);
            assertThat(first.asMap()).containsOnlyKeys(stringKey("user_id"));
            assertThat(second.asMap()).containsOnlyKeys(stringKey("user_id"));
            assertThat(output.getAll().lines().filter(line -> line.contains("WARN") && line.contains("unparsable")))
                    .hasSize(1);
        });
    }

    @Test
    @DisplayName("когда метод бросает исключение, атрибуты не ставятся, а исключение пробрасывается без изменений")
    void given_methodThrows_when_called_then_noAttributesAndSameException() {
        CONTEXT.run(context -> {
            TokenService tokens = context.getBean(TokenService.class);
            Runnable failingCall = () -> assertThatThrownBy(() -> tokens.failing("bookstore-web"))
                    .isExactlyInstanceOf(IllegalStateException.class)
                    .hasMessage("token endpoint unavailable");

            Attributes attributes = attributesSetDuring(failingCall);

            assertThat(attributes.isEmpty()).isTrue();
        });
    }

    @Test
    @DisplayName("ключи поисковых атрибутов регистрируются, ключи с searchable = false — нет")
    void given_searchableAndNonSearchableAttributes_when_methodReturns_then_onlySearchableKeysRegistered() {
        CONTEXT.run(context -> {
            SearchableAttributeKeys keys = context.getBean(SearchableAttributeKeys.class);

            attributesSetDuring(() -> context.getBean(SecondFactorService.class).verify("as-777", "123456", 2));

            assertThat(Stream.of("user_id", "auth.factor", "idp.auth_session_id", "oauth.authorization_code"))
                    .allMatch(keys::contains);
            assertThat(keys.contains("otp.attempt")).isFalse();
        });
    }

    static Stream<Arguments> proxyFlavours() {
        return Stream.of(
                Arguments.of("JDK proxy", CONTEXT.withPropertyValues("spring.aop.proxy-target-class=false")),
                Arguments.of("CGLIB proxy", CONTEXT.withPropertyValues("spring.aop.proxy-target-class=true")),
                Arguments.of(
                        "CGLIB proxy without AspectJ",
                        CONTEXT.withClassLoader(new FilteredClassLoader("org.aspectj"))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("proxyFlavours")
    @DisplayName("аннотации, объявленные на методе интерфейса, действуют на реализацию")
    void given_annotationsOnInterface_when_implementationCalled_then_attributesSet(
            String flavour, ApplicationContextRunner runner) {
        runner.run(context -> {
            SessionLookup lookup = context.getBean(SessionLookup.class);

            Attributes attributes = attributesSetDuring(() -> lookup.find("as-777"));

            assertThat(AopUtils.isAopProxy(lookup)).isTrue();
            assertThat(attributes.get(stringKey("idp.auth_session_id"))).isEqualTo("as-777");
            assertThat(attributes.get(stringKey("user_id"))).isEqualTo("u-42");
            assertThat(AopUtils.isJdkDynamicProxy(lookup)).isEqualTo(flavour.equals("JDK proxy"));
        });
    }

    @Test
    @DisplayName("падающий toString() значения не ломает метод и не мешает следующим атрибутам")
    void given_valueWhoseToStringThrows_when_methodReturns_then_resultReturnedAndLaterAttributeApplied() {
        CONTEXT.run(context -> {
            Object[] returned = new Object[1];
            Attributes attributes = attributesSetDuring(
                    () -> returned[0] = context.getBean(TokenService.class).explodeOnToString());

            assertThat(returned[0]).isInstanceOf(IdpServiceFixture.ExplodingToString.class);
            assertThat(attributes.get(stringKey("bad"))).isNull();
            assertThat(attributes.get(stringKey("good"))).isEqualTo("ok");
        });
    }

    private Attributes attributesSetDuring(Runnable call) {
        Span span = tracer.spanBuilder("request").startSpan();
        try {
            Context.current().with(span).wrap(call).run();
        } finally {
            span.end();
        }
        return finishedSpans.getFinishedSpanItems().getLast().getAttributes();
    }
}
