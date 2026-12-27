# MicroRaft in Stoneforge

This module is a copy of the `microraft` module of [MicroRaft](https://github.com/MicroRaft/MicroRaft) 0.9, tag `v0.9`, commit `c091343`. It is licensed under the [Apache License 2.0](LICENSE). See also the [notice](NOTICE).

Stoneforge uses the copy because it needs a fix that no release contains. [Decision 15](../docs/decisions.md#15-the-source-of-microraft-is-part-of-this-repository) explains the choice.

## Changes to the source

| File | Change |
| --- | --- |
| `impl/handler/PreVoteResponseHandler.java` | A node takes over the later term that a refused pre-vote names. Before, two of three nodes could refuse to elect each other forever. |
| `impl/PreVoteTermTest.java` | New tests for that fix. |
| `impl/LaggingStateMachineQueryTest.java` | One test waits for the first commit of the new leader. It failed about once in 800 runs without that. |
| `impl/RaftStoreFailureTest.java` | One test waits for the report of a terminated node. The node publishes it just after it changes its status. |
| `impl/RestoredPromotionTest.java` | A new test that shows an open bug. A node that crashes while it installs a snapshot with its own promotion to a voter cannot start again. Stoneforge avoids it, because `RocksRaftStore` reads from the stored members whether the node votes. |
| `build.gradle.kts`, `src/test/resources` | Replaced to fit the build of Stoneforge. |

To see all changes, compare `src` with the same folder at the tag.

## Tests

`./gradlew :microraft:test` runs MicroRaft's own tests. `./gradlew build` includes them.
