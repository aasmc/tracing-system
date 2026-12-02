package ru.aasmc.tracing.collector.domain;

import java.io.Serial;

/**
 * Выбрасывается, когда доменный объект был бы создан в недопустимом состоянии. Наследует
 * {@link IllegalArgumentException}, потому что каждый такой случай — это недопустимый аргумент. Отсутствующий
 * ({@code null}) аргумент — это ошибка программирования, которая выбрасывает {@link NullPointerException}.
 */
public final class DomainViolationException extends IllegalArgumentException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final ViolationCode code;

    public DomainViolationException(ViolationCode code, String message) {
        super(code + ": " + message);
        this.code = code;
    }

    /** Выбрасывает нарушение с {@code code} и {@code message}, если условие {@code condition} не выполняется. */
    public static void require(boolean condition, ViolationCode code, String message) {
        if (!condition) {
            throw new DomainViolationException(code, message);
        }
    }

    public ViolationCode code() {
        return code;
    }
}
