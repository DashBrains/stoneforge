# Kotlin/JVM implementation ecosystem evaluation

> **Status: Proposed evaluation with a selected first POC candidate — not yet executed.** The [POC stack recommendation](poc-stack-recommendation.md) selects Kotlin/JVM with Apache Ratis as the first disposable distributed spike, chosen for architectural fit with the required narrow-adapter boundary. This remains a documentation-only integration assessment, not an implementation result, production dependency approval, benchmark, or release claim. It uses the Stoneforge status vocabulary: **Current** statements are traceable to this repository; **Proposed** items are intended validation work; **Open** items are unresolved; and **Deferred** items are intentionally outside the initial distributed release.

## Purpose and evidence boundary

This evaluation identifies Kotlin/JVM implementation options and the evidence needed before a POC candidate can become a production commitment. SOFAJRaft is selected only as the first adapter spike, and gRPC Java/protobuf Java is the minimum-boilerplate POC RPC path. This document does **not** approve a production Raft library/version, executor model, physical log layout, native packaging approach, or telemetry vendor.

Unless stated otherwise, linked external sources are primary project, specification, or vendor documentation and were accessed **2026-09-01**. Source claims describe those projects, not Stoneforge behavior. In particular, a library feature is not evidence that Stoneforge's correctness, compatibility, operational, or security contract is implemented.

## Current repository baseline

