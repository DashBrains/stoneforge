# Compatibility plan

> **Status: test strategy and design contract — not yet implemented.** Current source has no network protocol or persisted cluster format to test for compatibility.

Stoneforge compatibility is explicit across four independent dimensions: client gRPC API, peer replication protocol, durable data format, and backup manifest format. A version number alone is not sufficient. Each release declares minimum/maximum supported versions for each dimension, a wire-feature set, and whether a migration is reversible.

## Compatibility rules

| Dimension | During mixed version | Compatibility promise | Irreversible boundary |
| --- | --- | --- | --- |
| Client gRPC API | New servers accept the supported previous client API. | Additive fields/methods are optional; removed behavior requires a major deprecation path. | Removing an accepted semantic or auth requirement. |
| Peer protocol | Negotiate common version and use the cluster protocol floor. | Nodes cannot use a feature above the floor for durable consensus/replication messages. | Raising the committed peer-protocol floor. |
| Data format | Readers must understand existing files before writers emit a newer format. | New format is opt-in after all relevant nodes are upgraded. | Compaction/write emits a format older binaries cannot read. |
| Backup manifest | Restore tooling supports declared retained manifest versions. | Manifest includes version and checksums; unknown required fields fail closed. | Deleting the last toolchain able to restore retained backups. |
| Metadata schema | Migrations are additive/dual-read until all voters are compatible. | Metadata snapshots carry schema version and migration state. | Removing old schema interpretation after floor bump. |

## Upgrade phases

1. **Prepare:** release supports both old and new wire/schema formats without writing new-only durable state.
2. **Mixed:** roll nodes while the metadata protocol floor stays at the old level. New features are disabled or operate in compatible mode.
3. **Finalize:** after all required nodes and recovery tooling are compatible, commit a metadata feature/floor transition through the normal quorum path.
4. **Retire:** only after retention windows and restore tests permit it may support for older formats be removed.

The finalization transition is an auditable, explicit operation and cannot be implied by the last node restart. It is blocked if any registered node, required client compatibility window, or retained backup needs the prior interpretation.

## Test matrix

For every supported release pair N/N+1, test old client→new server, new client→old server where declared, old/new peer combinations, rolling upgrades across a three-voter metadata quorum and RF=3 ranges, backup created on N restored by N+1, and rollback before finalization. For every irreversible floor change, test that an older binary is rejected clearly instead of attempting an unsafe start.

Maintain golden fixtures for metadata snapshots, range data, and backup manifests for each supported format. Fixtures include invalid/truncated variants to verify fail-closed parsing. Fuzz protobuf/gRPC decoding and manifest decoding with size limits, unknown fields, reordered fields, and malicious lengths; parser compatibility must not weaken transport authentication or resource bounds.

## Embedded versus standalone

Local embedded storage has its own versioned export/import or backup boundary and is not repurposed as distributed consensus state. Migration from local embedded to a cluster is tested as export/import into clean ranges followed by checksum and application-level read verification.

An embedded distributed node uses the same live storage, peer protocol, snapshot, and feature-floor compatibility rules as a standalone node. Compatibility testing includes switching packaging through a controlled stop/restart while preserving node identity and data directory, plus mixed standalone/embedded rolling upgrades. The embedded API's language-level binary/source compatibility is versioned separately from the gRPC contract.

See the operational [Upgrade and rollback](../operations/upgrade-and-rollback.md) procedure and [Correctness matrix](correctness-matrix.md) release gates.
