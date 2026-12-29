# Design

This page describes what the code does today. The [roadmap](roadmap.md) lists what comes next.

## Overview

The keys are cut into ranges. A range can be split while the cluster runs. A fixed number of nodes, three by default, hold a copy of each range. A `Replica` is the copy of one range on one node. It has its own MicroRaft node, which agrees with the other nodes on an ordered log of the writes to that range. All replicas of a node share one RocksDB database, which stores the logs and the resulting data.

```text
KeyValueStore (get, scan, write, split)
        |
   RangedStore (finds the range of a key) ---- calls ---- nodes that hold the other ranges
        |
  Replica, one per range ------- messages ------- replicas of the range on other nodes
        |
  +-----+----------------+
  | Raft log             | applied data
  | RocksRaftStore       | AppliedState
  +-----+----------------+
        |
   NodeDatabase (one RocksDB per node)
```

`Replica` starts no threads and reads no clock. Its host supplies the executor, transport, clock and randomness. The tests use this to run a whole cluster on one thread with simulated time.

`StoneforgeNode` is the host for real use. It opens the database, gives each replica a thread and the system clock, and connects them to the other nodes. The server process runs one `StoneforgeNode` and offers it to clients. An application can also run one inside its own process.

Every node accepts every call. If the node holds the range, `CallRouter` passes on what only the leader can do. If it does not, `RangeRouting` sends the call to a node that does.

## Ranges

A range has an ID, a first key and an end. The end is not part of the range, and the last range has none. Together the ranges hold every key.

`NodeOptions.splitKeys` lists the keys at which a range starts when the cluster is created. A server reads them from `split.keys`. Without any, one range holds all keys. These first ranges have the IDs 1 to n in key order. Each node stores the split keys with its identity and refuses to start with others. Two nodes could still be created with different ones, and an ID would then mean different ranges on them. Every message between nodes therefore carries a hash of the split keys, the number of copies and the founders, and a node refuses messages with another hash. Later splits change neither the settings nor the hash.

Each node keeps a list of the ranges that it holds in its database, and opens the ranges in that list when it starts.

