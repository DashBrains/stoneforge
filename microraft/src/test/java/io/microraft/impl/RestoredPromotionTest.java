/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.microraft.impl;

import static io.microraft.MembershipChangeMode.ADD_LEARNER;
import static io.microraft.MembershipChangeMode.ADD_OR_PROMOTE_TO_FOLLOWER;
import static io.microraft.impl.local.LocalRaftGroup.IN_MEMORY_RAFT_STATE_STORE_FACTORY;
import static io.microraft.impl.local.SimpleStateMachine.applyValue;
import static io.microraft.test.util.RaftTestUtils.getRaftStore;
import static io.microraft.test.util.RaftTestUtils.getSnapshotEntry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.After;
import org.junit.Test;

import io.microraft.RaftConfig;
import io.microraft.impl.local.InMemoryRaftStore;
import io.microraft.impl.local.LocalRaftGroup;
import io.microraft.model.impl.persistence.DefaultRaftEndpointPersistentStateOrBuilder;
import io.microraft.persistence.RestoredRaftState;
import io.microraft.test.util.BaseTest;

/**
 * Demonstrates a bug. A node that receives its promotion inside a snapshot
 * persists the snapshot first and its voting flag afterwards. After a crash
 * between the two, it cannot start anymore.
 */
public class RestoredPromotionTest extends BaseTest {

    private LocalRaftGroup group;

    @After
    public void destroy() {
        if (group != null) {
            group.destroy();
        }
    }

    @Test(timeout = 300_000)
    public void when_crashedBetweenSnapshotAndVotingFlag_then_itCannotBeRestored() {
        RaftConfig config = RaftConfig.newBuilder().setCommitCountToTakeSnapshot(50).setLeaderHeartbeatPeriodSecs(1)
                .setLeaderHeartbeatTimeoutSecs(30).build();
        group = LocalRaftGroup.newBuilder(3).setConfig(config).enableNewTermOperation()
                .setRaftStoreFactory(IN_MEMORY_RAFT_STATE_STORE_FACTORY).start();
        RaftNodeImpl leader = group.waitUntilLeaderElected();
        RaftNodeImpl learner = group.createNewNode();
        long index = leader.changeMembership(learner.getLocalEndpoint(), ADD_LEARNER, 0).join().getCommitIndex();
        leader.changeMembership(learner.getLocalEndpoint(), ADD_OR_PROMOTE_TO_FOLLOWER, index).join();
        while (getSnapshotEntry(learner).getIndex() == 0) {
            leader.replicate(applyValue("val")).join();
        }
        group.terminateNode(learner.getLocalEndpoint());

        InMemoryRaftStore store = getRaftStore(learner);
        RestoredRaftState complete = store.toRestoredRaftState();
        assertThat(complete.getSnapshotEntry().getGroupMembersView().getVotingMembers())
                .contains(learner.getLocalEndpoint());
        RestoredRaftState beforeFlag = new RestoredRaftState(
                new DefaultRaftEndpointPersistentStateOrBuilder().setLocalEndpoint(learner.getLocalEndpoint())
                        .setVoting(false).build(),
                complete.getInitialGroupMembers(), complete.getTermPersistentState(), complete.getSnapshotEntry(),
                complete.getLogEntries());

        assertThatThrownBy(() -> group.restoreNode(beforeFlag, store)).hasRootCauseInstanceOf(NullPointerException.class);
    }
}
