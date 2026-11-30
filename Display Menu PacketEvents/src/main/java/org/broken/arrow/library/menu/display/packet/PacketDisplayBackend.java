package org.broken.arrow.library.menu.display.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.util.PEVersion;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.broken.arrow.library.menu.core.CanvasGeometry;
import org.broken.arrow.library.menu.core.CanvasGeometry.Rect;
import org.broken.arrow.library.menu.core.CanvasGeometry.Vec;
import org.broken.arrow.library.menu.display.DisplayFrame;
import org.broken.arrow.library.menu.display.DisplayMenuDefinition;
import org.broken.arrow.library.menu.display.DisplayFrame.Primitive;
import org.broken.arrow.library.menu.display.DisplayMenuDefinition.Canvas;
import org.broken.arrow.library.menu.display.DisplayRenderBackend;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Private packet transport using Paper's unspawned display entities as metadata builders.
 * No display is added to a world, registered in the entity tracker or saved to a chunk.
 * The server allocates each protocol ID when the unspawned entity is constructed; no manual ID range is used.
 */
public final class PacketDisplayBackend implements DisplayRenderBackend {
    private final PacketSceneInputRouter inputRouter = new PacketSceneInputRouter();
    private static final PEVersion MINIMUM_VERSION = new PEVersion(2, 14, 0);
    private final Logger logger;
    private PacketHudTracker hudTracker;

    /**
     * Creates a transport backed by the server's existing PacketEvents instance.
     * @param logger owning plugin's diagnostic logger
     */
    public PacketDisplayBackend(Logger logger) { this.logger = Objects.requireNonNull(logger); }

    /**
     * Enables optional persistent HUD observation before any sessions are opened, preferably at startup.
     * Disable only after closing all scenes, for example during an atomic configuration reload.
     * @param enabled whether a loaded detached menu requests sidebar or boss bar masking
     */
    public void configureHudTracking(boolean enabled) {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("HUD configuration requires the primary server thread");
        if (enabled) {
            if (hudTracker == null) {
                if (!dependencyReady()) throw new IllegalStateException("PacketEvents HUD transport unavailable");
                hudTracker = new PacketHudTracker(logger);
            }
        } else if (hudTracker != null) {
            PacketHudTracker previous = hudTracker;
            hudTracker = null;
            previous.close();
        }
    }

    /** Retires the optional overlay journal after the runtime has closed all scenes. */
    @Override
    public void close() { configureHudTracking(false); }

    /**
     * Checks the initialized external dependency without attempting to bootstrap it.
     * @return whether the shared PacketEvents API is ready
     */
    public static boolean dependencyReady() {
        return Bukkit.getPluginManager().isPluginEnabled("packetevents") && PacketEvents.getAPI() != null
                && PacketEvents.getAPI().isInitialized() && !PacketEvents.getAPI().isTerminated()
                && PacketEvents.getAPI().getVersion().compareTo(MINIMUM_VERSION) >= 0;
    }

    /**
     * @param viewer viewer
     * @return whether a modern release client and the transport are available
     */
    @Override
    public boolean available(Player viewer) {
        if (!dependencyReady()) return false;
        var manager = PacketEvents.getAPI().getPlayerManager();
        var user = manager.getUser(viewer);
        if (user == null || user.getEncoderState() != ConnectionState.PLAY) return false;
        var version = manager.getClientVersion(viewer);
        return version != null && version != ClientVersion.UNKNOWN && version.isRelease()
                && version.isNewerThanOrEquals(ClientVersion.V_26_1);
    }

    /**
     * @param viewer viewer
     * @param geometry anchored plane
     * @param definition rendering and camera settings
     * @return empty private packet scene
     */
    @Override
    public Scene open(Player viewer, CanvasGeometry geometry, DisplayMenuDefinition definition) {
        if (!available(viewer)) throw new IllegalStateException("PacketEvents display transport unavailable");
        if (definition.camera().detached() && definition.hud().tracked()) configureHudTracking(true);
        return new PacketScene(viewer, geometry, definition, inputRouter, hudTracker);
    }

