package org.broken.arrow.library.menu.display.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCamera;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAcknowledgeBlockChanges;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.broken.arrow.library.menu.core.CanvasGeometry;
import org.broken.arrow.library.menu.core.CanvasGeometry.Vec;
import org.broken.arrow.library.menu.display.DisplayMenuDefinition;
import org.broken.arrow.library.menu.display.DisplayRenderBackend.SceneInput;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Pig;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.ItemStack;
import net.kyori.adventure.text.minimessage.MiniMessage;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerActionBar;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerClearTitles;
import org.bukkit.util.Transformation;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * Owns an experimental detached camera, six opaque visual walls and one virtual cursor.
 * No actual blocks, game modes or world entities are changed by the renderer. Client mount prediction requires integration testing.
 */
final class PacketVirtualCamera implements AutoCloseable {
    private final Player viewer;
    private final CanvasGeometry geometry;
    private final DisplayMenuDefinition definition;
    private final PacketSceneInputRouter router;
    private final PacketHudTracker hudTracker;
    private PacketHudTracker.Lease hudLease;
    private final Location origin;
    private final Location cursorOrigin;
    private final Quaternionf basis;
    private final List<Entity> handles = new ArrayList<>(9);
    private PacketSceneInputRouter.InputState input;
    private Display cursor;
    private Pig mount;
    private boolean mountAttached;
    private boolean cameraSent;
    private boolean closed;

    /**
     * Creates an empty owned camera scene without sending packets.
     * @param viewer private recipient
     * @param geometry menu plane
     * @param definition camera and rendering configuration
     * @param router shared backend input router
     * @param hudTracker optional shared HUD observer
     */
    PacketVirtualCamera(Player viewer, CanvasGeometry geometry, DisplayMenuDefinition definition, PacketSceneInputRouter router, PacketHudTracker hudTracker) {
        this.viewer = viewer;
        this.geometry = geometry;
        this.definition = definition;
        this.router = router;
        this.hudTracker = hudTracker;
        Vec eye = geometry.center().add(geometry.normal().scale(definition.camera().distance()));
        this.origin = new Location(viewer.getWorld(), eye.x(), eye.y(), eye.z(), 0, 0);
        Vec center = geometry.center();
        this.cursorOrigin = new Location(viewer.getWorld(), center.x(), center.y(), center.z(), 0, 0);
        this.basis = new Quaternionf().setFromNormalized(new Matrix3f().setColumn(0, vector(geometry.right()))
                .setColumn(1, vector(geometry.up())).setColumn(2, vector(geometry.normal())));
    }

