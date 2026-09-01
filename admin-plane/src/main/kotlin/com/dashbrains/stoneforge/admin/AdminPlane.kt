package com.dashbrains.stoneforge.admin

/**
 * ADR 0001 module boundary marker: provides privileged cluster, node, range, and
 * maintenance operations through a separate gRPC service with its own authentication,
 * audit, and rate-limit policy. No behavior yet (T0001-01).
 */
interface AdminPlane
