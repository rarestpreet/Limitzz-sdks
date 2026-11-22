package dev.limitzz.client;

/** What check() answers when Limitzz cannot be reached in time (or the plan quota is used up). */
public enum FailMode {
    /** Let the request through (default): a limiter outage must not take your API down. */
    OPEN,
    /** Refuse the request. */
    CLOSED
}