    /** Owns the virtual entities and their latest render state for one viewer. */
    private static final class PacketScene implements Scene {
        private final Player viewer;
        private final CanvasGeometry geometry;
        private final Canvas canvas;
        private final Location origin;
        private final Quaternionf basis;
        private final PacketVirtualCamera camera;
        private final Map<String, Handle> handles = new LinkedHashMap<>();
        private final Map<String, BlockData> blockStates = new HashMap<>();
        private String hovered;
        private boolean closed;

        /**
         * @param viewer viewer
         * @param geometry anchored plane
         * @param definition rendering and camera settings
         * @param inputRouter shared input router
         * @param hudTracker optional shared HUD observer
         */
        private PacketScene(Player viewer, CanvasGeometry geometry, DisplayMenuDefinition definition, PacketSceneInputRouter inputRouter, PacketHudTracker hudTracker) {
            this.viewer = viewer;
            this.geometry = geometry;
            this.canvas = definition.canvas();
            this.camera = definition.camera().detached() ? new PacketVirtualCamera(viewer, geometry, definition, inputRouter, hudTracker) : null;
            Vec center = geometry.center();
            this.origin = new Location(viewer.getWorld(), center.x(), center.y(), center.z(), 0, 0);
            this.basis = new Quaternionf().setFromNormalized(new Matrix3f().setColumn(0, vector(geometry.right()))
                    .setColumn(1, vector(geometry.up())).setColumn(2, vector(geometry.normal())));
        }

        /**
         * Diffs the new frame against the current handles, preserving unchanged entities and IDs.
         * @param frame next visible page
         */
        @Override
        public void render(DisplayFrame frame) { renderScroll(frame, "", 0); }

        /**
         * Interpolates movement only for retained primitives of the changing viewport.
         * @param frame next immutable visible frame
         * @param area viewport identifier
         * @param duration native interpolation duration in ticks
         */
        @Override
        public void renderScroll(DisplayFrame frame, String area, int duration) {
            if (closed) throw new IllegalStateException("Display scene is closed");
            List<Integer> removed = new ArrayList<>();
            for (var entry : handles.entrySet()) {
                Primitive replacement = frame.primitives().get(entry.getKey());
                if (replacement == null || replacement.kind() != entry.getValue().primitive.kind())
                    removed.add(entry.getValue().entity.getEntityId());
            }
            // Retain handles until the destroy packet is accepted, so failure cleanup can retry.
            destroy(removed.stream().mapToInt(Integer::intValue).toArray());
            handles.entrySet().removeIf(entry -> {
                Primitive replacement = frame.primitives().get(entry.getKey());
                return replacement == null || replacement.kind() != entry.getValue().primitive.kind();
            });
            for (var entry : frame.primitives().entrySet()) {
                String key = entry.getKey();
                Primitive primitive = entry.getValue();
                Handle handle = handles.get(key);
                if (handle == null) {
                    Display display = create(primitive);
                    handle = new Handle(display, primitive);
                    // Track before sending so a partial spawn can be removed during error cleanup.
                    handles.put(key, handle);
                    configure(display, primitive);
                    spawn(display);
                    metadata(display);
                } else if (!handle.primitive.equals(primitive)) {
                    boolean moving = duration > 0 && (key.startsWith("entry/" + area + "/") || key.equals("scroll/" + area + "/thumb"))
                            && (!handle.primitive.bounds().equals(primitive.bounds()) || !handle.primitive.transform().equals(primitive.transform()));
                    handle.entity.setInterpolationDuration(moving ? duration : 0);
                    handle.entity.setInterpolationDelay(0);
                    configure(handle.entity, primitive);
                    metadata(handle.entity);
                    handle.primitive = primitive;
                }
            }
        }

