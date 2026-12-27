# Project rules

Stoneforge is a distributed RocksDB: an ordered key-value store replicated with Raft. It runs as a server or as a library inside another JVM process.

- Keep SQL, tables, schemas, secondary indexes and transactions wider than one write out of this repository. They belong in Ironclad, a separate database built on Stoneforge.
- Server mode and library mode share the code in `core` and pass the same tests.
- `core` holds the store API, Raft, RocksDB and the traffic between nodes. `client` holds `RemoteStore` and `store.proto`. `server` holds only the process, its settings and the service for clients. `benchmark` holds the load tool. `microraft` holds the source of MicroRaft.
- Create a module when it has code to hold.
- Change `microraft` only to fix a bug that Stoneforge meets. Add a test for it there and list the change in `microraft/README.md`. The Kotlin rules below do not apply to that code.

## Sources of truth

- `docs/design.md` describes what the code does today. Update it in the change that alters the behavior.
- `docs/decisions.md` records choices that would be expensive to reverse, one short entry each.
- `docs/roadmap.md` lists the build order and what is done.
- `gradle/libs.versions.toml`, the Gradle wrapper and the JDK toolchain in the build files own every version. Wait seven days after a release before using it, except for urgent security fixes.
- Add a design document only with the code that uses it. Do not commit review reports, audit reports or reviews of reviews.

## Working commands and validation

- `./gradlew build` compiles everything and runs every test. CI runs the same tasks in two jobs, one of them for the tests of `microraft`.
- `./gradlew :core:test --tests '*RocksRaftStoreTest'` runs one test class.
- `./gradlew :core:test --tests '*ClusterSimulationTest' -Pstoneforge.simulation.seeds=N` checks N simulated histories. Add `-Pstoneforge.simulation.firstSeed=S` with `seeds=1` to replay seed S.
- A task is done when a test shows the behavior working. Empty interfaces and placeholder modules do not count.
- Any change to writes, recovery or replication needs a test that crashes a node. Use `copyAfterPowerLoss` for one database and `ClusterSimulationTest` for the cluster.
- Treat a failing seed as a safety bug until a replay explains it. Never skip a seed or loosen the checker to get a pass.
- When you change the checker or the simulation, plant a known bug in a scratch copy and confirm the tests still catch it.
- Production code in `core` takes its clock, randomness, executor and transport from the caller, so that the simulation controls them.
- Do not let a test depend on how fast the machine is. In `core`, use the simulated clock. In tests with real processes or connections, wait for a condition with a time limit, such as `awaitConnections`.
- Keep unsynced writes well below 1 MiB in tests that call `copyAfterPowerLoss`. RocksDB writes a full buffer to disk by itself.
- Back a claim about speed with runs of the load tool before and after the change, on the same machine and with the same options. Alternate the two builds.

## Storage and threads

- One thread applies the log and changes a replica's state. Reads run on any thread and go through `NodeDatabase.read`, which keeps them away from a closed database. Replace data only inside `NodeDatabase.exclusively`.
- Touching a closed RocksDB object crashes the JVM. Close every iterator, batch, snapshot and options object, and end all other work on the database before `NodeDatabase.close`.
- Call `iterator.status()` after a loop over an iterator. A failed read otherwise looks like the end of the data.
- Never hold a lock while completing a caller's future or sending a message.
- Stop the node when its storage fails or an entry cannot be applied. Continuing would let its data differ from the others.

## Compatibility

- Never reuse or renumber a field in a `.proto` file. If a message changes its meaning, give the call a new name, so that an old client gets an error instead of a wrong answer.
- Never send a write again once it may have reached a node. Report `OutcomeUnknown`.
- Return a server's own failures inside a normal answer. The client treats every gRPC error on a write as an unknown outcome.
- Keep keys and values out of logs and messages.

## Kotlin

- Follow the official Kotlin style. Separate the steps of a function with one blank line.
- Make declarations `internal` or `private` unless applications need them.
- Avoid `!!`. Use `checkNotNull` or `requireNotNull` with a message.
- Keep one concept per file and files under about 300 lines. Put code in the package of what it does, not in `utils` or `common`.
- Name tests with a sentence in backticks that states the behavior.

## Authority and Git

- The maintainer approves scope, dependencies, on-disk format changes and merges.
- Commit and push only when the maintainer asks. Work on a branch and merge to `main` through a pull request with passing CI.
- `archive/pre-redesign` keeps the code and documents from before the redesign. Read it for history and do not build on it.

## Replaced pack rules

These pack sections are disabled.

- Core "Copy and design work", because this project has no user interface.
- Core "Spacing within functions" and "Files and folders". The Kotlin section above replaces them.
- Core "Prototypes and shipping" and "Toolchains and scaffolds". The sections on validation and sources of truth replace them.
- Agent workflow "Documents and references", "Delegation and review" and "Handoff". They describe how one maintainer works with agents, not this project.
- Git hygiene "Branches and releases". No branch deploys, and there are no releases yet.
