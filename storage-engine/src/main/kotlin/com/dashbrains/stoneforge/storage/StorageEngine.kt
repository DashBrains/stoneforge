package com.dashbrains.stoneforge.storage

/**
 * ADR 0001 module boundary marker: RocksDB-backed atomic writes, snapshots, and local
 * metadata namespaces. Has no network-facing API. No behavior yet (T0001-01); the
 * atomic apply boundary, namespace layout, and recovery procedure land in T0004-*.
 */
interface StorageEngine
