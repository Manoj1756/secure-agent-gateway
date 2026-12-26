package com.manoj.agentgateway.audit;

/**
 * Thrown only in strict mode ({@code gateway.audit.kafka.fail-on-error=true})
 * when an audit event cannot be published. In the default mode publish
 * failures are logged and swallowed so auditing never breaks tool calls.
 */
public class AuditPublishException extends RuntimeException {

    public AuditPublishException(String message, Throwable cause) {
        super(message, cause);
    }
}
