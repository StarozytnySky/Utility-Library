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
import org.broken.arrow.library.menu.display.DisplayMenuDefinition;
import org.broken.arrow.library.menu.display.DisplayRenderBackend.SceneInput;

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
     * @return owned input state
     */
    InputState attach(UUID viewer, DisplayMenuDefinition definition, int cameraId) {
        InputState state = new InputState(definition, cameraId);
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
        if (type == PacketType.Play.Client.PLAYER_INPUT) {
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
            if (action == DiggingAction.SWAP_ITEM_WITH_OFFHAND && state.closeOnSwap) state.requestClose();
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
        } else if (type == PacketType.Play.Client.HELD_ITEM_CHANGE || type == PacketType.Play.Client.ENTITY_ACTION
                || type == PacketType.Play.Client.CREATIVE_INVENTORY_ACTION || type == PacketType.Play.Client.CLICK_WINDOW
                || type == PacketType.Play.Client.PLAYER_ABILITIES
                || type == PacketType.Play.Client.SPECTATE_ENTITY || type == PacketType.Play.Client.CHANGE_GAME_MODE) {
            event.setCancelled(true);
        }
        // Do not cancel movement/teleport acknowledgement, keep-alive or other transport packets.
        // Actual movement invalidates the scene in the primary-thread runtime.
    }

    /**
     * Notices a camera replacement by the server or another plugin without overriding it on cleanup.
     * @param event outgoing packet
     */
    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.getPacketType() != PacketType.Play.Server.CAMERA || event.isCancelled()) return;
        UUID uuid = event.getUser().getUUID();
        if (uuid == null) return;
        InputState state = viewers.get(uuid);
        if (state != null && new WrapperPlayServerCamera(event).getCameraId() != state.cameraId) state.supersede();
    }

    /** One synchronized mailbox; held direction plus coalesced edge-triggered actions. */
    static final class InputState {
        private final boolean closeOnSwap;
        private final boolean leftClick;
        private final boolean confirmWithJump;
        private final int cameraId;
        private int horizontal;
        private int vertical;
        private boolean jump;
        private boolean shift;
        private boolean select;
        private boolean close;
        private boolean superseded;
        private int pendingSequence = -1;

        /**
         * @param definition configured input policy
         * @param cameraId owned camera protocol ID
         */
        private InputState(DisplayMenuDefinition definition, int cameraId) {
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
            horizontal = (right ? 1 : 0) - (left ? 1 : 0);
            vertical = (backward ? 1 : 0) - (forward ? 1 : 0);
            if (nextJump && !jump && confirmWithJump) select = true;
            if (nextShift && !shift && !closeOnSwap) close = true;
            jump = nextJump;
            shift = nextShift;
        }

        /** Coalesces selection requests until the main thread consumes them. */
        synchronized void requestSelect() { select = true; }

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
            if (horizontal == 0 && vertical == 0 && !select && !close) return SceneInput.NONE;
            var result = new SceneInput(horizontal, vertical, select, close);
            select = false;
            close = false;
            return result;
        }
    }
}
