package ru.aasmc.tracing.collector.domain.attribute;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.ArrayValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.BoolValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.BytesValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.DoubleValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.EmptyValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.IntValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.KeyValueListValue;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue.StringValue;

class IndexedValuesTest {

    private static final int MAX_LENGTH = 256;

    @Test
    @DisplayName("у каждого скаляра одна каноническая форма")
    void given_scalars_when_indexed_then_canonicalForms() {
        assertThat(IndexedValues.of(new StringValue("as-777"), MAX_LENGTH)).containsExactly("as-777");
        assertThat(IndexedValues.of(new BoolValue(true), MAX_LENGTH)).containsExactly("true");
        assertThat(IndexedValues.of(new BoolValue(false), MAX_LENGTH)).containsExactly("false");
        assertThat(IndexedValues.of(new IntValue(-9_007_199_254_740_993L), MAX_LENGTH))
                .containsExactly("-9007199254740993");
        assertThat(IndexedValues.of(new DoubleValue(3), MAX_LENGTH)).containsExactly("3.0");
        assertThat(IndexedValues.of(new DoubleValue(0.1), MAX_LENGTH)).containsExactly("0.1");
    }

    @Test
    @DisplayName("массив даёт формы своих скалярных элементов по порядку; вложенные массивы и карты пропускаются")
    void given_array_when_indexed_then_scalarElementsOneLevel() {
        ArrayValue array = new ArrayValue(List.of(
                new StringValue("a"),
                new IntValue(2),
                new ArrayValue(List.of(new StringValue("nested"))),
                new KeyValueListValue(attributes().put("k", "v").build()),
                new BoolValue(true)));

        assertThat(IndexedValues.of(array, MAX_LENGTH)).containsExactly("a", "2", "true");
    }

    @Test
    @DisplayName("карты, байты и пустые значения не индексируются")
    void given_mapOrBytes_when_indexed_then_nothing() {
        assertThat(IndexedValues.of(
                        new KeyValueListValue(attributes().put("k", "v").build()), MAX_LENGTH))
                .isEmpty();
        assertThat(IndexedValues.of(new BytesValue(new byte[] {1}), MAX_LENGTH)).isEmpty();
        assertThat(IndexedValues.of(new EmptyValue(), MAX_LENGTH)).isEmpty();
        assertThat(IndexedValues.of(new ArrayValue(List.of(new EmptyValue(), new IntValue(1))), MAX_LENGTH))
                .containsExactly("1");
    }

    @Test
    @DisplayName("длина считает символы, поэтому символ вне базовой плоскости считается один раз")
    void given_supplementaryCharacters_when_indexed_then_countedAsCharacters() {
        String threeEmoji = "\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00";

        assertThat(IndexedValues.of(new StringValue(threeEmoji), 3)).containsExactly(threeEmoji);
        assertThat(IndexedValues.of(new StringValue(threeEmoji), 2)).isEmpty();
    }

    @Test
    @DisplayName("форма длиннее предела отбрасывается; ровно предельная длина сохраняется")
    void given_longForms_when_indexed_then_tooLongDropped() {
        assertThat(IndexedValues.of(new StringValue("abcd"), 3)).isEmpty();
        assertThat(IndexedValues.of(new StringValue("abc"), 3)).containsExactly("abc");
        assertThat(IndexedValues.of(new ArrayValue(List.of(new StringValue("abcd"), new IntValue(123))), 3))
                .containsExactly("123");
    }

    @Test
    @DisplayName("слишком длинные формы считаются отдельно: ровно предельная длина и непоисковые значения не считаются")
    void given_longForms_when_tooLongCounted_then_onlyOverLimitCounted() {
        assertThat(IndexedValues.tooLong(new StringValue("abcd"), 3)).isEqualTo(1);
        assertThat(IndexedValues.tooLong(new StringValue("abc"), 3)).isZero();
        assertThat(IndexedValues.tooLong(
                        new ArrayValue(List.of(new StringValue("abcd"), new IntValue(123), new IntValue(1234))), 3))
                .isEqualTo(2);
        assertThat(IndexedValues.tooLong(new BytesValue(new byte[] {1, 2, 3, 4}), 3))
                .isZero();
    }
}
