# Roadmap

The first milestone is three nodes that hold the same data and keep every acknowledged write through crashes.

| Step | Outcome | Status |
| --- | --- | --- |
| 1 | Three simulated replicas survive power loss, network splits and lost messages | Done, tested by `ClusterSimulationTest` |
| 2 | Snapshots shorten the log, and a node that fell far behind fetches the data | Done, tested by `ClusterSimulationTest` and `DataTransferTest` |
| 3 | Three server processes and their clients talk over gRPC, and no acknowledged write is lost when processes are killed under load | Done, tested by `ServerClusterTest` |
| 4 | Library mode passes the same tests as server mode | Done, tested by `EmbeddedClusterTest` |
| 5 | Every node accepts every call, and a read chooses its consistency | Done, tested by `ClusterSimulationTest`, `AnyNodeTest`, `CallRouterTest`, `ServerClusterTest` and `EmbeddedClusterTest` |
| 6 | An experiment runs 1,000 idle ranges on one node before designing range splitting | Done, see [decision 12](decisions.md#12-one-raft-group-and-one-virtual-thread-per-range) |
| 7 | A node runs several ranges | Done, tested by `ClusterSimulationTest`, `RangeSimulationTest`, `RangeDataTest`, `NodeReplicasTest`, `SeveralRangesTest`, `ServerClusterTest` and `EmbeddedClusterTest` |
| 8 | A caller splits a range while the cluster runs | Done, tested by `ClusterSimulationTest`, `SplitSimulationTest`, `SplitDataTest`, `SplitReplicasTest`, `SplitNodesTest`, `RemoteStoreTest`, `ServerClusterTest` and `EmbeddedClusterTest` |
| 9 | The nodes share out the leaders of the ranges | Done, tested by `ClusterSimulationTest`, `LeadershipSimulationTest`, `LeadershipTransferTest` and `LeaderBalancerTest` |
| 10 | Ranges that grow too large split by themselves | Done, tested by `ClusterSimulationTest`, `AutomaticSplitTest`, `RangeSplitterTest`, `SplitDataTest`, `SplitSearchTest`, `StoneforgeNodeTest` and `ServerConfigTest` |
| 11 | A caller can remove a node that is lost | Done, tested by `ClusterSimulationTest`, `RemoveNodeTest`, `RemovalSimulationTest`, `NodeRemovalTest`, `LeavingNodesTest`, `RemoveNodeCommandTest` and `ServerReplacementTest` |

The `benchmark` module measures a running cluster. See [benchmarks](benchmarks.md) for measurements on rented servers against etcd, TiKV and FoundationDB.

## More nodes than copies

The second milestone is a cluster with more nodes than each range has copies, so that more nodes hold more data.

| Step | Outcome | Status |
| --- | --- | --- |
| 1 | The cluster keeps a replicated list of its nodes, and a node can belong to it without holding a range | Done, tested by `ClusterSimulationTest`, `NodeListSimulationTest`, `NodeRegistryTest`, `StoredNodeListTest`, `OwnRegistrationTest`, `NodeJoiningTest` and `RemoveNodeTest`. See [decision 19](decisions.md#19-the-cluster-keeps-a-list-of-its-nodes-in-a-range-of-its-own) |
| 2 | A node holds only some of the ranges and still accepts every call | Done, tested by `ClusterSimulationTest`, `PartialPlacementTest`, `PartialReplacementTest`, `RemoteRangesTest`, `ReplacementCrashTest`, `MissingReplicasTest`, `LeavingNodesTest`, `PartialServerClusterTest` and `ServerReplacementTest`. See [decision 20](decisions.md#20-every-node-knows-where-every-range-is) |
| 3 | A range moves from one node to another while clients use it | Done, tested by `ClusterSimulationTest`, `MoveSimulationTest`, `MovedRangeTest`, `MoveConflictTest`, `MissedSplitRemovalTest`, `ReplicaDeletionTest`, `LeavingReplicaTest`, `RangeChangesTest` and `MoveTest`. See [decision 21](decisions.md#21-every-copy-of-a-range-has-a-number-of-its-own) |
| 4 | The leader of the internal range plans the moves, so that the nodes hold about the same amount of data, and replaces the copies of nodes that are lost | Done, tested by `ClusterSimulationTest`, `PlannerSimulationTest`, `PlanningPropertyTest`, `PlannedChangesTest`, `RangePlannerTest`, `NodeContactsTest`, `RangeSizesTest`, `SpreadToNewNodeTest` and `ServerConfigTest`. See [decision 22](decisions.md#22-the-node-that-leads-the-list-of-nodes-plans-the-changes) |
| 5 | Measurements show what more nodes bring | Planned |

Merging ranges, backup, authentication and rolling upgrades have no design yet.
