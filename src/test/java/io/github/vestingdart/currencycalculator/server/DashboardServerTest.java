package io.github.vestingdart.currencycalculator.server;

import io.github.vestingdart.currencycalculator.market.MarketDataService;
import io.github.vestingdart.currencycalculator.market.ProviderChains;
import io.github.vestingdart.currencycalculator.market.RefreshSettings;
import io.github.vestingdart.currencycalculator.provider.demo.DemoProvider;
import io.github.vestingdart.currencycalculator.testutil.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.util.List;

import static io.github.vestingdart.currencycalculator.server.TestServer.CATALOG;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Starting the server: ports, the dashboard URL. */
class DashboardServerTest {

    private final MutableClock clock = MutableClock.atNoon();
    private final MarketDataService market = new MarketDataService(CATALOG, List.of(new DemoProvider(clock)),
            ProviderChains.only(DemoProvider.ID), RefreshSettings.defaults(), clock);

    @AfterEach
    void closeMarket() {
        market.close();
    }

    private static DashboardServer.Settings settings(int port, int portTries) {
        return new DashboardServer.Settings("127.0.0.1", port, portTries, "test", "demo", "EUR");
    }

    @Test
    void theDashboardUrlNamesLocalhost() throws IOException {
        try (DashboardServer server = DashboardServer.start(market, settings(0, 1))) {
            assertThat(server.port()).isPositive();
            assertThat(server.url()).isEqualTo(URI.create("http://localhost:" + server.port() + "/"));
            assertThat(server.liveClients()).isZero();
        }
    }

    @Test
    void aBusyPortGivesAMessageForPeople() throws IOException {
        try (ServerSocket busy = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            int port = busy.getLocalPort();

            assertThatThrownBy(() -> DashboardServer.start(market, settings(port, 1)))
                    .isInstanceOf(BindException.class)
                    .hasMessage("Port " + port + " is already in use. Use --port to pick another one.");
        }
    }

    @Test
    void namesTheWholeRangeWhenEveryTriedPortIsBusy() throws IOException {
        try (ServerSocket first = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            int port = first.getLocalPort();
            assumeTrue(port < 65535, "the next port must exist");
            try (ServerSocket second = occupy(port + 1)) {
                assertThatThrownBy(() -> DashboardServer.start(market, settings(port, 2)))
                        .isInstanceOf(BindException.class)
                        .hasMessage("Port " + port + "-" + (port + 1) + " is already in use. Use --port to pick another one.");
            }
        }
    }

    /** Takes the port, or returns {@code null} if another program has it already - busy either way. */
    private static ServerSocket occupy(int port) {
        try {
            return new ServerSocket(port, 50, InetAddress.getLoopbackAddress());
        } catch (IOException e) {
            return null;
        }
    }
}