        /**
         * Updates only the previously hovered and newly hovered backgrounds.
         * @param component hovered component key, or null
         */
        @Override
        public void hover(String component) {
            if (closed || Objects.equals(hovered, component)) return;
            String previous = hovered;
            hovered = component;
            updateBackground(previous);
            updateBackground(component);
        }

        /** @param component component key whose block state may need to change */
        private void updateBackground(String component) {
            if (component == null) return;
            Handle handle = handles.get(component + "/block");
            if (handle == null || !(handle.entity instanceof BlockDisplay block) || handle.primitive.hoverBlock().isBlank()) return;
            BlockData desired = blockData(material(handle.primitive));
            if (block.getBlock().equals(desired)) return;
            block.setBlock(desired);
            metadata(block);
        }

        /**
         * @param primitive visual descriptor
         * @return block state corresponding to current hover state
         */
        private String material(Primitive primitive) {
            return primitive.component().equals(hovered) && !primitive.hoverBlock().isBlank() ? primitive.hoverBlock() : primitive.block();
        }

        /**
         * @param state validated canonical block state
         * @return cached block data
         */
        private BlockData blockData(String state) { return blockStates.computeIfAbsent(state, Bukkit::createBlockData); }

        /**
         * Allocates an unspawned Paper entity to obtain a server-owned protocol ID and metadata container.
         * @param primitive visual descriptor
         * @return unspawned display entity
         */
        private Display create(Primitive primitive) {
            return switch (primitive.kind()) {
                case BLOCK -> origin.getWorld().createEntity(origin, BlockDisplay.class);
                case TEXT -> origin.getWorld().createEntity(origin, TextDisplay.class);
                case ITEM -> origin.getWorld().createEntity(origin, ItemDisplay.class);
            };
        }

        /**
         * Applies metadata through the modern Paper API; no version-specific metadata indices are embedded.
         * @param entity unspawned entity serving as a metadata builder
         * @param primitive visual descriptor
         */
        private void configure(Display entity, Primitive primitive) {
            entity.setBillboard(Display.Billboard.FIXED);
            entity.setBrightness(new Display.Brightness(canvas.blockLight(), canvas.skyLight()));
            entity.setViewRange(canvas.viewRange());
            // Zero culling dimensions disable the default narrow culling box for translated display models.
            entity.setDisplayWidth(0);
            entity.setDisplayHeight(0);
            Rect r = primitive.bounds();
            double depth = primitive.node().layer() * canvas.layerStep();
            double sx = canvas.width() / canvas.logicalWidth();
            double sy = canvas.height() / canvas.logicalHeight();
            Quaternionf rotation = new Quaternionf(basis).rotateZ((float) -primitive.transform().angle());
            double localScale = primitive.transform().scale();
            Vec point;
            Vector3f scale;
            if (entity instanceof BlockDisplay block) {
                block.setBlock(blockData(material(primitive)));
                point = transformedPoint(primitive, r.x(), r.y() + r.height(), depth);
                scale = new Vector3f((float) (r.width() * sx * localScale), (float) (r.height() * sy * localScale), (float) primitive.node().thickness());
            } else if (entity instanceof TextDisplay text) {
                var style = primitive.node().text();
                text.text(primitive.text());
                text.setLineWidth(style.lineWidth());
                text.setDefaultBackground(false);
                text.setBackgroundColor(Color.fromARGB(style.backgroundArgb()));
                text.setTextOpacity((byte) style.opacity());
                text.setShadowed(style.shadow());
                text.setSeeThrough(style.seeThrough());
                text.setAlignment(style.alignment());
                // Vanilla glyphs use 1/40 world units per font pixel before entity scaling.
                float textScale = (float) (Math.min(sx, sy) * 40 * style.scale() * localScale);
                double lines = Math.max(1, style.text().lines().count());
                point = transformedPoint(primitive, r.x() + r.width() * .5, r.y() + r.height() * .5 + lines * 4.5 * style.scale() + style.offsetY(),
                        depth + primitive.node().thickness() + .001);
                scale = new Vector3f(textScale, textScale, textScale);
            } else if (entity instanceof ItemDisplay item) {
                var style = primitive.node().item();
                item.setItemStack(primitive.item());
                item.setItemDisplayTransform(style.transform());
                float itemScale = (float) (Math.min(r.width() * sx, r.height() * sy) * style.scale() * localScale);
                rotation.rotateYXZ((float) Math.toRadians(style.yaw()), (float) Math.toRadians(style.pitch()), (float) Math.toRadians(style.roll()));
                point = transformedPoint(primitive, r.x() + r.width() * .5, r.y() + r.height() * .5, depth + itemScale * .5);
                scale = new Vector3f(itemScale, itemScale, itemScale);
            } else throw new IllegalArgumentException("Unsupported display type");
            entity.setTransformation(new Transformation(vector(point.subtract(geometry.center())), rotation, scale, new Quaternionf()));
        }

