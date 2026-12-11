package com.bennoura.laya.cognition

/** Explicit bounds for durable canonical snapshots; limits fail closed before allocation or replacement. */
public data class CanonicalStoreFileConfig(
    public val maximumEntries: Int = 1_000_000,
    public val maximumStringBytes: Int = 16 * 1024 * 1024,
    public val maximumFileBytes: Long = 256L * 1024L * 1024L
) {
    init {
        require(maximumEntries > 0)
        require(maximumStringBytes > 0)
        require(maximumFileBytes >= maximumStringBytes.toLong())
    }
}
