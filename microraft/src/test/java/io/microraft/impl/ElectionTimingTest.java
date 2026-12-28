package io.microraft.impl;

import static io.microraft.impl.local.SimpleStateMachine.applyValue;
import static io.microraft.test.util.AssertionUtils.eventually;
import static io.microraft.test.util.RaftTestUtils.TEST_RAFT_CONFIG;
import static io.microraft.test.util.RaftTestUtils.getLastLogOrSnapshotEntry;
import static io.microraft.test.util.RaftTestUtils.getTerm;
import static io.microraft.test.util.RaftTestUtils.readRaftState;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.annotation.Nonnull;

import org.junit.After;
import org.junit.Test;

import io.microraft.RaftEndpoint;
import io.microraft.RaftRole;
import io.microraft.impl.local.LocalRaftGroup;
import io.microraft.impl.task.LeaderElectionTimeoutTask;
import io.microraft.model.impl.DefaultRaftModelFactory;
import io.microraft.model.message.RaftMessage;
import io.microraft.model.message.VoteRequest;
import io.microraft.model.message.VoteResponse;
import io.microraft.model.persistence.RaftTermPersistentState;
import io.microraft.persistence.NopRaftStore;
import io.microraft.test.util.BaseTest;

/**
 * Added for Stoneforge. Tests how often an election waits for the disk, and
 * that a round gets its full time.
 */
public class ElectionTimingTest extends BaseTest {

    private final Map<RaftEndpoint, List<RaftTermPersistentState>> savedTerms = new ConcurrentHashMap<>();
    private final CompletableFuture<RaftMessage> firstSent = new CompletableFuture<>();
    private LocalRaftGroup group;

    @After
    public void destroy() {
        if (group != null) {
            group.destroy();
        }
    }

    @Test(timeout = 300_000)
    public void when_voteIsGrantedInNewTerm_then_termAndVoteAreSavedTogether() {
        RaftNodeImpl voter = startAndIsolateFollower();
        RaftEndpoint candidate = group.getAnyNodeExcept(voter.getLocalEndpoint()).getLocalEndpoint();
        int term = getTerm(voter) + 10;

        List<RaftTermPersistentState> saved = savedBeforeAnswer(voter, voteRequest(voter, candidate, term, 100), true);

        assertThat(saved).hasSize(1);
        assertThat(saved.get(0).getTerm()).isEqualTo(term);
        assertThat(saved.get(0).getVotedFor()).isEqualTo(candidate);
    }

    @Test(timeout = 300_000)
    public void when_voteIsRefusedInNewTerm_then_onlyTermIsSaved() {
        RaftNodeImpl voter = startAndIsolateFollower();
        RaftEndpoint candidate = group.getAnyNodeExcept(voter.getLocalEndpoint()).getLocalEndpoint();
        int term = getTerm(voter) + 10;

        List<RaftTermPersistentState> saved = savedBeforeAnswer(voter, voteRequest(voter, candidate, term, 0), false);

        assertThat(saved).hasSize(1);
        assertThat(saved.get(0).getTerm()).isEqualTo(term);
        assertThat(saved.get(0).getVotedFor()).isNull();
    }

    @Test(timeout = 300_000)
    public void when_candidateStartsRound_then_termAndOwnVoteAreSavedTogether() {
        RaftNodeImpl candidate = startAndIsolateFollower();
        RaftEndpoint voter = group.getAnyNodeExcept(candidate.getLocalEndpoint()).getLocalEndpoint();
        int term = getTerm(candidate) + 1;

        List<RaftTermPersistentState> saved = savedBeforeSending(VoteRequest.class, candidate, voter,
                () -> readRaftState(candidate, () -> {
                    candidate.toCandidate(true);
                    return null;
                }));

        assertThat(saved).hasSize(1);
        assertThat(saved.get(0).getTerm()).isEqualTo(term);
        assertThat(saved.get(0).getVotedFor()).isEqualTo(candidate.getLocalEndpoint());
        assertThat(savedTerms.get(candidate.getLocalEndpoint())).isEqualTo(saved);
    }

    @Test(timeout = 300_000)
    public void when_timeoutOfEarlierRoundFires_then_currentRoundContinues() {
        RaftNodeImpl candidate = startAndAwaitCandidate();

        boolean isRoundOver = readRaftState(candidate, () -> {
            int term = candidate.state().term();
            new LeaderElectionTimeoutTask(candidate, term - 1).run();
            return candidate.state().term() != term;
        });

        assertThat(isRoundOver).isFalse();
    }

