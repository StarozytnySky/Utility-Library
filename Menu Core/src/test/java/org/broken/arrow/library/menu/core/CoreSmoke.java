package org.broken.arrow.library.menu.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.broken.arrow.library.menu.core.CanvasGeometry.*;

/** Dependency-free verification of the foundational menu contracts. */
public final class CoreSmoke {
    private static int checks;

    /** Prevents utility instantiation. */
    private CoreSmoke() { }

    /**
     * Runs the deterministic core checks without a server or third-party libraries.
     * @param args unused command-line arguments
     */
    public static void main(String[] args) {
        checks = 0;
        pages();
        geometry();
        layouts();
        dataViews();
        variablesAndRefresh();
        eventBuffer();
        history();
        cursor();
        mouse();
        hud();
        sessions();
        isolatedClassloader();
        actions();
        m2Closure();
        visualMotionAndDeltas();
        System.out.println("Core checks passed: " + checks);
    }

    /** Verifies native animation timing, bounded keyframes and reset-safe metadata deltas. */
    private static void visualMotionAndDeltas() {
        var spin = new MenuMotion(MenuMotion.Preset.SPIN, 120, 6, 360, true, List.of());
        check(spin.animated());
        check(spin.sample(0).equals(MenuMotion.Pose.IDENTITY));
        check(spin.sample(30).yaw() == 90);
        check(spin.sample(120).equals(spin.sample(0)));
        check(spin.sample(-1).equals(spin.sample(0)));
        var pulse = new MenuMotion(MenuMotion.Preset.PULSE, 80, 4, .2, true, List.of());
        check(Math.abs(pulse.sample(20).scale() - 1.2) < 1e-9);
        check(Math.abs(pulse.sample(60).scale() - .8) < 1e-9);
        var drift = new MenuMotion(MenuMotion.Preset.FLOAT, 80, 4, 10, true, List.of());
        check(drift.sample(20).offsetY() == 10);
        var initial = new MenuMotion.Keyframe(0, MenuMotion.Pose.IDENTITY, MenuMotion.Easing.LINEAR);
        var peak = new MenuMotion.Keyframe(40, new MenuMotion.Pose(1.2, 20, 45), MenuMotion.Easing.SINE_IN_OUT);
        var end = new MenuMotion.Keyframe(80, MenuMotion.Pose.IDENTITY, MenuMotion.Easing.SMOOTHSTEP);
        var timeline = new MenuMotion(MenuMotion.Preset.KEYFRAME, 80, 4, 0, true, List.of(initial, peak, end));
        check(timeline.animated());
        check(timeline.sample(40).equals(peak.pose()));
        check(Math.abs(timeline.sample(20).scale() - 1.1) < 1e-9);
        check(Math.abs(timeline.sample(20).offsetY() - 10) < 1e-9);
        check(timeline.sample(80).equals(initial.pose()));
        check(!timeline.finished(1000));
        var once = new MenuMotion(MenuMotion.Preset.KEYFRAME, 40, 4, 0, false, List.of(initial, peak));
        check(once.finished(40) && once.sample(100).equals(peak.pose()));
        check(!once.finished(39));
        rejects(() -> new MenuMotion(MenuMotion.Preset.SPIN, 4, 4, 360, true, List.of()));
        rejects(() -> new MenuMotion(MenuMotion.Preset.SPIN, 80, 4, 90, true, List.of()));
        rejects(() -> new MenuMotion(MenuMotion.Preset.PULSE, 80, 4, Double.NaN, true, List.of()));
        rejects(() -> new MenuMotion(MenuMotion.Preset.KEYFRAME, 40, 4, 0, true, List.of(initial, peak)));
        rejects(() -> new MenuMotion(MenuMotion.Preset.KEYFRAME, 80, 4, 0, true, List.of(initial, end, peak)));
        rejects(() -> new MenuMotion(MenuMotion.Preset.KEYFRAME, 80, 4, 0, true, List.of(initial, end, end)));
        rejects(() -> new MenuMotion.Pose(0, 0, 0));
        rejects(() -> new MenuMotion.Pose(1, Double.POSITIVE_INFINITY, 0));
        rejects(() -> new MenuMotion.Pose(1, 0, 4000));
        record Field(int index, String type, Object value) { }
        var a = new Field(10, "flag", true);
        var b = new Field(35, "color", 42);
        var reset = new Field(35, "color", 0);
        var other = new Field(90, "color", 0);
        var previous = List.of(a, b);
        check(FieldDelta.between(List.<Field>of(), previous, Field::index, Field::equals).equals(previous));
        check(FieldDelta.between(previous, previous, Field::index, Field::equals).isEmpty());
        check(FieldDelta.between(previous, List.of(a, reset), Field::index, Field::equals).equals(List.of(reset)));
        check(FieldDelta.between(previous, List.of(b, a), Field::index, Field::equals).isEmpty());
        check(FieldDelta.between(previous, List.of(a, other), Field::index, Field::equals).equals(List.of(a, other)));
        check(FieldDelta.between(previous, List.of(reset), Field::index, Field::equals).equals(List.of(reset)));
        check(FieldDelta.between(List.of(a, a), previous, Field::index, Field::equals).equals(previous));
        check(FieldDelta.between(previous, List.of(a, a), Field::index, Field::equals).equals(List.of(a, a)));
    }

