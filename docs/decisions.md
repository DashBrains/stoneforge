# Decisions

Each entry records a choice that would be expensive to reverse.

## 1. MicroRaft instead of Apache Ratis

Stoneforge uses MicroRaft 0.9, with two fixes described in decision 15. MicroRaft lets Stoneforge supply the storage, network, clock, randomness and executor. That allows one RocksDB write-ahead log per node and repeatable cluster simulation.

Ratis 3.3.1 manages its own log files and timers, so neither would be possible without changing Ratis.

MicroRaft has three costs. It is a smaller project, it passes snapshots through memory, and Stoneforge owns the log storage and network code. Decision 7 avoids the second cost.

## 2. One RocksDB database per node

The Raft log and user data share one database and one write-ahead log. The replica applies an entry and marks it applied in one atomic write. One sync covers both.

Separate databases would need a recovery protocol to agree on what was applied.

## 3. Syncs are explicit

RocksDB runs with manual write-ahead log flushing. Writes stay in process memory until Raft asks for a sync. This produces one sync per batch of log entries. It also lets tests model a power loss, as long as a test leaves less than 1 MiB unsynced.

## 4. RocksDB's own directory lock

Earlier code used a custom lock file. A failed second open in the same process released the first owner's lock. Another process could then open the same data. RocksDB already locks its directory, so Stoneforge removed the custom lock.

## 5. Protocol Buffers for stored records

Stoneforge stores log entries and metadata as Protocol Buffers messages defined in `core/src/main/proto/raft_storage.proto`. Adding fields does not break existing data.

## 6. Atomic writes stop at one range

All keys of a write must lie in one range, also those of its conditions. A write over a boundary fails and has no effect. The error names the start of a range, at which the caller can cut the write. Stoneforge does not cut it, because the caller would no longer know which part took effect. Databases built on Stoneforge provide wider transactions.

## 7. Send live data instead of stored snapshots

A Raft snapshot in Stoneforge is a marker. A node that needs the data streams it from the leader's live database. CockroachDB and TiKV also create this data only when a node needs it.

A stored copy for every snapshot would cost disk space on every node, and most copies would never be used. RocksDB can export its files cheaply as hard links. Its Java API cannot import them on another machine.

The cost is a transfer protocol next to MicroRaft's own messages.

## 8. gRPC between nodes and for clients

Nodes and clients talk over gRPC. TiKV and CockroachDB also use it for both. Clients in other languages can use the same `store.proto`.

The network code between nodes is in `core`, because a node inside another application needs it as well. The `server` module adds only its settings and the service for clients.

A server's own failures travel inside a normal gRPC answer. The client treats every gRPC error on a write as an unknown outcome, because the write may have arrived.

The cost is about 10 MB of libraries for every application that embeds a node. The client also depends on `core` and therefore on RocksDB. Splitting out the shared types would remove that.

## 9. Nodes pass calls on, clients do not look for the leader

