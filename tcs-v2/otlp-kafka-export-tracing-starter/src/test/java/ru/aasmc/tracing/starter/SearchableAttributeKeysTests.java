package ru.aasmc.tracing.starter;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SearchableAttributeKeysTests {

    @Test
    @DisplayName("initial keys are searchable, other keys are not")
    void given_initialKeys_when_queried_then_onlyThoseContained() {
        SearchableAttributeKeys keys = new SearchableAttributeKeys(List.of("user_id", "idp.auth_session_id"));

        assertThat(keys.contains("user_id")).isTrue();
        assertThat(keys.contains("idp.auth_session_id")).isTrue();
        assertThat(keys.contains("otp.attempt")).isFalse();
    }

    @Test
    @DisplayName("added keys become searchable; adding a key twice is harmless")
    void given_noKeys_when_keyAddedTwice_then_contained() {
        SearchableAttributeKeys keys = new SearchableAttributeKeys(List.of());

        keys.add("client_id");
        keys.add("client_id");

        assertThat(keys.contains("client_id")).isTrue();
    }

    @Test
    @DisplayName("keys added from many threads at once are all kept")
    void given_concurrentAdds_when_allFinished_then_everyKeyContained() {
        SearchableAttributeKeys keys = new SearchableAttributeKeys(List.of());
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            CompletableFuture.allOf(IntStream.range(0, 1_000)
                            .mapToObj(i -> CompletableFuture.runAsync(() -> keys.add("key-" + i), pool))
                            .toArray(CompletableFuture[]::new))
                    .join();
        }

        assertThat(IntStream.range(0, 1_000)).allMatch(i -> keys.contains("key-" + i));
    }
}
