package io.github.vestingdart.currencycalculator.config;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/** Name and version of the application, from {@code app.properties} (filled in by Maven). */
public final class AppInfo {

    public static final String NAME = "Currency Calculator";

    private static final String VERSION = loadVersion();

    private AppInfo() {
    }

    /** Version from the build, or {@code "dev"} when running from an IDE without a Maven build. */
    public static String version() {
        return VERSION;
    }

    private static String loadVersion() {
        Properties properties = new Properties();
        try (InputStream in = AppInfo.class.getResourceAsStream("/app.properties")) {
            if (in != null) {
                properties.load(in);
            }
        } catch (IOException ignored) {
            // fall through to "dev"
        }
        String version = properties.getProperty("app.version", "");
        return version.isBlank() || version.contains("${") ? "dev" : version.trim();
    }
}
