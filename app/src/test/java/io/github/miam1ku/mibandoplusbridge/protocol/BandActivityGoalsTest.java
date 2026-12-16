// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;

public class BandActivityGoalsTest {
    @Test public void goalQueryCarriesNoTargetAmountsOrProfileData() {
        assertArrayEquals(new byte[]{8, 8, 16, 42}, BandHealthConfigCommand.activityGoalsQuery().toByteArray());
    }

    @Test public void goalReminderQueryCarriesNoSettings() {
        assertArrayEquals(new byte[]{8, 8, 16, 21}, BandHealthConfigCommand.goalReminderQuery().toByteArray());
    }

    @Test public void reminderWriteCarriesOnlyReminderSettings() {
        var off = XiaomiProto.GoalNotification.newBuilder().setEnabled(false).build();
        var on = BandHealthConfigCommand.goalReminderSet(off, true);
        assertArrayEquals(new byte[]{8, 8, 16, 22, 82, 6, 106, 4, 8, 1, 16, 1}, on.toByteArray());
        var restored = BandHealthConfigCommand.goalReminderSet(on.getHealth().getGoalNotification(), false);
        assertEquals(off.toBuilder().setUnknown2(1).build(), restored.getHealth().getGoalNotification());
        assertThrows(IllegalArgumentException.class, () -> BandHealthConfigCommand.goalReminderSet(off, false));
    }

    @Test public void swapPreservesOtherGoalsAndSupportsExactRollback() {
        var base = XiaomiProto.GoalsConfig.newBuilder().addCurrentGoals(goal(2)).addCurrentGoals(goal(1))
                .addCurrentGoals(goal(3)).addSupportedGoals(goal(1)).addSupportedGoals(goal(2))
                .addSupportedGoals(goal(3)).addSupportedGoals(goal(4)).build();
        var cmd = BandHealthConfigCommand.activityDurationGoal(base, 4);
        var changed = cmd.getHealth().getGoalsConfig();
        assertEquals(43, cmd.getSubtype());
        assertEquals(base.toBuilder().setCurrentGoals(2, goal(4)).build(), changed);
        assertEquals(base, BandHealthConfigCommand.activityDurationGoal(changed, 3).getHealth().getGoalsConfig());
        assertThrows(IllegalArgumentException.class, () -> BandHealthConfigCommand.activityDurationGoal(
                base.toBuilder().addCurrentGoals(goal(4)).build(), 4));
    }

    private static XiaomiProto.Goal goal(int id) {
        return XiaomiProto.Goal.newBuilder().setId(id).build();
    }
}
