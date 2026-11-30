package org.broken.arrow.library.menu.display.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.EventManager;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerInput;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerBlockPlacement;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientUseItem;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCamera;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSystemChatMessage;
import org.broken.arrow.library.menu.display.DisplayMenuDefinition;
import org.broken.arrow.library.menu.display.DisplayRenderBackend.SceneInput;

import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientHeldItemChange;
import org.broken.arrow.library.menu.core.MouseRotation;
import org.broken.arrow.library.menu.display.DisplayMouseDefinition;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** One lazily registered packet listener per backend, with bounded session-local input mailboxes. */
final class PacketSceneInputRouter extends PacketListenerAbstract {
    private final ConcurrentMap<UUID, InputState> viewers = new ConcurrentHashMap<>();
    private EventManager manager;

    /** Creates a router that is registered only while detached scenes are active. */
    PacketSceneInputRouter() { super(PacketListenerPriority.HIGH); }

    /**
     * Installs a mailbox before changing the client camera, on the primary thread.
     * @param viewer viewer UUID
     * @param definition menu settings
     * @param cameraId expected camera entity ID
     * @param heldSlot initial client hotbar selection
     * @return owned input state
     */
    InputState attach(UUID viewer, DisplayMenuDefinition definition, int cameraId, int heldSlot) {
        InputState state = new InputState(definition, cameraId, heldSlot);
        if (viewers.putIfAbsent(viewer, state) != null) throw new IllegalStateException("Duplicate virtual camera input session");
        try {
            if (manager == null) {
                EventManager next = PacketEvents.getAPI().getEventManager();
                next.registerListener(this);
                manager = next;
            }
            return state;
        } catch (RuntimeException | LinkageError failure) {
            viewers.remove(viewer, state);
            throw failure;
        }
    }

    /**
     * Removes exactly the owning mailbox and unregisters the idle listener.
     * @param viewer viewer UUID
     * @param state expected input state
     */
    void detach(UUID viewer, InputState state) {
        viewers.remove(viewer, state);
        if (viewers.isEmpty() && manager != null) {
            EventManager previous = manager;
            manager = null;
            previous.unregisterListener(this);
        }
    }