        /**
         * Projects the same transformed logical point used by the hit-testing engine.
         * @param primitive visual descriptor
         * @param x original horizontal position
         * @param y original vertical position
         * @param depth depth toward the viewer
         * @return world-space position
         */
        private Vec transformedPoint(Primitive primitive, double x, double y, double depth) {
            var point = primitive.transform().apply(x, y);
            return geometry.point(point.x(), point.y(), depth);
        }

        /** @param entity configured unspawned display whose network identity will be sent to the viewer */
        private void spawn(Display entity) {
            PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, new WrapperPlayServerSpawnEntity(entity.getEntityId(),
                    entity.getUniqueId(), SpigotConversionUtil.fromBukkitEntityType(entity.getType()),
                    SpigotConversionUtil.fromBukkitLocation(origin), 0, 0, null));
        }

        /** @param entity unspawned display whose metadata changed */
        private void metadata(Display entity) {
            PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,
                    new WrapperPlayServerEntityMetadata(entity.getEntityId(), SpigotConversionUtil.getEntityMetadata(entity)));
        }

        /** @param ids virtual protocol IDs to remove in one packet */
        private void destroy(int[] ids) {
            if (ids.length != 0 && viewer.isOnline() && PacketEvents.getAPI() != null && !PacketEvents.getAPI().isTerminated())
                PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, new WrapperPlayServerDestroyEntities(ids));
        }

        /** Activates a detached camera after the first frame has been rendered. */
        @Override
        public void activate() { if (camera != null) camera.activate(); }

        /** @return latest bounded virtual camera input */
        @Override
        public SceneInput pollInput() { return camera == null ? SceneInput.NONE : camera.pollInput(); }

        /**
         * Moves the virtual cursor without touching the rest of the scene.
         * @param x logical horizontal position
         * @param y logical vertical position
         */
        @Override
        public void cursor(double x, double y) { if (camera != null) camera.cursor(x, y); }

        /** Clears pending input without destroying the compatible scene. */
        @Override
        public void resetGestures() { if (camera != null) camera.resetGestures(); }

        /** Restores the camera first, then removes all virtual menu entities. */
        @Override
        public void close() {
            if (closed) return;
            closed = true;
            try { if (camera != null) camera.close(); }
            finally {
                try { destroy(handles.values().stream().mapToInt(handle -> handle.entity.getEntityId()).toArray()); }
                finally { handles.clear(); blockStates.clear(); hovered = null; }
            }
        }

        /**
         * @param value immutable geometric vector
         * @return float vector for Paper transformations
         */
        private static Vector3f vector(Vec value) { return new Vector3f((float) value.x(), (float) value.y(), (float) value.z()); }
    }

    /** Latest primitive descriptor and its reserved server protocol identity. */
    private static final class Handle {
        private final Display entity;
        private Primitive primitive;

        /**
         * @param entity unspawned metadata builder
         * @param primitive latest render state
         */
        private Handle(Display entity, Primitive primitive) { this.entity = entity; this.primitive = primitive; }
    }
}
