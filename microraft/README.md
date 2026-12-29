# MicroRaft in Stoneforge

This module is a copy of the `microraft` module of [MicroRaft](https://github.com/MicroRaft/MicroRaft) 0.9, tag `v0.9`, commit `c091343`. It is licensed under the [Apache License 2.0](LICENSE). See also the [notice](NOTICE).

Stoneforge uses the copy because it needs fixes that no release contains. [Decision 15](../docs/decisions.md#15-the-source-of-microraft-is-part-of-this-repository) explains the choice.

## Changes to the source

| File | Change |
| --- | --- |
| `impl/handler/PreVoteResponseHandler.java` | A node takes over the later term that a refused pre-vote names. Before, two of three nodes could refuse to elect each other forever. |
| `impl/PreVoteTermTest.java` | New tests for that fix. |
| `impl/RaftNodeImpl.java` | A leader refuses a change of the members while it hands over the leadership. Before, the change could remove the target of the transfer, and the transfer then failed without an end, so that the leader refused all writes. |
| `impl/RaftNodeImpl.java`, `impl/task/TransferLeadershipTask.java`, `impl/handler/AppendEntriesSuccessResponseHandler.java` | A leader that hands over the leadership asks the target to take over as soon as the last entry of its log is committed, and again when the target confirms that it has that entry. Before, it asked only once a second, and refused all writes until then. |
| `impl/LeadershipTransferTest.java` | New tests for these two fixes. |
| `impl/handler/VoteRequestHandler.java`, `impl/state/RaftState.java` | A node saves a new term and its vote in that term together. Before, it waited for the disk twice, and with a slow disk the vote arrived too late. |
| `impl/RaftNodeImpl.java`, `impl/state/RaftState.java` | A candidate waits between one and two election timeouts for votes, and twice as long after each of the first two rounds that bring no leader. Before, it always waited one timeout and at most 0.1 s more. No election could succeed while votes took longer than that, and several candidates often started together and split the votes. |
| `impl/task/LeaderElectionTimeoutTask.java` | The timeout of an earlier election round no longer ends the current one. |
| `impl/ElectionTimingTest.java` | New tests for how a term and a vote are saved and for that timeout. `ElectionTest` in `core` tests the longer waits. |
| `impl/LaggingStateMachineQueryTest.java` | One test waits for the first commit of the new leader. It failed about once in 800 runs without that. |
| `impl/RaftStoreFailureTest.java` | One test waits for the report of a terminated node. The node publishes it just after it changes its status. |
| `impl/RestoredPromotionTest.java` | A new test that shows an open bug. A node that crashes while it installs a snapshot with its own promotion to a voter cannot start again. Stoneforge avoids it, because `RocksRaftStore` reads from the stored members whether the node votes. |
| `build.gradle.kts`, `src/test/resources` | Replaced to fit the build of Stoneforge. |

To see all changes, compare `src` with the same folder at the tag.

## Tests

`./gradlew :microraft:test` runs MicroRaft's own tests. `./gradlew build` includes them.
