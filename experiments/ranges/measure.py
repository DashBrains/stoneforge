#!/usr/bin/env python3
"""Drive three localhost JVMs and keep raw observations, histograms and JVM logs."""

import argparse
import concurrent.futures
from contextlib import contextmanager
import fcntl
import http.client
import json
import os
from pathlib import Path
import shutil
import signal
import socket
import statistics
import subprocess
import tempfile
import time
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parents[2]
SCRATCH = Path(tempfile.gettempdir()) / "stoneforge-ranges"
JAVA_HOME = Path(os.environ["JAVA_HOME"])
MAIN = "com.dashbrains.stoneforge.experiment.RangeExperimentKt"
NODES = (1, 2, 3)
STATUS = ("time_ns", "cpu_ns", "frames", "bytes", "changes", "heap_bytes",
          "heap_max_bytes", "threads", "wal_syncs", "started", "started_ms", "wal_flush_us")


def now_ms():
    return time.time_ns() / 1e6



def jcmd(pid, *args):
    return subprocess.check_output(
        [JAVA_HOME / "bin/jcmd", "-J-Xmx256m", str(pid), *map(str, args)],
        cwd=SCRATCH, stderr=subprocess.STDOUT, text=True, timeout=30,
    )


def ports():
    for _ in range(20):
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            base = probe.getsockname()[1]
        if base > 65531:
            continue
        checks = []
        try:
            for n in NODES:
                listener = socket.socket()
                checks.append(listener)
                listener.bind(("127.0.0.1", base + n))
            return base
        except OSError:
            pass
        finally:
            for listener in checks:
                listener.close()
    raise RuntimeError("could not find three free ports")


class Cluster:
    def __init__(self, output, n, threads, messages, args):
        self.output = output
        self.classpath = (ROOT / "core/build/range-experiment-classpath").read_text().strip()
        self.data = Path(tempfile.mkdtemp(prefix="data-", dir=SCRATCH))
        self.args = args
        self.start_progress = []
        self.n = n
        self.threads = threads
        self.messages = messages
        self.peers = ports()
        self.controls = ports()
        while abs(self.peers - self.controls) < 4:
            self.controls = ports()
        self.processes = {}
        self.launches = {}
        self.pool = concurrent.futures.ThreadPoolExecutor(3)

    def start(self, node, *, restarted=False):
        shared_lib = self.data / f"lib-{node}"
        shared_lib.mkdir(exist_ok=True)
        command = [
            JAVA_HOME / "bin/java", "-Xmx3g", "--enable-native-access=ALL-UNNAMED",
            f"-Djava.io.tmpdir={self.data}", f"-XX:ErrorFile={self.output}/hs_err_pid%p.log",
            f"-Dstoneforge.range.receiveWindow={self.args.receive_window}",
            f"-Dstoneforge.range.startBatch={self.args.restart_batch if restarted else self.args.start_batch}",
            f"-Dstoneforge.range.shareSyncs={str(self.args.share_syncs).lower()}",
            f"-Dstoneforge.range.snapshotEntries={self.args.snapshot_entries}",
            f"-Dstoneforge.range.electionMs={self.args.election_ms}",
            f"-Dstoneforge.range.startStepMs={self.args.start_step_ms}",
            "-cp", self.classpath, MAIN, str(node), str(self.n), self.threads, self.messages,
            str(self.peers), str(self.controls), str(self.data / f"node-{node}"),
        ]
        suffix = "-restarted" if restarted else ""
        with (self.output / f"node-{node}{suffix}.log").open("w") as log:
            self.launches[node] = now_ms()
            self.processes[node] = subprocess.Popen(
                command, cwd=self.data, stdout=log, stderr=subprocess.STDOUT,
                env={**os.environ, "ROCKSDB_SHAREDLIB_DIR": str(shared_lib)},
            )

    def stop(self, node):
        process = self.processes.pop(node)
        if process.poll() is None:
            process.kill()
        return process.wait(timeout=10)

    def close(self):
        try:
            for node in list(self.processes):
                self.stop(node)
        finally:
            self.pool.shutdown(wait=True, cancel_futures=True)
            shutil.rmtree(self.data)

    def verify_live(self):
        for node, process in self.processes.items():
            if process.poll() is not None:
                raise RuntimeError(f"node {node} exited {process.returncode}, see {self.output}")

    def get(self, node, path, timeout=3):
        url = f"http://127.0.0.1:{self.controls + node}{path}"
        try:
            with urllib.request.urlopen(url, timeout=timeout) as reply:
                return reply.read().decode()
        except urllib.error.HTTPError as failure:
            raise RuntimeError(f"node {node} {path}: {failure.read().decode()}") from failure

    def all(self, fn, nodes=None):
        nodes = list(self.processes if nodes is None else nodes)
        tasks = {node: self.pool.submit(fn, node) for node in nodes}
        return {node: future.result() for node, future in tasks.items()}

    def status(self, node):
        return dict(zip(STATUS, map(int, self.get(node, "/status").split()), strict=True))

    def groups(self, node):
        values = [line.split() for line in self.get(node, "/groups").splitlines()]
        if any(running != "true" for _, _, running in values):
            raise RuntimeError(f"node {node} has a stopped range")
        return [(int(leader), int(applied)) for leader, applied, _ in values]

    def view(self):
        groups = self.all(self.groups)
        leaders = {}
        for group, rows in enumerate(zip(*groups.values(), strict=True), start=1):
            candidates = [(node, elected, applied)
                          for node, (elected, applied) in zip(groups, rows, strict=True) if elected]
            if len(candidates) == 1:
                leaders[group] = candidates[0]
        return groups, leaders

    def wait(self, condition, timeout=90, interval=0.1):
        until = time.monotonic() + timeout
        while time.monotonic() < until:
            self.verify_live()
            try:
                result = condition()
                if result is not None:
                    return result
            except (urllib.error.URLError, TimeoutError, ConnectionResetError, http.client.RemoteDisconnected, http.client.BadStatusLine):
                pass
            time.sleep(interval)
        raise RuntimeError(f"condition timed out after {timeout} s, see {self.output}")

    def settled(self):
        groups, leaders = self.view()
        state = self.all(self.status)
        since = now_ms() - min(self.launches.values())
        if not self.start_progress or since - self.start_progress[-1]["ms"] > 5000:
            self.start_progress.append(dict(ms=since, leaders=len(leaders), spread=spread(leaders),
                                            started=[item["started"] for item in state.values()],
                                            syncs=[item["wal_syncs"] for item in state.values()]))
        if len(leaders) == self.n and all(item["started"] == self.n and item["started_ms"] for item in state.values()):
            if all(applied >= 1 for _, _, applied in leaders.values()):
                return groups, leaders, state
        return None


