# Benchmarks

This page compares Stoneforge with etcd, TiKV and FoundationDB on three rented servers, measured on 27 December 2026. Writes are Stoneforge's main weak spot. With 1,000 clients, TiKV writes about 4.5 times faster than 12-range Stoneforge, and etcd writes about 2.3 times faster than 1-range Stoneforge. Strong reads with 12 ranges are close to the other stores at 1,000 clients, reaching 167,296 calls per second against 198,829 to 217,981. At 100 clients, strong reads trail the other stores at 30,820 calls per second against 67,733 to 160,925. Strong scans with 12 ranges beat etcd and TiKV at 1,000 clients, while FoundationDB stays ahead. Eventual reads reach 446,426 calls per second with 12 ranges and 469,887 with one range at 1,000 clients.

## Setup

The cluster ran on three Hetzner CCX33 servers, each with 8 dedicated AMD Milan cores, 32 GB of memory and local NVMe storage. A fourth Hetzner CPX62 server with 16 shared cores generated the load. All four machines ran Ubuntu 26.04 on a private network with a round trip of 0.3 to 0.45 ms. Stoneforge ran on Java 25. A synced 4 KiB disk write took 0.27 ms at the median on one cluster server and 0.63 ms on the other two.

| Store | Version and configuration |
| --- | --- |
| Stoneforge | Commit `cb37354`, tested with 1 range and with 12 ranges |
| etcd | 3.7.5 |
| TiKV | 8.5.8, raw key-value API, 12 regions with leaders spread evenly across the three servers |
| FoundationDB | 7.3.77, `double ssd-redwood-1`, 6 processes per server |

Each workload used 1 million 8-byte keys with 256-byte random values over 12 connections. A strong scan read up to 100 entries from a random key. Each client sent its next call after the previous call returned. Every run warmed up for 3 s and measured for 10 s. Every store started empty in each round and synced every write to disk before confirming it.

The tables report medians across rounds. One-range Stoneforge ran for 5 rounds. Twelve-range Stoneforge, etcd, TiKV and FoundationDB ran in turns for 3 rounds each.

## 100 clients

Each cell shows median calls per second, with p99 latency in milliseconds in parentheses.

| Workload | Stoneforge (1 range) | Stoneforge (12 ranges) | etcd | TiKV | FoundationDB |
| --- | ---: | ---: | ---: | ---: | ---: |
| Write | 14,917 (11.71 ms) | 22,526 (11.21 ms) | 27,298 (10.96 ms) | 45,418 (3.75 ms) | 18,409 (11.87 ms) |
| Strong read | 19,009 (8.73 ms) | 30,820 (5.32 ms) | 79,490 (2.34 ms) | 160,925 (2.80 ms) | 67,733 (3.83 ms) |
| Strong scan | 6,964 (20.26 ms) | 27,546 (7.04 ms) | 23,718 (11.58 ms) | 44,472 (6.93 ms) | 42,408 (5.91 ms) |
| Eventual read | 108,084 (1.80 ms) | 100,048 (1.86 ms) | 186,564 (1.58 ms) | not measured | not measured |
| Batch of 100 writes | 1,729 (108.10 ms) | not measured | 1,182 (464.67 ms) | 4,389 (40.52 ms) | 2,809 (534.15 ms) |

FoundationDB timed out on 74 batches at 100 clients. No other call failed at 100 clients.

## 1,000 clients

Each cell shows median calls per second, with p99 latency in milliseconds in parentheses.

| Workload | Stoneforge (1 range) | Stoneforge (12 ranges) | etcd | TiKV | FoundationDB |
| --- | ---: | ---: | ---: | ---: | ---: |
| Write | 29,600 (53.37 ms) | 38,598 (87.14 ms) | 68,453 (44.98 ms) | 171,931 (12.48 ms) | 106,314 (37.92 ms) |
| Strong read | 63,004 (23.93 ms) | 167,296 (9.16 ms) | 217,981 (11.86 ms) | 212,615 (13.40 ms) | 198,829 (32.82 ms) |
| Strong scan | 11,002 (123.10 ms) | 59,433 (28.70 ms) | 23,493 (160.64 ms) | 49,961 (162.23 ms) | 76,770 (27.72 ms) |
| Eventual read | 469,887 (4.20 ms) | 446,426 (4.81 ms) | 308,927 (9.96 ms) | not measured | not measured |
| Batch of 100 writes | 1,771 (687.02 ms) | not measured | 1,180 (1,665.10 ms) | 5,856 (305.03 ms) | 559 (1,985.72 ms) |

In one round of 1,000-client writes, etcd rejected 8,686 writes with "too many requests". No other call failed at 1,000 clients.

## Killing and replacing a server

One test killed one of the three servers during a 30 s run against 12-range Stoneforge with 100 clients. No strong read failed, and the longest strong read took 3.8 s. During the kill, 100 writes ended with an unknown outcome, one for each client.

Replacing the dead server under load took 52 s. No call failed during the replacement. Writes ran at 19,500 calls per second during the replacement, down from 22,000 calls per second before the kill.

## Limits

- A Go tool using each store's own Go client drove etcd, TiKV and FoundationDB, while Stoneforge's Kotlin tool drove Stoneforge. Both sent the same kinds of calls. The load machine was nearly full for the other three stores, dropping to 9 to 14% idle at the lowest compared with 43% for Stoneforge. Their highest read rates may therefore be too low.
- FoundationDB kept two copies of the data, while the other stores kept three. Both setups survive the loss of one server.
- etcd runs one Raft group, so its fair counterpart is Stoneforge with one range.
- The server was killed and replaced once, so those numbers show one run and not a typical value.
- Every store ran with mostly default settings and no expert tuning. All data fitted in memory.
- TiKV's raw client and FoundationDB have no result for eventual reads. Stoneforge with 12 ranges has no batch result because the load tool's batches cross ranges, and a Stoneforge write must stay inside one range.
- A batch in TiKV's raw API is not atomic across regions, unlike the batches in the other stores.
