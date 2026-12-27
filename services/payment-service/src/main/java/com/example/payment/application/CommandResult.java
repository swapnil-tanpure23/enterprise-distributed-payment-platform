package com.example.payment.application;

/**
 * The answer to an idempotent request.
 *
 * @param replayed whether this repeats the response of an earlier identical request
 */
public record CommandResult<T>(T body, int responseStatus, boolean replayed) {}
