package ru.aasmc.tracing.collector.query;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Обзор трейса в ответах API: корень, временные границы, счётчики и сервисы.
 *
 * <p>Корень — начавшийся раньше всех спан без родителя. Трейс может быть неполным: корневой фрагмент ещё не
 * пришёл или уже удалён по сроку хранения; тогда корнем считается самый ранний из пришедших спанов, а
 * {@code rootSpanFound} равно {@code false}, чтобы клиент мог показать «частичный трейс».
 *
 * @param traceId трейс, 32 шестнадцатеричных символа в нижнем регистре
 * @param rootServiceName сервис корневого спана
 * @param rootSpanName имя корневого спана
 * @param rootSpanFound является ли корень спаном без родителя
 * @param start самое раннее начало спана
 * @param duration от самого раннего начала до самого позднего окончания спанов
 * @param spanCount число спанов
 * @param errorCount число спанов со статусом {@code ERROR}
 * @param serviceNames сервисы всех спанов, отсортированные, неизменяемая копия
 * @param important читается ли трейс из долговременного хранилища
 * @param expiresAt срок важного трейса или {@code null} для ordinary
 * @param matchedRules идентификаторы и исторические имена совпавших правил; пусто для ordinary
 */
public record TraceSummaryView(
        String traceId,
        String rootServiceName,
        String rootSpanName,
        boolean rootSpanFound,
        Instant start,
        Duration duration,
        int spanCount,
        int errorCount,
        List<String> serviceNames,
        boolean important,
        @Nullable Instant expiresAt,
        List<MatchedRuleView> matchedRules) {

    public TraceSummaryView {
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(rootServiceName, "rootServiceName");
        Objects.requireNonNull(rootSpanName, "rootSpanName");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(duration, "duration");
        serviceNames = List.copyOf(serviceNames);
        matchedRules = List.copyOf(matchedRules);
    }
}