    /** Verifies scoped clocks, catalog publication, routing, scroll geometry and transformed hitboxes. */
    private static void m2Closure() {
        var change = new MenuRefreshPolicy(MenuRefreshPolicy.Mode.ON_CHANGE, 20);
        var interval = new MenuRefreshPolicy(MenuRefreshPolicy.Mode.INTERVAL, 40);
        var left = new MenuUpdateClock(0, change);
        var right = new MenuUpdateClock(0, interval);
        left.invalidate();
        check(!left.due(19, change));
        check(left.due(20, change));
        check(!right.due(20, interval));
        left.refreshed(20, change);
        check(!left.due(40, change));
        check(right.due(40, interval));
        left.invalidate();
        check(left.due(40, change));
        var registry = new MenuRegistry<String>();
        registry.replaceAll(Map.of("old", "original"), value -> {});
        rejects(() -> registry.replaceAll(Map.of("new", "invalid"), value -> { throw new IllegalArgumentException(); }));
        check(registry.find("old").orElseThrow().equals("original"));
        check(registry.find("new").isEmpty());
        var router = new MenuService<String>();
        var permission = new java.util.concurrent.atomic.AtomicBoolean(true);
        check(router.open("context", value -> permission.get(), value -> { permission.set(false); return false; }, value -> { throw new AssertionError(); }) == MenuService.Result.DENIED);
        check(router.open("context", value -> true, value -> false, value -> true) == MenuService.Result.FALLBACK);
        check(router.open("context", value -> true, value -> true, value -> { throw new AssertionError(); }) == MenuService.Result.PREFERRED);
        var rect = new Rect(10, 10, 100, 40);
        var transform = new PlaneTransform.Local(.8, 45, .5, .5, 0, 0).resolve(rect);
        var point = transform.apply(60, 30);
        check(transform.contains(rect, point.x(), point.y()));
        var inverse = transform.inverse(point.x(), point.y());
        check(Math.abs(inverse.x() - 60) < 1e-8 && Math.abs(inverse.y() - 30) < 1e-8);
        check(!transform.contains(rect, 0, 0));
        var shifted = transform.shifted(100, 200).apply(160, 230);
        check(Math.abs(shifted.x() - point.x() - 100) < 1e-8 && Math.abs(shifted.y() - point.y() - 200) < 1e-8);
        var first = PageWindow.sliding(20, 6, 3, 0).thumb(20, 6, 100, 8);
        var last = PageWindow.sliding(20, 6, 3, 100).thumb(20, 6, 100, 8);
        check(first.offset() == 0 && first.length() == 30);
        check(Math.abs(last.offset() + last.length() - 100) < 1e-8);
        check(PageWindow.of(0, 6, 0).thumb(0, 6, 100, 8).length() == 100);
        var bindings = new MenuEventBindings(Map.of(MenuViewEvent.Type.DENIED, List.of("test:denied")));
        check(bindings.keys(MenuViewEvent.Type.DENIED).equals(List.of("test:denied")));
        rejects(() -> new MenuEventBindings(Map.of(MenuViewEvent.Type.DENIED, List.of("not-namespaced"))));
    }

    /** Verifies ordered, bounded observer notifications without retaining a player or scene. */
    private static void eventBuffer() {
        UUID viewer = new UUID(0, 1), view = new UUID(0, 2);
        var opened = new MenuViewEvent(viewer, view, "test", MenuViewEvent.Type.OPEN, "");
        var focus = new MenuViewEvent(viewer, view, "test", MenuViewEvent.Type.FOCUS_CHANGED, "button");
        var closed = new MenuViewEvent(viewer, view, "test", MenuViewEvent.Type.CLOSE, "");
        var buffer = new MenuEventBuffer(2);
        buffer.add(opened);
        buffer.add(focus);
        buffer.add(closed);
        check(buffer.dropped() == 1);
        check(buffer.drain().equals(List.of(focus, closed)));
        check(buffer.drain().isEmpty());
        check(buffer.dropped() == 1);
        rejects(() -> new MenuEventBuffer(0));
    }

