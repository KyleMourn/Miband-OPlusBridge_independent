// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.ui;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.DialogFragment;
import com.google.android.material.datepicker.CalendarConstraints;
import com.google.android.material.datepicker.DateValidatorPointForward;
import com.google.android.material.datepicker.MaterialDatePicker;
import com.google.android.material.timepicker.MaterialTimePicker;
import com.google.android.material.timepicker.TimeFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.function.Consumer;

/** Calendar and clock dialogs that inherit the bridge Material 3 theme. */
public final class BridgePickers {
    private static final String TAG = "bridge_picker";

    private BridgePickers() {}

    @FunctionalInterface
    public interface TimeSelection {
        void select(int hour, int minute);
    }

    // Unconfirmed selections belong to the original form or device snapshot.
    // Positive listeners are not persisted by Material picker fragments.
    public static void dismissRestoredPicker(AppCompatActivity activity) {
        var restored = activity.getSupportFragmentManager().findFragmentByTag(TAG);
        if (restored instanceof DialogFragment dialog) dialog.dismissNow();
    }

    public static void date(AppCompatActivity activity, LocalDate selected, @Nullable LocalDate minimum,
            Consumer<LocalDate> onSelection) {
        var manager = activity.getSupportFragmentManager();
        if (manager.isStateSaved() || manager.findFragmentByTag(TAG) != null) return;
        LocalDate initial = minimum != null && selected.isBefore(minimum) ? minimum : selected;
        long day = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        var constraints = new CalendarConstraints.Builder().setOpenAt(day);
        if (minimum != null) {
            long first = minimum.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
            constraints.setStart(first).setValidator(DateValidatorPointForward.from(first));
        }
        var picker = MaterialDatePicker.Builder.datePicker()
                .setTitleText("选择日期")
                .setPositiveButtonText("确定")
                .setNegativeButtonText("取消")
                .setCalendarConstraints(constraints.build())
                .setSelection(day)
                .build();
        picker.addOnPositiveButtonClickListener(value ->
                onSelection.accept(Instant.ofEpochMilli(value).atZone(ZoneOffset.UTC).toLocalDate()));
        picker.showNow(manager, TAG);
    }

    public static void time(AppCompatActivity activity, CharSequence title, int hour, int minute,
            TimeSelection onSelection) {
        var manager = activity.getSupportFragmentManager();
        if (manager.isStateSaved() || manager.findFragmentByTag(TAG) != null) return;
        var picker = new MaterialTimePicker.Builder()
                .setTitleText(title)
                .setPositiveButtonText("确定")
                .setNegativeButtonText("取消")
                .setTimeFormat(TimeFormat.CLOCK_24H)
                .setInputMode(MaterialTimePicker.INPUT_MODE_CLOCK)
                .setHour(hour)
                .setMinute(minute)
                .build();
        picker.addOnPositiveButtonClickListener(view -> onSelection.select(picker.getHour(), picker.getMinute()));
        picker.showNow(manager, TAG);
    }
}
