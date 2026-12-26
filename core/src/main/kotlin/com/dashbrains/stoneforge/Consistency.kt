package com.dashbrains.stoneforge

/** What a read promises. Any node can answer a read of each kind. */
enum class Consistency {

    /**
     * The read sees every write acknowledged before it started. It fails if no leader confirms that
     * in time. Use it for every read that a later write depends on, such as a read in a transaction.
     */
    STRONG,

    /**
     * Like [STRONG] if the leader confirms the read and this node catches up within about a second.
     * Otherwise the node answers from its own data like [EVENTUAL], at once if it reaches no leader.
     * The answer does not say which of the two happened.
     */
    BEST_EFFORT,

    /**
     * The node answers from its own data and asks no other node. The data can be outdated without
     * limit if the node lost its connection. It never holds a write that the cluster can still lose.
     */
    EVENTUAL,
}