    /** Creates the enclosure and cursor before exposing the detached camera to the client. */
    void activate() {
        if (closed || cameraSent || !handles.isEmpty()) throw new IllegalStateException("Camera scene cannot be activated twice");
        double r = definition.camera().enclosureRadius();
        double diameter = 2 * r;
        // Six solid slabs, slightly overlapping at the corners. The floor is above the world ceiling.
        wall(-r, -r, -r, diameter, diameter, .25);
        wall(-r, -r, r - .25, diameter, diameter, .25);
        wall(-r, -r, -r, .25, diameter, diameter);
        wall(r - .25, -r, -r, .25, diameter, diameter);
        wall(-r, -r, -r, diameter, .25, diameter);
        wall(-r, r - .25, -r, diameter, .25, diameter);
        cursor = createCursor();
        var settings = definition.camera().mouse();
        positionCursor(Math.min(geometry.canvasWidth() * settings.startX(), Math.nextDown((double) geometry.canvasWidth())),
                Math.min(geometry.canvasHeight() * settings.startY(), Math.nextDown((double) geometry.canvasHeight())));
        spawn(cursor, cursorOrigin);
        TextDisplay camera = origin.getWorld().createEntity(origin, TextDisplay.class);
        handles.add(camera);
        camera.setGravity(false);
        camera.setDisplayWidth(0);
        camera.setDisplayHeight(0);
        camera.setBillboard(Display.Billboard.FIXED);
        camera.text(net.kyori.adventure.text.Component.empty());
        camera.setDefaultBackground(false);
        camera.setBackgroundColor(org.bukkit.Color.fromARGB(0));
        camera.setTextOpacity((byte) 0);
        spawn(camera, origin);
        input = router.attach(viewer.getUniqueId(), definition, camera.getEntityId(), viewer.getInventory().getHeldItemSlot());
        if (definition.camera().mouse().mouse()) {
            // The mount is near the actual body, never in the remote camera scene.
            Location body = viewer.getLocation();
            mount = body.getWorld().createEntity(body, Pig.class);
            handles.add(mount);
            mount.setInvisible(true);
            mount.setAI(false);
            mount.setGravity(false);
            mount.setSilent(true);
            mount.setCollidable(false);
            spawn(mount, body);
            mountAttached = true;
            PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,
                    new WrapperPlayServerSetPassengers(mount.getEntityId(), new int[]{viewer.getEntityId()}));
        }
        activateHud();
        // Mark before sending so failure cleanup also handles a partially accepted camera packet.
        cameraSent = true;
        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, new WrapperPlayServerCamera(camera.getEntityId()));
    }

    /** Masks configured overlays on the client without changing actual HUD ownership or game state. */
    private void activateHud() {
        var policy = definition.hud();
        if (!policy.hideActionBar() && !policy.hideTitles() && !policy.tracked()) return;
        var user = PacketEvents.getAPI().getPlayerManager().getUser(viewer);
        if (user == null) throw new IllegalStateException("HUD viewer connection unavailable");
        if (policy.tracked() && hudTracker != null) hudLease = hudTracker.open(user, policy);
        // These are transient texts, not persistent overlays. Do not replay old text on release.
        if (policy.hideActionBar()) user.sendPacketSilently(new WrapperPlayServerActionBar(net.kyori.adventure.text.Component.empty()));
        if (policy.hideTitles()) user.sendPacketSilently(new WrapperPlayServerClearTitles(false));
    }

    /** @return a tracked cursor using the configured primitive style */
    private Display createCursor() {
        var settings = definition.camera();
        if (settings.mouse().style() == org.broken.arrow.library.menu.display.DisplayMouseDefinition.Style.BLOCK)
            return createBlock(cursorOrigin, settings.cursorBlock());
        Display display;
        if (settings.mouse().style() == org.broken.arrow.library.menu.display.DisplayMouseDefinition.Style.TEXT) {
            TextDisplay text = cursorOrigin.getWorld().createEntity(cursorOrigin, TextDisplay.class);
            text.text(MiniMessage.miniMessage().deserialize(settings.mouse().text()));
            text.setDefaultBackground(false);
            text.setBackgroundColor(org.bukkit.Color.fromARGB(0));
            text.setShadowed(true);
            display = text;
        } else {
            ItemDisplay item = cursorOrigin.getWorld().createEntity(cursorOrigin, ItemDisplay.class);
            item.setItemStack(new ItemStack(settings.cursorBlock()));
            item.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.GUI);
            display = item;
        }
        handles.add(display);
        display.setGravity(false);
        display.setBillboard(Display.Billboard.FIXED);
        display.setBrightness(new Display.Brightness(definition.canvas().blockLight(), definition.canvas().skyLight()));
        display.setViewRange(Math.max(1, definition.canvas().viewRange()));
        display.setDisplayWidth(0);
        display.setDisplayHeight(0);
        return display;
    }

    /**
     * Creates a solid visual wall relative to the stationary camera.
     * @param x local x
     * @param y local y
     * @param z local z
     * @param width world width
     * @param height world height
     * @param depth world depth
     */
    private void wall(double x, double y, double z, double width, double height, double depth) {
        BlockDisplay display = createBlock(origin, definition.camera().background());
        display.setTransformation(new Transformation(new Vector3f((float) x, (float) y, (float) z), new Quaternionf(),
                new Vector3f((float) width, (float) height, (float) depth), new Quaternionf()));
        spawn(display, origin);
    }

    /**
     * Creates a tracked, unspawned metadata builder with full brightness.
     * @param location packet position
     * @param material opaque block material
     * @return owned display entity
     */
    private BlockDisplay createBlock(Location location, Material material) {
        BlockDisplay display = location.getWorld().createEntity(location, BlockDisplay.class);
        handles.add(display);
        display.setBlock(material.createBlockData());
        display.setGravity(false);
        display.setBillboard(Display.Billboard.FIXED);
        display.setBrightness(new Display.Brightness(definition.canvas().blockLight(), definition.canvas().skyLight()));
        display.setViewRange(Math.max(1, definition.canvas().viewRange()));
        display.setDisplayWidth(0);
        display.setDisplayHeight(0);
        return display;
    }

    /**
     * Applies the cursor transform relative to the menu center, without respawning it.
     * @param x cursor logical x
     * @param y cursor logical y
     */
    private void positionCursor(double x, double y) {
        double size = definition.camera().cursorSize();
        x += definition.camera().mouse().offsetX();
        y += definition.camera().mouse().offsetY();
        // Keep the cursor in front of every configured component, including scaled item models.
        double depth = definition.camera().distance() * .45;
        // Perspective changes apparent screen coordinates at different depths. Project toward the camera
        // to retain the cursor's logical position on the base hit plane.
        Vec eye = geometry.center().add(geometry.normal().scale(definition.camera().distance()));
        double ratio = 1 - depth / definition.camera().distance();
        boolean block = cursor instanceof BlockDisplay;
        Vec base = geometry.point(block ? x - size * .5 : x, block ? y + size * .5 : y, 0);
        Vec point = eye.add(base.subtract(eye).scale(ratio));
        float sx = (float) (size * geometry.width() / geometry.canvasWidth() * ratio);
        float sy = (float) (size * geometry.height() / geometry.canvasHeight() * ratio);
        Vector3f scale = block ? new Vector3f(sx, sy, .002f)
                : new Vector3f(cursor instanceof TextDisplay ? sy * 5 : sy);
        cursor.setTransformation(new Transformation(vector(point.subtract(geometry.center())), new Quaternionf(basis), scale, new Quaternionf()));
    }

    /**
     * Sends only cursor metadata after a logical movement.
     * @param x logical horizontal coordinate
     * @param y logical vertical coordinate
     */
    void cursor(double x, double y) {
        if (closed || cursor == null) return;
        int duration = definition.camera().mouse().interpolationTicks();
        cursor.setInterpolationDuration(duration);
        cursor.setInterpolationDelay(0);
        positionCursor(x, y);
        metadata(cursor);
    }

    /** @return latest input directions and pending edge-triggered actions */
    SceneInput pollInput() {
        if (input == null) return SceneInput.NONE;
        acknowledgePredictions();
        Float yaw = input.recenterYaw();
        if (yaw != null && transportReady()) PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,
                new WrapperPlayServerPlayerRotation(yaw, false, 0, false));
        return input.poll();
    }

    /** Clears pending view gestures while preserving the camera and mouse baseline. */
    void resetGestures() { if (input != null) input.resetGestures(); }

    /** Sends at most one coalesced prediction acknowledgement per tick. */
    private void acknowledgePredictions() {
        if (input == null || !transportReady()) return;
        int sequence = input.takeSequence();
        if (sequence >= 0) PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,
                new WrapperPlayServerAcknowledgeBlockChanges(sequence));
    }

    /**
     * Sends a private entity and its authoritative initial metadata.
     * @param display unspawned display entity
     * @param location spawn location
     */
    private void spawn(Entity display, Location location) {
        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, new WrapperPlayServerSpawnEntity(display.getEntityId(),
                display.getUniqueId(), SpigotConversionUtil.fromBukkitEntityType(display.getType()),
                SpigotConversionUtil.fromBukkitLocation(location), 0, 0, null));
        metadata(display);
    }

    /** @param display entity whose metadata should be sent */
    private void metadata(Entity display) {
        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,
                new WrapperPlayServerEntityMetadata(display.getEntityId(), SpigotConversionUtil.getEntityMetadata(display)));
    }

    /** @return whether the viewer and shared transport can receive cleanup packets */
    private boolean transportReady() {
        return viewer.isOnline() && PacketEvents.getAPI() != null && !PacketEvents.getAPI().isTerminated();
    }

    /** Restores each client subsystem independently before releasing all scene handles. */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        RuntimeException failure = null;
        try {
            if (transportReady()) {
                // Always attempt camera restoration even if passenger detachment or another packet fails.
                if (mountAttached) {
                    failure = cleanupStep(failure, () -> PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,
                            new WrapperPlayServerSetPassengers(mount.getEntityId(), new int[0])));
                    failure = cleanupStep(failure, () -> {
                        Location body = viewer.getLocation();
                        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,
                                new WrapperPlayServerPlayerRotation(body.getYaw(), false, body.getPitch(), false));
                    });
                }
                if (cameraSent && (input == null || !input.superseded())) {
                    failure = cleanupStep(failure, () -> PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,
                            new WrapperPlayServerCamera(viewer.getEntityId())));
                }
                if (input != null) failure = cleanupStep(failure, this::acknowledgePredictions);
                if (cameraSent || mountAttached || input != null) {
                    failure = cleanupStep(failure, () -> PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,
                            new WrapperPlayServerHeldItemChange(viewer.getInventory().getHeldItemSlot())));
                    failure = cleanupStep(failure, viewer::updateInventory);
                }
                if (!handles.isEmpty()) failure = cleanupStep(failure, () -> PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,
                        new WrapperPlayServerDestroyEntities(handles.stream().mapToInt(Entity::getEntityId).toArray())));
            } else if (viewer.isOnline() && (cameraSent || mountAttached || !handles.isEmpty())) {
                failure = new IllegalStateException("Display transport unavailable during client restoration");
            }
        } finally {
            try {
                if (hudLease != null) failure = cleanupStep(failure, hudLease::close);
                if (input != null) failure = cleanupStep(failure, () -> router.detach(viewer.getUniqueId(), input));
            } finally {
                handles.clear();
                hudLease = null;
                cursor = null;
                mount = null;
                input = null;
            }
        }
        if (failure != null) throw failure;
    }

    /**
     * Attempts every cleanup step while retaining previous failures for diagnostics.
     * @param previous accumulated failure, or null
     * @param action independent cleanup step
     * @return accumulated failure, or null if every step has succeeded
     */
    private static RuntimeException cleanupStep(RuntimeException previous, Runnable action) {
        try { action.run(); }
        catch (RuntimeException | LinkageError failure) {
            if (previous == null) return new IllegalStateException("Display scene restoration failed", failure);
            if (previous != failure) previous.addSuppressed(failure);
        }
        return previous;
    }

    /**
     * @param value finite world-space vector
     * @return float vector for display metadata
     */
    private static Vector3f vector(Vec value) { return new Vector3f((float) value.x(), (float) value.y(), (float) value.z()); }
}
