package com.dashbrains.stoneforge.routing

/**
 * ADR 0001 module boundary marker: owns descriptor lookup, staleness handling, and
 * retry hints. Does not own user data. No behavior yet (T0001-01); the range
 * descriptor model and fencing rules land in T0002-*.
 */
interface RangeRouter
