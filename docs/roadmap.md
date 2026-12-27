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
| 11 | A caller replaces a node that is lost | Done, tested by `ReplaceNodeTest`, `ReplacementSimulationTest`, `ReplacementCrashTest`, `MissedSplitReplacementTest`, `NodeInstanceTest`, `NodeJoiningTest` and `ServerReplacementTest` |

The `benchmark` module measures a running cluster. See [benchmarks](benchmarks.md) for measurements on rented servers against etcd, TiKV and FoundationDB.

Merging ranges, changing the number of nodes, placement, backup, authentication and rolling upgrades have no design yet. They come after the first milestone.
