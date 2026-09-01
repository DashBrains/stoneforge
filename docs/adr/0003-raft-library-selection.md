# ADR 0003: Raft library selection

- **Status:** Accepted
- **Date:** 2026-08-29

## Context

Stoneforge is committed to one Raft group per range, but the project has not committed to a specific Raft implementation. The library choice determines the shape of the event loop, persistent state, snapshots, membership changes, backpressure, and failure recovery. A seemingly convenient API can be a poor fit if it hides durability boundaries or requires global coordination that conflicts with multi-Raft scheduling.

## Direction

Select a maintained JVM-compatible Raft library only after it passes a focused evaluation behind a small `ConsensusAdapter` interface. The adapter must allow the range replica to:

- submit commands and observe committed entries in per-range order;
- persist hard state and log entries before reporting them durable;
- save and restore snapshots with an application-defined checkpoint boundary;
- send and receive opaque protocol messages keyed by range/group identity;
- drive deterministic ticks and expose leadership/readiness state; and
- perform membership changes without bypassing the replicated state machine.

The range state machine, RocksDB layout, and internal wire contract must depend on this adapter, not on a library's types or serialized messages. Library-owned bytes may be stored in the Raft metadata namespace, but user-data encodings and public API semantics remain Stoneforge-owned.

## Evaluation gates

A candidate must demonstrate:

1. Correct restart behavior when crashes occur before and after every persistence acknowledgment.
2. Safe snapshot installation and log compaction with multiple concurrently active groups.
3. Bounded per-group memory and controllable outbound-message backpressure.
4. Support for required membership and leader-transfer operations, or a clear extension path.
5. Testability under deterministic clocks, message loss, duplication, reordering, and partitions.
6. A license, maintenance posture, and dependency footprint acceptable for the project.
7. PreVote or a documented equivalent that prevents avoidable term inflation and incumbent disruption when an isolated follower rejoins. CheckQuorum support is evaluated separately as a complementary leader self-demotion/readiness mechanism, not as a substitute for PreVote. The candidate must expose deterministic-tick behavior and enough state to test both mechanisms with leader readiness.

## Evaluation record

The [ADR 0003 Raft-library evaluation](../evaluations/0003-raft-library-evaluation.md) applies these gates to maintained JVM candidates and documents matched future conformance experiments. Its Go and Rust entries are comparative ecosystem research only: this ADR's accepted direction remains JVM-compatible, so a non-JVM implementation would first require a superseding language/runtime decision. The evaluation orders Apache Ratis first for a disposable POC, on architectural-fit grounds, with SOFAJRaft as a close second, but selects no production library or version and is not implementation or Gate-B evidence.

## Alternatives

- **Embed library APIs throughout the server:** rejected because it makes replacement and durable-format review unnecessarily expensive.
- **Write a Raft implementation now:** deferred; it creates substantial correctness and operational work without demonstrating a requirement unmet by candidates.
- **One process-wide Raft group:** rejected by the accepted multi-Raft range architecture.

## Consequences

- The first implementation includes adapter and fault-injection tests before broad client features.
- A library migration remains feasible, though persisted library-specific state may need a migration plan.
- The selected library becomes an implementation detail only to the extent its persisted state is isolated.

## Resolved directions

- Raft is the replication mechanism for each range.
- The Raft dependency is encapsulated by a Stoneforge-owned adapter.

## Open implementation choices

- The specific Raft library and version.
- Event-loop ownership, threading, batching, and message serialization format.
- Snapshot transfer chunking, encryption, compression, and rate limits.
- Whether and how CheckQuorum is enabled after its interaction with leader readiness, partitions, and any future lease-based optimization is tested.
