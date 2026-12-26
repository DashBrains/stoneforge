# Many ranges on one node

This is throwaway code for one experiment. Do not build on it. It runs three nodes on one machine, each with many Raft groups that share one RocksDB database and one connection to each other node.

Each case is `ranges/threads/messages`. Threads are `own` (one per range), `shared` (a pool with one thread per core) or `virtual` (a virtual thread per range). Messages are `single` or `grouped`.

```sh
export JAVA_HOME=...  # JDK 25
./gradlew :core:rangeExperimentClasspath
c="--share-syncs --snapshot-entries 1000"
python3 experiments/ranges/measure.py startup 1000/virtual/single 1000/shared/single $c
python3 experiments/ranges/measure.py power 1000/virtual/single 5000/virtual/single $c
python3 experiments/ranges/measure.py idle 1000/virtual/single $c --recover 1000/virtual/single
python3 experiments/ranges/measure.py load 1/virtual/single 1000/virtual/single $c
```

`power` kills all three nodes and starts them again together. `--recover` kills the node that leads the most ranges.
