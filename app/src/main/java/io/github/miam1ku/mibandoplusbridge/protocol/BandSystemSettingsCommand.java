// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/** Band-side display and reminder settings carried on the system channel (type 2).
 *  Raised-to-wake is 2/24 get and 2/25 set; misc settings are 2/14 get and 2/15 set,
 *  where the misc subsystem carries the notification wake-screen, DND sync and the
 *  wearing mode. Mi Fitness writes the same three through 2/15. */
public final class BandSystemSettingsCommand {

    private static final int TYPE_SYSTEM = 2;
    private static final int RAISE_TO_WAKE_GET = 24;
    private static final int RAISE_TO_WAKE_SET = 25;
    private static final int MISC_SETTING_GET = 14;
    private static final int MISC_SETTING_SET = 15;
    private static final int DISPLAY_ITEMS_GET = 29;
    private static final int DISPLAY_ITEMS_SET = 30;
    private static final int SIMPLE_WIDGETS_GET = 28;
    private static final int WIDGET_SCREENS_GET = 51;
    private static final int WIDGET_SCREENS_SET = 52;
    private static final int WIDGET_PARTS_GET = 53;
    private static final int DND_STATUS = 34;
    private static final int LANGUAGE_GET = 6;
    private static final int CAMERA_GET = 7;

    /** MiscSettingGet.setting value that asks for the DND sync flag. */
    private static final int MISC_DND_SYNC = 2;

    public static final int WAKE_ALL_DAY = 0;
    public static final int WAKE_SCHEDULED = 1;
    public static final int WAKE_OFF = 2;

    public static final int WEAR_WRISTBAND = 0;
    public static final int WEAR_PEBBLE = 1;
    public static final int WEAR_NECKLACE = 2;

    private BandSystemSettingsCommand() {}

    public static XiaomiProto.Command cameraQuery() {
        return XiaomiProto.Command.newBuilder().setType(TYPE_SYSTEM).setSubtype(CAMERA_GET).build();
    }

    public static boolean cameraEnabled(XiaomiProto.Command reply) {
        if (reply == null || reply.getType() != TYPE_SYSTEM || reply.getSubtype() != CAMERA_GET
                || reply.getStatus() != 0 || !reply.getSystem().hasCamera()
                || !reply.getSystem().getCamera().hasEnabled()) {
            throw new IllegalArgumentException("CAMERA_HID_UNCONFIRMED");
        }
        return reply.getSystem().getCamera().getEnabled();
    }