    /** Verifies view-local types, automatic refresh timing and stale worker results. */
    private static void variablesAndRefresh() {
        var initial = new MenuVariables(Map.of("show", true, "amount", 3, "label", "example", "scale", 1.0));
        var changed = initial.toggle("show").setLiteral("amount", "5").setLiteral("label", "new");
        check(initial.values().get("show").equals(true));
        check(changed.values().get("show").equals(false));
        check(changed.values().get("amount").equals(5));
        check(changed.values().get("label").equals("new"));
        check(changed.set("amount", 5) == changed);
        check(changed.toggle("show").values().get("show").equals(true));
        rejects(() -> initial.set("unknown", 1));
        rejects(() -> initial.set("amount", 2L));
        rejects(() -> initial.setLiteral("show", "yes"));
        rejects(() -> initial.toggle("amount"));
        rejects(() -> initial.setLiteral("scale", "NaN"));
        rejects(() -> initial.setLiteral("amount", "2147483648"));
        rejects(() -> new MenuVariables(Map.of("Invalid", true)));
        rejects(() -> new MenuVariables(Map.of("id", true)));
        var manual = MenuRefreshPolicy.manual();
        var interval = new MenuRefreshPolicy(MenuRefreshPolicy.Mode.INTERVAL, 100);
        var onChange = new MenuRefreshPolicy(MenuRefreshPolicy.Mode.ON_CHANGE, 20);
        check(!manual.due(100, 20, true));
        check(!interval.due(99, 100, true));
        check(interval.due(100, 100, false));
        check(!onChange.due(100, 20, false));
        check(!onChange.due(19, 20, true));
        check(onChange.due(20, 20, true));
        rejects(() -> new MenuRefreshPolicy(MenuRefreshPolicy.Mode.INTERVAL, 19));
        rejects(() -> new MenuRefreshPolicy(MenuRefreshPolicy.Mode.ON_CHANGE, 12001));
        var gate = new SnapshotGate();
        var first = gate.begin();
        var latest = gate.begin();
        check(!gate.consume(first));
        check(!new SnapshotGate().consume(latest));
        check(gate.consume(latest));
        check(!gate.consume(latest));
        check(!gate.consume(null));
    }

    /** Verifies bounded overlay tracking, authoritative restoration and independent mask lifetimes. */
    private static void hud() {
        HudLedger<String> hud = new HudLedger<>(2);
        UUID a = new UUID(0, 1), b = new UUID(0, 2), c = new UUID(0, 3), d = new UUID(0, 4);
        hud.addBar(a, "old-a");
        hud.addBar(b, "old-b");
        hud.addBar(c, "overflow");
        hud.updateBar(d, previous -> "unknown");
        hud.assign(0, "player-list");
        hud.assign(1, "old-sidebar");
        hud.assign(2, "below-name");
        hud.assign(3, "team-black");
        hud.assign(18, "team-white");
        hud.assign(19, "invalid-slot");
        var opening = hud.begin(true, true);
        check(opening.bars().equals(Map.of(a, "old-a", b, "old-b")));
        check(new ArrayList<>(opening.bars().keySet()).equals(List.of(a, b)));
        check(opening.sidebars().equals(Map.of(1, "old-sidebar", 3, "team-black", 18, "team-white")));
        rejects(() -> new HudLedger<String>(0));
        check(hud.maskBar(a, false, false));
        check(!hud.maskBar(c, true, false));
        check(!hud.maskBar(d, false, false));
        hud.updateBar(a, previous -> "new-a");
        hud.removeBar(b);
        check(!hud.maskBar(b, false, true));
        check(!hud.maskBar(b, false, false));
        hud.addBar(c, "new-c");
        check(hud.maskBar(c, true, false));
        hud.updateBar(c, previous -> "latest-c");
        hud.assign(1, "new-sidebar");
        check(hud.maskAssignment(1, "new-sidebar"));
        hud.assign(3, "");
        check(!hud.maskAssignment(3, ""));
        hud.removeObjective("team-white");
        hud.assign(6, "new-team");
        check(hud.maskAssignment(6, "new-team"));
        check(!hud.maskAssignment(0, "player-list"));
        check(!hud.maskAssignment(2, "below-name"));
        check(!hud.maskAssignment(19, "invalid-slot"));
        var closing = hud.end();
        check(closing.bars().equals(Map.of(a, "new-a", c, "latest-c")));
        check(closing.sidebars().equals(Map.of(1, "new-sidebar", 6, "new-team")));
        check(opening.bars().get(a).equals("old-a"));
        check(hud.end().bars().isEmpty() && hud.end().sidebars().isEmpty());
        check(!hud.maskBar(a, false, false));
        check(!hud.maskAssignment(1, "new-sidebar"));
        var sidebarOnly = hud.begin(true, false);
        check(sidebarOnly.bars().isEmpty() && sidebarOnly.sidebars().size() == 2);
        check(!hud.maskBar(c, false, false));
        check(hud.end().bars().isEmpty());
        var bossOnly = hud.begin(false, true);
        check(bossOnly.sidebars().isEmpty() && bossOnly.bars().size() == 2);
        check(!hud.maskAssignment(1, "new-sidebar"));
        hud.removeBar(a);
        hud.removeBar(c);
        check(hud.end().bars().isEmpty());
        check(HudLedger.sidebarSlot(1) && HudLedger.sidebarSlot(3) && HudLedger.sidebarSlot(18));
        check(!HudLedger.sidebarSlot(-1) && !HudLedger.sidebarSlot(0) && !HudLedger.sidebarSlot(2) && !HudLedger.sidebarSlot(19));
    }

