# Architecture Decision Records

This directory records durable architectural decisions and the reasoning behind them. ADRs describe intended system behavior rather than implementation status.

## Status vocabulary

- **Proposed** — the direction is under review. It may guide prototypes, but implementation choices remain open.
- **Accepted** — the project has committed to the direction. Follow-on ADRs may refine it without contradicting its invariant.

An ADR may explicitly list open choices. Those choices are not decisions merely because they appear in an Accepted record.

## Index

| ADR | Status | Decision |
| --- | --- | --- |
| [0001](0001-module-and-deployment-boundaries.md) | Proposed | Separate transport, routing, consensus, storage, and administration concerns; expose public APIs through gRPC. |
| [0002](0002-range-sharding-and-descriptor-epochs.md) | Accepted | Partition each namespace into ranges with independent Raft groups, per-range descriptor generations, and a global routing epoch. |
| [0003](0003-raft-library-selection.md) | Proposed | Select a Raft library behind a narrow adapter after evaluating correctness, lifecycle, and persistence fit. |
| [0004](0004-rocksdb-layout-and-durability.md) | Accepted | Use RocksDB for local persistent state with explicit separation of replicated data and consensus metadata. |
| [0005](0005-read-consistency-contract.md) | Proposed | Make read consistency explicit in the client API rather than implicit in replica selection. |
| [0006](0006-transaction-scope.md) | Proposed | Start with single-range atomicity and define cross-range transactions as a separately committed protocol. |

## Conventions

- New ADRs use the next zero-padded number and a descriptive kebab-case filename.
- Do not rewrite an Accepted decision to hide history. Supersede it with a new ADR when its direction changes.
- API fields and wire formats referenced here are design contracts until an implementation release declares them stable.