def spread(leaders):
    return [sum(node == owner for owner, _, _ in leaders.values()) for node in NODES]


def creation(cluster):
    _, leaders, status = cluster.wait(cluster.settled, timeout=cluster.args.start_timeout)
    start = min(cluster.launches.values())
    per_node = []
    for node in NODES:
        intervals = sorted(tuple(map(int, line.split()))
                           for line in cluster.get(node, "/sync").splitlines())
        total = sum(end - begin for begin, end in intervals)
        union = 0
        covered = 0
        for begin, end in intervals:
            union += end - max(begin, covered) if end > covered else 0
            covered = max(covered, end)
        per_node.append(dict(
            node=node, sync_calls=len(intervals), sync_sum_ms=total / 1e6,
            sync_union_ms=union / 1e6, sync_mean_ms=(total / len(intervals) / 1e6 if intervals else 0),
            started_ms=status[node]["started_ms"] - cluster.launches[node],
            wal_syncs_at_all_leaders=status[node]["wal_syncs"],
            wal_flush_sum_ms=status[node]["wal_flush_us"] / 1000,
        ))
    return dict(elected_ms=max(timestamp for _, timestamp, _ in leaders.values()) - start,
                committed_observed_ms=now_ms() - start, spread=spread(leaders), nodes=per_node)


def idle(cluster, settle_seconds, seconds):
    time.sleep(settle_seconds)
    memory = {}
    for node, process in cluster.processes.items():
        pid = process.pid
        if cluster.n == 1000:
            result = jcmd(pid, "GC.class_histogram")
            (cluster.output / f"histogram-{node}.txt").write_text(result)
        else:
            jcmd(pid, "GC.run")
        state = cluster.status(node)
        rss_kib = int(subprocess.check_output(["ps", "-o", "rss=", "-p", str(pid)]).strip())
        memory[node] = {key: state[key] for key in ("heap_bytes", "heap_max_bytes", "threads")}
        memory[node]["rss_kib"] = rss_kib

    # Give any full-GC scheduling disruption time to clear before the idle window.
    time.sleep(min(settle_seconds, 2))
    before = cluster.all(cluster.status)
    _, leaders = cluster.view()
    time.sleep(seconds)
    after = cluster.all(cluster.status)
    _, final_leaders = cluster.view()
    assert len(leaders) == len(final_leaders) == cluster.n
    for node in NODES:
        a, b = before[node], after[node]
        wall_ns = b["time_ns"] - a["time_ns"]
        memory[node].update(
            elapsed_seconds=wall_ns / 1e9, cpu_core_pct=100 * (b["cpu_ns"] - a["cpu_ns"]) / wall_ns,
            frames_per_sec=(b["frames"] - a["frames"]) * 1e9 / wall_ns,
            grpc_bytes_per_sec=(b["bytes"] - a["bytes"]) * 1e9 / wall_ns,
            changes=b["changes"] - a["changes"], leaders=spread(final_leaders)[node - 1],
        )
    return dict(nodes=list(memory.values()), start_spread=spread(leaders), end_spread=spread(final_leaders))