    /** mode: 0 all day, 1 scheduled window, 2 off. */
    public static XiaomiProto.Command raiseToWake(int mode, int startHour, int startMinute,
            int endHour, int endMinute) {
        var wake = XiaomiProto.RaiseToWake.newBuilder()
                .setMode(mode)
                .setStart(hourMinute(startHour, startMinute))
                .setEnd(hourMinute(endHour, endMinute));
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_SYSTEM).setSubtype(RAISE_TO_WAKE_SET)
                .setSystem(XiaomiProto.System.newBuilder().setRaiseToWake(wake))
                .build();
    }

    public static XiaomiProto.Command raiseToWakeQuery() {
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_SYSTEM).setSubtype(RAISE_TO_WAKE_GET)
                .setSystem(XiaomiProto.System.newBuilder()
                        .setRaiseToWake(XiaomiProto.RaiseToWake.newBuilder()))
                .build();
    }

    public static XiaomiProto.Command raiseToWakeBareQuery() {
        return XiaomiProto.Command.newBuilder().setType(TYPE_SYSTEM).setSubtype(RAISE_TO_WAKE_GET).build();
    }

    public static XiaomiProto.RaiseToWake raiseToWakeValue(XiaomiProto.Command reply) {
        if (reply == null || reply.getType() != TYPE_SYSTEM || reply.getSubtype() != RAISE_TO_WAKE_GET
                || reply.getStatus() != 0 || !reply.hasSystem() || !reply.getSystem().hasRaiseToWake()) {
            throw new IllegalArgumentException("RAISE_TO_WAKE_UNCONFIRMED");
        }
        var setting = reply.getSystem().getRaiseToWake();
        if (!setting.hasMode() || Integer.compareUnsigned(setting.getMode(), 2) > 0
                || (setting.getMode() == 1 && (!setting.hasStart() || !setting.hasEnd()
                        || !validWakeTime(setting.getStart()) || !validWakeTime(setting.getEnd())))) {
            throw new IllegalArgumentException("RAISE_TO_WAKE_UNCONFIRMED");
        }
        return setting;
    }

    private static boolean validWakeTime(XiaomiProto.HourMinute time) {
        return time.hasHour() && time.hasMinute() && Integer.compareUnsigned(time.getHour(), 23) <= 0
                && Integer.compareUnsigned(time.getMinute(), 59) <= 0;
    }

    /** 1 turns the screen on for a notification, 2 keeps it off. */
    public static XiaomiProto.Command notificationWakeScreen(boolean on) {
        var notifications = XiaomiProto.MiscNotificationSettings.newBuilder()
                .setWakeScreen(on ? 1 : 2);
        return miscSet(XiaomiProto.MiscSettingSet.newBuilder()
                .setMiscNotificationSettings(notifications));
    }

    /** Mirrors the phone's DND state onto the band when enabled. */
    public static XiaomiProto.Command dndSync(boolean on) {
        var sync = XiaomiProto.DndSync.newBuilder().setEnabled(on ? 1 : 0);
        return miscSet(XiaomiProto.MiscSettingSet.newBuilder().setDndSync(sync));
    }

    /** 0 wristband, 1 pebble (shows the buckle), 2 necklace. */
    public static XiaomiProto.Command wearingMode(int mode) {
        var wearing = XiaomiProto.WearingMode.newBuilder().setMode(mode);
        return miscSet(XiaomiProto.MiscSettingSet.newBuilder().setWearingMode(wearing));
    }

    public static XiaomiProto.Command dndSyncQuery() {
        var get = XiaomiProto.MiscSettingGet.newBuilder().setSetting(MISC_DND_SYNC);
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_SYSTEM).setSubtype(MISC_SETTING_GET)
                .setSystem(XiaomiProto.System.newBuilder().setMiscSettingGet(get))
                .build();
    }

    /** Raw probe for the Huami settings channel: module id 10, version/settings queries.
     *  Kept for diagnostics until the reply layout is known. */
    public static XiaomiProto.Command probeSettingsChannel(int subtype) {
        return XiaomiProto.Command.newBuilder()
                .setType(10).setSubtype(subtype)
                .build();
    }

    /** 2/29 getter for the band menu items (DisplayItems: code/name/disabled). */
    public static XiaomiProto.Command displayItemsQuery() {
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_SYSTEM).setSubtype(DISPLAY_ITEMS_GET)
                .setSystem(XiaomiProto.System.newBuilder()
                        .setDisplayItems(XiaomiProto.DisplayItems.newBuilder()))
                .build();
    }

    /** 2/30 setter: rewrites the whole menu list, so callers must pass every item back.
     *  Enabled items go first without the disabled field; hidden ones follow with disabled=true. */
    public static XiaomiProto.Command displayItemsSet(
            java.util.List<XiaomiProto.DisplayItem> items) {
        return displayItemsSet(XiaomiProto.DisplayItems.newBuilder().addAllDisplayItem(items).build());
    }

    public static XiaomiProto.Command displayItemsSet(XiaomiProto.DisplayItems payload) {
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_SYSTEM).setSubtype(DISPLAY_ITEMS_SET)
                .setSystem(XiaomiProto.System.newBuilder().setDisplayItems(payload))
                .build();
    }

    /** 2/28 getter for the simple widgets layout. */
    public static XiaomiProto.Command simpleWidgetsQuery() {
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_SYSTEM).setSubtype(SIMPLE_WIDGETS_GET)
                .setSystem(XiaomiProto.System.newBuilder()
                        .setSimpleWidgets(XiaomiProto.SimpleWidgets.newBuilder()))
                .build();
    }

    /** 2/34 getter for the band DND state. */
    public static XiaomiProto.Command dndStatusQuery() {
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_SYSTEM).setSubtype(DND_STATUS)
                .setSystem(XiaomiProto.System.newBuilder()
                        .setDndStatus(XiaomiProto.DoNotDisturb.newBuilder()))
                .build();
    }

    /** 2/6 getter for the band UI language. */
    public static XiaomiProto.Command languageQuery() {
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_SYSTEM).setSubtype(LANGUAGE_GET)
                .setSystem(XiaomiProto.System.newBuilder()
                        .setLanguage(XiaomiProto.Language.newBuilder()))
                .build();
    }

    /** Reads that reveal how much of the system channel the band still answers. */
    public static XiaomiProto.Command[] systemProbes() {
        return new XiaomiProto.Command[] {
                displayItemsQuery(), simpleWidgetsQuery(), dndStatusQuery(), languageQuery()
        };
    }

    /** Payload-less reads for every remaining system getter Gadgetbridge knows:
     *  6 language, 7 camera, 9 password, 43 silent mode, 46 vibration patterns,
     *  51 widget screens, 53 widget parts, 78 device state, 79 device state report,
     *  109 phone zen rules, 39 workout types. */
    public static XiaomiProto.Command[] systemSweep() {
        // Mi Fitness also has a distinct V3 layout (83) and catalog (85).
        int[] subtypes = {6, 7, 9, 39, 43, 46, 51, 53, 78, 79, 83, 85, 109};
        XiaomiProto.Command[] commands = new XiaomiProto.Command[subtypes.length];
        for (int i = 0; i < subtypes.length; i++) {
            commands[i] = XiaomiProto.Command.newBuilder()
                    .setType(TYPE_SYSTEM).setSubtype(subtypes[i])
                    .setSystem(XiaomiProto.System.newBuilder())
                    .build();
        }
        return commands;
    }

    /** 2/39 getter for the band's sport list. */
    public static XiaomiProto.Command workoutTypesQuery() {
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_SYSTEM).setSubtype(39)
                .setSystem(XiaomiProto.System.newBuilder()
                        .setWorkoutTypes(XiaomiProto.WorkoutTypes.newBuilder()))
                .build();
    }

    /** 2/51 getter for the widget screens shown when swiping left on the band. */
    public static XiaomiProto.Command widgetScreensQuery() {
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_SYSTEM).setSubtype(WIDGET_SCREENS_GET)
                .setSystem(XiaomiProto.System.newBuilder())
                .build();
    }

    /** 2/53 getter for every widget the band can show, with its title and size class. */
    public static XiaomiProto.Command widgetPartsQuery() {
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_SYSTEM).setSubtype(WIDGET_PARTS_GET)
                .setSystem(XiaomiProto.System.newBuilder())
                .build();
    }

    /** 2/52 setter. isFullList=1 means the band replaces every screen with this list. */
    public static XiaomiProto.Command widgetScreensSet(
            java.util.List<XiaomiProto.WidgetScreen> screens) {
        var payload = XiaomiProto.WidgetScreens.newBuilder().setIsFullList(1);
        for (var screen : screens) {
            var outgoing = screen.toBuilder();
            for (int i = 0; i < screen.getWidgetPartCount(); i++) {
                // The band supplies localized titles in query replies, not write requests.
                outgoing.setWidgetPart(i, screen.getWidgetPart(i).toBuilder().clearTitle());
            }
            payload.addWidgetScreen(outgoing);
        }
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_SYSTEM).setSubtype(WIDGET_SCREENS_SET)
                .setSystem(XiaomiProto.System.newBuilder().setWidgetScreens(payload))
                .build();
    }

    public static XiaomiProto.Command vibrationQuery() {
        return XiaomiProto.Command.newBuilder().setType(TYPE_SYSTEM).setSubtype(46)
                .setSystem(XiaomiProto.System.newBuilder()).build();
    }

    /** Band 10 application notification: only default and the observed Jump preset. */
    public static XiaomiProto.Command notificationVibrationPreset(int preset) {
        return vibrationPreset(4, preset);
    }

    public static boolean editableVibrationCategory(int category) { return category == 1 || category == 4; }

    public static XiaomiProto.Command vibrationPreset(int category, int preset) {
        if (!editableVibrationCategory(category) || (preset != 0 && preset != 254)) {
            throw new IllegalArgumentException("VIBRATION_PRESET_UNVERIFIED");
        }
        var assignment = XiaomiProto.VibrationNotificationType.newBuilder().setNotificationType(category).setPreset(preset);
        return XiaomiProto.Command.newBuilder().setType(TYPE_SYSTEM).setSubtype(47)
                .setSystem(XiaomiProto.System.newBuilder().setVibrationSetPreset(assignment)).build();
    }

    public static java.util.OptionalInt notificationVibrationPreset(XiaomiProto.VibrationPatterns patterns) {
        return vibrationPreset(patterns, 4);
    }

    public static java.util.OptionalInt vibrationPreset(XiaomiProto.VibrationPatterns patterns, int category) {
        var matches = patterns.getNotificationTypeList().stream()
                .filter(x -> x.hasNotificationType() && x.getNotificationType() == category).toList();
        return matches.size() == 1 && matches.get(0).hasPreset()
                ? java.util.OptionalInt.of(matches.get(0).getPreset()) : java.util.OptionalInt.empty();
    }

    public static XiaomiProto.VibrationPatterns withVibrationPreset(XiaomiProto.VibrationPatterns before, int category, int preset) {
        int current = vibrationPreset(before, category).orElse(-1);
        if (!editableVibrationCategory(category) || (preset != 0 && preset != 254)
                || (current != 0 && current != 254) || current == preset) {
            throw new IllegalArgumentException("VIBRATION_PRESET_UNVERIFIED");
        }
        for (int i = 0; i < before.getNotificationTypeCount(); i++) {
            var assignment = before.getNotificationType(i);
            if (assignment.hasNotificationType() && assignment.getNotificationType() == category) {
                return before.toBuilder().setNotificationType(i, assignment.toBuilder().setPreset(preset)).build();
            }
        }
        throw new IllegalArgumentException("VIBRATION_PRESET_UNVERIFIED");
    }

    public static XiaomiProto.Command widgetV3Query(boolean catalog) {
        return XiaomiProto.Command.newBuilder().setType(TYPE_SYSTEM).setSubtype(catalog ? 85 : 83)
                .setSystem(XiaomiProto.System.newBuilder()).build();
    }

    public static XiaomiProto.Command widgetV3BareLayoutQuery() {
        return XiaomiProto.Command.newBuilder().setType(TYPE_SYSTEM).setSubtype(83).build();
    }

    /** The official writer sends only widget identities, in display order. */
    public static XiaomiProto.Command widgetV3Order(java.util.List<Integer> ids) {
        if (ids.isEmpty() || ids.stream().anyMatch(id -> id == null || id == 0)
                || new java.util.HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException("INVALID_WIDGET_V3_ORDER");
        }
        var layout = XiaomiProto.WidgetV3Layout.newBuilder();
        for (int id : ids) layout.addItem(XiaomiProto.WidgetV3Item.newBuilder().setId(id));
        return XiaomiProto.Command.newBuilder().setType(TYPE_SYSTEM).setSubtype(84)
                .setSystem(XiaomiProto.System.newBuilder().setWidgetV3Layout(layout)).build();
    }

    private static XiaomiProto.Command miscSet(XiaomiProto.MiscSettingSet.Builder payload) {
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_SYSTEM).setSubtype(MISC_SETTING_SET)
                .setSystem(XiaomiProto.System.newBuilder().setMiscSettingSet(payload))
                .build();
    }

    private static XiaomiProto.HourMinute hourMinute(int hour, int minute) {
        return XiaomiProto.HourMinute.newBuilder().setHour(hour).setMinute(minute).build();
    }
}
