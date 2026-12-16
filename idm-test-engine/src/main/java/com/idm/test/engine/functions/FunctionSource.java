package com.idm.test.engine.functions;

/**
 * One JavaScript file of the function library.
 *
 * @param name  the path under {@code functions/}, with {@code /} separators, for example {@code hr/ids.js}
 * @param bytes the file as stored, before any decoding
 */
public record FunctionSource(String name, byte[] bytes) {
}
