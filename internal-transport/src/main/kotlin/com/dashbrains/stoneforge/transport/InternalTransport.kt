package com.dashbrains.stoneforge.transport

/**
 * ADR 0001 module boundary marker: carries authenticated replica traffic and snapshots.
 * Its wire contract is distinct from the public client API. No behavior yet (T0001-01);
 * the bounded gRPC envelope and mTLS admission land in later A1/A2-bundle tasks.
 */
interface InternalTransport