    /**
     * Captures input on the network thread without invoking Bukkit or scheduling tasks per packet.
     * @param event inbound packet
     */
    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        UUID uuid = event.getUser().getUUID();
        if (uuid == null) return;
        InputState state = viewers.get(uuid);
        if (state == null || event.isCancelled()) return;
        var type = event.getPacketType();
        if (state.mouse.mouse() && (type == PacketType.Play.Client.PLAYER_ROTATION || type == PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION)) {
            var rotation = new WrapperPlayClientPlayerFlying(event).getLocation();
            state.rotation(rotation.getYaw(), rotation.getPitch());
            // Client-only mount rotation must never rotate or reposition the actual player.
            event.setCancelled(true);
        } else if (state.mouse.mouse() && (type == PacketType.Play.Client.VEHICLE_MOVE || type == PacketType.Play.Client.PLAYER_POSITION)) {
            event.setCancelled(true);
        } else if (type == PacketType.Play.Client.PLAYER_INPUT) {
            var input = new WrapperPlayClientPlayerInput(event);
            state.keys(input.isForward(), input.isBackward(), input.isLeft(), input.isRight(), input.isJump(), input.isShift());
            // Forward a neutral input so the server never retains a movement/sneak key from before the scene.
            input.setForward(false);
            input.setBackward(false);
            input.setLeft(false);
            input.setRight(false);
            input.setJump(false);
            input.setShift(false);
            input.setSprint(false);
            event.markForReEncode(true);
        } else if (type == PacketType.Play.Client.PLAYER_DIGGING) {
            var digging = new WrapperPlayClientPlayerDigging(event);
            var action = digging.getAction();
            if (action == DiggingAction.SWAP_ITEM_WITH_OFFHAND) {
                if (state.closeOnSwap) state.requestClose();
                else state.requestBack();
            }
            else if (action == DiggingAction.START_DIGGING && state.leftClick) state.requestSelect();
            if (action == DiggingAction.START_DIGGING || action == DiggingAction.FINISHED_DIGGING || action == DiggingAction.CANCELLED_DIGGING)
                state.acknowledge(digging.getSequence());
            event.setCancelled(true);
        } else if (type == PacketType.Play.Client.ATTACK || type == PacketType.Play.Client.PUNCH) {
            if (state.leftClick) state.requestSelect();
            event.setCancelled(true);
        } else if (type == PacketType.Play.Client.USE_ITEM || type == PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT
                || type == PacketType.Play.Client.INTERACT_ENTITY) {
            if (!state.leftClick) state.requestSelect();
            if (type == PacketType.Play.Client.USE_ITEM) state.acknowledge(new WrapperPlayClientUseItem(event).getSequence());
            else if (type == PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT)
                state.acknowledge(new WrapperPlayClientPlayerBlockPlacement(event).getSequence());
            event.setCancelled(true);
        } else if (type == PacketType.Play.Client.HELD_ITEM_CHANGE) {
            state.slot(new WrapperPlayClientHeldItemChange(event).getSlot());
            event.setCancelled(true);
        } else if (type == PacketType.Play.Client.ENTITY_ACTION
                || type == PacketType.Play.Client.CREATIVE_INVENTORY_ACTION || type == PacketType.Play.Client.CLICK_WINDOW
                || type == PacketType.Play.Client.PLAYER_ABILITIES
                || type == PacketType.Play.Client.SPECTATE_ENTITY || type == PacketType.Play.Client.CHANGE_GAME_MODE) {
            event.setCancelled(true);
        }
        // Do not cancel teleport acknowledgement, keep-alive or other transport packets.
        // Actual movement invalidates the scene in the primary-thread runtime.
    }

    /**
     * Observes external camera replacement and filters explicitly disabled transient overlays.
     * @param event outgoing packet
     */
    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.isCancelled()) return;
        var type = event.getPacketType();
        if (type != PacketType.Play.Server.CAMERA && type != PacketType.Play.Server.ACTION_BAR
                && type != PacketType.Play.Server.SYSTEM_CHAT_MESSAGE
                && type != PacketType.Play.Server.SET_TITLE_TEXT && type != PacketType.Play.Server.SET_TITLE_SUBTITLE) return;
        UUID uuid = event.getUser().getUUID();
        if (uuid == null) return;
        InputState state = viewers.get(uuid);
        if (state == null) return;
        if (type == PacketType.Play.Server.CAMERA) {
            if (new WrapperPlayServerCamera(event).getCameraId() != state.cameraId) state.supersede();
        } else if (state.hideTitles && (type == PacketType.Play.Server.SET_TITLE_TEXT || type == PacketType.Play.Server.SET_TITLE_SUBTITLE)) {
            // Do not suppress title timings or clear packets; those are not transient text.
            event.setCancelled(true);
        } else if (state.hideActionBar && (type == PacketType.Play.Server.ACTION_BAR
                || (type == PacketType.Play.Server.SYSTEM_CHAT_MESSAGE && new WrapperPlayServerSystemChatMessage(event).isOverlay()))) {
            // Action bars are transient; never suppress ordinary chat or replay stale messages.
            event.setCancelled(true);
        }
    }

    /** One synchronized mailbox; held direction plus coalesced edge-triggered actions. */
    static final class InputState {
        private final boolean hideActionBar;
        private final boolean hideTitles;
        private final boolean closeOnSwap;
        private final boolean leftClick;
        private final boolean confirmWithJump;
        private final int cameraId;
        private final DisplayMouseDefinition mouse;
        private final MouseRotation rotation;
        private final int width;
        private final int height;
        private int heldSlot;
        private double dx;
        private double dy;
        private double clickX;
        private double clickY;
        private int pageDelta;
        private boolean resetPending;
        private int resetWait;
        private int horizontal;
        private int vertical;
        private boolean jump;
        private boolean shift;
        private boolean select;
        private boolean close;
        private boolean back;
        private boolean superseded;
        private int pendingSequence = -1;

        /**
         * @param definition configured input policy
         * @param cameraId owned camera protocol ID
         * @param heldSlot initial client slot
         */
        private InputState(DisplayMenuDefinition definition, int cameraId, int heldSlot) {
            this.hideActionBar = definition.hud().hideActionBar();
            this.hideTitles = definition.hud().hideTitles();
            this.mouse = definition.camera().mouse();
            this.rotation = new MouseRotation(mouse.maxDelta());
            this.width = definition.canvas().logicalWidth();
            this.height = definition.canvas().logicalHeight();
            this.heldSlot = heldSlot;
            this.closeOnSwap = definition.input().close() == DisplayMenuDefinition.Close.SWAP_HAND;
            this.leftClick = definition.input().select() == DisplayMenuDefinition.Select.LEFT_CLICK;
            this.confirmWithJump = definition.camera().confirmWithJump();
            this.cameraId = cameraId;
        }

        /**
         * Updates held directions and preserves rising edges until the next server tick.
         * @param forward upward cursor key
         * @param backward downward cursor key
         * @param left leftward cursor key
         * @param right rightward cursor key
         * @param nextJump current jump key
         * @param nextShift current sneak key
         */
        synchronized void keys(boolean forward, boolean backward, boolean left, boolean right, boolean nextJump, boolean nextShift) {
            horizontal = mouse.keyboard() ? (right ? 1 : 0) - (left ? 1 : 0) : 0;
            vertical = mouse.keyboard() ? (backward ? 1 : 0) - (forward ? 1 : 0) : 0;
            if (nextJump && !jump && confirmWithJump) requestSelect();
            if (nextShift && !shift && !closeOnSwap) close = true;
            jump = nextJump;
            shift = nextShift;
        }

        /** Coalesces selection requests until the main thread consumes them. */
        synchronized void requestSelect() {
            if (select) return;
            select = true;
            clickX = dx;
            clickY = dy;
            dx = 0;
            dy = 0;
        }

        /**
         * Accumulates bounded relative rotation; a correction waits for a near-zero pitch sample.
         * @param yaw incoming yaw
         * @param pitch incoming pitch
         */
        synchronized void rotation(float yaw, float pitch) {
            if (!Float.isFinite(yaw) || !Float.isFinite(pitch) || Math.abs(pitch) > 90) return;
            if (resetPending) {
                if (Math.abs(pitch) <= 25 || ++resetWait >= 20) {
                    rotation.reset(yaw, pitch);
                    resetPending = false;
                }
                return;
            }
            var delta = rotation.accept(yaw, pitch);
            dx = Math.clamp(dx + delta.x() * mouse.sensitivityX() * (mouse.invertX() ? -1 : 1), -width, width);
            dy = Math.clamp(dy + delta.y() * mouse.sensitivityY() * (mouse.invertY() ? -1 : 1), -height, height);
        }

        /** @return current yaw for a pitch-only correction, or null when no correction is needed */
        synchronized Float recenterYaw() {
            if (!mouse.mouse() || !mouse.recenter() || resetPending || Math.abs(rotation.pitch()) < mouse.pitchThreshold()) return null;
            resetPending = true;
            resetWait = 0;
            return rotation.yaw();
        }

        /**
         * Interprets a changed client slot as a bounded paging gesture, not a raw wheel event.
         * @param slot client-selected slot
         */
        synchronized void slot(int slot) {
            if (slot < 0 || slot > 8) return;
            int difference = Math.floorMod(slot - heldSlot + 4, 9) - 4;
            heldSlot = slot;
            if (mouse.scrollPages() && difference != 0 && !select) pageDelta = Integer.signum(difference);
        }

        /** Clears queued view gestures while preserving the physical held-key and rotation state. */
        synchronized void resetGestures() {
            dx = dy = clickX = clickY = 0;
            pageDelta = 0;
            select = false;
            back = false;
        }

        /** Queues one back gesture for the current view without invoking Bukkit on the network thread. */
        synchronized void requestBack() { back = true; }

        /** Requests a close without executing Bukkit code on the network thread. */
        synchronized void requestClose() { close = true; }

        /** Marks the camera as no longer owned and schedules session teardown. */
        synchronized void supersede() { superseded = true; close = true; }

        /** @return whether the camera has been replaced externally */
        synchronized boolean superseded() { return superseded; }

        /**
         * Coalesces block prediction acknowledgements instead of sending a packet for every input.
         * @param sequence sequence supplied by the client
         */
        synchronized void acknowledge(int sequence) { pendingSequence = Math.max(pendingSequence, sequence); }

        /** @return highest pending prediction sequence, or -1 if none */
        synchronized int takeSequence() {
            int result = pendingSequence;
            pendingSequence = -1;
            return result;
        }

        /** @return current directions and one-shot action flags */
        synchronized SceneInput poll() {
            if (horizontal == 0 && vertical == 0 && !select && !close && !back && dx == 0 && dy == 0 && pageDelta == 0) return SceneInput.NONE;
            // A click is evaluated at the motion preceding it, not at a later cursor position.
            var result = new SceneInput(horizontal, vertical, select, close, back, select ? clickX : dx, select ? clickY : dy,
                    select ? 0 : pageDelta);
            if (!select) { dx = dy = 0; }
            select = false;
            close = false;
            back = false;
            pageDelta = 0;
            return result;
        }
    }
}
