package com.explore.aigateway.core.invocation;

import java.util.Objects;

/**
 * One turn of a conversation.
 * <p>
 * {@code toString()} is overridden to leave the content out. A record's generated
 * {@code toString()} prints every component, and the first time someone logs a request object at
 * debug level the prompt text would land in the log pipeline. The privacy rule is "no payload in
 * logs, ever"; this makes the easy mistake impossible rather than merely discouraged.
 */
public record Message(MessageRole role, String content) {

    public Message {
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(content, "content");
    }

    @Override
    public String toString() {
        return "Message[role=" + role + ", content=<" + content.length() + " chars redacted>]";
    }
}
