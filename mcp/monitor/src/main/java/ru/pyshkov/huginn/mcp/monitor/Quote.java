package ru.pyshkov.huginn.mcp.monitor;

import java.time.Instant;

/** Один замер котировки. */
public record Quote(
        String pair,
        String last,
        String volume24h,
        int trades24h,
        Instant retrievedAt,
        String source
) {
}
