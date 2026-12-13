package io.github.vestingdart.currencycalculator.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class AppConfigTest {

    @ParameterizedTest
    @CsvSource({"8090, 8090", "' 9000 ', 9000", "0, 0", "65535, 65535"})
    void readsThePortFromThePortVariable(String text, int port) {
        assertThat(AppConfig.parsePort(text)).hasValue(port);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "70000", "65536", "-1", "abc", "80.5", "8080x"})
    void ignoresAPortVariableThatIsNoPort(String text) {
        // A typo in PORT used to stop every command - even --help - with a stack trace.
        assertThat(AppConfig.parsePort(text)).isEmpty();
    }

    @Test
    void defaultsAreSafe() {
        AppConfig defaults = AppConfig.defaults();

        assertThat(defaults.host()).isEqualTo("127.0.0.1"); // this computer only
        assertThat(defaults.demo()).isFalse();
        assertThat(defaults.openBrowser()).isTrue();
        assertThat(defaults.hotRefresh()).isEqualTo(Duration.ofSeconds(20));
        assertThat(defaults.disabledProviders()).isEmpty();
        assertThat(defaults.verbose()).isFalse();
        assumeTrue(System.getenv("PORT") == null, "PORT is set in this environment");
        assertThat(defaults.port()).isEqualTo(AppConfig.DEFAULT_PORT).isEqualTo(8080);
        assertThat(defaults.portExplicit()).isFalse();
    }

    @Test
    void withersChangeOneSettingOnly() {
        AppConfig defaults = AppConfig.defaults();

        AppConfig changed = defaults.withPort(9000).withDemo(true).withDisabledProviders(List.of("yahoo"));

        assertThat(changed.port()).isEqualTo(9000);
        assertThat(changed.portExplicit()).isTrue(); // chosen by the user: do not pick another one
        assertThat(changed.demo()).isTrue();
        assertThat(changed.disabledProviders()).containsExactly("yahoo");
        assertThat(changed.host()).isEqualTo(defaults.host());
        assertThat(changed.hotRefresh()).isEqualTo(defaults.hotRefresh());
        assertThat(changed.withColor(false).color()).isFalse();
        assertThat(changed.withVerbose(true).verbose()).isTrue();
    }

    @Test
    void refusesImpossiblePorts() {
        AppConfig defaults = AppConfig.defaults();

        assertThatThrownBy(() -> defaults.withPort(70000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Port must be between 0 and 65535");
        assertThatThrownBy(() -> defaults.withPort(-1)).isInstanceOf(IllegalArgumentException.class);
    }
}
