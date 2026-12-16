// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import static org.junit.Assert.*;

import java.util.List;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;

public class BandWidgetLayoutTest {
    private static XiaomiProto.WidgetPart part(int id, int function) {
        return XiaomiProto.WidgetPart.newBuilder().setType(3).setFunction(function).setId(id)
                .setAppId("widget.app").setUnknown7("opaque").setSubType(8).build();
    }

    private static XiaomiProto.WidgetScreen screen(int id, XiaomiProto.WidgetPart part) {
        return XiaomiProto.WidgetScreen.newBuilder().setId(id).setLayout(BandWidgetLayout.TALL)
                .addWidgetPart(part).build();
    }

    @Test public void reorderChangesOnlyPositionIdAndBuildsFullReplacement() throws Exception {
        var raw = part(7, 2).toByteArray();
        byte[] extended = java.util.Arrays.copyOf(raw, raw.length + 2);
        extended[raw.length] = 0x78;
        extended[raw.length + 1] = 0x07;
        var steps = XiaomiProto.WidgetPart.parseFrom(extended);
        var heart = part(1, 3);
        var ordered = BandWidgetLayout.positioned(List.of(screen(2, heart), screen(1, steps)));
        var cmd = BandSystemSettingsCommand.widgetScreensSet(ordered);
        assertEquals(52, cmd.getSubtype());
        assertEquals(1, cmd.getSystem().getWidgetScreens().getIsFullList());
        assertEquals(1, ordered.get(0).getId());
        assertEquals(2, ordered.get(1).getId());
        assertEquals(7, ordered.get(1).getWidgetPart(0).getId());
        assertArrayEquals(extended, ordered.get(1).getWidgetPart(0).toByteArray());
        var named = steps.toBuilder().setTitle("Steps").build();
        var sent = BandSystemSettingsCommand.widgetScreensSet(List.of(screen(1, named)))
                .getSystem().getWidgetScreens().getWidgetScreen(0).getWidgetPart(0);
        assertFalse(sent.hasTitle());
        assertArrayEquals(extended, sent.toByteArray());
    }

    @Test public void readbackChecksOrderAndIdentityNotDisplayTitle() {
        var steps = part(7, 2);
        var heart = part(1, 3);
        var wanted = List.of(screen(1, steps), screen(2, heart));
        assertTrue(BandWidgetLayout.matches(wanted, List.of(screen(1, steps.toBuilder().setTitle("步数").build()), screen(2, heart))));
        assertFalse(BandWidgetLayout.matches(wanted, List.of(screen(1, heart), screen(2, steps))));
        assertFalse(BandWidgetLayout.matches(wanted, List.of(screen(1, steps.toBuilder().setSubType(9).build()), screen(2, heart))));
    }

    @Test public void rejectsPartialAndNonSequentialLayoutsAndLimitsAdditions() {
        var used = part(1, 2);
        var free = part(2, 2);
        var layout = XiaomiProto.WidgetScreens.newBuilder().addWidgetScreen(screen(1, used))
                .setWidgetsCapabilities(XiaomiProto.WidgetsCapabilities.newBuilder().setMaxWidgets(2)
                        .setSupportedLayoutStyles(BandWidgetLayout.TALL));
        assertFalse(BandWidgetLayout.editable(layout.build()));
        layout.setIsFullList(1);
        assertTrue(BandWidgetLayout.editable(layout.build()));
        assertFalse(BandWidgetLayout.editable(layout.clone().setWidgetScreen(0, screen(2, used)).build()));
        var catalog = XiaomiProto.WidgetParts.newBuilder().addWidgetPart(used).addWidgetPart(free)
                .addWidgetPart(free).addWidgetPart(free.toBuilder().setType(2)).build();
        assertEquals(List.of(free), BandWidgetLayout.addable(layout.build(), catalog));
        assertTrue(BandWidgetLayout.addable(layout.addWidgetScreen(screen(2, free)).build(), catalog).isEmpty());
    }

    @Test public void queryFramesUseVerifiedEmptySystemEnvelope() {
        assertArrayEquals(new byte[] {8, 2, 16, 83}, BandSystemSettingsCommand.widgetV3BareLayoutQuery().toByteArray());
        assertArrayEquals(new byte[] {8, 2, 16, 51, 34, 0}, BandSystemSettingsCommand.widgetScreensQuery().toByteArray());
        assertArrayEquals(new byte[] {8, 2, 16, 53, 34, 0}, BandSystemSettingsCommand.widgetPartsQuery().toByteArray());
    }

