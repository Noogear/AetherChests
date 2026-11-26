package com.aetherchests.configlib;

/**
 * Thrown by {@link ValueCodec} implementations when a YAML node cannot be decoded cleanly.
 */
public final class ConfigDecodeException extends RuntimeException {

    public ConfigDecodeException(String message) {
        super(message);
    }

    public ConfigDecodeException(String message, Throwable cause) {
        super(message, cause);
    }
}
