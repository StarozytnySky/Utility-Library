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
import org.bukkit.util.Transformation;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * Owns an experimental detached camera, six opaque visual walls and one virtual cursor.
 * No actual blocks, game modes, world entities or player positions are changed.
 */
final class PacketVirtualCamera implements AutoCloseable {
    private final Player viewer;
    private final CanvasGeometry geometry;
    private final DisplayMenuDefinition definition;
    private final PacketSceneInputRouter router;
    private final Location origin;
    private final Location cursorOrigin;
    private final Quaternionf basis;
    private final List<Display> handles = new ArrayList<>(8);
    private PacketSceneInputRouter.InputState input;
    private BlockDisplay cursor;
    private boolean cameraSent;
    private boolean closed;

    /**
     * Creates an empty owned camera scene without sending packets.
     * @param viewer private recipient
     * @param geometry menu plane
     * @param definition camera and rendering configuration
     * @param router shared backend input router
     */
    PacketVirtualCamera(Player viewer, CanvasGeometry geometry, DisplayMenuDefinition definition, PacketSceneInputRouter router) {
        this.viewer = viewer;
        this.geometry = geometry;
        this.definition = definition;
        this.router = router;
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
        cursor = createBlock(cursorOrigin, definition.camera().cursorBlock());
        positionCursor(geometry.canvasWidth() * .5, geometry.canvasHeight() * .5);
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
        input = router.attach(viewer.getUniqueId(), definition, camera.getEntityId());
        // Mark before sending so failure cleanup also handles a partially accepted camera packet.
        cameraSent = true;
        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, new WrapperPlayServerCamera(camera.getEntityId()));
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
        // Keep the cursor in front of every configured component, including scaled item models.
        double depth = definition.camera().distance() * .45;
        // Perspective changes apparent screen coordinates at different depths. Project toward the camera
        // to retain the cursor's logical position on the base hit plane.
        Vec eye = geometry.center().add(geometry.normal().scale(definition.camera().distance()));
        double ratio = 1 - depth / definition.camera().distance();
        Vec base = geometry.point(x - size * .5, y + size * .5, 0);
        Vec point = eye.add(base.subtract(eye).scale(ratio));
        cursor.setTransformation(new Transformation(vector(point.subtract(geometry.center())), new Quaternionf(basis),
                new Vector3f((float) (size * geometry.width() / geometry.canvasWidth() * ratio),
                        (float) (size * geometry.height() / geometry.canvasHeight() * ratio), .002f), new Quaternionf()));
    }

    /**
     * Sends only cursor metadata after a logical movement.
     * @param x logical horizontal coordinate
     * @param y logical vertical coordinate
     */
    void cursor(double x, double y) {
        if (closed || cursor == null) return;
        positionCursor(x, y);
        metadata(cursor);
    }

    /** @return latest input directions and pending edge-triggered actions */
    SceneInput pollInput() {
        if (input == null) return SceneInput.NONE;
        acknowledgePredictions();
        return input.poll();
    }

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
    private void spawn(Display display, Location location) {
        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, new WrapperPlayServerSpawnEntity(display.getEntityId(),
                display.getUniqueId(), SpigotConversionUtil.fromBukkitEntityType(display.getType()),
                SpigotConversionUtil.fromBukkitLocation(location), 0, 0, null));
        metadata(display);
    }

    /** @param display entity whose metadata should be sent */
    private void metadata(Display display) {
        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,
                new WrapperPlayServerEntityMetadata(display.getEntityId(), SpigotConversionUtil.getEntityMetadata(display)));
    }

    /** @return whether the viewer and shared transport can receive cleanup packets */
    private boolean transportReady() {
        return viewer.isOnline() && PacketEvents.getAPI() != null && !PacketEvents.getAPI().isTerminated();
    }

    /** Restores the local player camera before removing the visual enclosure, unless externally replaced. */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            if (cameraSent && transportReady()) {
                if (input == null || !input.superseded())
                    PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, new WrapperPlayServerCamera(viewer.getEntityId()));
                acknowledgePredictions();
                // The client may have predicted an item use or a hotbar change; send live server state.
                PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,
                        new WrapperPlayServerHeldItemChange(viewer.getInventory().getHeldItemSlot()));
                viewer.updateInventory();
            }
        } finally {
            try {
                if (input != null) router.detach(viewer.getUniqueId(), input);
            } finally {
                try {
                    if (!handles.isEmpty() && transportReady()) {
                        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, new WrapperPlayServerDestroyEntities(
                                handles.stream().mapToInt(Display::getEntityId).toArray()));
                    }
                } finally {
                    handles.clear();
                    cursor = null;
                    input = null;
                }
            }
        }
    }

    /**
     * @param value finite world-space vector
     * @return float vector for display metadata
     */
    private static Vector3f vector(Vec value) { return new Vector3f((float) value.x(), (float) value.y(), (float) value.z()); }
}
