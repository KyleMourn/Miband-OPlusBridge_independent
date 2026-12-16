// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import io.github.miam1ku.mibandoplusbridge.oplus.OplusHomeActivity;
import io.github.miam1ku.mibandoplusbridge.oplus.OplusToolsActivity;
import io.github.miam1ku.mibandoplusbridge.protocol.BandAlarmCommand;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/** Opt-in hardware test. Uses the same service methods as the normal alarm screen. */
public final class AlarmRoundTripInstrumentation extends Instrumentation {
    private boolean authorized;
    private boolean inspectAlarmScreen;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        authorized = args != null && "true".equals(args.getString("temporaryDisabledAlarm"));
        inspectAlarmScreen = args != null && "true".equals(args.getString("inspectAlarmScreen"));
        start();
    }

    @Override public void onStart() {
        Bundle evidence = new Bundle();
        long mutationSession = 0;
        XiaomiProto.Alarms mutationBaseline = null;
        XiaomiProto.AlarmDetails temporary = null;
        try {
            if (inspectAlarmScreen) {
                var monitor = addMonitor(OplusToolsActivity.class.getName(), null, false);
                Activity home = startActivitySync(new Intent(getTargetContext(), OplusHomeActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                long session = awaitSession();
                var expected = await(BandLiveService.readBandAlarms(session));
                runOnMainSync(() -> clickLabel(home, "闹钟   · 可用   ›"));
                Activity activity = waitForMonitorWithTimeout(monitor, 5_000);
                if (activity == null) throw new IllegalStateException("HOME_ALARM_NAVIGATION_FAILED");
                runOnMainSync(() -> {
                    View root = activity.getWindow().getDecorView();
                    evidence.putBoolean("phone_follow_visible", hasLabel(root, "跟随系统时钟响铃"));
                    evidence.putBoolean("band_alarm_read_visible", hasLabel(root, "读取手环闹钟"));
                    evidence.putBoolean("weather_section_present", hasLabel(root, "天气推送"));
                });
                if (!evidence.getBoolean("phone_follow_visible") || !evidence.getBoolean("band_alarm_read_visible")
                        || evidence.getBoolean("weather_section_present")) throw new IllegalStateException("ALARM_SCREEN_MISMATCH");
                runOnMainSync(() -> clickLabel(activity, "读取手环闹钟"));
                String total = "手环闹钟：" + expected.getAlarmCount() + " 项"
                        + (expected.hasMaxAlarms() ? " · 容量 " + expected.getMaxAlarms() : "");
                long deadline = SystemClock.elapsedRealtime() + 8_000;
                do {
                    runOnMainSync(() -> evidence.putBoolean("live_list_rendered",
                            hasLabel(activity.getWindow().getDecorView(), total)));
                    if (evidence.getBoolean("live_list_rendered")) break;
                    SystemClock.sleep(100);
                } while (SystemClock.elapsedRealtime() < deadline);
                if (!evidence.getBoolean("live_list_rendered")) throw new IllegalStateException("ALARM_LIST_NOT_RENDERED");
                evidence.putInt("alarm_count", expected.getAlarmCount());
                evidence.putString("result", "VERIFIED");
                finish(Activity.RESULT_OK, evidence);
                return;
            }
            if (!authorized) throw new IllegalStateException("EXPLICIT_TEMPORARY_ALARM_REQUIRED");
            startActivitySync(new Intent(getTargetContext(), OplusHomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            long session = awaitSession();
            var baseline = await(BandLiveService.readBandAlarms(session));
            evidence.putInt("baseline_count", baseline.getAlarmCount());
            int minute = 0;
            for (; minute < 60; minute++) {
                int candidate = minute;
                if (baseline.getAlarmList().stream().noneMatch(row -> row.getAlarmDetails().hasTime()
                        && row.getAlarmDetails().getTime().getHour() == 4
                        && row.getAlarmDetails().getTime().getMinute() == candidate)) break;
            }
            var request = BandAlarmCommand.createDisabledAlarm(baseline, 4, minute).getSchedule().getCreateAlarm();
            mutationSession = session;
            mutationBaseline = baseline;
            temporary = request;
            evidence.putString("phase", "CREATE");
            evidence.putInt("temporary_hour", 4);
            evidence.putInt("temporary_minute", minute);
            var actual = await(BandLiveService.createBandAlarm(session, baseline, 4, minute));
            evidence.putInt("after_create_count", actual.getAlarmCount());
            var created = BandAlarmCommand.createdAlarm(baseline, actual, request);
            if (created == null) {
                evidence.putBoolean("baseline_unchanged", BandAlarmCommand.sameAlarms(baseline, actual));
                throw new IllegalStateException("CREATE_NOT_VERIFIED");
            }
            evidence.putInt("temporary_id", created.getId());
            evidence.putString("phase", "DELETE");
            var restored = await(BandLiveService.deleteBandAlarm(session, actual, created));
            boolean exact = BandAlarmCommand.deletedAlarm(actual, created, restored)
                    && BandAlarmCommand.sameAlarms(baseline, restored);
            evidence.putInt("after_delete_count", restored.getAlarmCount());
            evidence.putBoolean("baseline_restored", exact);
            if (!exact) throw new IllegalStateException("RESTORE_NOT_VERIFIED");
            evidence.putString("result", "VERIFIED");
            finish(Activity.RESULT_OK, evidence);
        } catch (Exception failure) {
            evidence.putString("result", "INCONCLUSIVE");
            Throwable cause = BandLiveService.bandAlarmCause(failure);
            evidence.putString("reason", cause.toString());
            if (cause instanceof BandLiveService.BandAlarmEditFailure editFailure) {
                evidence.putBoolean("failed_edit_may_have_written", editFailure.mayHaveWritten);
            }
            if (mutationBaseline != null) {
                diagnoseRestoration(evidence, mutationSession, mutationBaseline, temporary);
            }
            finish(Activity.RESULT_CANCELED, evidence);
        }
    }

    private static void diagnoseRestoration(Bundle evidence, long session, XiaomiProto.Alarms baseline,
            XiaomiProto.AlarmDetails temporary) {
        // Never issue a second create/delete on failure: an unconfirmed edit could have
        // applied, and a new session might belong to another physical band.
        evidence.putBoolean("baseline_restored", false);
        evidence.putString("cleanup", "NOT_VERIFIED: reconnect if needed and inspect the band alarm list manually; do not rerun the test to clean up");
        if (session != BandLiveService.bandAlarmSessionId() || BandLiveService.bandAlarmReconnectRequired(session)) return;
        try {
            var actual = await(BandLiveService.readBandAlarms(session));
            evidence.putInt("diagnostic_count", actual.getAlarmCount());
            if (BandAlarmCommand.sameAlarms(baseline, actual)) {
                evidence.putBoolean("baseline_observed_in_diagnostic", true);
                evidence.putString("cleanup", "BASELINE_OBSERVED: no temporary alarm visible on this read; the failed round trip remains unverified");
            } else {
                var candidate = BandAlarmCommand.createdAlarm(baseline, actual, temporary);
                if (candidate != null) {
                    evidence.putInt("diagnostic_temporary_id", candidate.getId());
                    evidence.putString("cleanup", "BASELINE_NOT_RESTORED: verified temporary disabled alarm remains; inspect it manually");
                } else {
                    evidence.putString("cleanup", "BASELINE_NOT_RESTORED: changed list cannot safely identify the temporary alarm; inspect manually");
                }
            }
        } catch (Exception failure) {
            evidence.putString("diagnostic_reason", BandLiveService.bandAlarmCause(failure).toString());
        }
    }

    private static boolean hasLabel(View view, String expected) {
        return findLabel(view, expected) != null;
    }

    private static void clickLabel(Activity activity, String label) {
        View target = findLabel(activity.getWindow().getDecorView(), label);
        if (target == null || !target.performClick()) throw new IllegalStateException("ALARM_BUTTON_UNAVAILABLE: " + label);
    }

    private static View findLabel(View view, String expected) {
        if (view instanceof TextView text && expected.contentEquals(text.getText()) && text.isShown()) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View match = findLabel(group.getChildAt(i), expected);
                if (match != null) return match;
            }
        }
        return null;
    }

    private long awaitSession() {
        long until = SystemClock.elapsedRealtime() + 30_000;
        do {
            long session = BandLiveService.bandAlarmSessionId();
            if (session != 0 && BandLiveService.notificationSessionReady(getTargetContext())) return session;
            SystemClock.sleep(250);
        } while (SystemClock.elapsedRealtime() < until);
        throw new IllegalStateException("AUTHENTICATED_SESSION_REQUIRED");
    }

    private static <T> T await(CompletionStage<T> result) throws Exception {
        return result.toCompletableFuture().get(25, TimeUnit.SECONDS);
    }
}
