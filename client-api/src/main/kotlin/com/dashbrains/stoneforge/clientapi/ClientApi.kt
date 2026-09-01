package com.dashbrains.stoneforge.clientapi

/**
 * ADR 0001 module boundary marker: validates gRPC requests, applies authentication
 * and admission policy, resolves a key to a range via routing, and maps domain
 * errors to the public contract. No behavior yet (T0001-01).
 */
interface ClientApi
