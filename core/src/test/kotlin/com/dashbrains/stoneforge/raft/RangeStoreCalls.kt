package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import java.util.concurrent.CompletableFuture

internal fun RangeStore.put(key: Bytes, value: Bytes): CompletableFuture<WriteResult> = write(Write(listOf(Mutation.Put(key, value))))

internal fun RangeStore.delete(key: Bytes): CompletableFuture<WriteResult> = write(Write(listOf(Mutation.Delete(key))))
