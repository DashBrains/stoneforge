# Stoneforge design review — end to end

**Reviewed:** all of `docs/` (README, `adr/0001`–`0006`, `architecture/00`–`12`, `api/*`, `operations/*`, `testing/*`, `references.md`).
**Not reviewed:** `src/`, `data/`, `build.gradle.kts` — out of scope per request; this is a documentation/design review only.
**Method:** read every file in full, cross-checked claims between documents (ADRs vs. architecture docs vs. proto files vs. the README's ownership table), and checked the doc set's own internal invariants for self-consistency.

## Verdict

This is an unusually disciplined design corpus for a pre-implementation project. The status vocabulary (Current/Proposed/Open/Deferred) is applied honestly — the README and every architecture doc go out of their way to say "not yet implemented" rather than letting aspiration read as fact. The core safety model (descriptor generations + a routing epoch, joint-consensus reconfiguration, a single atomic apply boundary tying Raft index to RocksDB state, explicit consistency modes) is coherent and traceable through every downstream document. The failure-scenario table, fault-injection catalogue, and correctness matrix are the strongest part of the set — they read as an actual acceptance plan, not filler.

The issues below are not "this design is wrong." They're places where the documents disagree with each other, where a decision that's load-bearing for the safety invariants is left as an aside, or where the document *structure itself* will actively mislead a contributor before a single line of implementation exists. Given how much of this project's value is "the docs are the authority," these are worth fixing before more ADRs move from Proposed to Accepted.

## Score

**Overall: 8.0 / 10** — a strong, invariant-driven design for a pre-implementation project; held back from a higher score by cross-document consistency debt and a few safety-relevant decisions that are under-stated relative to how load-bearing they are. None of the findings below indicate a wrong architecture; they indicate a documentation set that has outgrown its own bookkeeping.

| Dimension | Score | Basis |
| --- | --- | --- |
| Architectural soundness (range/Raft/fencing model) | 9 / 10 | The generation+epoch fencing model is defined once and reused without drift across 20+ documents and the wire protos. Split, membership change, and recovery all reduce to the same invariant. |
| Safety-critical completeness | 7 / 10 | Core apply/recovery boundary (`05`) is rigorous. Docked for Finding 4: guarantees stated as unconditional (retry invariant, exactly-once across splits) rest on an idempotency-retention/GC design that's only an "open decision," not flagged as a blocker. |
| Cross-document consistency | 6 / 10 | The weakest dimension. Findings 1–3 and 7 are all cases of two documents (or a document and its proto) describing the same concept differently: the ownership table omits 5 of 13 architecture docs, three lifecycle vocabularies overlap without reconciliation, and `06`'s admin API prose has drifted from `admin-v1.proto`. |
| Operational and failure-handling design | 9 / 10 | The failure-scenario table, repair conservatism, and recovery runbooks are consistently precise about what must never happen, not just what's expected. |
| Testing / verification strategy | 9 / 10 | The correctness matrix, fault-injection catalogue, and performance methodology read as an actual acceptance plan with oracles and exit gates, not a checklist. |
| API / wire contract design | 8 / 10 | The protos are consistent with the prose contracts they implement (key model, error model, consistency modes). Docked slightly for the `06`/proto drift in Finding 3 and the unresolved namespace-vs-range authorization granularity in Finding 7. |
| Scope and boundary clarity | 7 / 10 | V1 non-goals are stated clearly up front. Docked for Finding 8: the 3-zone-minimum topology requirement is a real product-scope decision (some deployments structurally can never reach full redundancy) that's never named as such. |

## Strengths worth preserving

- **One authority per concept, stated as a rule** (`docs/README.md`, "Documentation ownership rules") — a good policy, even though its table hasn't kept up with the doc set (see Finding 1).
- **The fencing model is genuinely uniform.** `descriptor_generation` + `routing_epoch` is defined once in ADR 0002 and then reused, without drift, in routing, splits, snapshots, backup manifests, and the wire protos. That's a real achievement across 20+ documents.
- **Failure scenarios are written as tables with a "must never happen" column**, not just "expected behavior." That's the right shape for a system whose main promise is safety-over-availability.
- **The ADRs are honest about what they're not deciding.** Every ADR separates "Resolved directions" from "Open implementation choices" instead of quietly implying the whole document is settled.
- **The split protocol's "pause writes, fence, cut, publish" design is the right conservative default**, and the doc says so explicitly rather than hiding the availability cost (see Finding 6 for where that honesty could go further).

## Finding 1 — The documentation ownership table is stale relative to the doc set it governs

`docs/README.md`'s "Documentation ownership rules" table lists an authority for eight concepts, but the architecture directory has thirteen documents (`00`–`12`). Missing from the table entirely: **`04-range-lifecycle-and-splits.md`, `07-replication-and-repair.md`, `08-topology-and-placement.md`, `09-security-and-transport.md`, and `10-failure-scenarios.md`.** These aren't minor documents — `08` is the sole home of placement/anti-affinity policy, `09` is the sole home of the auth/mTLS model, and `10` is the safety-boundary reference cited by both the fault-injection plan and the correctness matrix.

Worse, the one entry that *does* try to cover this ground is arguably assigned to the wrong document: the table says "Placement and repair automation" is owned by `06-control-plane.md`. But `06` barely discusses placement — it's about the metadata range's records and consistency boundaries. Placement policy (zone anti-affinity, node lifecycle, capacity admission) lives in `08`; repair automation lives in `07`. `06` is not a reasonable single citation for either.

This matters because the project's own rule is "summaries in other files should link back to the authority instead of redefining the contract" — but a contributor following that rule for placement or security content today has nowhere correct to point.

**Recommendation:** regenerate the ownership table against the actual 13-document set. It's a five-minute fix that removes a source of drift that will only get harder to untangle as more docs are added.

## Finding 2 — Three different state models share vocabulary ("Draining," "Tombstoned") across three different entities, with no document saying they're distinct

There are three separate lifecycle state machines in the corpus, and they are never explicitly reconciled:

| Document | Entity | States |
| --- | --- | --- |
| `03-raft-replication-and-membership.md` (state diagram) | A replica's **Raft configuration role** | `Bootstrap → Learner → Voter → Leader`, plus `Draining → Removed`, `Recovering` |
| `07-replication-and-repair.md` | A replica's **health/serving status reported to the control plane** | `Healthy, Degraded, CatchingUp, Draining, Failed, Tombstoned` |
| `08-topology-and-placement.md` | A **node's** lifecycle state | `Joining, Active, Draining, Maintenance, Unavailable, Tombstoned` |

These are plausibly three orthogonal axes — a replica can be a Raft *Voter* while its health status is *Degraded*, and the node hosting it can independently be in *Maintenance*. If that's the intent, it's a reasonable design. But nothing in any of the three documents says so. Instead, `Draining` and `Tombstoned` are reused verbatim across replica-role, replica-health, and node-lifecycle without a cross-reference, and `07`'s `CatchingUp`/`Failed` have no stated mapping to `03`'s `Learner`/`Recovering` (are they the same underlying condition described at two granularities, or genuinely different signals?). A reader implementing the health-reporting path in `07` has no way to derive it from `03`'s state diagram, and vice versa.

**Recommendation:** add one short section (probably in `07`, since it's the newest/most-derived of the three) that explicitly states these are three independent dimensions, with a table mapping which combinations are valid/expected (e.g., can a node be `Active` while a replica it hosts is `Failed`? Presumably yes — say so).

## Finding 3 — `06-control-plane.md`'s admin API surface prose has drifted from `admin-v1.proto`

`06-control-plane.md` states: "The planned administrative API is gRPC ... It exposes `GetCluster`, `ListNodes`, `ListRanges`, `GetOperation`, `BeginDrain`, `CancelOperation` (when still safe), `CreateBackup`, and `BeginRestore`."

`docs/api/admin-v1.proto` defines those methods, but also `GetNode`, `GetRange`, **`SplitRange`**, and **`ChangeReplicas`**. The last two aren't cosmetic omissions — `ChangeReplicas` is the method that actually drives the learner-then-joint-consensus workflow described at length in `03` and `07`, and `SplitRange` is the entry point for the protocol in `04`. A reader who reads `06`'s prose without cross-checking the `.proto` would conclude the admin surface can't trigger a split or a membership change at all.

**Recommendation:** either regenerate `06`'s prose list from the proto, or (better, given how often this kind of prose/IDL drift will recur) stop restating the method list in prose at all and just link to `admin-v1.proto` as the authority, consistent with the project's own "one authority per concept" rule.

## Finding 4 — Two safety-critical decisions are marked "Open" but are load-bearing for guarantees the docs otherwise state as mandatory

- **Idempotency retention window.** `01-key-model-and-consistency.md` states the retry invariant as a flat guarantee: "re-executing one idempotency identity does not create a second logical mutation." `04-range-lifecycle-and-splits.md` goes further and calls exactly-once logical effects across a split boundary "mandatory." Yet the retention window for the deduplication table — how long a replayed idempotency key is honored before the record can be discarded — is listed only as an "open decision," in the same breath as `UNKNOWN_DEDUPLICATION_STATE` behavior, which isn't defined anywhere else in the corpus. A guarantee stated as unconditional ("does not create a second logical mutation") is actually conditional on a retention policy that doesn't exist yet. Nothing in the doc set flags this as a P0 gap the way, say, the leader-transfer timeout in `03` is flagged as blocking automated drains.
- **Dedup-table growth.** Relatedly, nothing addresses how the deduplication table is bounded or garbage-collected. `04` says split children must not inherit "deduplication records outside their necessary retained scope" — implying scoping exists — but the mechanism is never specified, only gestured at.

**Recommendation:** at minimum, upgrade these from "open decision" callouts to the same explicit-blocker treatment given to leader transfer in `03` ("V1 must define the transfer timeout and fallback behavior before enabling automated drains") — i.e., say plainly that V1 cannot claim the retry invariant until retention and GC are specified, rather than leaving that implication for the reader to draw.

## Finding 5 — The metadata range and the global `routing_epoch` are both singular, cluster-wide serialization points, and the scaling ceiling this implies is never estimated

ADR 0002 (Accepted) makes `routing_epoch` "globally monotonic," advancing on *any* change anywhere in the cluster that can alter a client's route or authority — every split, every membership change, every node registration. `06-control-plane.md` separately commits to "one metadata range per cluster" for V1 and explicitly defers metadata sharding "because it would introduce cross-range atomicity and recovery complexity."

Individually these are reasonable, conservative V1 choices. Together, they mean that in a cluster with many ranges, *every* control-plane mutation anywhere in the system — a split on range A, a replica repair on range B, a node joining — funnels through one Raft group's leader and one global counter. ADR 0002 acknowledges the epoch might need to go away "if measurement proves that its serialization cost outweighs the simpler multi-descriptor consistency model," but no document gives even a rough estimate of where that ceiling is (ranges/sec of control-plane churn, or range count, at which the single metadata range becomes the bottleneck), and none of the SLO or performance-methodology documents include a metadata-range-throughput benchmark in their steady-state test list (`testing/performance-methodology.md` §"Steady-state and degraded tests" covers data-path degradation modes but not control-plane mutation throughput under a large range count).

**Recommendation:** this doesn't need to be solved now, but it should be named as a known scaling risk with an explicit trigger condition ("if sustained split/repair rate exceeds X/sec on the reference topology, revisit metadata sharding and the global-epoch requirement") rather than left implicit in two separate "deferred" notes that don't reference each other.

## Finding 6 — Two read-path/availability windows are under-specified in ways that matter for correctness reasoning

- **Split-fence read behavior.** `04-range-lifecycle-and-splits.md` is precise about writes during `SPLIT_FENCED` ("rejects new user mutations (or returns retry)") but never states what happens to reads during the same window. Since the state hasn't diverged yet, it's plausible reads can continue safely, but "plausible" isn't the standard the rest of this document holds itself to — every other transition in the split protocol is spelled out to the level of "why the fence is required." This one is left to inference.
- **Backup barrier duration.** `operations/backup-and-restore.md` says the barrier "freezes the descriptor set for the backup operation and serializes conflicting split/merge/restore transitions," then separately says an in-flight split "waits until the descriptor cut is captured." Read together, this implies the freeze is a brief, point-in-time metadata read, not a hold for the full duration of a (potentially long, multi-range) backup upload — but the document never says this outright, and a careless reader could conclude that backups pause all splits cluster-wide for the whole backup window. Given how much of this design's credibility rests on precise language, this section should say explicitly how long the freeze lasts.

## Finding 7 — Namespace-scoped tenancy vs. range-scoped authorization aren't reconciled

`00-system-overview.md` correctly flags tenancy/quotas as an open decision needing resolution "before an externally consumable API is frozen." But `09-security-and-transport.md` already commits to a specific authorization granularity: "Clients receive data-range permissions." Meanwhile the key model (`01`) makes the namespace, not the range, the unit of isolation ("namespaces isolate keyspaces," "a logical key is the tuple `(namespace, key)`"). If authorization is ultimately going to be granted at namespace granularity (the natural tenant boundary, and the only one exposed to clients directly), a range-level permission model in `09` is either a placeholder that will need rework, or an intentional finer-grained control that hasn't been justified. Since ranges are an internal sharding artifact that split and move without client involvement, granting *permissions* at range granularity is an odd fit — a client shouldn't need re-authorization because a range it already had access to split into two. Worth resolving as part of the tenancy decision rather than leaving `09`'s "data-range permissions" as the only stated position.

## Finding 8 — No supported topology below three zones is defined, and the gap is never named as a scope question

Placement policy (`08`) is unambiguous: for RF=3, one voter per zone is a hard rule, and "when zones are unavailable, the range remains under-replicated rather than silently placing multiple voting replicas in one zone." `operations/bootstrap.md` bakes the same assumption into its preconditions ("at least three metadata-voter hosts in distinct zones"). Taken together, a cluster deployed across one or two zones can *never* reach full redundancy under this design — not "degraded until fixed," but structurally incapable of ever satisfying RF=3. That's a defensible safety stance, but it's never stated as a product-scope decision ("Stoneforge does not support a fully-redundant single- or dual-zone deployment; smaller topologies are explicitly best-effort/dev-only"). It would be worth a one-line explicit statement of that scope boundary — most likely in `08` or the README's V1 scope section — so it reads as a decision rather than something a smaller deployer discovers by hitting a permanent `under-replicated` alert.

## Minor / editorial

- **Two different "Proposed" vocabularies.** `docs/README.md`'s status vocabulary defines `Proposed` as "intended direction ... subject to validation" (applies to whole design documents). `docs/adr/README.md` separately defines `Proposed` as "the direction is under review... implementation choices remain open" (applies to individual decisions). The words are close enough in meaning, applied at different granularity (document vs. decision), that a new contributor could reasonably conflate them. A one-line cross-reference between the two README status tables would remove the ambiguity cheaply.
- ADR 0005 calls `LINEARIZABLE` "the proposed default for point reads and scans," which sits awkwardly next to `01-key-model-and-consistency.md`'s explicit invariant that there is "no unlabelled server default" and unspecified consistency is always rejected. The two aren't actually contradictory (the "default" is scoped to SDKs, per `01`), but ADR 0005's phrasing reads like a server-side default on first pass. Tightening the wording in ADR 0005 to match `01`'s more careful phrasing would remove the double-take.
- The error model (`api/error-model.md`) has no distinct reason token for admission-control throttling (the extensive back-pressure behavior described in `12-operations-and-slo.md`), leaving it presumably folded into `RETRY_LATER`. If that's intentional it's fine, but worth a one-line note in the error model so the overlap reads as a decision rather than an omission.

## Suggested priority if resolving before more ADRs move to Accepted

1. Fix the ownership table (Finding 1) — cheap, prevents compounding drift.
2. Reconcile the three lifecycle state models (Finding 2) — will get more expensive to untangle the more docs reference them.
3. Elevate the idempotency-retention and dedup-GC gap from "open decision" to an explicit blocker (Finding 4) — it's currently understated relative to how load-bearing it is.
4. Resolve the namespace-vs-range authorization granularity (Finding 7) before `09` or the tenancy decision get any more concrete.
5. Everything else (Findings 3, 5, 6, 8, and the editorial notes) is worth fixing but doesn't block other work in the meantime.
