# Compatibility plan

> **Status: test strategy and design contract — not yet implemented.** Current source has no network protocol or persisted cluster format to test for compatibility.

Stoneforge compatibility is explicit across four independent dimensions: client gRPC API, peer replication protocol, durable data format, and backup manifest format. A version number alone is not sufficient. Each release declares minimum/maximum supported versions for each dimension, a wire-feature set, and whether a migration is reversible.

## Compatibility rules

| Dimension | During mixed version | Compatibility promise | Irreversible boundary |
| --- | --- | --- | --- |
| Client gRPC API | New servers accept the supported previous client API. | Additive fields/methods are optional; removed behavior requires a major deprecation path. | Removing a previously stabilized semantic or authorization requirement. |
| Peer protocol | Negotiate common version and use the cluster protocol floor. | Nodes cannot use a feature above the floor for durable consensus/replication messages. | Raising the committed peer-protocol floor. |
| Data format | Readers must understand existing files before writers emit a newer format. | New format is opt-in after all relevant nodes are upgraded. | Compaction/write emits a format older binaries cannot read. |
| Backup manifest | Restore tooling supports declared retained manifest versions. | Manifest includes version and checksums; unknown required fields fail closed. | Deleting the last toolchain able to restore retained backups. |
| Metadata schema | Migrations are additive/dual-read until all voters are compatible. | Metadata snapshots carry schema version and migration state. | Removing old schema interpretation after floor bump. |

## Decision-package floors and rollback rules

The following is a planned compatibility map for selected design directions. It asserts no implemented format or completed compatibility result. Every future migration records its source/target versions, active protocol and schema floors, feature/profile/format identities, topology, rollback point, fixtures, traces, checksums, and restore outcome.

| Package / P0 IDs | Planned compatibility floor | Planned rollback rule |
| --- | --- | --- |
| BA-P0-01–12 | Genesis/enrollment token, cluster-CA reference, directory binding, and recovery records are additive and floor-gated; recovery tooling retains decoders for retained metadata backups. | Before a token/record floor, roll back using the prior compatible schema. After it, old participants fail closed; recovery retains compatible tooling and keeps restore-epoch fencing. |
| AR-P0-01–12 | Credential claims, policy bundle/revision, audit schema, and retained replay binding remain dual-readable until all eligible participants understand them. | Do not downgrade into a binary that would reinterpret a principal/resource/policy binding; rotate issuer keys with overlap while canonical subject identity remains stable. |
| RLP-P0-01–13 | Ledger, floor/tombstone, GC, and limit-profile records carry versions; the effective limit is the lowest safe decoder/persister/recovery capability among eligible participants and the committed profile. | Roll back before finalizing an irreversible ledger/profile floor; never lower a profile or remove a decoder in a way that makes retained snapshots or committed entries unreadable. |
| STM-P0-01–08 | Evidence metadata evolves additively with explicit presence/kind; no old client may infer wall-clock value age from missing, zero, or unknown metadata. | A new value-age model is a distinct evidence kind; it cannot silently redefine local replication-evidence semantics during downgrade or rollback. |
| P0-TR-01–08 | Phase roles, configuration identities, transition intent, allocator/audit records, restore epoch, and local fences require a common writer floor. | Roll back only uncommitted orchestration intent. Never roll back committed Raft membership; reject an older binary that cannot preserve directory/fence/epoch records. |
| P0-BK-01–10 | Backup operation, seal/pin, coordinator-fencing, manifest, and key-reference schemas are self-describing; all potential sealers must understand pins/fencing before activation. | Block downgrade after a sealed/complete record the target cannot preserve. Preflight then finish, retain, or abandon safely; if early release is unavailable, retain the full-duration barrier. |
| LOG-01–07 | No Raft-log backend/layout floor is selected. Any later candidate must supply a versioned format and recovery-tool floor before migration. | A later selection must define its own reversible point; before it, retain old format/tooling. After it, reject unsafe starts rather than attempt ambiguous recovery. |

## Upgrade phases

1. **Prepare:** release supports both old and new wire/schema formats without writing new-only durable state.
2. **Mixed:** roll nodes while the metadata protocol floor stays at the old level. New features are disabled or operate in compatible mode.
3. **Finalize:** after all required nodes and recovery tooling are compatible, commit a metadata feature/floor transition through the normal quorum path.
4. **Retire:** only after retention windows and restore tests permit it may support for older formats be removed.

The finalization transition is an auditable, explicit operation and cannot be implied by the last node restart. It is blocked if any registered node, required client compatibility window, or retained backup needs the prior interpretation.

## Test matrix

For every supported release pair N/N+1, plan old client→new server, new client→old server where declared, old/new peer combinations, rolling upgrades across a three-voter metadata quorum and RF=3 ranges, backup created on N restored by N+1, and rollback before finalization. When planned resource limits change, the planned mixed-version effective limit must never admit a command, entry, snapshot, or response an eligible old participant cannot safely process. For every irreversible floor change, plan a clear older-binary rejection rather than an unsafe start.

Maintain golden fixtures for metadata snapshots, range data, and backup manifests for each supported format. Fixtures include invalid/truncated variants to verify fail-closed parsing. Fuzz protobuf/gRPC decoding and manifest decoding with size limits, unknown fields, reordered fields, and malicious lengths; parser compatibility must not weaken transport authentication or resource bounds.

## Embedded versus standalone

Local embedded storage has its own versioned export/import or backup boundary and is not repurposed as distributed consensus state. Migration from local embedded to a cluster is tested as export/import into clean ranges followed by checksum and application-level read verification.

An embedded distributed node uses the same live storage, peer protocol, snapshot, and feature-floor compatibility rules as a standalone node. Compatibility testing includes switching packaging through a controlled stop/restart while preserving node identity and data directory, plus mixed standalone/embedded rolling upgrades. The embedded API's language-level binary/source compatibility is versioned separately from the gRPC contract.

See the operational [Upgrade and rollback](../operations/upgrade-and-rollback.md) procedure and [Correctness matrix](correctness-matrix.md) release gates.
