package run.halo.aifoundation.provider.opencode;

import java.util.Map;
import java.util.UUID;

/** Stable attribution and session headers for OpenCode requests. */
final class OpenCodeHeaders {

    static final String USER_AGENT = "halo-ai-foundation";
    static final String USER_AGENT_HEADER = "User-Agent";
    static final String SESSION_HEADER = "x-opencode-session";

    private OpenCodeHeaders() {}

    static Map<String, String> defaults() {
        return Map.of(USER_AGENT_HEADER, USER_AGENT);
    }

    static Map<String, String> language() {
        return Map.of(USER_AGENT_HEADER, USER_AGENT, SESSION_HEADER, newSessionId());
    }

    static String newSessionId() {
        return "ses_" + UUID.randomUUID().toString().replace("-", "");
    }
}