def failover(cluster):
    _, leaders = cluster.view()
    assert len(leaders) == cluster.n
    victim = max(NODES, key=lambda node: spread(leaders)[node - 1])
    survivors = tuple(node for node in NODES if node != victim)
    lost = {group for group, (node, _, _) in leaders.items() if node == victim}
    previous = cluster.all(cluster.status, survivors)
    peaks = {node: 0.0 for node in survivors}
    combined_peak = 0.0
    samples = []
    killed_at = now_ms()
    assert cluster.stop(victim) == -signal.SIGKILL

    def recover():
        nonlocal previous, combined_peak
        groups, view = cluster.view()
        status = cluster.all(cluster.status)
        simultaneous = []
        for node, state in status.items():
            a, b = previous[node], state
            cpu = 100 * (b["cpu_ns"] - a["cpu_ns"]) / (b["time_ns"] - a["time_ns"])
            peaks[node] = max(cpu, peaks[node])
            simultaneous.append(cpu)
        previous = status
        combined_peak = max(combined_peak, sum(simultaneous))
        samples.append([now_ms() - killed_at, len(view), sum(simultaneous)])
        if len(view) == cluster.n and all(view[group][1] > killed_at for group in lost):
            if all(view[group][2] > leaders[group][2] for group in lost):
                return groups, view, status
        return None

    before_syncs = {node: previous[node]["wal_syncs"] for node in survivors}
    try:
        _, elected, recovered = cluster.wait(recover, timeout=40, interval=0.2)
    finally:
        (cluster.output / "failover-progress.json").write_text(json.dumps(
            dict(victim=victim, lost=len(lost), samples=samples), indent=2) + "\n")
    lost_times = [elected[group][1] - killed_at for group in lost]
    all_times = [max(0, elected[group][1] - killed_at) for group in elected]
    recovered_ms = max(all_times)
    commit_observed_ms = now_ms() - killed_at

    # Put a distinct marker in each range while the victim is offline.
    def write_markers(node):
        groups = [str(group) for group, (owner, _, _) in elected.items() if node == owner]
        return int(cluster.get(node, "/mark?" + ",".join(groups), timeout=60)) if groups else 0

    marks = cluster.all(write_markers)
    assert sum(marks.values()) == cluster.n
    _, marked = cluster.view()
    assert len(marked) == cluster.n

    cluster.start(victim, restarted=True)
    restart = cluster.launches[victim]

    def caught_up():
        status = cluster.status(victim)
        if status["started"] < cluster.n or not status["started_ms"]:
            return None
        groups = cluster.groups(victim)
        if not all(applied >= marked[group][2] for group, (_, applied) in enumerate(groups, start=1)):
            return None
        return status

    ready = cluster.wait(caught_up)
    eventual = int(cluster.get(victim, "/verify?eventual", timeout=30)) - restart
    strong = int(cluster.get(victim, "/verify?strong", timeout=45)) - restart
    return dict(victim=victim, lost=len(lost), lost_median_ms=statistics.median(lost_times),
                all_median_ms=statistics.median(all_times), last_election_ms=recovered_ms,
                last_commit_observed_ms=commit_observed_ms, peak_core_pct=peaks,
                survivors_peak_core_pct=combined_peak,
                wal_syncs={node: recovered[node]["wal_syncs"] - before_syncs[node] for node in survivors},
                restart_local_serve_ms=ready["started_ms"] - restart, restart_eventual_verified_ms=eventual,
                restart_strong_verified_ms=strong, markers_verified=cluster.n, samples=samples)


def power(cluster):
    """Kills all nodes at once and starts them again together."""
    for node in NODES:
        cluster.stop(node)
    begin = now_ms()
    for node in NODES:
        cluster.start(node, restarted=True)
    samples = []

    def elected():
        try:
            _, view = cluster.view()
        except Exception:
            return None
        samples.append([round(now_ms() - begin), len(view)])
        return True if len(view) == cluster.n else None

    try:
        cluster.wait(elected, timeout=45, interval=0.5)
        return dict(all_elected_ms=now_ms() - begin, samples=samples[::3])
    except RuntimeError:
        return dict(all_elected_ms=None, samples=samples[::5])