    /** Verifies pagination bounds, empty data sets and integer overflow protection. */
    private static void pages() {
        check(PageWindow.of(0, 6, 8).equals(new PageWindow(0, 1, 0, 0)));
        check(PageWindow.of(13, 6, 99).equals(new PageWindow(2, 3, 12, 13)));
        check(PageWindow.of(13, 6, -1).equals(new PageWindow(0, 3, 0, 6)));
        check(PageWindow.of(Integer.MAX_VALUE, Integer.MAX_VALUE - 1, 1).to() == Integer.MAX_VALUE);
        check(PageWindow.of(13, 6, 1).hasPrevious() && PageWindow.of(13, 6, 1).hasNext());
        rejects(() -> PageWindow.of(10, 0, 0));
        check(PageWindow.sliding(13, 6, 3, 0).equals(new PageWindow(0, 4, 0, 6)));
        check(PageWindow.sliding(13, 6, 3, 1).equals(new PageWindow(1, 4, 3, 9)));
        check(PageWindow.sliding(13, 6, 3, 99).equals(new PageWindow(3, 4, 9, 13)));
        check(PageWindow.sliding(0, 6, 3, 99).equals(new PageWindow(0, 1, 0, 0)));
        check(PageWindow.sliding(6, 6, 3, 1).equals(new PageWindow(0, 1, 0, 6)));
        check(PageWindow.sliding(Integer.MAX_VALUE, 6, 3, Integer.MAX_VALUE).to() == Integer.MAX_VALUE);
        rejects(() -> PageWindow.sliding(10, 6, 7, 0));
        rejects(() -> PageWindow.sliding(10, 6, 0, 0));
        for (int size = 0; size < 60; size++) {
            for (int stride = 1; stride <= 6; stride++) {
                var last = PageWindow.sliding(size, 6, stride, Integer.MAX_VALUE);
                check(last.to() == size && last.from() % stride == 0 && !last.hasNext());
                if (last.hasPrevious()) check(PageWindow.sliding(size, 6, stride, last.page() - 1).to() < size);
            }
        }
    }

