package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.MenuData;
import org.broken.arrow.library.menu.core.MenuMotion;
import org.broken.arrow.library.menu.display.DisplayMenuDefinition.TextStyle;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable visual properties; appearance never authorizes or redirects an action. */
public record DisplayAppearance(Native nativeStyle, Map<State, Variant> states,
                                List<MenuData.Condition> selectedWhen, List<MenuData.Condition> loadingWhen,
                                MenuMotion motion, int pressTicks) {
    /**
     * Freezes visual variants and their independent presentation predicates.
     * @param nativeStyle native display properties
     * @param states optional state-specific appearance overrides
     * @param selectedWhen predicates for the selected appearance
     * @param loadingWhen predicates for the loading appearance
     * @param motion optional passive item animation
     * @param pressTicks short accepted-click visual duration
     */
    public DisplayAppearance {
        Objects.requireNonNull(nativeStyle);
        states = Map.copyOf(states);
        selectedWhen = List.copyOf(selectedWhen);
        loadingWhen = List.copyOf(loadingWhen);
        if (pressTicks < 1 || pressTicks > 20) throw new IllegalArgumentException("Invalid pressed duration");
        if (selectedWhen.size() > 32 || loadingWhen.size() > 32) throw new IllegalArgumentException("Too many visual predicates");
    }

    /** @return default appearance preserving the existing canvas defaults */
    public static DisplayAppearance defaults() {
        return new DisplayAppearance(Native.defaults(), Map.of(), List.of(), List.of(), null, 3);
    }

    /** Visual states supported independently of the interaction engine. */
    public enum State { HOVER, PRESSED, DISABLED, SELECTED, LOADING }

    /**
     * Chooses the non-hover appearance without affecting target authorization.
     * @param disabled whether a button is not actionable
     * @param values trusted context values
     * @return active override, or null for the default appearance
     */
    public Variant resolve(boolean disabled, Map<String, ?> values) {
        if (disabled) return states.get(State.DISABLED);
        if (!loadingWhen.isEmpty() && loadingWhen.stream().allMatch(condition -> condition.test(values))) return states.get(State.LOADING);
        if (!selectedWhen.isEmpty() && selectedWhen.stream().allMatch(condition -> condition.test(values))) return states.get(State.SELECTED);
        return null;
    }

    /** Optional block and text overrides. Geometry and authorization remain immutable. */
    public record Variant(String block, TextStyle text) {
        /**
         * Validates the block override; an empty value inherits the base material.
         * @param block canonical block state or empty
         * @param text complete resolved text style or null
         */
        public Variant { Objects.requireNonNull(block); }
    }

    /** Lighting source for the native display brightness override. */
    public enum Lighting { CANVAS, NATURAL, CUSTOM }
    /** Camera-facing mode supported by the native Display API. */
    public enum Billboard { FIXED, VERTICAL, HORIZONTAL, CENTER }

    /** Native properties shared by all primitives belonging to a component. */
    public record Native(Lighting lighting, int blockLight, int skyLight, Float viewRange,
                         Billboard billboard, float shadowRadius, float shadowStrength,
                         float cullWidth, float cullHeight, boolean glowing, Integer glowRgb) {
        /**
         * Validates native render settings and bounded culling dimensions.
         * @param lighting brightness policy
         * @param blockLight custom block light (0-15)
         * @param skyLight custom sky light (0-15)
         * @param viewRange optional override of the canvas view range
         * @param billboard native camera-facing policy
         * @param shadowRadius world-space shadow radius
         * @param shadowStrength native shadow strength
         * @param cullWidth native culling width, zero disables narrow culling
         * @param cullHeight native culling height, zero disables narrow culling
         * @param glowing whether to request an outline
         * @param glowRgb optional RGB outline override
         */
        public Native {
            Objects.requireNonNull(lighting);
            Objects.requireNonNull(billboard);
            if (blockLight < 0 || blockLight > 15 || skyLight < 0 || skyLight > 15
                    || viewRange != null && (!Float.isFinite(viewRange) || viewRange <= 0 || viewRange > 16)
                    || !Float.isFinite(shadowRadius) || shadowRadius < 0 || shadowRadius > 8
                    || !Float.isFinite(shadowStrength) || shadowStrength < 0 || shadowStrength > 1
                    || !Float.isFinite(cullWidth) || cullWidth < 0 || cullWidth > 32
                    || !Float.isFinite(cullHeight) || cullHeight < 0 || cullHeight > 32
                    || glowRgb != null && (glowRgb < 0 || glowRgb > 0xffffff)) throw new IllegalArgumentException("Invalid native display properties");
        }

        /** @return defaults preserving the original fixed canvas appearance */
        public static Native defaults() {
            return new Native(Lighting.CANVAS, 15, 15, null, Billboard.FIXED, 0, 1, 0, 0, false, null);
        }
    }
}