    @Test public void diagnosticSweepProbesV3ReadsButNeverWrites() {
        var commands = java.util.Arrays.stream(BandSystemSettingsCommand.systemSweep()).toList();
        for (int subtype : new int[] {83, 85}) {
            var command = commands.stream().filter(c -> c.getSubtype() == subtype).findFirst().orElseThrow();
            assertArrayEquals(new byte[] {8, 2, 16, (byte) subtype, 34, 0}, command.toByteArray());
        }
        assertFalse(commands.stream().anyMatch(c -> c.getSubtype() == 52 || c.getSubtype() == 84));
    }

    @Test public void decodesCapturedBand10V3LayoutWithoutLosingOrderOrIds() throws Exception {
        var hex = "08021053226daa036a0a180881804c1212e4bb8ae697a5e6b4bbe58a9be68c87e6a087"
                + "0a0c088180141206e5bf83e78e870a1d08818084011216e69caae69da520323420e5b08fe697b6e5a4a9e6b094"
                + "0a0f088180301209e995bfe79da1e79ca00a0c088180541206e99fb3e4b99010001808";
        var bytes = java.util.HexFormat.of().parseHex(hex);
        var reply = XiaomiProto.Command.parseFrom(bytes);
        assertEquals(83, reply.getSubtype());
        assertTrue(reply.getSystem().hasWidgetV3Layout());
        var layout = reply.getSystem().getWidgetV3Layout();
        assertEquals(5, layout.getItemCount());
        assertEquals(0, layout.getMinCount());
        assertEquals(8, layout.getMaxCount());
        assertEquals(List.of("今日活力指标", "心率", "未来 24 小时天气", "长睡眠", "音乐"),
                layout.getItemList().stream().map(XiaomiProto.WidgetV3Item::getTitle).toList());
        assertEquals(0x130001, layout.getItem(0).getId());
        assertArrayEquals(bytes, reply.toByteArray());
    }

    @Test public void officialV3WriteCarriesOnlyOrderedIds() {
        var command = BandSystemSettingsCommand.widgetV3Order(List.of(0x50001, 0x130001));
        assertArrayEquals(java.util.HexFormat.of().parseHex("08021054220faa030c0a04088180140a040881804c"),
                command.toByteArray());
        assertThrows(IllegalArgumentException.class, () -> BandSystemSettingsCommand.widgetV3Order(List.of(1, 1)));
    }

    @Test public void v3SizeChangesRequireReportedLimitsAndKeepOneWidget() {
        var layout = XiaomiProto.WidgetV3Layout.newBuilder().setMinCount(0).setMaxCount(3)
                .addItem(XiaomiProto.WidgetV3Item.newBuilder().setId(1))
                .addItem(XiaomiProto.WidgetV3Item.newBuilder().setId(2));
        assertTrue(BandWidgetLayout.fitsV3(layout.build(), List.of(1)));
        assertTrue(BandWidgetLayout.fitsV3(layout.build(), List.of(1, 2, 3)));
        assertFalse(BandWidgetLayout.fitsV3(layout.build(), List.of()));
        assertFalse(BandWidgetLayout.fitsV3(layout.build(), List.of(1, 2, 3, 4)));
        assertFalse(BandWidgetLayout.fitsV3(layout.clearMaxCount().build(), List.of(1)));
        assertTrue(BandWidgetLayout.fitsV3(layout.build(), List.of(2, 1)));
    }

    @Test public void releasedV3WritesOnlyMoveTheSameValidIds() {
        assertTrue(BandWidgetLayout.isV3Reorder(List.of(1, 2), List.of(2, 1)));
        assertFalse(BandWidgetLayout.isV3Reorder(List.of(1, 2), List.of(1, 3)));
        assertFalse(BandWidgetLayout.isV3Reorder(List.of(1, 2), List.of(1)));
        assertFalse(BandWidgetLayout.isV3Reorder(List.of(1, 2), List.of(1, 2, 3)));
        assertFalse(BandWidgetLayout.isV3Reorder(List.of(1, 1), List.of(1, 1)));
    }

    @Test public void v3CatalogFiltersActiveDuplicateAndMissingIds() {
        var item = XiaomiProto.WidgetV3Item.newBuilder().setId(5).setTitle("候选").build();
        var catalog = XiaomiProto.WidgetV3Catalog.newBuilder().addGroup(XiaomiProto.WidgetV3Group.newBuilder()
                .addItem(XiaomiProto.WidgetV3Item.getDefaultInstance())
                .addItem(XiaomiProto.WidgetV3Item.newBuilder().setId(3)).addItem(item).addItem(item)).build();
        assertEquals(List.of(item), BandWidgetLayout.v3Candidates(catalog, List.of(3)));
    }
}