    /** Verifies layout offsets, nested permissions, stable paths and bounded geometry. */
    private static void layouts() {
        var root = new Rect(0, 0, 200, 100);
        var left = leaf("left", box(0, 0, 40, 30), "button.use");
        var right = leaf("right", box(0, 0, 60, 50), "");
        var horizontal = new LayoutTree.Layout(LayoutTree.Mode.HORIZONTAL, 10, 5, 1, LayoutTree.Alignment.CENTER);
        var area = new LayoutTree.Element<String>("toolbar", box(20, 10, 150, 80), "area.view", horizontal, List.of(left, right), null);
        var resolved = LayoutTree.compile(root, LayoutTree.Layout.absolute(), List.of(area));
        check(resolved.size() == 2);
        check(resolved.get(0).id().equals("toolbar/left"));
        check(resolved.get(0).bounds().equals(new Rect(30, 35, 40, 30)));
        check(resolved.get(1).bounds().equals(new Rect(75, 25, 60, 50)));
        check(resolved.get(0).permissions().equals(List.of("area.view", "button.use")));
        check(resolved.get(1).permissions().equals(List.of("area.view")));
        check(LayoutTree.compile(root, LayoutTree.Layout.absolute(), List.of(area)).equals(resolved));
        var half = new LayoutTree.Box(new LayoutTree.Length(25, true), new LayoutTree.Length(10, true),
                new LayoutTree.Length(50, true), new LayoutTree.Length(50, true));
        check(LayoutTree.compile(root, LayoutTree.Layout.absolute(), List.of(leaf("percent", half, ""))).get(0)
                .bounds().equals(new Rect(50, 10, 100, 50)));
        var vertical = new LayoutTree.Layout(LayoutTree.Mode.VERTICAL, 0, 5, 1, LayoutTree.Alignment.END);
        var stacked = LayoutTree.compile(root, vertical, List.of(left, right));
        check(stacked.get(0).bounds().equals(new Rect(160, 0, 40, 30)));
        check(stacked.get(1).bounds().equals(new Rect(140, 35, 60, 50)));
        var grid = new LayoutTree.Layout(LayoutTree.Mode.GRID, 0, 10, 2, LayoutTree.Alignment.CENTER);
        var square = leaf("a", box(0, 0, 30, 30), "");
        var second = leaf("b", box(0, 0, 30, 30), "");
        var third = leaf("c", box(0, 0, 30, 30), "");
        var gridded = LayoutTree.compile(root, grid, List.of(square, second, third));
        check(gridded.get(0).bounds().equals(new Rect(32.5, 7.5, 30, 30)));
        check(gridded.get(1).bounds().equals(new Rect(137.5, 7.5, 30, 30)));
        check(gridded.get(2).bounds().equals(new Rect(32.5, 62.5, 30, 30)));
        var stack = new LayoutTree.Layout(LayoutTree.Mode.STACK, 0, 0, 1, LayoutTree.Alignment.CENTER);
        check(LayoutTree.compile(root, stack, List.of(left, right)).get(1).bounds().equals(new Rect(70, 25, 60, 50)));
        rejects(() -> LayoutTree.compile(root, LayoutTree.Layout.absolute(), List.of(left, left)));
        rejects(() -> LayoutTree.compile(root, horizontal, List.of(leaf("offset", box(1, 0, 10, 10), ""))));
        rejects(() -> LayoutTree.compile(root, horizontal, List.of(leaf("wide", box(0, 0, 190, 10), ""))));
        rejects(() -> LayoutTree.compile(root, LayoutTree.Layout.absolute(), List.of(leaf("outside", box(199, 0, 2, 1), ""))));
        rejects(() -> new LayoutTree.Length(Double.NaN, false));
        rejects(() -> new LayoutTree.Length(101, true));
        rejects(() -> box(0, 0, 0, 1));
        rejects(() -> new LayoutTree.Layout(LayoutTree.Mode.GRID, 0, 0, 0, LayoutTree.Alignment.START));
        var empty = new LayoutTree.Element<String>("empty", box(0, 0, 10, 10), "", LayoutTree.Layout.absolute(), List.of(), null);
        check(LayoutTree.compile(root, LayoutTree.Layout.absolute(), List.of(empty)).isEmpty());
        LayoutTree.Element<String> nested = square;
        for (int i = 0; i < 17; i++)
            nested = new LayoutTree.Element<>("n" + i, box(0, 0, 100, 100), "", LayoutTree.Layout.absolute(), List.of(nested), null);
        var flex = new LayoutTree.Layout(LayoutTree.Mode.FLEX, 0, 20, 1, LayoutTree.Alignment.CENTER);
        var small = new LayoutTree.Box(new LayoutTree.Length(0, false), new LayoutTree.Length(0, false), new LayoutTree.Length(100, true),
                new LayoutTree.Length(50, true), 5, LayoutTree.Alignment.START, LayoutTree.Alignment.START, 1);
        var large = new LayoutTree.Box(small.x(), small.y(), small.width(), small.height(), 5, small.anchorX(), small.anchorY(), 2);
        var flexed = LayoutTree.compile(root, flex, List.of(leaf("a", small, ""), leaf("b", large, "")));
        check(flexed.get(0).bounds().equals(new Rect(5, 27.5, 50, 45)));
        check(flexed.get(1).bounds().equals(new Rect(85, 27.5, 110, 45)));
        var anchored = new LayoutTree.Box(new LayoutTree.Length(10, false), new LayoutTree.Length(0, false), new LayoutTree.Length(40, false),
                new LayoutTree.Length(20, false), 5, LayoutTree.Alignment.END, LayoutTree.Alignment.CENTER, 1);
        check(LayoutTree.compile(root, LayoutTree.Layout.absolute(), List.of(leaf("anchor", anchored, ""))).getFirst().bounds().equals(new Rect(145, 40, 40, 20)));
        rejects(() -> LayoutTree.compile(root, flex, List.of(leaf("anchor", anchored, ""))));
        var tooDeep = nested;
        rejects(() -> LayoutTree.compile(root, LayoutTree.Layout.absolute(), List.of(tooDeep)));
    }

