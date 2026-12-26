# Project rules

Stoneforge is a distributed RocksDB: an ordered key-value store replicated with Raft. It runs as a server or as a library inside another JVM process.

- Keep SQL, tables, schemas, secondary indexes and transactions wider than one write out of this repository. They belong in Ironclad, a separate database built on Stoneforge.
- Server mode and library mode share the code in `core` and pass the same tests. `server` holds only process and network code.
- Create a module when it has code to hold. `client` is added together with the network API.

## Sources of truth

- `docs/design.md` describes what the code does today. Update it in the change that alters the behavior.
- `docs/decisions.md` records choices that would be expensive to reverse, one short entry each.
- `docs/roadmap.md` lists the build order and what is done.
- `gradle/libs.versions.toml`, the Gradle wrapper and the JDK toolchain in the build files own every version.
- Add a design document only with the code that uses it. Do not commit review reports, audit reports or reviews of reviews.

## Working commands and validation

- `./gradlew build` compiles everything and runs every test. CI runs the same command.
- `./gradlew :core:test --tests '*RocksRaftStoreTest'` runs one test class.
- `./gradlew :core:test --tests '*ClusterSimulationTest' -Pstoneforge.simulation.seeds=N` checks N simulated histories. Add `-Pstoneforge.simulation.firstSeed=S` with `seeds=1` to replay seed S.
- A task is done when a test shows the behavior working. Empty interfaces and placeholder modules do not count.
- Any change to writes, recovery or replication needs a test that crashes a node. Use `copyAfterPowerLoss` for one database and `ClusterSimulationTest` for the cluster.
- Treat a failing seed as a safety bug until a replay explains it. Never skip a seed or loosen the checker to get a pass.
- When you change the checker or the simulation, plant a known bug in a scratch copy and confirm the tests still catch it.
- Production code in `core` takes its clock, randomness, executor and transport from the caller, so that the simulation controls them.

## Authority and Git

- The maintainer approves scope, dependencies, on-disk format changes and merges.
- Commit and push only when the maintainer asks. Work on a branch and merge to `main` through a pull request with passing CI.
- `archive/pre-redesign` keeps the code and documents from before the redesign. Read it for history and do not build on it.

## Replaced pack rules

- The core section "Copy and design work" is disabled. This project has no user interface.
