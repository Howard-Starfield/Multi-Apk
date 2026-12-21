package top.niunaijun.blackbox.core.system.am;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Services a clone may not start (local change, see UPSTREAM.md).
 *
 * Some apps start a service only to pre-start another process in case it is needed later. In a clone on
 * a phone with little memory that costs hundreds of MB, and Android kills the process within a minute
 * anyway. Skipping the service changes nothing else: the process still starts when the app really needs
 * it (opening a web page starts the web process).
 */
final class SkippedServices {
    /** 唱吧: pre-starts its web process (about 290 MB) right after its main screen appears. */
    private static final Set<String> NAMES = new HashSet<>(Arrays.asList(
            "com.changba.webview.web.PreloadWebProcessService"));

    private SkippedServices() {
    }

    static boolean contains(String serviceClass) {
        return serviceClass != null && NAMES.contains(serviceClass);
    }
}