    /** Tests typed numeric sorting, missing values, immutable snapshots and bounded source registration. */
    private static void dataViews() {
        var first = Map.<String, Object>of("name", "B", "chance", 2.5, "rarity", 3);
        var second = Map.<String, Object>of("name", "A", "chance", 10, "rarity", 5);
        var hidden = Map.<String, Object>of("name", "C", "rarity", 1);
        var rows = List.of(first, hidden, second);
        var descending = new MenuData.View(List.of(), "chance", MenuData.Order.DESC);
        check(descending.apply(rows, value -> value).equals(List.of(second, first, hidden)));
        check(new MenuData.View(List.of(), "chance", MenuData.Order.ASC).apply(rows, value -> value).equals(List.of(first, second, hidden)));
        var rare = new MenuData.Condition("rarity", MenuData.Operator.GE, 3);
        check(rare.test(first) && rare.test(second) && !rare.test(hidden));
        check(!rare.test(Map.of("rarity", "5")));
        check(!new MenuData.Condition("chance", MenuData.Operator.NE, 0).test(hidden));
        check(new MenuData.Condition("name", MenuData.Operator.CONTAINS, "B").test(first));
        check(new MenuData.Condition("chance", MenuData.Operator.EXISTS, null).test(second));
        check(!new MenuData.Condition("chance", MenuData.Operator.EXISTS, null).test(hidden));
        check(new MenuData.View(List.of(rare), "chance", MenuData.Order.DESC).apply(rows, value -> value).equals(List.of(second, first)));
        var mutable = new java.util.HashMap<String, Object>();
        mutable.put("balance", 1);
        var snapshot = MenuData.snapshot(mutable);
        mutable.put("balance", 5);
        check(snapshot.get("balance").equals(1));
        rejects(() -> MenuData.snapshot(Map.of("id", "reserved")));
        rejects(() -> MenuData.snapshot(Map.of("bad", Double.NaN)));
        rejects(() -> MenuData.snapshot(Map.of("bad", new StringBuilder())));
        rejects(() -> new MenuData.Condition("chance", MenuData.Operator.EXISTS, 1));
        var providers = new DataProviderRegistry<String, List<String>>();
        providers.register("test:rows", List::of);
        check(providers.contains("test:rows"));
        check(providers.resolve("test:rows", "row").equals(List.of("row")));
        rejects(() -> providers.register("test:rows", List::of));
        rejects(() -> providers.resolve("test:missing", "row"));
        rejects(() -> providers.register("unqualified", List::of));
        var mixed = List.of(Map.<String, Object>of("x", 1), Map.<String, Object>of("x", "x"), Map.<String, Object>of("x", true));
        check(new MenuData.View(List.of(), "x", MenuData.Order.DESC).apply(mixed, value -> value).equals(mixed));
    }

    /** Exercises bounded LIFO navigation and release of old views. */
    private static void history() {
        var history = new MenuHistory<String>(2);
        history.push("a"); history.push("b"); history.push("c");
        check(history.size() == 2);
        check("c".equals(history.pop()));
        check("b".equals(history.pop()));
        check(history.pop() == null);
        history.push("d"); history.clear();
        check(history.size() == 0);
        rejects(() -> new MenuHistory<>(0));
    }

    /**
     * Creates a literal placement for the layout fixture.
     * @param x horizontal offset
     * @param y vertical offset
     * @param width logical width
     * @param height logical height
     * @return immutable placement
     */
    private static LayoutTree.Box box(double x, double y, double width, double height) {
        return new LayoutTree.Box(new LayoutTree.Length(x, false), new LayoutTree.Length(y, false),
                new LayoutTree.Length(width, false), new LayoutTree.Length(height, false));
    }

    /**
     * Creates a simple immutable leaf for layout contract tests.
     * @param id local identifier
     * @param box placement
     * @param permission optional visibility permission
     * @return leaf node
     */
    private static LayoutTree.Element<String> leaf(String id, LayoutTree.Box box, String permission) {
        return new LayoutTree.Element<>(id, box, permission, null, List.of(), id);
    }

    /** Verifies front-facing projection, reach and randomized coordinate round-trips. */
    private static void geometry() {
        Vec eye = new Vec(20, 64, -30);
        Vec forward = new Vec(0, 0, 1);
        CanvasGeometry plane = CanvasGeometry.facing(eye, forward, 3.5, 3.6, 2.52, 1000, 700);
        Hit center = plane.intersect(eye, forward, 4);
        check(center != null && near(center.x(), 500) && near(center.y(), 350));
        check(plane.intersect(eye, forward, 3) == null);
        check(plane.intersect(eye, forward.scale(-1), 4) == null);
        check(plane.intersect(eye, new Vec(1, 0, 0), 4) == null);
        check(plane.intersect(eye, plane.point(-2, 100, 0).subtract(eye), 5) == null);
        check(new Rect(0, 0, 10, 10).contains(0, 0));
        check(!new Rect(0, 0, 10, 10).contains(10, 5));
        rejects(() -> new Vec(0, 0, 0).unit());
        Random random = new Random(20261130);
        for (int i = 0; i < 1000; i++) {
            Vec direction = i == 0 ? new Vec(0, 1, 0) : i == 1 ? new Vec(0, -1, 0)
                    : new Vec(random.nextDouble() - .5, random.nextDouble() - .5, random.nextDouble() - .5);
            CanvasGeometry canvas = CanvasGeometry.facing(eye, direction, 3.5, 3.6, 2.52, 1000, 700);
            double x = 1 + random.nextDouble() * 998, y = 1 + random.nextDouble() * 698;
            Hit hit = canvas.intersect(eye, canvas.point(x, y, 0).subtract(eye), 6);
            check(hit != null && near(hit.x(), x) && near(hit.y(), y));
        }
    }

