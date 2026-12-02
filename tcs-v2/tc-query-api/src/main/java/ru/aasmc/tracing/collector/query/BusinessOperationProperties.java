package ru.aasmc.tracing.collector.query;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperationDefinition;
import ru.aasmc.tracing.collector.domain.operation.WalkLimits;

/**
 * Настройки бизнес-операций в {@code tcs.business-operations}: определения видов операций и границы обхода.
 * Связывание нормализует отсутствующие описание и список ключей в пустые значения, а проверки выполняют
 * доменные типы, поэтому недопустимая конфигурация роняет старт контекста с внятным сообщением, а не первый
 * запрос.
 *
 * @param maxTraces наибольшее число трейсов одной операции: значение, разделяемое очень многими трейсами,
 *     иначе подтянуло бы тысячи трейсов в один ответ
 * @param maxRounds наибольшее число раундов обхода в ширину; каждый раунд следует значениям, найденным в
 *     предыдущем
 * @param definitions определения видов операций с уникальными именами; отсутствующий список означает, что
 *     бизнес-операции не настроены
 */
@ConfigurationProperties("tcs.business-operations")
public record BusinessOperationProperties(int maxTraces, int maxRounds, List<Definition> definitions) {

    public BusinessOperationProperties {
        // границы проверяются тем же типом, что использует обход, чтобы сообщения об ошибках не расходились
        new WalkLimits(maxTraces, maxRounds);
        definitions = definitions == null ? List.of() : List.copyOf(definitions);
        Set<String> names = new HashSet<>();
        for (Definition definition : definitions) {
            if (!names.add(definition.name())) {
                throw new IllegalArgumentException(
                        "duplicate business operation definition name: " + definition.name());
            }
        }
    }

    /** Определение с именем {@code name}, если оно настроено. */
    public Optional<BusinessOperationDefinition> definition(String name) {
        return definitions.stream()
                .filter(definition -> definition.name().equals(name))
                .findFirst()
                .map(Definition::toDomain);
    }

    /** Все настроенные определения в доменном виде. */
    public List<BusinessOperationDefinition> operationDefinitions() {
        return definitions.stream().map(Definition::toDomain).toList();
    }

    /** Границы обхода для поиска трейсов одной операции. */
    public WalkLimits walkLimits() {
        return new WalkLimits(maxTraces, maxRounds);
    }

    /**
     * Сырая форма определения из конфигурации. Отсутствующие описание и ключи нормализуются в пустые значения,
     * а правила (непустое имя, хотя бы один непустой неповторяющийся ключ) проверяет доменная запись, поэтому
     * ошибка связывания несёт её сообщение.
     *
     * @param name уникальное имя, например {@code idp.login}
     * @param description текст для людей; отсутствующий означает пустую строку
     * @param keys ключи корреляции; первый — первичный
     */
    public record Definition(
            String name,
            @Nullable String description,
            @Nullable List<String> keys) {

        public Definition {
            description = description == null ? "" : description;
            keys = keys == null ? List.of() : List.copyOf(keys);
            // правила проверяет доменная запись; обращение к параметрам, а не к полям: поля записи
            // присваиваются только после тела компактного конструктора
            new BusinessOperationDefinition(name, description, keys);
        }

        /** Доменное определение; бросает нарушение, если сырая форма недопустима. */
        public BusinessOperationDefinition toDomain() {
            return new BusinessOperationDefinition(name, description, keys);
        }
    }
}