A caller can use any node. The node passes a write to the leader. For a strong read it only asks the leader how current it has to be, and then reads its own data. etcd [passes both on in the same way](https://github.com/etcd-io/raft/blob/main/raft.go). A node that does not hold the range sends the whole call to one that does. [Decision 20](#20-every-node-knows-where-every-range-is) explains how it finds that node.

The alternative was to name the leader in an error and let every caller follow it. An application with a node inside cannot do that, because it has no connection to the other nodes. Every client in another language would also need that logic.

The cost is one more message each way for most calls. A strong read through a node without the range can take two, one to a holder and one from there to the leader. A client that always asks the leader would save them.

## 10. Three kinds of reads, strong by default

A read is `STRONG`, `BEST_EFFORT` or `EVENTUAL`. [Consul](https://developer.hashicorp.com/consul/api-docs/features/consistency) also offers a strong read and one that can be outdated. No common name exists for the one in between, and products give "best effort" different meanings. Here it means a strong read that falls back to the data of a node that holds the range when the leader does not confirm it within a second.

The answer does not say whether it fell back. A caller who needs to know can send a strong read, and an eventual one if that fails.

Strong is the default, because outdated data in a read before a write leads to lost updates. Transactions built on Stoneforge must use it for the same reason.

## 11. Reads share their work

All strong reads that wait on a node share one question to the leader. etcd [does the same](https://github.com/etcd-io/etcd/blob/v3.6.18/server/etcdserver/v3_server.go). A read joins only a question that has not been sent yet, because an older answer could miss a write that was acknowledged before the read started.

A node reads RocksDB on many threads through one open database. A pool of read-only instances was the alternative. RocksDB is safe to read from many threads, and a read-only instance does not see later writes.

A client sends one request with reads of the same consistency to each server at a time. Reads that arrive meanwhile leave together in the next one. gRPC spends far more time on a message than RocksDB spends on a read. The cost is that one lost message delays every read in it.

## 12. One Raft group and one virtual thread per range

Each range has its own Raft group with its own members, and its own virtual thread. An [experiment](https://github.com/DashBrains/stoneforge/tree/b9e313c4bbfd7281fa272f46c684ed8398bcc204/experiments/ranges) ran three nodes on one laptop, each with 1,000 mostly empty ranges in one RocksDB database. It answered whether a MicroRaft node per range is cheap enough.

| Threads | All three nodes restart together | One node dies | CPU while idle |
| --- | --- | --- | --- |
| A virtual thread per range | Every range has a leader after 3.6 to 4.1 s | 3.0 to 3.8 s | 11% of one core |
| A thread per range | Not measured | 4.6 to 5.1 s | 30% to 37% of one core |
| A pool with 12 threads | No range had a leader after 45 s | 4.7 s in one run, not done after 40 s in the other | 7% to 10% of one core |

A range waits for the disk whenever it votes or stores log entries. In a pool, 12 waiting ranges stop all the others, so votes probably arrive too late. With a virtual thread for each range, all waiting ranges share the next sync. With 5,000 ranges, every range had a leader 6.3 s after a restart of all nodes, in one run.

Three things follow for the design.

- One place on the node syncs the write-ahead log for all ranges. A range whose write a finished sync already covers does not wait for the next one.
- With many ranges, each must keep a shorter log than 50,000 entries. That is still the default and a setting. MicroRaft reserves memory for the whole log, which took 250 KB for each empty range. With 1,000 entries, a node with 1,000 ranges held 46 MB of heap instead of about 250 MB.
- MicroRaft can stay as it is. CockroachDB [combines the heartbeats of many ranges](https://www.cockroachlabs.com/blog/scaling-raft/) and TiKV [lets idle ranges sleep](https://docs.pingcap.com/best-practices/massive-regions-best-practices/), but at this size heartbeats cost little. MicroRaft 0.9 cannot let a range sleep.

The experiment says nothing about ranges with much data, slow networks or several disks.

## 13. A split is an entry in the log of the range it cuts

The split keys in the settings make the first ranges. After that, a caller splits a range at a key. The split goes through the log of that range, so every replica cuts it at the same point between two writes. The old range keeps its ID and the lower half, and the new one gets the rest without moving data.

The node that proposes a split picks a random ID of 64 bits. Nothing checks that the ID is new. With a million ranges, the chance that any two of them share an ID is about 3 in 100 million. A counter would need one range or node that hands out IDs, and every split would depend on it. There is no central list of ranges either. Each node [reports its own ranges to all others](#20-every-node-knows-where-every-range-is), and an ID in two reports means the same range.

The settings keep the first split keys, and every message between nodes carries a hash of them. The founders and the number of copies are part of the hash, because they decide which node gets which of the first ranges. Without it, two nodes with different settings could give one ID to different ranges, and no single node could notice.

User keys have no range prefix, so a split does not rewrite them. The log and the metadata of a range do start with its ID, because all ranges use the same log indexes.

Ranges cannot be merged. [Decision 17](#17-the-leader-of-a-range-splits-it-by-size) adds splits that no caller asks for.

## 14. A node that missed a split gets all of its old range at once

A node can fetch data from after a split that it never saw. The leader then sends the old range and every range that was cut off it, from one database snapshot. The node replaces everything in one step.

The alternative was to install the lower half first, delete the rest and fetch each new range later. Each transfer would be smaller, but the cluster could lose acknowledged writes. The leader may be the only node that has applied the split, while a second node has it only in its log. If the third node now deletes its upper half before the new data arrives and the leader is lost, two of three nodes are left and neither can start the new range with all of its data.

The cost is one larger transfer, which starts over as a whole if it fails.

This changed when ranges began to move. A node can now ask when no voter of the old range holds the new ones anymore. It then takes what the sender has and deletes the rest. The case above cannot occur, because a node only gives up a new range after the others have its data.

## 15. The source of MicroRaft is part of this repository

The `microraft` module holds the source of MicroRaft 0.9 with its tests. Release 0.9 has an election bug. If one of three nodes is down, the other two can refuse to elect each other forever. A node in an earlier term never learns the later one, although the refusal names it.

Stoneforge first worked around this outside MicroRaft. It turned some refusals into consents, so that the node started an election that it had to lose. Each such election opened a new term, so over a bad connection a node could disturb a working cluster again and again. The fix inside MicroRaft is one condition. The node only takes over a term that another node is already in. A leader in an earlier term steps down once when it meets that term, as Raft requires.

A fork with its own releases was the alternative. It needs a place to publish them, and every build of Stoneforge would have to fetch them from there.

The costs are about 33,000 more lines, half of them tests, and a longer test run. New versions of MicroRaft have to be merged by hand. An application that uses Stoneforge as a library cannot use another version of MicroRaft in the same class path. A second bug came up in the simulation later. A leader could remove the node to which it was handing the leadership, and then refused all writes. The fix is one more condition as well.

Go back to the released library once a release contains both fixes. `microraft/README.md` lists every change to the source.

## 16. Each node hands over its own surplus of leaders

A node that leads at least two ranges more than another voter of one of them hands that range to it. Every node [knows the leader of every range](#20-every-node-knows-where-every-range-is), so no node has to decide for the others, and nothing is stored.

In CockroachDB, [each leaseholder also decides itself](https://docs.cockroachlabs.com/docs/stable/architecture/replication-layer) whether another replica should take over. In TiKV, [a scheduler in the separate Placement Driver](https://github.com/tikv/pd/blob/master/pkg/schedule/schedulers/balance_leader.go) decides, which would be another process to run.

The nodes can act on slightly different views. Two of them can then give a range each to the same third node, and it hands one on. A random wait between checks makes that rare. The nodes count ranges and not load, so one busy range among many idle ones still weighs as much as the others.

Only a voter can lead a range, and ranges can have different voters. The rule then does not always find the best result. In a calculation with 3,600 random layouts of 5 to 12 nodes and three copies, the busiest node led at most one range more than it had to. A layout made for the purpose, with nine nodes, stopped at four ranges where two were possible. A plan for the whole cluster would do better, but one node would have to make it.

## 17. The leader of a range splits it by size

The leader of a range counts its bytes once it takes more than a limit in memory and in files, and proposes a split through the log like a caller. In CockroachDB, [the node that serves a range also splits it](https://github.com/cockroachdb/cockroach/blob/master/pkg/kv/kvserver/split_queue.go) once it is larger than the limit. The leader has the data at hand, and no other process has to run.

All keys of one write must lie in one range, so a split at a bad place breaks an application that worked before. Automatic splits are therefore off by default, and `KeyGrouping` lets the application say which keys belong together. HBase offers the same two rules, [a prefix of fixed length](https://hbase.apache.org/2.6/devapidocs/org/apache/hadoop/hbase/regionserver/KeyPrefixRegionSplitPolicy.html) and [a prefix up to a delimiter](https://hbase.apache.org/2.6/devapidocs/org/apache/hadoop/hbase/regionserver/DelimitedKeyPrefixRegionSplitPolicy.html). A function from the application would allow any rule, but a server has no place to load one from.

The nodes do not compare these settings with each other. With different ones, the rule of the node that leads a range at that moment decides where it is cut. No data is lost then, but a write can fail with `CrossesRanges`.

Load does not count. A small range that gets most of the calls is not split.

## 18. A replacement is a new node with a new ID

A node that lost its data has also lost its votes and what it acknowledged. If it came back under its old ID, it could help to elect a leader without acknowledged writes. A replacement therefore always gets a new ID, and an ID never comes back. etcd also tells its operators [to remove a failed member and add a new one](https://etcd.io/docs/v3.5/op-guide/runtime-configuration/), and a member exits if it starts with the data of one that was removed.

An ID in the settings cannot tell an empty disk from the old one. Every data directory therefore has a random instance ID, which the [list of the nodes](#19-the-cluster-keeps-a-list-of-its-nodes-in-a-range-of-its-own) holds. It costs eight bytes in each message.

The new node first receives the data without a vote. Then the old one leaves, and then the new one votes. etcd recommends [to remove the old member first](https://etcd.io/docs/v3.5/faq/), because adding a voter raises the majority. Here the data is copied before that, so the time in which every voter has to answer is short. The alternative of changing both in one step needs joint consensus, which MicroRaft does not have.

The cluster records an operator's request as a change from active to leaving. That state prevents it from giving new ranges to the node. The cluster range leader confirms that every range has given up the node before marking it removed. Each range change follows from its committed members, so neither the caller nor a particular leader has to stay up. [`NodeRegistry`](../core/src/main/kotlin/com/dashbrains/stoneforge/range/NodeRegistry.kt), [`LeavingNodes`](../core/src/main/kotlin/com/dashbrains/stoneforge/range/LeavingNodes.kt)

The cluster cannot tell a lost node from one that is slow or cut off, so it never removes a node from the list by itself. After a node was out of reach for a long time, it only [gives the ranges of that node to others](#22-the-node-that-leads-the-list-of-nodes-plans-the-changes).

The members in the settings keep their first meaning, the nodes that created the cluster. Changing them on every node after a replacement would need a restart of all of them, and a mistake there would be hard to notice.

A server has no users or passwords, so the call has an address of its own that is off by default. Only the admin address accepts removal requests.

## 19. The cluster keeps a list of its nodes in a range of its own

At first, a node belonged to the cluster if any range had it as a member. That cannot work once a node can hold only some ranges, because a node without a range would count as removed. The cluster now has an explicit list of its nodes. It lies in an internal range with the ID 0, which has as many copies as every other range.

The internal range uses the same Raft, storage and data transfer as the ranges of users. The list therefore survives the same failures as user data, and no other process has to run. Each node also keeps the newest list that it has seen, and nodes send it to each other. A node can then judge a sender while the internal range has no leader, or without being a member of it.

TiKV keeps the list of its stores in the Placement Driver, which [consists of at least three more servers](https://docs.pingcap.com/tidb/stable/tidb-architecture/). An operator would have to run and watch them, and library mode has no place for them.

In CockroachDB, [nodes spread what they know by gossip](https://github.com/cockroachdb/cockroach/blob/master/docs/design.md), and each node has a record in a system table that shows whether it is alive. Gossip suits large clusters, because no node talks to all others. Here every node has a connection to every other node anyway, so it sends the list directly.

One committed list proves that a node was removed or lost its data. Before this, a node stopped only when a majority of the voters refused it. It had to ask all of them, and a node that came back after all others were replaced could not find out whom to trust. This and the addresses in the logs of the ranges are gone.

It has these costs.

- A new node, a new address and a removal need a majority of the internal range. User ranges do not need it.
- The nodes that keep the list have one more Raft group with its own log and heartbeats.
- The list never gets shorter, because the records of removed nodes stay. A record takes less than 100 bytes with a short ID and host name.
- A founder that lost its data before it was registered no longer stops by itself. The others refuse it and log that.
- A node that joined later and moves needs a majority without itself to store its new address.

## 20. Every node knows where every range is

A cluster can have more nodes than each range has copies. A node therefore has to find out who holds a key that it lacks. Each node reports its own ranges to all others, and every node keeps the reports in memory. A lookup needs no message.

What a node has heard can be out of date. That is safe, because the holder of a range checks the keys of each call itself and refuses a call for a range that it does not have. An old report never replaces a new one. The end of the range, the log index of the last change of its members and the term of its leader show which one is newer.

CockroachDB stores the places in [meta ranges](https://docs.cockroachlabs.com/docs/stable/architecture/distribution-layer#meta-ranges), a two-level index in the cluster itself. Its nodes look a range up there and remember the answer. This suits clusters with so many ranges that no node wants to know all of them. It also means that every split and every change of members is a write to a second range, and that calls to a new place wait for the meta ranges if these have no leader.

In TiKV, the nodes report to the [Placement Driver](https://docs.pingcap.com/tidb/stable/tidb-architecture/), and clients ask it for the place of a key. That needs at least three more servers, and library mode has no place for them.

The first placement follows from the settings alone, so the founders need no leader and no message to agree on it. The number of copies is fixed when the cluster is created. Three copies are the default. A cluster of five nodes kept five before, and needs the setting for that now.

A node that joined creates a replica of a range when a report names it as a member. The alternative was a message from the leader that tells it to. Such a message can get lost, so the leader would have to repeat it until the replica exists. The reports already do that.

It has these costs.

- Every node keeps a record of every range in memory, and sends all its own to every other node over each new connection.
- Every node needs a connection to every other one, also without a common range.
- After a split or a change of leader, a node can ask the wrong one for a moment. The call then takes longer.
- A node that has just started does not know the ranges elsewhere until the first reports arrive.

## 21. Every copy of a range has a number of its own

A range can move away from a node and come back later. A member of a range is therefore a replica, which is a node ID and a number. The nodes that keep a range from its start have replicas with the number 0. One that is added later gets a higher number, which follows from the log index of the last change of the members. A node drops a Raft message that is meant for another number than its own.

Without the number, the node that comes back would be taken for the member that it was before. It has deleted its votes and its log since. Another node that is behind could still count on them and lead without acknowledged writes. The alternative was to never let a node have the same range twice. That needs no number, but in a small cluster the moves would soon run out of nodes. CockroachDB also gives [each replica of a range the next number](https://github.com/cockroachdb/cockroach/blob/master/pkg/roachpb/metadata.proto).

A node deletes its copy once a member of the range shows it committed members without that copy. One member is enough, because a number is never used again, so a copy that was removed can never become a member once more. In TiKV, [a message from another node tells the replica to remove itself](https://github.com/tikv/tikv/blob/master/components/raftstore/src/store/fsm/peer.rs). In CockroachDB, a node [looks its range up in the meta ranges](https://github.com/cockroachdb/cockroach/blob/master/pkg/kv/kvserver/replica_gc_queue.go) before it deletes the replica. Here the nodes already send each other reports with the committed members, so there is no extra message.

A node that hears of no member keeps its copy, however long that takes. Time alone never deletes data.

A move adds the new copy before it removes the old one. A replacement does it the other way round, because the node that it removes is dead. While a move has both, a range with three copies has four voters, and three of them must answer. The range still survives the loss of any one node, as before.

It has these costs.

- A node keeps a small note about each range that it once held, for good.
- Every Raft message carries two more numbers.
- The disk space of a deleted copy comes back only when RocksDB compacts the files.
- The stored data has a new format, and older data directories cannot be opened.

## 22. The node that leads the list of nodes plans the changes

One node decides which ranges move, and it is the one that leads the internal range. If that node fails, the next leader goes on, and no other process has to run. It plans with what every node already knows, the [reports about the ranges](#20-every-node-knows-where-every-range-is), and stores nothing. If two nodes believe for a moment that they lead, the leader of each range still takes only steps that fit its members.

In TiKV, the separate Placement Driver plans for the whole cluster, among others with [a scheduler that evens out the regions](https://github.com/tikv/pd/blob/v8.5.0/pkg/schedule/schedulers/balance_region.go). In CockroachDB, each node decides for the ranges that it leads, and [knows the others by gossip](https://github.com/cockroachdb/cockroach/blob/v24.3.0/pkg/kv/kvserver/allocator/storepool/store_pool.go). That needs no single planner, but several nodes can pick the same target at once. Here, one planner can keep to a limit for the whole cluster and to one new copy per node.

A node counts as lost after 30 minutes. That is also [the default of the Placement Driver](https://github.com/tikv/pd/blob/v8.5.0/pkg/schedule/config/config.go#L77). CockroachDB waits [five minutes](https://github.com/cockroachdb/cockroach/blob/v24.3.0/pkg/kv/kvserver/liveness/liveness.go#L51-L56). A short time restores the copies sooner. A long one spares the cluster from copying all ranges of a node that only gets an upgrade or a repair. The time can be set, but not below one minute.

Both products leave a distance before they move data, so that it does not go back and forth. CockroachDB tolerates [5% above or below the mean number of ranges, and at least two ranges](https://github.com/cockroachdb/cockroach/blob/v24.3.0/pkg/kv/kvserver/allocator/allocatorimpl/allocator_scorer.go#L132-L140). The Placement Driver tolerates [a multiple of the size of an average region](https://github.com/tikv/pd/blob/v8.5.0/pkg/schedule/schedulers/utils.go#L169-L181). Stoneforge compares bytes, because its ranges can differ much in size. The margin is 5% of the load of the fuller node and 0.5 MiB, on top of the weight of the range that would move. Each move then makes the sum of the squared loads smaller, so the moves come to an end.

It has these costs.

- While the internal range has no leader, nothing is repaired and nothing moves.
- With a short time until a node is lost, a long restart copies much data twice.
- The planner knows sizes but neither the use of a range nor the free disk space of a node.
- The nodes do not compare their settings. The time of the node that plans at that moment counts.
