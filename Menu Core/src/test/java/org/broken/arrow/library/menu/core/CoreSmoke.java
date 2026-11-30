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
        cursor();
        mouse();
        hud();
        sessions();
        isolatedClassloader();
        actions();
        System.out.println("Core checks passed: " + checks);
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
