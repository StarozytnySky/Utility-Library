package org.broken.arrow.library.menu.display;

/**
 * Optional client-only overlay policy for a detached scene. Untracked overlays are never guessed.
 * @param hideActionBar suppress transient action bars
 * @param hideTitles suppress title and subtitle text while preserving timing updates
 * @param hideSidebar mask known plain and team sidebar assignments
 * @param hideBossBars mask known boss bars and retain their latest packet state
 */
public record DisplayHudDefinition(boolean hideActionBar, boolean hideTitles, boolean hideSidebar, boolean hideBossBars) {
    public static final DisplayHudDefinition NONE = new DisplayHudDefinition(false, false, false, false);

    /** @return whether persistent overlay packet observation is required */
    public boolean tracked() { return hideSidebar || hideBossBars; }
}
