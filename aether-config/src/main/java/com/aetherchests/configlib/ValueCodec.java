package com.aetherchests.configlib;

/**
 * Typed decoder transforming a {@link ConfigValue} into a domain value.
 */
@FunctionalInterface
public interface ValueCodec<T> {

    T decode(ConfigValue value) throws ConfigDecodeException;
}
