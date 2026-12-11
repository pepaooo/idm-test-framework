package com.idm.test.engine.result;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Secret values of a run")
class SecretValuesTest {

    @Test
    @DisplayName("A value shorter than four characters is not masked")
    void testShortValueIgnored() {
        SecretValues values = new SecretValues();
        values.add("abc");
        values.add(null);
        assertThat(values.values()).isEmpty();
        assertThat(values.mask("abc abc")).isEqualTo("abc abc");
    }

    @Test
    @DisplayName("The longest value is replaced first, so one that contains another goes whole")
    void testLongestFirst() {
        SecretValues values = new SecretValues();
        values.add("Pass");
        values.add("Pass-Word-12");
        assertThat(values.values()).containsExactly("Pass-Word-12", "Pass");
        assertThat(values.mask("x Pass-Word-12 y Pass")).isEqualTo("x **** y ****");
        assertThat(values.mask(null)).isNull();
    }

    @Test
    @DisplayName("Values added from several threads are all kept")
    void testConcurrentAdds() throws Exception {
        SecretValues values = new SecretValues();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<String> added = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            String value = "secret-value-" + i;
            added.add(value);
            pool.submit(() -> values.add(value));
        }
        pool.shutdown();
        assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        assertThat(values.values()).containsExactlyInAnyOrderElementsOf(added);
    }

    @Test
    @DisplayName("A secret with a quote or backslash is masked in JSON text too, where it appears escaped (ITF-78 review)")
    void testJsonEscapedSecretMasked() {
        SecretValues values = new SecretValues();
        values.add("Ab3\"x\\yz");

        String json = "{\"password\":\"Ab3\\\"x\\\\yz\"}";

        assertThat(values.mask(json)).doesNotContain("Ab3").isEqualTo("{\"password\":\"****\"}");
        assertThat(values.mask("raw Ab3\"x\\yz")).isEqualTo("raw ****");
    }
}
