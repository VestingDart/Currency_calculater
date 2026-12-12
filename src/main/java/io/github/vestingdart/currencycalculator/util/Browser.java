package io.github.vestingdart.currencycalculator.util;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Locale;

/** Opens a URL in the default web browser, if this computer has one. */
public final class Browser {

    private static final System.Logger LOG = System.getLogger(Browser.class.getName());

    private Browser() {
    }

    /** @return {@code true} if a browser was (probably) started */
    public static boolean open(URI url) {
        try {
            if (!GraphicsEnvironment.isHeadless() && Desktop.isDesktopSupported()
                    && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(url);
                return true;
            }
        } catch (IOException | RuntimeException | LinkageError e) {
            LOG.log(System.Logger.Level.DEBUG, "Desktop browse failed: {0}", e.toString());
        }
        return openWithCommand(url);
    }

    private static boolean openWithCommand(URI url) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        List<String> command;
        if (os.contains("win")) {
            command = List.of("rundll32", "url.dll,FileProtocolHandler", url.toString());
        } else if (os.contains("mac")) {
            command = List.of("open", url.toString());
        } else if (System.getenv("DISPLAY") != null || System.getenv("WAYLAND_DISPLAY") != null) {
            command = List.of("xdg-open", url.toString());
        } else {
            return false; // a server without a screen
        }
        try {
            new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            return true;
        } catch (IOException e) {
            LOG.log(System.Logger.Level.DEBUG, "Could not start {0}: {1}", command.getFirst(), e.toString());
            return false;
        }
    }
}
