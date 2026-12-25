package com.lp.nunu.host;

/**
 * Bridges Mimi.nni's exact Mimi_host_call return format:
 *   "MIMI_HOST_DISPATCH:<operation>\n<payload>"
 * directly into a registered NunuHost without modifying Mimi.nni.
 */
public final class MimiBridge {
    public static final String DISPATCH_PREFIX = "MIMI_HOST_DISPATCH:";
    public static final String REQUIRED_PREFIX = "MIMI_HOST_REQUIRED:";

    private final NunuHost host;

    public MimiBridge(NunuHost host) {
        if (host == null) throw new IllegalArgumentException("host is null");
        this.host = host;
    }

    public NunuHost getHost() {
        return host;
    }

    /** Returns true when a Mimi_host_call return value is a host dispatch envelope. */
    public static boolean isDispatchEnvelope(String value) {
        return value != null && value.startsWith(DISPATCH_PREFIX);
    }

    /** Parses and dispatches a Mimi_host_call envelope, or returns the original value unchanged. */
    public String routeIfEnvelope(String mimiResult) {
        if (mimiResult == null) return "MIMI_ERROR:NULL_RESULT";
        if (mimiResult.startsWith(REQUIRED_PREFIX)) return mimiResult;
        if (!mimiResult.startsWith(DISPATCH_PREFIX)) return mimiResult;

        String body = mimiResult.substring(DISPATCH_PREFIX.length());
        int nl = body.indexOf('\n');
        String operation;
        String payload;
        if (nl < 0) {
            operation = body.trim();
            payload = "";
        } else {
            operation = body.substring(0, nl).trim();
            payload = body.substring(nl + 1);
        }
        if (operation.isEmpty()) return "MIMI_ERROR:EMPTY_OPERATION";
        return host.dispatch(operation, payload);
    }

    /** Dispatches an operation and payload directly through the wrapped host. */
    public String call(String operation, String payload) {
        if (operation == null || operation.trim().isEmpty()) {
            return "MIMI_ERROR:EMPTY_OPERATION";
        }
        return host.dispatch(operation.trim(), payload == null ? "" : payload);
    }
}
