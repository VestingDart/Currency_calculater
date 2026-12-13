package io.github.vestingdart.currencycalculator.server;

import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Reads a Server-Sent Events response block by block. A background thread collects the lines, so a
 * test waits at most a few seconds for the next block and can never hang on a silent stream.
 */
final class EventStream implements AutoCloseable {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final HttpResponse<Stream<String>> response;
    /** Lines in the order they arrived; an empty {@code Optional} marks the end of the stream. */
    private final BlockingQueue<Optional<String>> lines = new LinkedBlockingQueue<>();
    private volatile boolean ended;

    EventStream(HttpResponse<Stream<String>> response) {
        this.response = response;
        Thread.ofVirtual().name("event-stream-reader").start(this::readLines);
    }

    private void readLines() {
        try {
            response.body().forEach(line -> lines.add(Optional.of(line)));
        } catch (UncheckedIOException e) {
            // closed by the test or by the server - either way the stream is over
        } finally {
            lines.add(Optional.empty());
        }
    }

    HttpResponse<Stream<String>> response() {
        return response;
    }

    /**
     * The next block of the stream as field name → value, e.g. {@code {event=snapshot, data={...}}}.
     * A comment line such as {@code : ping} is returned under the name {@code ":"}.
     *
     * @throws AssertionError if the stream ends or nothing arrives within 5 seconds
     */
    Map<String, String> next() {
        Map<String, String> block = new LinkedHashMap<>();
        while (true) {
            String line = nextLine().orElseThrow(() -> new AssertionError("The stream ended"
                    + (block.isEmpty() ? "" : " in the middle of the block " + block)));
            if (line.isEmpty()) {
                if (!block.isEmpty()) {
                    return block; // an empty line ends a block
                }
                continue;
            }
            if (line.startsWith(":")) {
                block.put(":", line.substring(1).trim());
                continue;
            }
            int colon = line.indexOf(':');
            String field = colon < 0 ? line : line.substring(0, colon);
            String value = colon < 0 ? "" : line.substring(colon + 1);
            if (value.startsWith(" ")) {
                value = value.substring(1); // "data: x" means "x"
            }
            block.merge(field, value, (first, second) -> first + "\n" + second);
        }
    }

    /** The next block that is the event {@code name}, skipping everything else (pings, other events). */
    Map<String, String> nextEvent(String name) {
        while (true) {
            Map<String, String> block = next();
            if (name.equals(block.get("event"))) {
                return block;
            }
        }
    }

    /** {@code true} if the server ends the stream within 5 seconds; lines until then are skipped. */
    boolean ends() {
        while (!ended) {
            try {
                Optional<String> line = lines.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
                if (line == null) {
                    return false;
                }
                if (line.isEmpty()) {
                    ended = true;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    private Optional<String> nextLine() {
        if (ended) {
            return Optional.empty();
        }
        try {
            Optional<String> line = lines.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            if (line == null) {
                throw new AssertionError("Nothing arrived on the stream within " + TIMEOUT.toSeconds() + " s");
            }
            ended = line.isEmpty();
            return line;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while reading the stream", e);
        }
    }

    /** Hangs up, as a browser does when the tab is closed. */
    @Override
    public void close() {
        response.body().close();
    }
}