One more range is internal. The cluster range has the ID 0 and holds the [list of the nodes](#which-nodes-belong-to-the-cluster). It has a leader, a log and snapshots like any other range, and as many copies. No key of a user leads to it, it never splits, and the balancing of the leaders leaves it out.

### Which nodes hold a range

`NodeOptions.copies` says how many nodes hold each range. A server reads it from `copies`. The number is odd, three by default, and fixed when the cluster is created. Each node stores it.

The [founders](#founders) work out the first placement without asking each other. They sort their IDs. The first range goes to the first three founders, the second range to three founders from the second one on, and so on around the list. The cluster range has the same nodes as the first range. With five founders and three copies, every founder therefore lacks some ranges, and two of them lack the list of the nodes. If a cluster has no more founders than copies, every founder holds everything.

A split does not move data, so the new range has the same nodes as the one it was cut from. Only a [replacement](#replacing-a-copy) and a [move](#moving-a-range) change who holds a range. The cluster [plans them itself](#planning-the-changes), so that every range is complete and the nodes hold about the same amount of data.

### Where the ranges are

Every node knows where every range is. Each node reports the ranges that it holds to all other nodes. For each range, the report has the ends, the nodes that held it first, the members with the log index of their last change, the leader with its term, and about how many bytes the range takes on the node that reports. `RangeAdvertisements` sends the reports and `RangeLocations` keeps what they say.

A node sends all its ranges over each new connection. After that it looks for changes ten times a second and sends only these. A large report leaves in parts of up to 1 MiB. The receiver confirms each report. If no confirmation comes within about half a second, the node sends all its ranges again. A later confirmation still counts. A late report of a process that has since restarted can replace what the receiver knew. Its confirmation then tells the new process to send all its ranges again. A node takes reports only from senders that [belong to the cluster](#which-nodes-belong-to-the-cluster).

`RangeSizes` asks RocksDB for the size of each range every ten seconds, a few ranges in each second. That reads no user data. The size is rounded to about a tenth, and to at least 1 MiB, because each change of a size is a report to every other node. The copies of a range can differ in size, because each node compacts its files alone.

Reports arrive late and out of order, so the receiver merges them by age. A split only makes a range shorter, so the narrowest ends count. So do the members with the highest log index and the leader with the highest term. What a node has heard can be out of date, but it only decides whom to ask. The node that holds the range checks every call itself.

A node remembers a range after all its holders are gone, so calls for its keys wait and then fail with `Unavailable`. The reports are not stored. A node that has just started waits for them.

### Calls for ranges held elsewhere

A node without the range of a key sends the call to a node that has it. The receiver answers with its own replica and never passes the call on to a third node, so no call can go around in circles. If the receiver does not hold the range or has no data of it yet, it refuses. The refusal says that the call had no effect.

| Call | Who gets it |
| --- | --- |
| `write`, `split` | The leader, once it has reported the range itself. Before that, its answer could get lost, because it may have no connection to the caller yet. The rules are those of [writes](#writes) on a node that holds the range, and the code is the same. A write is never sent again once it may have arrived. |
| `STRONG` read | The leader, then the other voters. The one that answers asks the leader up to which entry it must read, as for its own callers. |
| `BEST_EFFORT` read | The leader, then the other voters if it refuses. Without an answer in about a second, all holders, which then answer from the data that they have. |
| `EVENTUAL` read | A random node that reported the range, then the others. |

A read asks the next node after about a second, or at once if the connection breaks or the node refuses. The first answer counts, also if it comes from a node that was asked earlier. If a key has moved to another range by a split, the call waits until the reports say where.

These calls and the reports run on a virtual thread of their own. A range without a majority leaves its calls waiting there, but they block nothing, and the calls to other ranges go on.

If this node starts to hold the range while a call is under way, the answer still finds the call. Later calls use the own replica as soon as it has data.

Each range elects its own leader, so different nodes can lead different ranges. The nodes [share them out](#sharing-out-the-leaders).

`RangedStore` stands in front of the replicas and sends each call to the range of its key.

| Call | With several ranges |
| --- | --- |
| `get` | Goes to the range that holds the key. |
| `getMany` | Asks all ranges with one of the keys at the same time and waits for all their answers. It returns the values up to the first key without an answer, about 1 MiB in total. It fails if the range of the first key fails. |
| `scan` | Reads from the range that holds the start key. The page ends with the range, and `nextKey` is then the first key of the next range. Such a page can be empty. |
| `write` | Needs all its keys in one range, also those of its conditions. It otherwise fails with `CrossesRanges` and has no effect. |
| `split` | Goes to the range that holds the key. If a range starts there already, it succeeds at once. |

`CrossesRanges` names a split key that separates the keys, so a caller can cut the write there and send two. Another split key can still separate the keys of one half. A write whose condition and mutation are on different sides cannot be cut without losing the condition.

### Splitting a range

`split(key)` cuts the range that holds `key`. The old range keeps its ID, its log and the keys below `key`. A new range starts at `key`. No split can be undone.

1. The node that the caller asked picks a random ID of 64 bits for the new range. It sends the split to the leader, as it would send a write.
2. The split is an entry in the log of the old range. It holds the key and the new ID.
3. Each node that applies the entry writes one batch. The batch holds the new end and applied index of the old range, the record of the new range, and what the Raft group of the new range starts with. A crash leaves all of it or nothing. No user data moves.
4. The node opens and starts the replica of the new range, syncs the batch, and then moves the end of the old one. No read of the old range runs meanwhile, so none sees half of a split. The other nodes take the new end as proof that this node has the split on its disk.
5. The call returns once the leader has applied the entry. The replicas of the new range elect a leader. Until then, calls for its keys wait.

The new Raft group starts with a snapshot marker at entry 1 of term 1. It is the same on every node and stands for the data right after the split. The first entry of its log has the index 2.

A call can meet a split at any point.

- A write or split that comes after the split in the log has no effect if one of its keys has moved. A write with keys on one side moves to the range that now holds them. One with keys on both sides fails with `CrossesRanges`.
- A read checks its keys when it reads the data. If one has moved, the read starts again in the range that holds it. A strong read then asks the leader of that range.
- A node can learn from the leader that a key has moved before it has applied the split itself. The call then waits on that node until it has.

A call keeps its time limit when it moves, so it still ends within about eight seconds.

A node drops the messages of Raft for a range that it does not have. That is normal for a moment after a split, so it logs them only at debug level. Raft repeats them.

### Sharing out the leaders

The leader of a range does most of its work, so the nodes keep the number of ranges that each leads about equal. Every node knows all leaders from the [reports](#where-the-ranges-are). Each node decides alone and only about the ranges that it leads. `LeaderBalancer` does this with no message of its own and no stored data.

Every 100 to 200 ms, a node counts the leaders. Only a voter can lead a range, so the node compares itself with the voters of the ranges that it leads. If one of them leads at least two ranges fewer, the node hands it a random range in which it votes, starting with the node that leads the fewest. It hands over one at a time. While it does not know the leader of a range, it counts that range for every voter, so it rather hands over too few. A gap of one stays, because moving a range would only swap the two numbers. A node leaves a range alone while it has more voters than copies. The range is then [moving](#moving-a-range), and the node that it leaves would be a likely target, because it has just given up the lead.

Each move makes the numbers more equal, so the moves come to an end. A node can pass a surplus on through others. The result can still miss the best one, because no node plans for the whole cluster. A chain of nodes that lead three, two, one and no ranges stays as it is if each of them shares ranges only with the next.

MicroRaft moves the leader. It refuses new writes of the range, waits until the logged ones are committed, and asks the target to start an election. The refused writes had no effect, so the nodes send them again, and callers only notice a delay. The leader asks as soon as it has committed the last entry, so the pause lasts about as long as one write and one election. A target that does not have all entries yet refuses. The leader asks again when the target confirms the last one, as [etcd does](https://github.com/etcd-io/raft/blob/main/raft.go). If a request gets lost, the next check follows within a second.

A target that is down or far behind would make writes wait until MicroRaft gives up after about two seconds. The leader therefore picks only a node that answered it within the last two seconds, misses at most 1,000 log entries, and does not need any entry from before the last snapshot. It asks a node that is not ready again after a second, and waits five seconds after a failed move.

A target can still stall for a second or more after it was asked. It can then win its election late, after the old leader has accepted writes again. Such a write can end with `OutcomeUnknown`, as after any other change of leader. If a third node is copying the data of the range from the old leader, it starts again with the new one.

### Automatic splits

With `NodeOptions.autoSplit`, the nodes also split ranges that grow too large. `RangeSplitter` runs on every node and looks only at the ranges that this node leads. It proposes a split in the same way as a caller, so nothing else in the cluster has to know about it.

Once a second, it asks RocksDB how many bytes each of its ranges takes in memory and in files. That reads no user data. If a range takes more than the limit, `SplitData` reads its keys and the sizes of its values in order, about 1 MiB at a time. Stored bytes can also be old versions and deleted keys, so only this count decides. RocksDB compresses the files, so a range with repetitive data can grow to several times the limit before anyone counts.

`SplitSearch` picks the place. It cuts where the first part holds about half of the limit, and stops reading soon after it has passed the limit. A range that is far too large therefore loses one part after the other, and a search that finds a place does not read all of it. Each part must hold at least a tenth of the limit.

`KeyGrouping` says which keys belong together. An automatic split falls only between two groups. A range that holds one large group stays as it is, and its leader logs a warning.

A search that leads to no split can have read a lot for nothing. The next one in that range waits 30 seconds, then twice as long each time, up to an hour. It also waits until the range has changed, unless the search failed because RocksDB could not read. A node searches one range at a time and starts no other search while a split is running. If the leader changes during a split, the new leader finds the range as large as before.

### Threads

Each range runs its tasks in order on a virtual thread of its own. While one range waits for the disk, the others continue. Raft, all writes and all strong and best-effort reads of a range run on its thread. An eventual read runs on the thread of its caller. Another virtual thread writes the messages for each other node to the network while there are any, so a range does not wait for that. The server handles a client's write on the thread that received it, because the node only queues the write there. One more virtual thread per node handles the [reports and the calls for ranges held elsewhere](#calls-for-ranges-held-elsewhere). One more thread per node shares out the leaders, looks for ranges to split, measures the ranges, plans the changes, carries them out and handles [node removal](#removing-a-node). It is a platform thread, because a long read on a virtual one can hold up the ranges of a node with few processors. While it reads a range, it hands over no leaders and plans nothing. One timer thread per node starts the delayed tasks.

The ranges of a node start together, and the node is ready once all have recovered. If one range stops because its storage failed or it could not apply an entry, the node stops all of them. That includes the cluster range and ranges that a split has just added. A range that the node [gives up](#giving-up-a-range) stops alone.

## Writes

1. The node that the caller asked sends the write to the leader, unless it leads itself.
2. The leader appends the write to its log and sends it to the followers.
3. Each node syncs its log to disk before it counts towards the majority.
4. Once a majority has the entry, each node applies it to its data. Each node checks conditions here, so every node reaches the same answer.
5. The leader answers the node that sent the write, and that node completes the caller's future.

A write is atomic. A node applies all mutations or none.

The leader encodes an entry once. It stores these bytes and sends the same ones to every follower, and a follower stores what it received. A node keeps the bytes in memory only until it has applied the entry. A follower that asks for an older entry makes the leader encode it again.

A node sends a write again only if the last attempt certainly had no effect. That is so if it knows no leader, if the message never left, or if the receiver answered that it did not log the write. It gives up after about eight seconds, which is usually long enough for a new leader to take over. If a write was sent and no answer came by then, its outcome is unknown.

If the outgoing stream that carried a write or split closes, the node waits for about half a second within the original time limit. The leader sends its answer on a separate stream, so a reply can still arrive in that time. Without a reply the node returns `OutcomeUnknown`. A refusal that confirms the change had no effect still permits a retry. The notice only applies to calls sent on the stream that closed. A frozen leader or packet loss that leaves the stream open keeps the original time limit. See [CallRouter](../core/src/main/kotlin/com/dashbrains/stoneforge/raft/CallRouter.kt) and [PeerConnections](../core/src/main/kotlin/com/dashbrains/stoneforge/network/PeerConnections.kt).

Every request has a random ID, and only the first answer to it counts. The network can repeat an answer. By then the node may have sent the write again, or lead and have it in its own log, and a repeated refusal must not make it try once more.

A failed call completes with one of three errors.

| Error | Meaning |
| --- | --- |
| `Unavailable` | The node found no leader in time, or it stopped. The call had no effect. |
| `OutcomeUnknown` | The write or split may or may not take effect. Reading the keys does not settle it, because the write can still land later. Repeating a split is harmless. |
| `CrossesRanges` | The keys of the write lie in more than one range. The write had no effect, and repeating it does not help. |

## Reads

The node that the caller asked answers from its own data, if it holds the range. Otherwise it sends the read to [a node that does](#calls-for-ranges-held-elsewhere), and the same rules apply there. The caller chooses how current that data must be.

- `STRONG` is the default. The node asks the leader up to which log entry it must have applied the log. The leader first confirms with a majority that it still leads. The node waits until it has applied that entry and then reads. The read therefore sees every write acknowledged before it started. etcd [names this level linearizable](https://etcd.io/docs/v3.5/op-guide/performance/).
- `BEST_EFFORT` tries the same for one second. If the node knows no leader, or the leader does not confirm in time, the node reads what it has. The answer does not say so.
- `EVENTUAL` reads what the node has and sends no message, unless the node does not hold the range. etcd names this level serializable, and [Consul names it stale](https://developer.hashicorp.com/consul/api-docs/features/consistency).

A node can have up to four questions to the leader in flight for strong and best-effort reads of a range. A read can start a question as soon as a slot is free. Reads that wait for a slot share the next question. A read uses only an answer to a question that the node asked after the read joined, because an earlier answer can miss a write acknowledged in between. A later question can also serve reads that waited for an earlier one.

A question frees its slot if the leader answers or refuses it, if it goes unanswered for about a second, or if the node learns of a different leader or term. A late answer can still serve reads that were waiting when its question started. The node retries on a timer when reads still need an answer. A best-effort read falls back to older data if its question is refused and no other one in flight can serve it, or when its time runs out.

Reads do not pass through Raft's log or its state machine. They go straight to RocksDB, which serves many threads at once. A node serves no read until its start has finished. It refuses reads with `Unavailable` once it begins to stop and after it failed to apply an entry. A read that RocksDB cannot serve also fails with `Unavailable`. Closing the database waits for the reads that still run.

A node holds only data that a majority has on disk, so even an outdated answer never shows a write that the cluster can still lose. Two `EVENTUAL` reads on two nodes can go back in time.

Every read that a later write depends on must be `STRONG`, such as a read in a transaction of a database on top of Stoneforge. The conditions of a write need no such care. Every node checks them when it applies the write.

One scan page is a consistent view of its range. Later pages can see newer writes.

## Storage

Each node has one RocksDB database with four column families.

| Column family | Contents |
| --- | --- |
| `default` | User keys and values, unchanged |
| `cluster` | The data of the cluster range, one record for each node |
| `raft_log` | Log entries by range and index |
| `metadata` | One record with the format version, node ID, instance ID, the nodes that created the cluster, the first split keys and the number of copies. The newest list of the nodes that this node has seen. The instance ID of each founder that it met. For each range that the node holds its start and end, the number of its replica, whether its data is missing, first members, term, vote, applied index and snapshot markers. For each range that the node gave up, the highest number of its replicas |

All ranges share these. The keys of a range in `raft_log` and `metadata` start with its ID in eight bytes. A user key needs no such prefix, because the key itself tells the range. A replica applies, scans, deletes and replaces data only between the ends of its range. The cluster range has a column family of its own, so nothing that reads or replaces user data can reach the records of the nodes.

A node refuses data in another format than its own. There is no migration.

The column families share one write-ahead log. The replica writes the last applied index in the same batch as the entry's data. After a restart, Raft replays its log. The replica skips every entry it already applied.

One sync covers the writes of all ranges. `SharedSync` runs one sync at a time. A range that asks for one waits until a sync that started after its write has finished. All ranges that ask while a sync runs share the next one. When it ends, they continue at once, even if another sync has started. If a sync fails, everyone who waited for it fails, and so does every later caller.

RocksDB locks its directory, so a second process cannot open the same data.

## Snapshots

By default, each range takes a snapshot every 50,000 log entries and deletes the older part of its log. The snapshot is a small marker. The applied data already holds everything the deleted entries did, and the sync that stores the marker makes that data durable too.

A node that was offline for too long may need log entries that the leader of a range has deleted. It then fetches the leader's data of that range. The other ranges are not part of this.

1. The leader offers its snapshot. The node holds the offer back and asks the leader for data.
2. The leader pins its current data of the range with a RocksDB snapshot. It sends that data in key order, about 1 MiB at a time. The node asks for each part. It asks again if no answer arrives.
3. The node writes the parts to a file in RocksDB's own format, syncs it and records durably that it has to install it.
4. The node deletes its old data of the range, loads the file and moves its applied index forward. No read of this range runs during this step. Reads of other ranges continue. If it crashes during this step, it repeats the step when it restarts, before it answers any read.

The leader's data is usually newer than the snapshot it offered. The node then skips the log entries that the data already holds.

If the leader stops answering, the node deletes the file and starts over with the next offer.

### A node that missed a split

The leader may have split the range since the node went offline. Its own data then ends before the end that the node knows. In its first request, the node therefore names the end of its range. The leader sends its own range and all the ranges after it up to that end. All of it comes from one RocksDB snapshot. Each range comes with its ID and its own applied index, and the node writes one file for each.

The leader names the snapshot with a random number in every part. If it restarts during the transfer, a repeated first request can make it send parts of a newer snapshot. The node sees the other number and starts over.

The node installs all files in one step. The batch that moves the applied index of the old range also holds its new end, the records of the new ranges and what their Raft groups start with. The node thus never gives up keys without holding their new data. If it crashes before that batch is on the disk, it still has the old end and repeats the step.

A new range on this node starts from the same marker as after a normal split, but its data can hold later entries. That is safe. The data holds only committed entries, and the node has told nobody that it holds later ones in its log. Its replay skips what the data already has.

A leader cannot send the data if it has not applied a split that the node already knows, if it is replacing the data itself, or if it does not hold all of the ranges. It then refuses. The node asks another voter with the next offer, and does the same if a node stops answering or sends data that is older than the offer. Every voter holds only committed entries, so any of them can help.

The new ranges can have moved to other nodes meanwhile. Then no voter holds all of them. After every voter has refused, the node accepts less. It gets the old range and the ranges after it, up to the first one that the sender does not hold, and gives up the keys from there on. If it is a member of that range, it [gets it](#how-the-new-node-gets-a-range) from its own members. No acknowledged write is lost by this, because a node only leaves a range once the others have the data.

A node that is no longer a member of a new range does not keep it. It deletes those keys when it applies the split or installs the data.

## Removing a node

`StoneforgeNode.removeNode` marks a node as leaving in the list of the nodes. A server offers the same call on its admin address. From then on the cluster goes on by itself, also if the caller gives up or its node stops. Repeating the call waits for the same removal, and nothing takes it back.

The call refuses an unknown ID and the ID of the node that it runs on. It also refuses if fewer active nodes would remain than each range has copies. Only the state in the list counts for that, not whether a node answers. If too few of the remaining nodes run, the removal waits, and its progress says that another node has to start. Several nodes can leave at once. The write that marks a node only takes effect if the records of the nodes that it counted on are still the same, so two removals cannot count on each other's nodes. [`NodeRemoval`](../core/src/main/kotlin/com/dashbrains/stoneforge/range/NodeRemoval.kt) makes the request and waits, and [`NodeRegistry`](../core/src/main/kotlin/com/dashbrains/stoneforge/range/NodeRegistry.kt) checks and stores it.

A leaving node stays a member of the cluster while the [planner](#planning-the-changes) moves its ranges away. That includes a founder that has not registered yet. It can still do so and then keeps its copies until others have them.

The leader of the cluster range ends the removal. Once a second, [`LeavingNodes`](../core/src/main/kotlin/com/dashbrains/stoneforge/range/LeavingNodes.kt) looks at the reports. If no range names the node and every range has all its voters, it asks the leader of each range to confirm that the node is gone. Then it marks the node as removed, and the node stops when it learns that.

The reports alone would prove nothing, because they can be old and a split can hide a range. A leader therefore also returns where its range ends. The confirmed ranges must cover every key and include the cluster range. If a range was split before its leader answered, the new end leaves a gap until the other half is reported. If it is split later, the new range inherits members without the node. A new leader of the cluster range asks everyone again.

No change picks a leaving node as its target. A step that was on its way when the node began to leave can still make it a learner of a range, even after its removal. The planner takes such a learner away again.

### Replacing a copy

A range replaces a copy on a lost node in four steps.

1. The leader adds the new node as a learner. A learner receives the log and does not vote.
2. The new node creates its replica and fetches the data of the range, as [below](#how-the-new-node-gets-a-range).
3. Once the new node has about the whole log, the leader removes the dead node. It does so only if a majority of the voters that remain has answered lately.
4. The leader makes the new node a voter.

The dead node leaves before the new one votes. With both among the voters, three of four would have to answer, and the loss of the new node would stop the range for good. Between steps 3 and 4, a range with three copies has two voters, and both must answer. [`Replacement`](../core/src/main/kotlin/com/dashbrains/stoneforge/raft/Replacement.kt)

Each change is one entry in the range log. After a crash or a change of leader, the next step follows from the committed members. If a `Move` stopped halfway and left a voter too many, a range with enough voters can remove the dead node without adding another one.

If the node being taken out still leads the range, it hands the range over first. No node ever gets its own removal into its log. After a restart it would otherwise count its own vote, which the others no longer do. [`MembersChanges`](../core/src/main/kotlin/com/dashbrains/stoneforge/raft/MembersChanges.kt)

A leader that hands its range over accepts no change of the members until that is done. MicroRaft 0.9 allowed it. The change could then remove the node that was to take over, and the leader refused all writes from then on. The copy of MicroRaft in this repository fixes that.

### How the new node gets a range

A node that has joined holds nothing. `MissingReplicas` looks at the [reports](#where-the-ranges-are) ten times a second. If the members of a range include this node and it has no replica of the range, the node creates one.

1. The node writes the record of the range to its database and syncs it. The record has the ends and the first members from the report, and a mark that the data is missing. After a crash, the node opens the replica again and goes on.
2. It opens the replica. The leader has sent its messages all the time and repeats them. The first one that arrives tells the replica whom to ask for the data.
3. The replica fetches the data. It then takes the log from the leader. Until the data is there, the replica answers no call and does not appear in the reports of this node, so nobody takes it for an empty range.

The replica keeps the messages of the leader away from MicroRaft until the data is there. Its ends can be narrower than those at the start of the log, if the range was split since. The log then holds writes that this replica could not apply, because some of their keys lie outside. After the data has arrived, the replica answers the last of these messages, so that the leader does not wait before it sends the log.

A report can be out of date in three ways.

- The range has been split since. The new replica then has too wide ends. The leader sends only its own range and says where that ends, and the replica shrinks to it. The other half comes with a report of its own.
- A range that this node already holds has too wide ends, because its own replica has not applied the split yet. The new range would overlap it. The node waits until the overlap is gone, as its own replica either brings the new range with the split or shrinks. If two missing ranges overlap, the node creates the first and waits with the second. The two halves of a split can therefore come in either order.
- The node is no longer a member. The replica then never gets data and never answers a call. The node deletes it once it hears of the newer members.

A node can also lack a range that it should have from the start. This happens if it missed the split and has given up the old range since. It then creates the replica in the same way. The replica has confirmed nothing, so it may vote for others. It must not lead, because it would make an empty range of it. It therefore starts no election before it has the data. A replica that the node once had and deleted never comes back, because the node has a [note](#giving-up-a-range) about it.

### Moving a range

A move takes one range from a node that works to another one, while clients use the range. `RangeChanges` runs it on any node, and it can run for several ranges at once. Like a replacement, it asks the leader for one step at a time, and each step follows from the members of the range alone. The same move can therefore go on after a crash, on another node or with another leader.

1. The leader adds the new node as a learner, which gets the data [as above](#how-the-new-node-gets-a-range).
2. Once the new node has about the whole log and enough voters answer, the leader makes it a voter.
3. The leader removes the old node. If the old node leads, it hands the range over first, if possible to the new one.

The order differs from that of a replacement, because the old node still works. The range never has fewer copies than before. Between steps 2 and 3, a range with three copies has four voters, and three of them must answer. It still survives the loss of any one of them.

Step 3 waits until most of the voters that remain have the whole log. It also waits until the old node has reported that it has applied every split. The new half of a split counts on every node that kept the old range. If the old node left before it applied the split, it would delete the keys of both halves, and one copy fewer would hold them until the node has fetched them again. A split that the leader applies at the very moment of step 3 can still cause that.

A leader refuses a move if the range has a voter too many that has nothing to do with it or a voter too few, or if both nodes vote and no voter is too many. Until the new node votes, it also refuses while another node is joining the range, because a replacement may be adding that node. The move then fails, and the caller can start it again later.

Before each step, the node that runs the move checks that the new node still answers. While it does not, the move waits. If the new node was removed from the cluster meanwhile, the move fails.

A split in the middle of a move gives the new range the same members, so it can start with a learner or with a fourth voter. The move does not look after that range.

### Planning the changes

The cluster decides by itself which ranges get which nodes. `RangePlanner` runs on every node and plans once a second, but only on the node that leads the cluster range. `planChanges` makes the decision. It decides from what the node knows at that moment, without a clock or messages. `RangeChanges` carries the plans out. Nothing about a plan is stored. After a change of leader, the next plan follows from the members of the ranges.

The planner looks at these cases in this order. A later case gets its turn only for changes that the earlier ones leave free.

1. A range with too few voters gets one. A learner that is up takes the place first, because it has some of the data already.
2. A voter on a lost node is replaced. If the range has too many voters, the lost one is removed without a new one.
3. A range with too many voters loses one. That is the one on a node that leaves, or else on the node with the most data.
4. A learner that no change explains is removed after 30 seconds. Another node can still be bringing it in before that.
5. The ranges of a node that leaves move away.
6. A range moves from a node with much data to one with little.

Every new copy goes to the node with the least data, including what is on its way there. The node must be up, must not be leaving, and must not have the range yet. If there is none, the range waits. A node that took too long to copy the range is avoided for a day, or until another node has the copy. It still gets a copy that the range needs if there is no other node. A cluster with as many nodes as copies therefore never moves anything.

A node has one of three states of health. It is up if it answers, is in the list of the nodes and has reported its ranges. Otherwise it is down. A node that has lost its data does not count as one that answers, because nobody takes its messages. A node is lost once it has not answered for `NodeOptions.replaceLostNodesAfter`, 30 minutes by default. For a node that leaves, 30 seconds are enough, because an operator has said that it will not stay. Every node counts the time for all others, so a new leader does not start again from zero. It counts from its own start at the earliest. If the process stood still, no more than five seconds of that time count, because nobody could reach it.

A lost node stays in the list of the nodes. If it comes back, it deletes the copies that it no longer needs and gets data again like a new node. A node that is down but not lost causes no change. The planner also evens out nothing while a node is down. A restart would otherwise set off moves that have to be undone, and would copy ranges that have a copy less at that moment.

The load of a node is the sum of the sizes of its copies, plus 1 MiB for each copy. That way, many empty ranges spread as well. A range moves only if the loads of the two nodes differ by more than the weight of the range, plus 0.5 MiB and 5% of the load of the fuller node. Small errors in the sizes therefore never send a range back and forth. A node also reports a new size only once it differs from the last one by about a tenth. The planner begins with the two nodes that differ most and picks the range that brings them closest together. When it stops, the loads of two nodes differ by no more than the lightest range that only the fuller one has, plus this margin.

These rules keep the changes from doing harm.

- At most four changes run in the cluster at a time. Each node receives one copy at most, and one range at most moves away from it.
- The planner does nothing if it reaches half of the nodes or fewer. It is then more likely to be cut off itself. A lost node that leaves does not count, because an operator has said that it is gone.
- A node that still receives a copy from before a change of the planner gets no second one, unless a range lacks a copy.
- It leaves a range alone that has no majority, because nobody could change its members.
- The leader of a range removes no healthy voter while another one does not answer. The range would have a usable copy less than it needs.
- When its node no longer leads the cluster range, it cancels its changes. A step that has begun still ends, and the new planner goes on from there.
- It gives up a change if a node that the change needs is lost, if the new node leaves, or if the node to be replaced is back. It also does so if such a node or a majority of the range does not answer for a minute. A change also ends if the members have stayed the same for ten minutes plus one second for each MiB of the range. The next decision can then pick another node.

A refused plan is normal, because the reports are a moment behind. The planner leaves that range alone for five seconds. The log names each start and end of a change with the range and the nodes, and each node that counts as lost.

### Numbers of replicas

A member of a range is a replica, which is a node ID and a number. The first members have the number 0. This also goes for the members that a new range gets from a split. A node that is added later gets the log index of the last change of the members plus one. MicroRaft makes a change only if that index is still the newest, so two replicas of one range never have the same ID.

Every message of Raft names the numbers of its sender and its receiver. A node ignores a message for a replica that it no longer has. Without this, a node that gave up a range and got it back would answer for its earlier replica, whose votes and log it has deleted.

### Giving up a range

No node gets its own removal into its log, so Raft does not tell a node that it was removed. The reports do. A replica has left the range for good if a report shows committed members without it, and the index of their last change is not below its own number. One report is enough, because no change ever adds the same replica again. A node that hears of no member keeps its data, however long that takes.

`RemovedMembers` looks for such replicas ten times a second and gives each of them up in five steps.

1. The replica takes no more calls. Calls that wait go on to another node. A write that has already left for the leader waits for its answer, because nobody may send it twice.
2. Raft and the data transfers of the range end. The other ranges of the node continue.
3. One batch deletes the keys of the range, its log and all its metadata, and adds a note with the number of the replica. The node then syncs.
4. The node deletes the files that it had received for the range.
5. The thread of the range ends.

If the database cannot delete the replica, the node stops. Until it has stopped, it creates no new replica of the range, because that one would start with what is left of the old log.

A crash before the batch is on the disk leaves the whole replica, and the node starts over. After it, only the note is left. The note stays forever and keeps an old report from bringing the replica back.

The node deletes only the keys between the ends that it knows. These can be too wide if it missed a split. Its other ranges never overlap them, because it creates no range where it still holds the keys.

RocksDB frees the disk space only when it compacts the files.

### Which nodes belong to the cluster

The cluster range holds a list with one record for each node. The record has the ID, the address, the instance ID and the state, which is active, leaving or removed. A leaving node remains a member of the cluster while its ranges move away. The record of a removed node stays forever, so its ID never comes back. Every data directory gets a random instance ID when a node first uses it, and every message between nodes carries it.

A change of the list is a write in the cluster range. A node without that range sends it to the leader, like any other write. It has the condition that nobody has changed the record since the writer read it. If two empty nodes join with the same ID at once, only one of them gets it. `NodeRegistry` makes these writes.

The version of the list is the index of the last entry that the cluster range has applied. Two lists with the same version are equal. A node keeps the newest list that it has seen in its metadata and syncs it before it acts on it, so a restart never takes the node back to an older list. A node gets new lists in four ways.

- Its own replica of the cluster range applies an entry or receives the data of the range, if it has one.
- Another node sends its list. Each new stream to a node starts with the list, and a newer list follows on the open stream as soon as the sender has it.
- Every answer to a stream or to a joining node contains the list of the node that answers.
- A member that changes the list reads it afterwards.

A node ignores a list that is not newer than its own. It also ignores one that lacks a node it knows, names another instance of a registered one or moves a state backwards. That cannot happen in one cluster, so the node logs that the list comes from another one.

The list decides from whom a node takes messages.

| The record of the sender | Answer |
| --- | --- |
| Is active or leaving and has the same instance ID | The node takes the messages. |
| Is active or leaving and has another instance ID | The node refuses. The sender has lost its data. |
| Is removed | The node refuses. |
| Does not exist | The node takes the messages only if the sender is a founder, as [below](#founders). It otherwise refuses, because one of the two is behind. |
| Is leaving and has no instance ID | An operator removes a founder that has not registered. It counts like a founder without a record. |

A node that lost its data must not vote. It has forgotten which entries it acknowledged, and it could elect a leader that lacks them.

A node that finds itself removed or with another instance ID in a list stops at once and logs what to do. One list is enough, whoever sent it, because every list is the result of committed entries. A refusal without such a list never stops a node. A node asks every ten seconds over each quiet connection, so a node that comes back learns of its removal even if no range talks to it.

A node reads the list in a message before it decides about the sender. After a long absence, a node may know none of the nodes that call it. The list that they bring says who they are, also if all other nodes were replaced meanwhile.

A node looks for the address of another node in its own settings first, then in the list, and then in the founder addresses that it stored when it joined. The settings name only founders.

### Founders

The founders are the nodes that create the cluster. All of them have the same members in their settings. The list is empty at first, and the cluster range needs a leader before anyone can write to it. A founder without a record therefore belongs to the cluster as well.

Each founder stores the instance ID of every other founder that it meets before it handles the first message. As long as that founder has not registered, the node refuses any other instance of it and logs that. This cannot stop the refused node, because no committed list proves that it lost its data. Replace it by a new node.

Once the cluster range has a leader, each founder writes its own record. `OwnRegistration` on each node compares the record with the node every second and repeats the write until they match. If the record has another instance ID, this founder has lost its data and stops.

### Joining

A new node starts with `joinThrough`, the address of a running member. A member without the cluster range passes the request on to the leader of that range.

1. It stores its ID and a new instance ID and syncs them.
2. It sends its ID, address and instance ID to the member with the call `Join`. The member writes the record.
3. The answer contains the founders, the first split keys, the number of copies, the list of the nodes and the instance IDs of founders that have no record yet. The node stores them in one batch.

If the node crashes before the last step is on the disk, it asks again as the same instance at the next start. Repeating the call changes nothing. No crash can leave a record of an instance that no disk has. The member refuses the ID of a founder, a removed ID and an ID that belongs to another instance.

A node that has joined belongs to the cluster, but no range has it as a member. It connects to the others, receives their lists and reports, and keeps running. It passes every call to its store on to the nodes that hold the range. It holds data once a replacement or a move has made it a member of a range. The cluster [plans the first moves](#planning-the-changes) to it within a few seconds, if all other nodes are up.

### New addresses

A founder gets a new address in the settings of every founder. Nodes that joined later learn it from the list. A node that joined later gets a new address only in its own settings. When a node starts and its record has another address, `OwnRegistration` corrects the record. The node cannot always do that by itself, because the leader answers to the old address. It therefore asks the other nodes in turn with the same call as for joining. It also takes a turn itself, through its own replica or, without one, through a node that keeps the list.

A write that was delayed on the way can bring back an old address. The node sees that in the list and corrects it again.

## Network

Each node listens on its member address for the other nodes. A server also listens on a client address, and on an admin address if its settings name one. All of them speak gRPC without authentication or encryption.

### Between nodes

A node opens one stream to each other node that is active or leaving in the list, also if they have no range in common, and sends all its messages there. A message that finds none before it leaves at once. Messages of any range that come while the node still writes the ones before wait and then leave together, up to 1 MiB at a time. A larger message leaves alone. Under load, many writes and their answers thus share the cost of one network message, and no timer holds one back. They share nothing else. Each write has its own answer, and a failed one does not change the others. If the connection breaks, the outcome of every write in the message is unknown, as if each had been sent alone.

The node drops a message if the connection is down or if too much already waits to be sent. Up to 8 MiB can wait in the queue of the node and 8 MiB more in gRPC. Raft, the data transfer and strong reads repeat what gets no answer. A write that another node passes on is never repeated, because the leader would apply it twice. A node that restarts gets messages again after about a second.

Each message names its range. Those of Raft also name the [numbers](#numbers-of-replicas) of the two replicas. A message can also be for the node as a whole, such as the list of the nodes or a report of ranges. No replica takes part in it. A node takes more messages from a stream while fewer than 16 MiB of that stream wait for their ranges. Each message counts for 512 bytes more than its content. A range that is stuck therefore does not hold up the others until 16 MiB wait for it. After that, messages wait at the sender.

A node refuses messages that name another receiver, or that come from a node that was created with other split keys, founders or another number of copies. A wrong setting then shows up in the log. It also refuses senders that do not [belong to the cluster](#which-nodes-belong-to-the-cluster).

A message can have up to 16 MiB. Three limits keep every message below that.

- A write can hold up to 4 MiB.
- A batch of log entries, a part of a data transfer and a scan page each end with the entry that brings them to 1 MiB.
- Each entry counts for 32 bytes more than its key and value, so many tiny entries also reach the limit.

### Between clients and servers

`RemoteStore` keeps one connection to each server and asks the server that answered last. It moves on to the next one if that server cannot answer.

The client repeats a call only if it had no effect. It sends a request only over an open connection, so a server that is down does not leave a write in doubt. If the connection breaks before the answer arrives, the client repeats a read. A write fails with `OutcomeUnknown` instead. The client stops after 10 seconds, unless the application sets another timeout. A call that had no effect then fails with `Unavailable`. It does not repeat a write that crosses ranges. It repeats a split in every case, because a second one changes nothing. If none is confirmed in time and one may have arrived, the split fails with `OutcomeUnknown`. A timeout below eight seconds can leave a write in doubt during an outage, because the server is still looking for a leader when the client stops waiting.

Reads of single keys share requests. Each connection can send up to four batches at a time for each read consistency. A read leaves at once if a slot is free. Reads that wait for a slot travel together, up to 1,024 keys and 4 MiB of keys per batch. `getMany`, writes and scans never wait in this queue. A read with less time left than one full attempt also leaves at once and alone.

The server ends an answer early at about 1 MiB. The client then asks for the other values in several requests at once. Each has as many keys as the answer had values. These requests do not wait for a slot, and new reads wait until fewer than four are running.

One attempt of a read, including its time in the queue, gets a third of the timeout or 2.5 seconds, whichever is longer. A server that does not answer therefore holds up no read longer than that. The 2.5 seconds are enough for a best-effort read that waits for another one, when each takes a second because no leader answers. With a timeout below 2.5 seconds, reads do not share requests, and many clients get fewer reads per second.

Servers and clients must run the same version.

## Failures

- Another node usually takes over a range three to six seconds after its leader disappears. It takes longer if the disks are slow or if candidates split the votes more than once. Calls for that range on the other nodes wait for it. A write already sent to the old leader fails with `OutcomeUnknown` about half a second after the connection breaks, or after eight seconds if it stays open.
- Before a real election, a node asks the others whether it could win. MicroRaft calls this a pre-vote. If another node refuses because it is in a later term, the node takes over that term. MicroRaft 0.9 ignores the later term, so a node with the longer log and one in the later term would refuse each other until a third node comes back. The copy of MicroRaft in this repository fixes that, see [decision 15](decisions.md#15-the-source-of-microraft-is-part-of-this-repository).
- A vote counts only once it is on disk. A candidate waits between 0.5 and 1 s for votes, then starts another round. The next wait is between 1 and 2 s, and all later ones are between 2 and 4 s, so that nodes with slow disks still elect a leader. Each wait is random, because candidates that start together split the votes. When a range gets its majority back after a long time, a candidate can therefore wait up to four seconds before it asks again, and once more for each round that nobody wins.
- If a node's storage fails, its server process exits with code 1. A supervisor can start it again.
- A node that loses power keeps everything it synced. It asks the others for the rest.
- With one of the three holders of a range down, the other two continue. With two down, writes and strong reads of that range fail on every node. The last holder still answers `BEST_EFFORT` and `EVENTUAL` reads, also those that come through other nodes. Ranges with other holders go on.
- A node that cannot apply a committed entry of any range stops itself. Continuing would let its data differ from the others.
- A node refuses to start if its data belongs to another node ID, another list of nodes that created the cluster, other first split keys or another number of copies, or has an older format.
- A node that lost its data or was removed stops itself once it sees a [list of the nodes](#which-nodes-belong-to-the-cluster) that says so.
- If the cluster range has no majority, reads and writes of all other ranges go on. New nodes, new addresses and removals wait. Every node goes by the newest list that it has.
- A `getMany` over several ranges waits for all of them. If one has no leader, a strong read of the others in the same call waits as well. `RemoteStore` puts single reads into such calls, so a range without a leader can delay reads of the others by up to one attempt of the client.

## Limits

- A node must finish fetching the data of a range before its leader takes the next snapshot. Otherwise it starts over. A large range under constant heavy writes can therefore keep a node behind. If the range was split meanwhile, the node fetches the data of the new ranges in the same transfer.
- Each node also holds the log entries since the last snapshot of each range in memory, up to 50,000 for every range by default. With many ranges, set a smaller number.
- The planner looks at the amount of data and not at how much the clients use it. Nodes can hold the same amount of data while one of them has most of the work.
- A range is the smallest unit that moves. A cluster with one large range keeps all data on three of its nodes, however many it has. Split the range or turn on [automatic splits](#automatic-splits).
- While a node is down, the data does not even out until the node is back or counts as lost. A node that joins meanwhile gets only copies that other ranges lack.
- A range can stay without a leader if one node is lost for good while the leader removes another one that does not answer. The leader can then no longer commit the removal, and its longer log keeps the others from leading, also after the removed node is back. With three copies, that takes two failures at the same time.
- Nothing limits how much disk space the copies take on a node, and the planner does not know how much is free.
- The number of copies cannot change.
- A removal waits while a range has no leader or a voter too few. A range that has lost its majority for good blocks every removal.
- Every node keeps the place of every range in memory and sends all its own over each new connection.
- A node keeps a note of less than 40 bytes for each range that it ever gave up.
- A node that joined later can store a new address only while a majority of the cluster range answers without it. If one of three nodes is down and such a node moves, the others cannot find it until the third one is back. A node that created the cluster does not have this limit, because the settings of the others name its address.
- A node that was removed and reaches none of the nodes that it knows never learns that it was removed. It cannot do harm, because everyone else refuses it.
- A node refuses a founder that lost its data only if the founder was registered or the two have met before. Before you store data, start all nodes of a new cluster together until they have reached each other. Otherwise a node that lost its data and one that never ran can form a majority without the data, if the third is down at that moment.
- Ranges can be split but not merged. If old keys are deleted and new ones always sort after them, automatic splits leave more and more empty ranges behind. Each still costs memory, a log and heartbeats.
- The nodes share out the leaders by number. They do not look at how much load a range has.

## How it is tested

`ClusterSimulationTest` runs three or five nodes with one, two or five ranges on real RocksDB files with simulated time and network. One of its two random tests keeps every range on every node. The other keeps three copies on five nodes. Each seed produces one repeatable run. Clients read and write a few keys on random nodes while nodes lose power and the network splits, breaks single connections, and drops, repeats or delays messages. To simulate power loss, the test copies the database files without unsynced bytes.

The test checks that the recorded writes and strong reads are linearizable. One order of operations must explain every answer. A read of several keys counts as one read for each key, because its values can come from different moments. Clients also split ranges, some of them twice at the same key. A split is a call in the recorded history like any other. A page must end where its range ends at that moment, and a write over a boundary must be refused and have no effect. The checker therefore accepts an old boundary only until the split has been answered, and a new one only after it has started. Every run has the cluster range as well, and in some of them a node joins, takes the place of another one and can move to a new address. Some runs have no splits. In one of seven, ranges also split by themselves, and the test records each of these splits as a call. Best-effort reads must pass the same check once the faults are over. Before that, they and eventual reads must be answered in time and show data that some node held. A node that does not hold the range may then fail with `Unavailable`. Once the faults are over, it must answer as well. At the end, the test compares the holders of every range with the placement that it expects, with the new node in the place of the lost one. The test also checks that the replicas of a range hold the same data whenever they reach the same log entry.

The simulated nodes encode and decode their messages like real ones, because a follower stores the bytes that it received. They do not group them.

`NodeListChecks` keeps its own record of every list that a node was told, also across power losses. A run fails if a node goes by an older list than it was told, if two lists with one version differ, if a newer list turns a leaving node active, or if a node takes a message from a sender that its newest list excludes. It also fails if a vote or an acknowledged entry of a node counts after that node has lost its data. `NodeListSimulationTest` uses these checks for single cases, such as a power loss before and after the record of a new node is stored.

The simulated cluster takes a snapshot every 20 entries and sends one key per message. Nodes therefore fetch data often. Other writes land while they do.

`PartialPlacementTest` and `PartialReplacementTest` create single cases with three copies on five nodes. Nodes without the cluster range change the list of the nodes. Two ranges lose their majority while calls to the others go on. A new node gets the two halves of a split in either order, loses power right after it has stored a new range, or hears an outdated report. `ReplacementCrashTest` cuts the power at every step of a replacement, with three and with five nodes. `RemoteRangesTest` covers the calls for ranges held elsewhere.

`LeavingNodesTest` covers changes of leader, old reports, splits and simultaneous removals. `RemovalSimulationTest` removes a healthy and a dead node while a caller loses power and clients write. `ServerReplacementTest` starts a new server and removes a dead founder through the admin command.

In a fourth of the runs with three copies on five nodes, the cluster plans its changes itself. A node joins, another one is lost for good and a third one is removed, each at a random moment during the faults. The removed node comes back later and has to stop. A node counts as lost after ten seconds there, so nodes that are only cut off often lose their ranges too. At the end, every range must be complete without the lost and the removed node, and the loads must be as close together as [the planner promises](#planning-the-changes). `PlanningPropertyTest` checks the decision alone in 3,000 random clusters of three to nine nodes. It takes the real steps of the plans on a model of the members, and no range may have fewer usable copies afterwards. The planning must also come to an end. `PlannedChangesTest`, `RangePlannerTest` and `PlannerSimulationTest` cover single cases, and `SpreadToNewNodeTest` adds a fourth node to three real ones.

In another fourth of these runs, ranges move between random nodes, up to four at once and also during the faults. Some of them come back to a node that had them before. At the end, no node may hold data outside its ranges. `MovedRangeTest` moves a range away and back under load and cuts the power at many moments of the deletion. `MissedSplitRemovalTest` covers nodes that missed a split and then lost one of the two ranges. `MoveConflictTest` lets a move meet a replacement and the sharing out of the leaders.

`RangeSimulationTest` uses the same cluster for single cases with several ranges, such as a node that fell behind in only one of them. `AutomaticSplitTest` fills a range until it splits by itself. `SplitSimulationTest` does the same for splits that a caller asks for. It crashes a node that missed one or two splits at many moments while it catches up, and it loses the only node that had applied a split.

`ProcessClusterTest` runs three or five nodes with three ranges in separate processes with real clocks and connections. The clients split these ranges while they read and write. It ends them with SIGKILL, one at a time or all together, stops the leader with SIGTERM and freezes the leader with SIGSTOP while clients read and write. The test fails if no other node takes over from the frozen leader, or if a process stops by itself. The same check then decides whether the answers are linearizable. A killed process does not lose what it handed to the operating system, so this test says nothing about power loss.

Three subclasses run this test. In `ServerClusterTest` the processes are servers, and the clients connect over the network. `PartialServerClusterTest` does the same with five servers and three copies. In `EmbeddedClusterTest` they are applications with a node inside, and each application calls its own node. A killed application takes its running calls with it. Each process therefore records its calls in a file before it sends them.

Only `EmbeddedClusterTest` calls a leader directly after it was frozen. The clients of a server move on to another one before that.

The simulation does not reliably catch every storage bug. It never cuts the power between two syncs of one Raft task. Separate tests cover an unsynced vote, an entry applied twice, a sync that never reaches the disk, a power loss while received data is installed, and a log that ends in the middle of a split.

It also rarely reaches the moment when a replaced leader still believes that it leads. `AnyNodeTest` creates that moment and checks that neither the old leader nor its last follower answers a strong read. The same test covers a read that starts while an older answer from the leader is on its way. The random calls of the simulation are too far apart for that. Every few seconds it therefore delays the messages to one node, and reads a key there before and after another node writes it.

Syncs take no time in the random runs. `ElectionTest` runs nodes whose syncs take 250 ms each.

The simulation runs on one thread. Seven tests therefore use real threads. `ConcurrentReadsTest` reads while entries are applied, while all data is replaced and while the database closes. `SharedSyncTest` decides when each sync ends. `NodeReplicasTest` writes to eight ranges at once and cuts the power while they share syncs. `SeveralRangesTest` runs three nodes and keeps one range busy while the others work. `SplitReplicasTest` splits the range of one node 99 times while clients use it, stops nodes during splits and cuts the power right after one. `GroupedWritesTest` sends hundreds of writes at once through three nodes, some of which must fail. It also cuts the power of all three under load and looks for every acknowledged write. `SplitNodesTest` splits ranges of three nodes while one of them closes and comes back.