    /** Verifies keyboard cursor bounds, diagonal normalization, idle behavior and invalid input. */
    private static void cursor() {
        VirtualCursor cursor = new VirtualCursor(1000, 700, .05);
        check(near(cursor.x(), 500) && near(cursor.y(), 350));
        check(!cursor.move(0, 0));
        check(cursor.move(1, 0) && near(cursor.x(), 535) && near(cursor.y(), 350));
        check(cursor.move(-1, 0) && near(cursor.x(), 500));
        check(cursor.move(1, 1) && near(Math.hypot(cursor.x() - 500, cursor.y() - 350), 35));
        for (int i = 0; i < 100; i++) cursor.move(1, 1);
        check(cursor.x() < 1000 && cursor.y() < 700 && near(cursor.x(), 1000) && near(cursor.y(), 700));
        check(!cursor.move(1, 1));
        for (int i = 0; i < 100; i++) cursor.move(-1, -1);
        check(cursor.x() == 0 && cursor.y() == 0);
        check(!cursor.move(-1, -1));
        rejects(() -> cursor.move(2, 0));
        rejects(() -> new VirtualCursor(0, 700, .05));
        rejects(() -> new VirtualCursor(1000, 700, Double.NaN));
    }

    /** Verifies mouse wrap, baseline resets, invalid samples and cursor clamping. */
    private static void mouse() {
        MouseRotation tracker = new MouseRotation(90);
        check(tracker.accept(179, 10).equals(MouseRotation.Delta.ZERO));
        var motion = tracker.accept(-179, 13);
        check(near(motion.x(), 2) && near(motion.y(), 3));
        motion = tracker.accept(179, 11);
        check(near(motion.x(), -2) && near(motion.y(), -2));
        check(tracker.accept(Float.NaN, 0).equals(MouseRotation.Delta.ZERO));
        check(tracker.accept(179, 91).equals(MouseRotation.Delta.ZERO));
        check(tracker.accept(0, 0).equals(MouseRotation.Delta.ZERO));
        tracker.reset(120, 0);
        check(tracker.accept(120, 0).equals(MouseRotation.Delta.ZERO));
        check(tracker.accept(125, -5).equals(new MouseRotation.Delta(5, -5)));
        tracker.reset(Float.NaN, 0);
        check(tracker.accept(0, 0).equals(MouseRotation.Delta.ZERO));
        rejects(() -> new MouseRotation(0));
        VirtualCursor cursor = new VirtualCursor(1000, 700, .05);
        check(cursor.translate(10, -15) && near(cursor.x(), 510) && near(cursor.y(), 335));
        check(!cursor.translate(Double.NaN, 0));
        check(cursor.translate(10000, -10000) && cursor.x() < 1000 && near(cursor.x(), 1000) && cursor.y() == 0);
        check(!cursor.translate(10, -10));
    }