    /** Lets the voter handle the request and returns what it had saved for it when it sent the expected answer. */
    private List<RaftTermPersistentState> savedBeforeAnswer(RaftNodeImpl voter, VoteRequest request,
            boolean isGranted) {
        List<RaftTermPersistentState> saved = savedBeforeSending(VoteResponse.class, voter, request.getSender(),
                () -> voter.handle(request));
        // Waits until the voter has finished with the request.
        assertThat(getTerm(voter)).isEqualTo(request.getTerm());
        assertThat(savedTerms.get(voter.getLocalEndpoint())).isEqualTo(saved);
        assertThat(((VoteResponse) firstSent.join()).isGranted()).isEqualTo(isGranted);

        return saved;
    }

    /** Runs the action and returns what the sender had saved since then when it sent its first message of the type. */
    private List<RaftTermPersistentState> savedBeforeSending(Class<? extends RaftMessage> type, RaftNodeImpl sender,
            RaftEndpoint receiver, Runnable action) {
        List<RaftTermPersistentState> saved = savedTerms.get(sender.getLocalEndpoint());
        CompletableFuture<List<RaftTermPersistentState>> savedBefore = new CompletableFuture<>();
        group.alterMessagesTo(sender.getLocalEndpoint(), receiver, message -> {
            if (type.isInstance(message)) {
                savedBefore.complete(List.copyOf(saved));
                firstSent.complete(message);
            }
            return message;
        });
        saved.clear();

        action.run();

        return savedBefore.join();
    }

    /** Returns a node whose requests for votes get lost, so that it stays a candidate. */
    private RaftNodeImpl startAndAwaitCandidate() {
        start();
        RaftNodeImpl leader = group.waitUntilLeaderElected();
        List<RaftNodeImpl> followers = group.getNodesExcept(leader.getLocalEndpoint());
        followers.forEach(follower -> group.dropMessagesToAll(follower.getLocalEndpoint(), VoteRequest.class));
        group.terminateNode(leader.getLocalEndpoint());
        eventually(() -> assertThat(followers).anyMatch(ElectionTimingTest::isCandidate));

        return isCandidate(followers.get(0)) ? followers.get(0) : followers.get(1);
    }

    /**
     * Returns a follower with an entry in its log that gets no more messages. It
     * stays in its term, because no answer to its pre-votes arrives.
     */
    private RaftNodeImpl startAndIsolateFollower() {
        start();
        RaftNodeImpl leader = group.waitUntilLeaderElected();
        RaftNodeImpl follower = group.getAnyNodeExcept(leader.getLocalEndpoint());
        leader.replicate(applyValue("1")).join();
        eventually(() -> assertThat(getLastLogOrSnapshotEntry(follower).getIndex()).isPositive());
        group.getNodesExcept(follower.getLocalEndpoint())
                .forEach(node -> group.dropAllMessagesTo(node.getLocalEndpoint(), follower.getLocalEndpoint()));
        eventually(() -> assertThat(readRaftState(follower, () -> follower.state().preCandidateState())).isNotNull());

        return follower;
    }

    private void start() {
        group = LocalRaftGroup.newBuilder(3).setConfig(TEST_RAFT_CONFIG).setRaftStoreFactory((endpoint, config) -> {
            List<RaftTermPersistentState> saved = new CopyOnWriteArrayList<>();
            savedTerms.put(endpoint, saved);
            return new NopRaftStore() {
                @Override
                public void persistAndFlushTerm(@Nonnull RaftTermPersistentState state) {
                    saved.add(state);
                }
            };
        }).start();
    }

    private static boolean isCandidate(RaftNodeImpl node) {
        return readRaftState(node, () -> node.state().role()) == RaftRole.CANDIDATE;
    }

    private static VoteRequest voteRequest(RaftNodeImpl voter, RaftEndpoint candidate, int term, long lastLogIndex) {
        return new DefaultRaftModelFactory().createVoteRequestBuilder().setGroupId(voter.getGroupId())
                .setSender(candidate).setTerm(term).setLastLogTerm(lastLogIndex == 0 ? 0 : term - 1)
                .setLastLogIndex(lastLogIndex).setSticky(false).build();
    }

}
