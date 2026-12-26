package io.microraft.impl;

import static io.microraft.impl.local.LocalRaftGroup.IN_MEMORY_RAFT_STATE_STORE_FACTORY;
import static io.microraft.impl.local.SimpleStateMachine.applyValue;
import static io.microraft.test.util.AssertionUtils.eventually;
import static io.microraft.test.util.RaftTestUtils.TEST_RAFT_CONFIG;
import static io.microraft.test.util.RaftTestUtils.getLastLogOrSnapshotEntry;
import static io.microraft.test.util.RaftTestUtils.getRaftStore;
import static io.microraft.test.util.RaftTestUtils.getRestoredState;
import static io.microraft.test.util.RaftTestUtils.getTerm;
import static io.microraft.test.util.RaftTestUtils.readRaftState;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.After;
import org.junit.Test;

import io.microraft.RaftEndpoint;
import io.microraft.impl.local.LocalRaftGroup;
import io.microraft.model.impl.DefaultRaftModelFactory;
import io.microraft.model.message.AppendEntriesRequest;
import io.microraft.model.message.PreVoteResponse;
import io.microraft.model.message.VoteRequest;
import io.microraft.persistence.RaftStore;
import io.microraft.persistence.RestoredRaftState;
import io.microraft.test.util.BaseTest;

/** Added for Stoneforge. Tests what a node does with the term of a refused pre-vote. */
public class PreVoteTermTest extends BaseTest {

    private LocalRaftGroup group;

    @After
    public void destroy() {
        if (group != null) {
            group.destroy();
        }
    }

    @Test(timeout = 300_000)
    public void when_nodeWithLongerLogIsInEarlierTerm_then_majorityElectsLeader() {
        group = LocalRaftGroup.newBuilder(3).setConfig(TEST_RAFT_CONFIG)
                .setRaftStoreFactory(IN_MEMORY_RAFT_STATE_STORE_FACTORY).start();
        RaftNodeImpl leader = group.waitUntilLeaderElected();
        leader.replicate(applyValue("1")).join();
        List<RaftNodeImpl> followers = group.getNodesExcept(leader.getLocalEndpoint());
        eventually(() -> followers.forEach(follower -> assertThat(lastIndex(follower)).isEqualTo(lastIndex(leader))));

        // From here on, the followers cannot elect a leader, however long the next steps take.
        followers.forEach(follower -> group.dropMessagesToAll(follower.getLocalEndpoint(), VoteRequest.class));

        // The leader appends one more entry only to its own log.
        int term = getTerm(leader);
        long index = lastIndex(leader);
        group.dropMessagesToAll(leader.getLocalEndpoint(), AppendEntriesRequest.class);
        leader.replicate(applyValue("2"));
        eventually(() -> assertThat(lastIndex(leader)).isEqualTo(index + 1));
        RestoredRaftState longerLog = getRestoredState(leader);
        RaftStore longerLogStore = getRaftStore(leader);
        assertThat(longerLog.getTermPersistentState().getTerm()).isEqualTo(term);

        // The followers pass the pre-vote, but nobody gets their vote requests, so a candidate retries in later terms.
        group.terminateNode(leader.getLocalEndpoint());
        eventually(() -> assertThat(followers).anyMatch(follower -> getTerm(follower) >= term + 2));
        RaftNodeImpl candidate = getTerm(followers.get(0)) >= term + 2 ? followers.get(0) : followers.get(1);
        followers.forEach(follower -> group.terminateNode(follower.getLocalEndpoint()));

        // Two of three nodes come back and can reach each other.
        group.restoreNode(longerLog, longerLogStore);
        group.restoreNode(getRestoredState(candidate), getRaftStore(candidate));

        group.waitUntilLeaderElected();
    }

    @Test(timeout = 300_000)
    public void when_preVoteIsRefusedForShorterLog_then_termStays() {
        RaftNodeImpl follower = startAndIsolateFollower();
        int term = getTerm(follower);

        // Such a refusal carries the requested term.
        follower.handle(refusal(follower, term + 1));
        assertThat(getTerm(follower)).isEqualTo(term);

        follower.handle(refusal(follower, term + 2));
        assertThat(getTerm(follower)).isEqualTo(term + 2);
    }

    @Test(timeout = 300_000)
    public void when_refusalArrivesAfterLeaderIsKnown_then_followerKeepsLeader() {
        group = LocalRaftGroup.start(3, TEST_RAFT_CONFIG);
        RaftNodeImpl leader = group.waitUntilLeaderElected();
        RaftNodeImpl follower = group.getAnyNodeExcept(leader.getLocalEndpoint());
        int term = getTerm(follower);

        follower.handle(refusal(follower, term + 10));

        assertThat(getTerm(follower)).isEqualTo(term);
        assertThat(readRaftState(follower, () -> follower.state().leader())).isEqualTo(leader.getLocalEndpoint());
    }

    /** Returns a follower that has lost its leader and asks for pre-votes that nobody answers. */
    private RaftNodeImpl startAndIsolateFollower() {
        group = LocalRaftGroup.start(3, TEST_RAFT_CONFIG);
        RaftNodeImpl leader = group.waitUntilLeaderElected();
        RaftNodeImpl follower = group.getAnyNodeExcept(leader.getLocalEndpoint());
        group.splitMembers(follower.getLocalEndpoint());
        eventually(() -> assertThat(readRaftState(follower, () -> follower.state().preCandidateState())).isNotNull());

        return follower;
    }

    private PreVoteResponse refusal(RaftNodeImpl receiver, int term) {
        RaftEndpoint sender = group.getAnyNodeExcept(receiver.getLocalEndpoint()).getLocalEndpoint();

        return new DefaultRaftModelFactory().createPreVoteResponseBuilder().setGroupId(receiver.getGroupId())
                .setSender(sender).setTerm(term).setGranted(false).build();
    }

    private static long lastIndex(RaftNodeImpl node) {
        return getLastLogOrSnapshotEntry(node).getIndex();
    }

}