def load(cluster):
    _, leaders = cluster.view()
    assert len(leaders) == cluster.n
    node, _, _ = leaders[1]
    values = cluster.get(node, "/load", timeout=45).split()
    keys = ("writes", "failures", "writes_per_sec", "p50_ms", "p95_ms", "p99_ms")
    return dict(node=node, **dict(zip(keys, map(float, values), strict=True)))


def profile(cluster, seconds):
    _, leaders = cluster.view()
    node = max(NODES, key=lambda candidate: spread(leaders)[candidate - 1])
    time.sleep(10)
    output = cluster.output / "idle.jfr"
    pid = cluster.processes[node].pid
    result = jcmd(pid, "JFR.start", "name=idle", "settings=profile")
    (cluster.output / "jfr-start.txt").write_text(result)
    time.sleep(seconds)
    result = jcmd(pid, "JFR.stop", "name=idle", f"filename={output}")
    (cluster.output / "jfr-stop.txt").write_text(result)
    assert output.stat().st_size > 0
    return dict(path=str(output), node=node, leaders=spread(leaders)[node - 1])


def trial(output, n, threads, messages, args):
    cluster = Cluster(output, n, threads, messages, args)
    mode = args.mode
    result = dict(n=n, threads=threads, messages=messages, mode=mode, output=str(output),
                  receive_window=args.receive_window, start_batch=args.start_batch, start_step_ms=args.start_step_ms,
                  share_syncs=args.share_syncs)
    try:
        for node in NODES:
            cluster.start(node)
        result["creation"] = creation(cluster)
        if mode in ("idle", "smoke"):
            result["idle"] = idle(cluster, args.settle, args.seconds)
        case_key = f"{n}/{threads}/{messages}"
        if mode in ("full", "smoke") and n > 1 or case_key in args.recover:
            if "idle" not in result:
                time.sleep(args.settle)
            result["failover"] = failover(cluster)
        if mode in ("load", "smoke"):
            time.sleep(args.settle)
            result["load"] = load(cluster)
        if mode == "power":
            time.sleep(3)
            result["power"] = power(cluster)
        if mode == "profile":
            result["profile"] = profile(cluster, args.seconds)
    except Exception as failure:
        result["error"] = repr(failure)
    finally:
        cluster.close()
    result["start_progress"] = cluster.start_progress
    (output / "result.json").write_text(json.dumps(result, indent=2) + "\n")
    return result


def cases(args):
    if args.cases:
        for case in args.cases:
            n, threads, messages = case.split("/")
            yield int(n), threads, messages
    else:
        for n in (1, 100, 1000):
            for threads, messages in (("shared", "single"), ("shared", "grouped"), ("own", "single")):
                yield n, threads, messages


def interrupted(signum, frame):
    raise SystemExit(128 + signum)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("mode", choices=("idle", "full", "load", "profile", "smoke", "startup", "power"))
    parser.add_argument("cases", nargs="*", help="Each case is N/threads/messages")
    parser.add_argument("--repeat", type=int, default=2)
    parser.add_argument("--seconds", type=int, default=30)
    parser.add_argument("--settle", type=int, default=10)
    parser.add_argument("--receive-window", type=int, default=256)
    parser.add_argument("--share-syncs", action="store_true")
    parser.add_argument("--recover", action="append", default=[], help="Also kill and restart a node in this case")
    parser.add_argument("--snapshot-entries", type=int, default=50_000)
    parser.add_argument("--election-ms", type=int, default=500)
    parser.add_argument("--restart-batch", type=int, default=0)
    parser.add_argument("--start-batch", type=int, default=0)
    parser.add_argument("--start-step-ms", type=int, default=0)
    parser.add_argument("--start-timeout", type=int, default=90)
    args = parser.parse_intermixed_args()

    signal.signal(signal.SIGTERM, interrupted)
    SCRATCH.mkdir(exist_ok=True)
    selected = list(cases(args))
    failed = False
    with (SCRATCH / "experiment.lock").open("w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        output = Path(tempfile.mkdtemp(prefix=f"{args.mode}-", dir=SCRATCH))
        print(output, flush=True)
        for run in range(1, args.repeat + 1):
            for n, threads, messages in selected:
                case = f"{n}-{threads}-{messages}-{run}"
                case_output = output / case
                case_output.mkdir()
                print(f"{case} running", flush=True)
                result = trial(case_output, n, threads, messages, args)
                failed |= "error" in result
                print(f"{case} " + json.dumps({k: v for k, v in result.items() if k not in ("failover", "start_progress")}), flush=True)
                if "failover" in result:
                    print(f"{case} failover " + json.dumps({k: v for k, v in result["failover"].items() if k != "samples"}), flush=True)
    return int(failed)


if __name__ == "__main__":
    raise SystemExit(main())