| Item | Status | Evidence and implication |
| --- | --- | --- |
| Language/toolchain | **Current** | [`build.gradle.kts`](../../build.gradle.kts) sets Kotlin JVM **2.3.0** and a JDK **25** toolchain. Candidate builds, test agents, and packaging tests must run on JDK 25 rather than relying solely on a library's older minimum-JDK claim. |
| Local storage dependency | **Current** | The only non-test runtime dependency is [`org.rocksdb:rocksdbjni:10.2.1`](../../build.gradle.kts). It supports the current local prototype; it does not establish a distributed storage format or a support policy. |
| Executable behavior | **Current** | The repository is a local RocksDB `TransactionDB` experiment, not a networked or replicated store. See the [system overview](../architecture/00-system-overview.md#current-implementation-versus-target). |
| Distributed architecture | **Proposed** | The target is many independently replicated ranges, one Raft group per range, RocksDB local state, gRPC transports, and standalone plus embedded deployment. The binding constraints are [ADR 0003](../adr/0003-raft-library-selection.md), [ADR 0004](../adr/0004-rocksdb-layout-and-durability.md), and the [system overview](../architecture/00-system-overview.md). |
| Public/peer protocol | **Proposed** | The `.proto` files under [`docs/api`](../api/) are design artifacts and are not connected to the build or a stable wire API. |

The evaluation must preserve the distinction above. For example, `WriteOptions.setSync(true)` in the local experiment is local WAL durability, not Raft quorum acknowledgement; this is already an explicit architecture warning.

## Architecture-fit gates

A viable implementation composition must satisfy the following before a candidate can move beyond evaluation. These are elaborations of, not replacements for, ADR 0003's required `ConsensusAdapter` boundary and gates.

| Gate | Required evidence | Why it matters to Stoneforge |
| --- | --- | --- |
| Adapter ownership | The candidate can sit behind a Stoneforge-owned `ConsensusAdapter`; library objects and serialized protocol messages do not leak into range, client, or durable user-data contracts. | Raft choice and Raft-log format remain replaceable at a controlled boundary. |
| Multi-Raft execution | Many independently ticked groups can share a process with bounded memory, fair outbound dispatch, cancellation/shutdown, and observable per-group overload. | A node hosts many range replicas; a one-cluster/global-event-loop assumption is not sufficient. |
| Durability boundaries | The implementation exposes or permits correct ordering for Raft entries/hard state, committed apply, applied-index persistence, snapshot activation, and restart. | The accepted storage direction requires no externally visible state ahead of its durable recovery evidence. |
| Lifecycle and membership | Learner catch-up, joint consensus, removal, leader transfer where needed, snapshot install, PreVote/equivalent, and deterministic ticks are supported or have a reviewable extension path. | These are required for safe repair, reconfiguration, and the ADR 0003 election gate. |
| Backpressure and fairness | Ingress, per-range, per-peer, snapshot, storage, and executor work are bounded; overload is explicit; control traffic cannot be indefinitely delayed by a hot range. | The proposed transport and resource-limit designs prohibit hidden unbounded work and starvation. |
| Security composition | gRPC/TLS identity is available without weakening peer assignment, cluster-ID, restore-epoch, deadline, and protocol-floor checks. | mTLS is transport admission, not an authorization or Raft-fencing substitute. |
| Operability | Metrics, traces, structured error surfaces, thread ownership, recovery tooling, versioning, CVE response, and dependency/SBOM visibility are available. | A usable library API alone is insufficient for a distributed storage service. |
| JDK 25 and packaging | Build, runtime, test, and distribution work on the supported JDK/platform matrix, including JNI loading and TLS providers. | Native dependencies and generated code frequently fail outside an IDE classpath. |

A candidate that cannot demonstrate a gate is **disqualified for the proposed distributed milestone** unless a specific, bounded extension plan is documented and tested. This is an evaluation outcome, not a claim that any named candidate has failed.

## Storage: RocksDB JNI

### Fit and boundaries

**Current:** `rocksdbjni:10.2.1` is present. RocksDB's Java binding exposes the native RocksDB engine through JNI; the upstream [Java README](https://github.com/facebook/rocksdb/tree/main/java) documents native-library packaging/loading and source builds, while the upstream [LICENSE](https://github.com/facebook/rocksdb/blob/main/LICENSE.Apache) is Apache-2.0 (accessed 2026-09-01).

**Proposed:** retain RocksDB only as the node-local engine described by [ADR 0004](../adr/0004-rocksdb-layout-and-durability.md): logically isolate replicated data, Raft log/meta, range metadata, snapshots, and node-local metadata. A `TransactionDB` API choice in the prototype must not decide whether future replicated apply uses transactions, a `WriteBatch`, column families, or key prefixes.

| Assessment area | Evaluation finding | Required validation |
| --- | --- | --- |
| Native distribution | `rocksdbjni` is a JNI dependency, so the process requires a compatible native binary for every OS, CPU architecture, libc/runtime, and JDK deployment target. Treat dependency resolution success as insufficient proof of loadability. | Run startup/open/close/reopen tests for every supported JDK 25 image and native target; retain `ldd`/`otool` or platform equivalent, resolved artifact coordinates/checksums, and `RocksDB.loadLibrary()` diagnostics. |
| Durability | RocksDB documents [WAL behavior](https://github.com/facebook/rocksdb/wiki/Write-Ahead-Log-%28WAL%29), [transactions](https://github.com/facebook/rocksdb/wiki/Transactions), and [checkpoints](https://github.com/facebook/rocksdb/wiki/Checkpoints) (accessed 2026-09-01). None supplies Raft ordering or quorum semantics. | Inject process termination around log/hard-state sync, state-machine batch commit, applied-index persistence, checkpoint creation, and snapshot activation. Verify the accepted ADR 0004 restart invariants. |
| Compaction and pressure | RocksDB's [write-stall documentation](https://github.com/facebook/rocksdb/wiki/Write-Stalls) shows that LSM pressure can delay writes (accessed 2026-09-01). A shared DB means one range's compaction can affect another range's Raft path. | Measure hot/cold range interference with WAL/fsync/compaction metrics, per-range queues, Raft heartbeat delay, and bounded admission enabled. |
| Threading | JNI calls and RocksDB background threads are not automatically coroutine-safe, non-blocking, or fairly scheduled. | Make all engine ownership, close ordering, callback behavior, and blocking call sites explicit; race close/restart/snapshot with traffic in stress tests. |
| Upgrade and recovery | Native engine and SST/WAL compatibility, backup/restore tools, and Java binding upgrades are distinct from Stoneforge's planned format floors. | Establish a versioned compatibility matrix before changing the dependency; test old data directories/checkpoints on the target runtime and clear unsafe-start handling. |

**Open:** supported operating systems/architectures; whether all distribution targets use glibc, musl, or platform installers; encryption-at-rest integration; exact column-family versus prefix layout; sync-grouping budget; and the support/patch policy for RocksDB JNI.

## Raft libraries

### Candidate comparison

| Candidate | Relevant upstream evidence | Architecture fit to evaluate | Principal uncertainty / decision risk |
| --- | --- | --- | --- |
| [Apache Ratis](https://ratis.apache.org/) | Apache Ratis describes itself as a customizable Java Raft library rather than a service. Its project site documents `ratis-server`, selectable gRPC/Netty/Hadoop transports, custom state machines, metrics implementations, and a replaceable Raft log; the default log is local files ([project site](https://ratis.apache.org/), accessed 2026-09-01). Its source is [Apache-2.0](https://github.com/apache/ratis/blob/master/LICENSE). | Potentially compatible with an adapter because it is a Java library with state-machine and transport/log extension points. Its gRPC transport warrants inspection alongside, not instead of, the Stoneforge internal `Exchange` design. | Exact multi-group scheduling model, deterministic-tick control, persistence callbacks/order, snapshot lifecycle, membership/PreVote/CheckQuorum exposure, log-format ownership, executor bounds, JDK 25 behavior, and upgrade story require source-level spike evidence. An off-the-shelf file Raft log may conflict with ADR 0004/0013 boundaries. |
| [SOFAJRaft](https://github.com/sofastack/sofa-jraft) | The upstream README describes a production-oriented Java Raft implementation with multi-group support, leader election/transfer, learners, snapshots, membership change, linearizable reads, replication pipelines, metrics, and Jepsen verification. It states Java/JDK 8+ build support and Apache-2.0 licensing ([README](https://github.com/sofastack/sofa-jraft#readme), [LICENSE](https://github.com/sofastack/sofa-jraft/blob/master/LICENSE), accessed 2026-09-01). | Its multi-group orientation and explicit learner/snapshot vocabulary map directly to Stoneforge's range model. Its documented capabilities make it a legitimate candidate for an adapter spike. | The same capabilities do not prove Stoneforge's durability ordering, deterministic testing seam, fair peer dispatch, package-size/dependency footprint, JDK 25 compatibility, or a usable storage abstraction. Validate its thread model, RocksDB/log integration choices, native dependencies, release cadence, and operational diagnostics. |
| Custom Raft implementation | Raft itself is specified by the original [Raft paper](https://raft.github.io/raft.pdf) and its [dissertation](https://web.stanford.edu/~ouster/cgi-bin/papers/OngaroPhD.pdf) (accessed 2026-09-01). | Maximum semantic control and a Stoneforge-native multi-Raft scheduler are possible. | **Deferred** by ADR 0003: it creates the largest correctness, fuzzing, operational, and upgrade burden without yet proving a candidate gap. It is not a baseline substitute for candidate evidence. |

Apache Ratis is the selected **first POC candidate** because its modular, pluggable transport/log/state-machine architecture requires Stoneforge to own every integration seam from the start, which is more likely to produce a genuinely isolated `ConsensusAdapter` on the first attempt than a more integrated framework's built-in conveniences. SOFAJRaft's documented multi-group and lifecycle shape requires less initial scaffolding and remains a close second and matched JVM comparison — it is not deprioritized for maturity or safety reasons, only because its convenience is the more likely source of adapter leakage. This order is not production selection evidence: runtime traces and crash/fault tests remain mandatory, and either candidate can be disqualified by an unmet gate.

### Archived or excluded candidates

| Candidate/category | Status | Reason for treatment |
| --- | --- | --- |
| [Atomix Copycat](https://github.com/atomix/copycat) | **Excluded** | The upstream repository is marked archived; it should not be introduced as a primary dependency without an explicit ownership, fork, patch, security-response, and JDK 25 support plan (repository status and [Apache-2.0 license](https://github.com/atomix/copycat/blob/master/LICENSE), accessed 2026-09-01). |
| Raft embedded in a larger product | **Excluded for initial library selection** | A product's internal consensus implementation can be a useful protocol reference, but coupling Stoneforge to its broker/database lifecycle, wire format, release train, or global assumptions does not satisfy ADR 0003's narrow-adapter goal. Reconsider only if it is separately consumable and passes the same gates. |
| A new bespoke implementation | **Deferred** | See above. This is an escalation option after documented candidate disqualifiers, not an assumed fallback. |

## RPC, schemas, and generated APIs

**Proposed:** use the existing client, peer, and administration `.proto` designs as the source of the transport contract once they are connected to the build. [gRPC Java's basics guide](https://grpc.io/docs/languages/java/basics/) documents generated service bases, blocking and asynchronous stubs, and unary/server/client/bidirectional streaming; it also specifies ordering within a stream (accessed 2026-09-01). [Protocol Buffers' Java generated-code reference](https://protobuf.dev/reference/java/java-generated/) documents the generated Java API, immutable messages/builders, and how options and field names affect generated types (accessed 2026-09-01).

| Option | Fit | Constraints to preserve |
| --- | --- | --- |
| gRPC Java + protobuf Java | Baseline JVM transport option: direct support for generated Java services/stubs, HTTP/2 streaming, metadata/deadlines/interceptors, and the broadest Java ecosystem. Kotlin can call generated Java APIs directly. | Do not let generated Java names, protobuf implementation classes, or a runtime version become Stoneforge's public semantic contract. `.proto` field numbers, unknown-field handling, size limits, error mapping, protocol floors, and cancellation/deadline behavior need explicit compatibility tests. |
| [gRPC Kotlin](https://github.com/grpc/grpc-kotlin) + protobuf Java | Kotlin-oriented coroutine stubs can improve call-site ergonomics while retaining gRPC Java transport and protobuf Java messages. The project documents coroutine-based generated stubs and depends on gRPC Java ([README](https://github.com/grpc/grpc-kotlin#readme), accessed 2026-09-01). | It does not turn blocking JNI, Raft persistence, or arbitrary callbacks into non-blocking work. Generated API/lifecycle compatibility, flow cancellation/backpressure, context propagation, error translation, and the gRPC Java version alignment must be tested. |

For the first POC, use gRPC Java and protobuf Java directly from Kotlin; defer gRPC Kotlin until coroutine stubs solve a demonstrated problem. For the Raft `Exchange` path, bidirectional streaming is transport multiplexing, not a proof of fairness. Stoneforge still needs bounded envelopes and append batches, per-range/per-peer/global admission, control-message priority or an equivalent guarantee, and a separate snapshot path as required by the [security and transport design](../architecture/09-security-and-transport.md#transport-rules). A candidate's simpler transport may be used only for an isolated preliminary adapter harness.

## Concurrency: coroutines, virtual threads, and bounded executors

These mechanisms are complementary, not substitutes.

* Kotlin's [coroutine documentation](https://kotlinlang.org/docs/coroutine-context-and-dispatchers.html) distinguishes `Dispatchers.Default` for CPU-oriented work from `Dispatchers.IO` for blocking I/O; it also notes that `runBlocking` blocks the calling thread (accessed 2026-09-01).
* JDK 25 includes virtual threads. [JEP 444](https://openjdk.org/jeps/444) states that virtual threads are intended to scale thread-per-request workloads and that they do not make CPU work faster or remove bottlenecks such as connection pools, memory, or external services (accessed 2026-09-01).
* `ThreadPoolExecutor` executes to `corePoolSize`, then queues, then grows to `maximumPoolSize` only when the queue is full, then invokes a rejection handler. Its [JDK 25 API](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ThreadPoolExecutor.html) cautions that an unbounded queue makes `maximumPoolSize` ineffective (accessed 2026-09-01).

| Work class | Candidate execution model | Mandatory bound and ownership rule |
| --- | --- | --- |
| Raft ticking, state transitions, and committed apply ordering | A Stoneforge-owned per-group serialized executor/event-loop abstraction, implemented over bounded shared workers or a candidate's explicitly controlled scheduler. | Never run concurrent state-machine apply for one range. Bound runnable groups, batch work, queue depth, CPU time, and shutdown behavior; expose queue age and ownership. |
| RocksDB JNI, WAL/fsync, checkpoints, snapshots, blocking RPC bridges | Dedicated bounded blocking-I/O executors or tightly limited coroutine dispatcher views; virtual-thread use may be evaluated where blocking is unavoidable. | Admission is separate from thread availability. Bound concurrent native operations, bytes in flight, file handles, snapshot chunks, and device queue pressure. Do not rely on unbounded `Dispatchers.IO` expansion or one virtual thread per inbound unit to enforce service limits. |
| gRPC callbacks and client request handling | gRPC Java event-loop/callback threads should perform minimal validation and hand off bounded work; gRPC Kotlin coroutines may make cancellation structured. | No blocking RocksDB call, Raft proposal wait, long policy evaluation, or unbounded queueing on a transport event-loop thread. Deadline/cancellation must release pending capacity. |
| CPU work: serialization, checksums, compression, policy checks | Fixed/bounded CPU executors or `Dispatchers.Default` views with explicit concurrency caps. | Budget CPU separately from I/O; keep peer heartbeats/votes and foreground work from being starved by compression/snapshot/repair. |
| Background maintenance | Bounded, rate-limited workers for compaction coordination, repair, backup verification, and cleanup. | Background work competes for shared disk/network/CPU budgets and must pause under foreground guardrails. |

**Open:** the event-loop ownership model required by the selected Raft library; the exact overload result at each boundary; whether virtual threads simplify a bounded blocking adapter without harming observability; coroutine version and structured-concurrency policy; and whether gRPC Kotlin is used on public, peer, both, or neither transport.

## TLS/mTLS and security integration

**Proposed:** standalone listeners use gRPC over HTTP/2 with mutual TLS, as specified in the [security and transport design](../architecture/09-security-and-transport.md). gRPC's [authentication guide](https://grpc.io/docs/guides/auth/) documents TLS server authentication and client-certificate configuration for mTLS, including Java-specific materials (accessed 2026-09-01).

| Security control | Ecosystem role | Validation boundary |
| --- | --- | --- |
| TLS/mTLS | gRPC Java channel/server credentials and the TLS provider establish encrypted peer channels and mutual certificate presentation. | Verify wrong CA, wrong cluster identity, client-cert absence, expired/revoked credentials, expected-service identity mismatch, rotation overlap, and platform trust-store behavior. |
| Stoneforge admission | Cluster ID, restore epoch, addressed node, protocol version/floor, registered node identity, and authorized bootstrap path remain Stoneforge checks above TLS. | Assert a valid certificate for a wrong cluster, node, or assignment does not reach Raft adapter delivery. |
| Authorization | Client namespace/span policy, peer range-assignment capability, and administration privileges remain separate application policy decisions. | Test authorization before forwarding/proposal and before retained-result disclosure; do not infer permission from an authenticated TLS identity alone. |
| Secret operations | TLS keys/certificates need loading, reload/rotation, least-privilege file/container access, and redacted diagnostics. | Test load failures, permission errors, no-secret telemetry, secure shutdown, certificate replacement, and recovery without copying key material. |

mTLS authenticates a connection endpoint; it does not establish Raft membership, linearizability, request idempotency, or an authorization decision. Those distinctions are mandatory in the existing design.

## Metrics, traces, and logs

| Option | Fit | Evaluation constraints |
| --- | --- | --- |
| [Micrometer](https://docs.micrometer.io/micrometer/reference/concepts.html) | Micrometer provides a facade over metric registries and an Observation API intended to connect metrics and tracing (official [concepts documentation](https://docs.micrometer.io/micrometer/reference/concepts.html), accessed 2026-09-01). | Select naming/cardinality rules before instrumenting every range/request ID. Range ID, client identity, key, certificate subject, and request ID are generally unsafe unbounded metric labels. |
| [OpenTelemetry Java](https://opentelemetry.io/docs/languages/java/instrumentation/) | The official Java instrumentation guidance covers SDK/agent/manual instrumentation and context extraction/injection at server and client boundaries (accessed 2026-09-01). | Instrument gRPC boundaries and explicit executor/coroutine context transitions. Audit the agent/manual combination to prevent duplicate spans and ensure no values, credentials, or retained results enter attributes/events. |
| Structured logging | Independent of either metrics API. | Correlate by safe request/operation IDs, trace IDs, group/range IDs where cardinality is bounded or logged, term/index, and outcome. Redact values and credential material. |

**Proposed minimum telemetry:** per-range and aggregate Raft role/term/commit/applied lag; proposal/apply/durable-ack latency; peer stream and queue depth/age; message and snapshot bytes; election/readiness transitions; RocksDB stalls/compaction/WAL/fsync signals; executor saturation/rejections; TLS/authn/authz failures; resource-limit outcomes; backup/repair workflow state; and version/floor/format identity. The [performance methodology](../testing/performance-methodology.md) and [correctness matrix](../testing/correctness-matrix.md) define the planned evidence these signals must support.

## Test and benchmark ecosystem

| Tool | Role | Required use and limitation |
| --- | --- | --- |
| [JUnit Jupiter](https://docs.junit.org/current/user-guide/) | JVM unit/integration test foundation with extensions, parameterized tests, test interfaces, and JUnit Platform integration (official user guide, accessed 2026-09-01). | Use for deterministic unit tests and lifecycle fixtures. A passing unit test is not consensus proof. |
| [jqwik](https://jqwik.net/docs/current/user-guide.html) | Property-based testing engine on the JUnit Platform; its guide documents generated cases, seeds, shrinking, and replay (accessed 2026-09-01). | Generate operations, retries, loss/duplication/reordering, partitions, restarts, membership changes, and split boundaries. Retain seed, shrunk counterexample, traces, indexes, and disk artifacts. |
| [Testcontainers for Java](https://java.testcontainers.org/) | Disposable Docker-backed integration environments, including JUnit Jupiter lifecycle integration and custom/multi-container setups (official documentation, accessed 2026-09-01). | Use for real gRPC/mTLS process boundaries, mixed packaging, disk/network failure harnesses, and three-node scenarios. Docker availability, privileged network fault injection, host filesystem semantics, and container timing make it insufficient as the sole failure environment. |
| [JMH](https://openjdk.org/projects/code-tools/jmh/) | OpenJDK's Java Microbenchmark Harness, designed to address JVM microbenchmark pitfalls (project site, accessed 2026-09-01). | Use only for isolated JVM costs: codecs, checksums, command construction, queue admission, and selected JNI call overhead. Do not use a JMH result as a cluster throughput, durability, tail-latency, or correctness result. |

The planned distributed verification program also needs a deterministic message/clock/fault harness, state-machine reference model/history checker, crash-process runner, and retained artifacts. Those needs come from Stoneforge's [fault-injection plan](../testing/fault-injection-plan.md) and [correctness matrix](../testing/correctness-matrix.md), not from a particular testing library.

## Native packaging and deployment

| Packaging path | Fit | Constraints and validation |
| --- | --- | --- |
| JVM distribution with Gradle application/shadow-style classpath | Simplest development and early integration path; matches the current JVM/JNI dependency form. | Define a reproducible dependency lock/SBOM, startup diagnostics, process signals, config/secret paths, and a supported JDK 25 runtime matrix. It still needs a native-library load test. |
| [`jlink`](https://docs.oracle.com/en/java/javase/25/docs/specs/man/jlink.html) custom runtime image | JDK 25 `jlink` can assemble selected Java modules and dependencies into a runtime image; developers are responsible for rebuilding the image for updates (accessed 2026-09-01). | Non-modular third-party JARs, service loading, reflection, TLS/security providers, JNI extraction, and JVM flags need image-level tests. A slim image must not silently omit a provider needed in production. |
| [`jpackage`](https://docs.oracle.com/en/java/javase/25/docs/specs/man/jpackage.html) application image/installer | JDK 25 `jpackage` creates self-contained app images and native installers, uses `jlink` by default, and requires each package format to be built on its target platform (accessed 2026-09-01). | Build/sign/notarize/package on each target platform; include the application JARs and JNI assets; verify install/upgrade/uninstall, service account permissions, CA/key locations, data-dir ownership, and rollback. It is packaging, not ahead-of-time compilation. |
| Ahead-of-time native image | **Open / not a baseline.** It could change startup and distribution properties. | RocksDB JNI, reflection/protobuf/gRPC configuration, dynamic TLS providers, reachability metadata, debugger/profiler support, and target-platform build support all require a separate feasibility and support analysis. Do not describe it as a delivery option before that evidence. |

**Proposed distribution rule:** ship only platform-specific artifacts that have passed an end-to-end JDK 25 launch, TLS, RocksDB open/recovery, and graceful shutdown test. Keep the supported target matrix deliberately small until automated CI covers it.

## Licensing, maintenance, and supply-chain/security posture

| Area | Evaluation requirement |
| --- | --- |
| License | Confirm direct and transitive licenses from resolved artifacts and source notices, not a project-description summary. RocksDB, Apache Ratis, and SOFAJRaft declare Apache-2.0 in their upstream repositories, but native artifacts and transitive dependencies still require a generated notice/SBOM review. |
| Maintenance | Record release recency, compatible JDK/Gradle/protobuf/gRPC versions, issue/PR responsiveness, published security policy/advisories, bus factor, test/release automation, and an escalation/fork plan. Repository stars or a historical production claim are not maintenance evidence. |
| Vulnerability management | Produce dependency/SBOM output for runtime, test, build-plugin, and native components; continuously scan it; define patch/rollback/SST-WAL compatibility procedure. Severity alone does not decide action: exploitability, reachable code, exposure, and recovery risk must be assessed. |
| Native code | JNI expands the attack and crash surface beyond Kotlin/Java. Track native artifact provenance/checksum, supported libc/OS/CPU, compiler/runtime assumptions, CVEs, and crash-dump handling. |
| Protocol supply chain | Pin protobuf/gRPC generator/runtime compatibility, regenerate deterministically, review generated-source diffs, and test old/new message decoding under size limits. |
| Test supply chain | Isolate Docker images and test fixtures by digest where practical; do not let a mutable test image hide a behavior change. |

No candidate gets a blanket “secure” or “maintained” label from this assessment. Those are time-bound, version-specific operational judgments that must be re-evaluated at dependency updates and release gates.

## Candidate disqualifiers and open questions

### Disqualifiers

A Raft candidate or ecosystem combination is not eligible for the proposed distributed milestone if validation finds any of the following and no bounded remedy is accepted:

1. It cannot preserve the required write-ahead, hard-state, commit/apply, applied-index, snapshot, and restart ordering.
2. It requires global coordination, unbounded per-group state, or opaque scheduling that prevents bounded multi-Raft operation and hot/cold fairness.
3. It cannot perform safe learner/joint-consensus workflows or expose a credible path for deterministic ticks, PreVote/equivalent, and required leadership/readiness tests.
4. It cannot carry opaque, authenticated, bounded peer messages under Stoneforge fencing and transport rules without making library wire bytes a public/durable cross-library contract.
5. It depends on unsupported/archived code without an explicit ownership and security-response plan.
6. It fails on a declared JDK 25/native-package target or requires undocumented runtime flags, reflection, or TLS/provider behavior that cannot be reproduced in CI.
7. It has no acceptable license/provenance/SBOM/CVE response posture for the proposed deployment model.
8. It cannot support fault injection and diagnostic artifacts sufficient to prove the planned correctness matrix.

### Open questions

1. Which Ratis and SOFAJRaft versions, transitive dependencies, and optional modules are compatible with Kotlin 2.3.0, JDK 25, the selected gRPC/protobuf versions, and the packaging targets?
2. Does either candidate provide the required persistence and snapshot seams without forcing a library-owned Raft-log format or duplicating RocksDB durability work?
3. What is the specific ownership and fair-scheduling design for hundreds or thousands of range groups per node?
4. Which listener stack and TLS provider provide the required mTLS, reload/rotation, ALPN/HTTP/2, observability, and native-package behavior on every target?
5. Where do gRPC Java callbacks, gRPC Kotlin coroutines, virtual threads, and bounded executors meet without deadlock, thread pinning, cancellation loss, or unbounded work?
6. What deployment targets are supported initially, and what is the operator experience for OS package, container image, standalone JVM image, and embedded mode?
7. What is the versioned upgrade/rollback policy for JNI, RocksDB data, Raft persistence, protobuf schemas, gRPC APIs, and telemetry exporters?
8. Which metrics and trace attributes have bounded cardinality, and how will the implementation prevent sensitive key/value/identity material from leaking into telemetry?

## Selected POC sequence

To preserve the minimum-boilerplate objective while testing the highest-risk seams in order:

1. pin an Apache Ratis version and modules, then build a `ConsensusAdapter` with one three-node group and no candidate types outside the adapter — checking adapter isolation specifically within the first one to two days, since that is the property this candidate order is optimizing for;
2. add RocksDB application state and run controlled persistence/restart probes around append, hard state, apply, applied progress, and acknowledgement;
3. add a small multi-group hot/cold scheduling smoke test with bounded proposal, peer, apply, and storage work;
4. connect gRPC Java/protobuf Java client and peer boundaries with deadlines, cancellation, message limits, and mTLS/identity checks appropriate to the POC stage; and
5. broaden property/fault tooling, packaging, telemetry, membership, snapshots, and compatibility work only after the candidate survives the preceding gates.

Stop and record the failed gate before moving to SOFAJRaft if Apache Ratis cannot provide the required isolation, durability lifecycle, reproducible fault control, bounded multi-group ownership, safe-read/membership surface, or JDK 25 dependency compatibility. Do not hide a missing seam behind an unsafe wrapper.

## Proposed validation experiments

All experiments below are **planned**. They must use the same Stoneforge semantics and retain the evidence described in the testing and performance documents; no benchmark number or winner is implied.

| ID | Experiment | Candidate-neutral setup | Pass evidence / disqualifying observation |
| --- | --- | --- | --- |
| ECO-01 | Build and API spike | Compile a minimal adapter against each candidate on Kotlin 2.3.0/JDK 25; implement one group, opaque peer message delivery, state-machine apply callback, start/stop, and observable role. | Reproducible build lock, dependency tree/SBOM, thread inventory, API notes, and no library types outside adapter. Missing lifecycle/seam is a candidate concern, not something hidden by wrappers. |
| ECO-02 | Crash-ordering campaign | RF=3 test cluster; terminate at every named persistence callback around append/hard state/apply/index/snapshot/restart. | Prefix-compatible committed histories; acknowledged operations are durable and visible exactly as the proposed idempotency rules require; raw disks/traces/indexes retained. Any applied-ahead or acknowledged-lost state disqualifies the configuration. |
| ECO-03 | Multi-Raft fairness | Hot range saturates appends/snapshots while cold ranges need heartbeats, votes, and small writes over shared peer/process resources. | Bounded queues/memory, declared rejection behavior, cold control-path progress, per-range/per-peer metrics, and no undocumented global choke point. |
| ECO-04 | Membership and election | Learner add/catch-up/promotion/removal, leader transfer, partitions, isolated follower rejoin, and restart during each phase. | Joint-consensus safety, no premature serving, PreVote/equivalent term-inflation result, readiness behavior, and deterministic replayable fault schedule. |
| ECO-05 | Transport/security | Actual gRPC Java and, if considered, gRPC Kotlin clients over mTLS; exercise invalid CA/identity/cluster/restore epoch, revoked/rotated certificates, deadlines, cancellation, stream pressure, and protocol-floor mismatch. | Fail-closed admission before adapter delivery; correct redaction/audit records; no event-loop blocking or capacity leak. |
| ECO-06 | Executor/concurrency | Compare bounded worker/event-loop, coroutine-dispatcher, and narrowly scoped virtual-thread arrangements under blocking RocksDB I/O, CPU load, client cancellation, and shutdown. | Explicit concurrency/queue/byte bounds, rejection/cancellation behavior, no state-machine ordering violation, and controllable thread/memory growth. |
| ECO-07 | RocksDB native/package matrix | Launch the resolved RocksDB JNI configuration from developer JVM, CI container, `jlink` image, and each proposed `jpackage` target; exercise open/write/checkpoint/recover/close. | Native provenance/load diagnostics, successful recovery, dependency/SBOM data, signed package metadata where applicable, and documented unsupported targets. |
| ECO-08 | Observability and test stack | Exercise JUnit/jqwik/Testcontainers/JMH integrations with a generated fault trace, real containers, metrics, traces, and redaction checks. | Reproducible jqwik seed/shrink, retained container/topology artifacts, trace context across RPC/executors, bounded telemetry labels, and JMH isolated from cluster claims. |
| ECO-09 | Upgrade/rollback | Upgrade/downgrade candidate runtime, gRPC/protobuf, RocksDB JNI, and packaging versions across retained data/snapshots under declared compatibility floors. | Versioned fixtures, clear safe/unsafe-start behavior, recovery-tool evidence, rollback point, and no silent reinterpretation of durable state. |

## Evaluation exit condition

The POC implementation order is selected, but this document remains **Proposed** until the SOFAJRaft experiments yield reviewed artifacts. A later production decision may approve components only when it states exact versions, accepted constraints, known limitations, supported deployment matrix, licensing/security review, and evidence for the architecture-fit gates. Until then, the **Current** local RocksDB experiment remains the only implemented runtime behavior, and all distributed claims remain **Proposed**.
