package dev.timstewart.piagent.clientgametest;

import java.awt.GraphicsEnvironment;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import org.lwjgl.sdl.SDLHints;

/**
 * Runs before Minecraft creates its window. The tests run on a desktop someone may be using, so nothing may take focus
 * (same setup as Slipway's client GameTests): SDL shows the window without activating it, and AWT stays headless so the
 * in-process dedicated server opens no GUI.
 */
public final class ClientGametestPreLaunch implements PreLaunchEntrypoint {
	@Override
	public void onPreLaunch() {
		SDLHints.SDL_SetHint(SDLHints.SDL_HINT_WINDOW_ACTIVATE_WHEN_SHOWN, "0");
		SDLHints.SDL_SetHint(SDLHints.SDL_HINT_WINDOW_ACTIVATE_WHEN_RAISED, "0");
		SDLHints.SDL_SetHint(SDLHints.SDL_HINT_FORCE_RAISEWINDOW, "0");
		System.setProperty("java.awt.headless", "true");
		GraphicsEnvironment.isHeadless();
	}
}