    /** Verifies replacement, identity-based closure and coordinated ownership. */
    private static void sessions() {
        UUID viewer = UUID.randomUUID();
        List<Object> disposed = new ArrayList<>();
        SessionRegistry<Object> registry = new SessionRegistry<>(disposed::add);
        Object first = new Object(), second = new Object();
        registry.replace(viewer, first);
        registry.replace(viewer, second);
        check(disposed.equals(List.of(first)) && registry.get(viewer) == second);
        check(!registry.close(viewer, first));
        check(registry.close(viewer, second));
        check(registry.size() == 0 && disposed.equals(List.of(first, second)));
        registry.replace(viewer, first);
        check(!registry.transfer(viewer, second, first));
        check(registry.transfer(viewer, first, second));
        check(registry.get(viewer) == second && disposed.size() == 2);
        check(!registry.close(viewer, first));
        check(registry.close(viewer, second) && disposed.size() == 3);
        AtomicInteger closures = new AtomicInteger();
        SessionCoordinator firstOwner = new SessionCoordinator();
        SessionCoordinator secondOwner = new SessionCoordinator();
        var peers = List.of(firstOwner.endpoint(), secondOwner.endpoint());
        AtomicReference<SessionCoordinator.Lease> firstLease = new AtomicReference<>();
        var a = firstOwner.claim(viewer, () -> {
            closures.incrementAndGet();
            firstOwner.release(firstLease.get());
        }, peers);
        firstLease.set(a);
        // A reservation cannot be evicted until its backend is ready.
        try { secondOwner.claim(viewer, () -> {}, peers); throw new AssertionError("Expected busy lease"); }
        catch (IllegalStateException expected) { check(secondOwner.endpoint().isEmpty()); }
        a.activate();
        var b = secondOwner.claim(viewer, () -> {}, peers);
        check(closures.get() == 1 && firstOwner.endpoint().isEmpty() && secondOwner.endpoint().get(viewer) == b);
        firstOwner.release(a);
        check(secondOwner.endpoint().get(viewer) == b);
        b.activate();
        // An owner that fails to release its lease is not silently displaced.
        try { firstOwner.claim(viewer, () -> {}, peers); throw new AssertionError("Expected unresolved owner"); }
        catch (IllegalStateException expected) { check(firstOwner.endpoint().isEmpty() && secondOwner.endpoint().get(viewer) == b); }
        secondOwner.release(b);
        var failed = new AtomicReference<SessionCoordinator.Lease>();
        failed.set(firstOwner.claim(viewer, () -> {
            failed.get().fail(new IllegalStateException("test cleanup"));
            firstOwner.release(failed.get());
        }, peers));
        failed.get().activate();
        try { secondOwner.claim(viewer, () -> {}, peers); throw new AssertionError("Expected cleanup failure"); }
        catch (IllegalStateException expected) { check(secondOwner.endpoint().isEmpty() && firstOwner.endpoint().isEmpty()); }
        var independent = firstOwner.claim(UUID.randomUUID(), () -> {}, peers);
        var next = secondOwner.claim(viewer, () -> {}, peers);
        check(firstOwner.endpoint().size() == 1 && secondOwner.endpoint().get(viewer) == next);
        firstOwner.release(independent);
        secondOwner.release(next);
        AtomicInteger attempts = new AtomicInteger();
        SessionRegistry<Object> failing = new SessionRegistry<>(ignored -> { attempts.incrementAndGet(); throw new IllegalStateException("test"); });
        failing.replace(viewer, first);
        failing.replace(UUID.randomUUID(), second);
        try { failing.closeAll(); throw new AssertionError("Expected cleanup failure"); }
        catch (IllegalStateException expected) { check(failing.size() == 0 && attempts.get() == 2 && expected.getSuppressed().length == 1); }
    }

    /** Verifies the JDK-only endpoint through a genuinely isolated library classloader. */
    private static void isolatedClassloader() {
        URL location = SessionCoordinator.class.getProtectionDomain().getCodeSource().getLocation();
        try (URLClassLoader loader = new URLClassLoader(new URL[]{location}, ClassLoader.getPlatformClassLoader())) {
            Class<?> type = loader.loadClass(SessionCoordinator.class.getName());
            check(type != SessionCoordinator.class);
            Object foreign = type.getConstructor().newInstance();
            Map<?, ?> endpoint = (Map<?, ?>) type.getMethod("endpoint").invoke(foreign);
            UUID viewer = UUID.randomUUID();
            var foreignLease = new AtomicReference<Object>();
            Runnable close = () -> {
                try { type.getMethod("release", foreignLease.get().getClass()).invoke(foreign, foreignLease.get()); }
                catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
            };
            Object lease = type.getMethod("claim", UUID.class, Runnable.class, Iterable.class)
                    .invoke(foreign, viewer, close, List.of(endpoint));
            foreignLease.set(lease);
            lease.getClass().getMethod("activate").invoke(lease);
            SessionCoordinator local = new SessionCoordinator();
            var next = local.claim(viewer, () -> {}, List.of(endpoint, local.endpoint()));
            check(endpoint.isEmpty() && local.endpoint().get(viewer) == next);
            local.release(next);
            check(local.endpoint().isEmpty());
        } catch (ReflectiveOperationException | java.io.IOException failure) {
            throw new AssertionError("Isolated lease endpoint test failed", failure);
        }
    }

    /** Verifies that only explicitly registered actions may execute. */
    private static void actions() {
        ActionRegistry<Integer> registry = new ActionRegistry<>();
        AtomicInteger sum = new AtomicInteger();
        registry.register("test:add", sum::addAndGet);
        check(registry.contains("test:add") && registry.execute("test:add", 5) && sum.get() == 5);
        check(!registry.execute("test:missing", 7) && sum.get() == 5);
        rejects(() -> registry.register("test:add", sum::addAndGet));
        rejects(() -> registry.register("arbitrary code", sum::addAndGet));
    }

    /**
     * Compares two projected coordinates with a small rounding tolerance.
     * @param a first coordinate
     * @param b second coordinate
     * @return whether the coordinates match
     */
    private static boolean near(double a, double b) { return Math.abs(a - b) < 1e-7; }

    /**
     * Asserts a condition independently of the JVM assertion flag.
     * @param condition required condition
     */
    private static void check(boolean condition) {
        checks++;
        if (!condition) throw new AssertionError("Core check failed: " + checks);
    }

    /**
     * Verifies that an invalid input is rejected.
     * @param action invalid operation
     */
    private static void rejects(Runnable action) {
        try { action.run(); throw new AssertionError("Expected validation failure"); }
        catch (IllegalArgumentException expected) { checks++; }
    }
}
