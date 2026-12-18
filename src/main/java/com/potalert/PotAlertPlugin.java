package com.potalert;

import com.google.inject.Provides;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.inject.Inject;
import javax.swing.SwingUtilities;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Actor;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.EnumComposition;
import net.runelite.api.EnumID;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.ParamID;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.StructComposition;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.GraphicChanged;
import net.runelite.api.events.HitsplatApplied;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.widgets.Widget;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.SpotanimID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.audio.AudioPlayer;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.game.ItemManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.util.AsyncBufferedImage;
import net.runelite.client.util.Filepath;
import net.runelite.client.util.ImageUtil;
import net.runelite.client.util.Text;

@Slf4j
@PluginDescriptor(
	name = "Pot Alert",
	internalName = "pot-alert",
	legacyDataDirectory = "pot-alert",
	description = "Color-coded edge glow and sound before your potions or prayer run out",
	tags = {"potion", "reminder", "divine", "antivenom", "antipoison", "antifire", "overload", "smelling salts", "stamina", "heart", "prayer", "boost", "goading", "fishing", "hunter", "agility", "zamorak brew", "slayer"}
)
public class PotAlertPlugin extends Plugin
{

	// Timer math below matches RuneLite's own Timers & Buffs plugin.
	// Poison varp: negative = immunity. Below -38 is anti-venom, -38 to -1 is antipoison only.
	private static final int VENOM_VALUE_CUTOFF = -38;
	private static final int POISON_TICK_LENGTH = 30;
	/** Spec energy (out of 1000) at or below which a surge dose isn't wasted */
	private static final int SURGE_SPEC_LEVEL = 750;
	private static final int ANTIFIRE_TICK_LENGTH = 30;
	private static final int SUPER_ANTIFIRE_TICK_LENGTH = 20;
	private static final int OVERLOAD_TICK_LENGTH = 25;
	private static final int[] OVERLOAD_VARBITS = {
		VarbitID.NZONE_OVERLOAD_POTION_EFFECTS, VarbitID.RAIDS_OVERLOAD_TIMER, VarbitID.DEADMAN_OVERLOAD_POTION_EFFECTS
	};

	/** How long a test button shows its alert */
	private static final long PREVIEW_MILLIS = 5000;

	@Inject
	private Client client;

	@Inject
	private ClientThread clientThread;

	@Inject
	private PotAlertConfig config;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private ClientToolbar clientToolbar;

	@Inject
	private ConfigManager configManager;

	@Inject
	private EdgeGlowOverlay overlay;

	@Inject
	private InventoryHighlightOverlay inventoryOverlay;

	@Inject
	private ItemManager itemManager;

	@Inject
	private AudioPlayer audioPlayer;

	private NavigationButton navButton;
	private PotAlertPanel panel;
	private Filepath soundDir;

	private final Map<AlertType, AlertState> states = new EnumMap<>(AlertType.class);
	private final Map<Integer, Color> potionColors = new ConcurrentHashMap<>();
	private final Set<Integer> loadingColors = ConcurrentHashMap.newKeySet();

	private int lastCombatTick = -1000;
	private int nextPoisonTick = -1;
	private int nextAntifireTick = -1;
	private int nextSuperAntifireTick = -1;
	private int nextOverloadTick = -1;

	/** Skills a brew or nectar knocks down */
	private static final Skill[] BREWED_SKILLS = {Skill.ATTACK, Skill.STRENGTH, Skill.DEFENCE, Skill.RANGED, Skill.MAGIC};
	private static final Set<AlertType.Kind> BOOST_KINDS = EnumSet.of(AlertType.Kind.BOOST, AlertType.Kind.HEART);
	private final Map<Skill, Integer> lastBoosted = new EnumMap<>(Skill.class);
	private final Map<Integer, Integer> lastDivineTimers = new HashMap<>();
	private int divineEndTick = -1;
	/** Boost warnings wait until this tick after a big stat drop */
	private int dropWaitUntil = -1;
	/** Timers the game only updates in chunks, by varbit: ticks per chunk */
	private static final Map<Integer, Integer> CHUNKED_TIMERS = Map.of(
		VarbitID.TOA_MIDRAIDLOOT_STATS_TIMER, 25,
		VarbitID.PRAYER_REGENERATION_POTION_TIMER, 12,
		VarbitID.STATRENEWAL_POTION_TIMER, 25,
		VarbitID.GOADING_POTION_TIMER, 6,
		VarbitID.STAMINA_DURATION, 10);
	/** When each chunked timer next ticks down, so we can count the ticks in between */
	private final Map<Integer, Integer> nextChunkTick = new HashMap<>();
	private final Map<Integer, Integer> lastChunkValue = new HashMap<>();
	private enum PoisonDrink
	{
		UNKNOWN, ANTI_VENOM, ANTIPOISON, AMBROSIA
	}

	/** Ambrosia doses in your inventory last tick, so we can tell when one gets drunk */
	private int lastAmbrosiaDoses = -1;
	private int ambrosiaDoses;

	/**
	 * What you last drank for poison. Kept through world hops on purpose, so the leftover
	 * antipoison part of an anti-venom doesn't get mistaken for a fresh antipoison.
	 */
	private PoisonDrink lastPoisonDrink = PoisonDrink.UNKNOWN;
	/** Anti-venom is what's protecting you, so only anti-venoms count as a pot for it */
	private boolean venomOnly;
	/** Boost types you're carrying a divine for */
	private final Set<AlertType> divinesCarried = EnumSet.noneOf(AlertType.class);
	private boolean waitingForFirstFight = true;
	private int enhanceEndTick = -1;
	private int adrenalineEndTick = -1;

	/** Colors of the alerts currently up, read by the overlay. */
	private volatile List<Color> activeColors = Collections.emptyList();
	private volatile Map<Integer, Color> activeHighlights = Collections.emptyMap();
	private volatile Map<Integer, Color> previewHighlights = Collections.emptyMap();
	private volatile long glowStart;

	// Test button state
	private volatile Color previewColor;
	private volatile long previewUntil;

	private static class AlertState
	{
		/** Ready to warn the next time this pot is needed */
		boolean armed;
		/** Tick the last warning started, or -1 */
		int firedTick = -1;
		/** The last warning was for protection running out */
		boolean firedForExpiry;
		/** A countdown was running last tick */
		boolean running;
		/** A countdown has been seen since logging in */
		boolean timerSeen;
		/** Anti-venom or antifire just ran out, warn once */
		boolean expiryPending;
		/** Reminders played since the first warning. They stop at the "Stop after" setting */
		int reminders;
		int lastDivineValue;
		int divineChangeTick;

		AlertState(AlertType type)
		{
			// Boosts and absorption wait until you've drunk one, so a pot you're saving stays quiet
			armed = type.getKind() != AlertType.Kind.BOOST && type.getKind() != AlertType.Kind.SKILL
				&& type.getKind() != AlertType.Kind.ABSORB;
		}
	}

	PotAlertConfig getConfig()
	{
		return config;
	}

	Filepath getSoundDir()
	{
		return soundDir;
	}

	@Provides
	PotAlertConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(PotAlertConfig.class);
	}

	@Override
	protected void startUp()
	{
		resetState();
		try
		{
			soundDir = getPluginDirectory();
			soundDir.createDirectories();
		}
		catch (Exception e)
		{
			log.warn("Pot Alert couldn't open its sound folder", e);
			soundDir = null;
		}
		clearMissingCustomSounds();
		overlayManager.add(overlay);
		overlayManager.add(inventoryOverlay);

		BufferedImage icon = ImageUtil.loadImageResource(PotAlertPlugin.class, "panel_icon.png");
		navButton = NavigationButton.builder()
			.tooltip("Pot Alert")
			.icon(icon)
			.priority(8)
			.panel(panel = new PotAlertPanel(this, configManager))
			.build();
		if (config.showSidebar())
		{
			clientToolbar.addNavigation(navButton);
		}
	}

	@Override
	protected void shutDown()
	{
		overlayManager.remove(overlay);
		overlayManager.remove(inventoryOverlay);
		clientToolbar.removeNavigation(navButton);
		states.clear();
		activeColors = Collections.emptyList();
		previewUntil = 0;
	}

	private void clearMissingCustomSounds()
	{
		for (AlertType type : AlertType.values())
		{
			String key = type.getKey() + "CustomFile";
			String file = configManager.getConfiguration(PotAlertConfig.GROUP, key);
			Filepath path = customSoundFile(file);
			if (file != null && !file.isEmpty() && (path == null || !path.exists()))
			{
				configManager.setConfiguration(PotAlertConfig.GROUP, key, "");
			}
		}
	}

	private void resetState()
	{
		for (AlertType type : AlertType.values())
		{
			states.put(type, new AlertState(type));
		}
		activeColors = Collections.emptyList();
		activeHighlights = Collections.emptyMap();
		nextPoisonTick = -1;
		nextAntifireTick = -1;
		nextSuperAntifireTick = -1;
		nextOverloadTick = -1;
		nextChunkTick.clear();
		lastBoosted.clear();
		lastDivineTimers.clear();
		divineEndTick = -1;
		dropWaitUntil = -1;
		lastChunkValue.clear();
		enhanceEndTick = -1;
		adrenalineEndTick = -1;
		waitingForFirstFight = true;
	}

	/** What the overlay should draw right now: a test alert if one is running, otherwise the real alerts. */
	Map<Integer, Color> getHighlights()
	{
		if (previewColor != null && System.currentTimeMillis() < previewUntil)
		{
			return previewHighlights;
		}
		return activeHighlights;
	}

	/**
	 * How bright the pulse is right now, from 0.25 to 1. It's timed from the latest warning,
	 * so a new warning starts at full brightness instead of wherever the pulse happened to be.
	 */
	double glowStrength()
	{
		int period = Math.max(200, config.pulseSpeed());
		long since = Math.max(0, System.currentTimeMillis() - glowStart);
		double phase = ((since + period / 2) % period) / (double) period;
		double pulse = 0.5 - 0.5 * Math.cos(2 * Math.PI * phase);
		return 0.25 + 0.75 * pulse;
	}

	/** Which pulse we're on since the latest warning, used to take turns between colors */
	long pulseCount()
	{
		int period = Math.max(200, config.pulseSpeed());
		return Math.max(0, System.currentTimeMillis() - glowStart) / period;
	}

	List<Color> getDisplayColors()
	{
		Color preview = previewColor;
		if (preview != null && System.currentTimeMillis() < previewUntil)
		{
			return Collections.singletonList(preview);
		}
		return activeColors;
	}

	// Test buttons

	/** Called from the sidebar. Shows that alert's glow and plays its sound for a few seconds. */
	void preview(AlertType type)
	{
		previewUntil = 0;
		clientThread.invokeLater(() ->
		{
			if (client.getGameState() != GameState.LOGGED_IN)
			{
				return;
			}
			Integer potId = findPots().get(type);
			if (potId != null && (isSharedPot(potId) || type == AlertType.PRAYER))
			{
				potId = null;
			}
			int id = potId != null ? potId : type.getSampleItemId();

			Color ready = loadedColor(type, id);
			if (ready != null)
			{
				startPreview(type, ready);
				return;
			}

			AsyncBufferedImage img = itemManager.getImage(id);
			img.onLoaded(() ->
			{
				Color c = PotionColorSampler.sample(img);
				if (c != null)
				{
					potionColors.put(id, c);
				}
				Color loaded = loadedColor(type, id);
				startPreview(type, loaded != null ? loaded : configColor(type));
			});
		});
	}

	private void startPreview(AlertType type, Color color)
	{
		previewColor = color;
		previewUntil = System.currentTimeMillis() + PREVIEW_MILLIS;
		glowStart = System.currentTimeMillis();
		playSound(type);

		// Outline that pot in your inventory too, so the test shows the whole warning
		Map<AlertType, Color> testing = new EnumMap<>(AlertType.class);
		testing.put(type, color);
		clientThread.invokeLater(() -> previewHighlights = findHighlights(testing));
	}

	private boolean isOpen(int componentId)
	{
		Widget widget = client.getWidget(componentId);
		return widget != null && !widget.isHidden();
	}

	private boolean isSharedPot(int potId)
	{
		String name = client.getItemDefinition(potId).getName().toLowerCase();
		int count = 0;
		for (AlertType t : AlertType.values())
		{
			if (t.matches(name))
			{
				count++;
			}
		}
		return count > 1;
	}

	// Events

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (!PotAlertConfig.GROUP.equals(event.getGroup()))
		{
			return;
		}
		if (event.getKey().endsWith("CustomFile") && panel != null)
		{
			SwingUtilities.invokeLater(panel::loadPickers);
		}
		else if (panel != null && (event.getKey().equals("showGlow") || event.getKey().equals("highlightInventory")
			|| event.getKey().equals("onlyInCombat") || event.getKey().equals("volume")))
		{
			SwingUtilities.invokeLater(panel::loadQuick);
		}
		else if (event.getKey().equals("showSidebar") && navButton != null)
		{
			SwingUtilities.invokeLater(() ->
			{
				clientToolbar.removeNavigation(navButton);
				if (config.showSidebar())
				{
					clientToolbar.addNavigation(navButton);
				}
			});
		}
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		// Only reset on a real logout or world hop. Teleports and portals also
		// show a loading screen, and those shouldn't restart your alerts.
		GameState gs = event.getGameState();
		if (gs == GameState.LOGIN_SCREEN || gs == GameState.HOPPING)
		{
			resetState();
		}
		else if (gs == GameState.LOGGED_IN)
		{
			for (AlertType type : AlertType.values())
			{
				requestColor(type.getSampleItemId());
			}
		}
	}

	/**
	 * You only count as in combat once there's real contact: your attack lands
	 * on something (hit or 0), or something hits you. Clicking an NPC doesn't
	 * count, and isMine() leaves out poison and venom damage.
	 */
	@Subscribe
	public void onHitsplatApplied(HitsplatApplied event)
	{
		if (!event.getHitsplat().isMine())
		{
			return;
		}
		boolean onMe = event.getActor() == client.getLocalPlayer();
		if (onMe && !config.hitsCountAsCombat())
		{
			return;
		}
		lastCombatTick = client.getTickCount();
		waitingForFirstFight = false;
	}

	/** A spell splashing on your target is real contact too, it just doesn't make a hitsplat. */
	@Subscribe
	public void onGraphicChanged(GraphicChanged event)
	{
		Player me = client.getLocalPlayer();
		Actor actor = event.getActor();
		if (me != null && actor != null && actor == me.getInteracting() && actor.hasSpotAnim(SpotanimID.FAILEDSPELL_IMPACT))
		{
			lastCombatTick = client.getTickCount();
			waitingForFirstFight = false;
		}
	}

	@Subscribe
	public void onChatMessage(ChatMessage event)
	{
		if (event.getType() != ChatMessageType.GAMEMESSAGE && event.getType() != ChatMessageType.SPAM)
		{
			return;
		}

		String message = Text.removeTags(event.getMessage());
		int tick = client.getTickCount();
		if (message.startsWith("You drink") && message.toLowerCase().contains("ambrosia"))
		{
			ambrosiaDrunk();
		}
		if (message.startsWith("You drink some of"))
		{
			waitingForFirstFight = false;

			String lower = message.toLowerCase();
			if (lower.contains("anti-venom") || lower.contains("antivenom"))
			{
				lastPoisonDrink = PoisonDrink.ANTI_VENOM;
			}
			else if (lower.contains("antipoison") || lower.contains("antidote") || lower.contains("sanfew"))
			{
				lastPoisonDrink = PoisonDrink.ANTIPOISON;
			}
		}
		if (message.startsWith("You drink some of your") && message.contains("prayer enhance"))
		{
			enhanceEndTick = tick + secondsToTicks(290);
		}
		else if (message.equals("Your prayer enhance effect has worn off."))
		{
			enhanceEndTick = -1;
		}
		else if (message.contains("reducing the energy cost of your special attacks"))
		{
			adrenalineEndTick = tick + secondsToTicks(150);
		}
	}

	@Subscribe
	public void onVarbitChanged(VarbitChanged event)
	{
		int tick = client.getTickCount();
		int value = event.getValue();
		int varbit = event.getVarbitId();

		if (event.getVarpId() == VarPlayerID.POISON)
		{
			nextPoisonTick = nextTimerTick(nextPoisonTick, value, tick, POISON_TICK_LENGTH);
		}
		else if (varbit == VarbitID.ANTIFIRE_POTION)
		{
			nextAntifireTick = nextTimerTick(nextAntifireTick, value, tick, ANTIFIRE_TICK_LENGTH);
		}
		else if (varbit == VarbitID.SUPER_ANTIFIRE_POTION)
		{
			nextSuperAntifireTick = nextTimerTick(nextSuperAntifireTick, value, tick, SUPER_ANTIFIRE_TICK_LENGTH);
		}
		else if (varbit == VarbitID.RAIDS_CLIENT_INDUNGEON && value == 0)
		{
			enhanceEndTick = -1;
		}
		else if (varbit == VarbitID.TOA_MIDRAIDLOOT_ENERGY_ACTIVE && value == 0)
		{
			adrenalineEndTick = -1;
		}
		else if (varbit == VarbitID.NZONE_OVERLOAD_POTION_EFFECTS
			|| varbit == VarbitID.RAIDS_OVERLOAD_TIMER
			|| varbit == VarbitID.DEADMAN_OVERLOAD_POTION_EFFECTS)
		{
			nextOverloadTick = nextTimerTick(nextOverloadTick, Math.max(0, value), tick, OVERLOAD_TICK_LENGTH);
		}
		else if (CHUNKED_TIMERS.containsKey(varbit))
		{
			int last = lastChunkValue.getOrDefault(varbit, 0);
			int next = nextChunkTick.getOrDefault(varbit, -1);
			if (value <= 0)
			{
				nextChunkTick.remove(varbit);
			}
			else if (value < last || next <= tick)
			{
				// It just ticked down (or started fresh), so the next step is a full chunk away
				nextChunkTick.put(varbit, tick + CHUNKED_TIMERS.get(varbit));
			}
			lastChunkValue.put(varbit, value);
		}
	}

	private static int nextTimerTick(int current, int value, int tick, int length)
	{
		if (value == 0)
		{
			return -1;
		}
		return current - tick <= 0 ? tick + length : current;
	}

	@Subscribe
	public void onGameTick(GameTick event)
	{
		try
		{
			tickAlerts();
		}
		catch (Exception e)
		{
			log.warn("Pot Alert tick failed", e);
		}
	}

	private void tickAlerts()
	{
		Player me = client.getLocalPlayer();
		if (me == null || states.isEmpty())
		{
			return;
		}

		int tick = client.getTickCount();
		boolean reallyInCombat = tick - lastCombatTick <= secondsToTicks(config.combatTimeout());
		boolean combatOk = !config.onlyInCombat() || reallyInCombat;
		int warnTicks = secondsToTicks(config.warnSeconds());
		int glowTicks = secondsToTicks(config.alertDuration());
		int remindTicks = secondsToTicks(config.remindEvery());
		boolean banking = isOpen(InterfaceID.Bankmain.UNIVERSE) || isOpen(InterfaceID.BankDepositbox.UNIVERSE)
			|| isOpen(InterfaceID.GeOffers.UNIVERSE);
		// After an anti-venom only another anti-venom helps, so a sanfew or antipoison doesn't count
		venomOnly = lastPoisonDrink == PoisonDrink.ANTI_VENOM && client.getVarpValue(VarPlayerID.POISON) <= 0;
		Map<AlertType, Integer> pots = findPots();

		// Drinking an ambrosia shows up as one less dose in your inventory
		if (!banking && lastAmbrosiaDoses > ambrosiaDoses)
		{
			ambrosiaDrunk();
		}
		lastAmbrosiaDoses = ambrosiaDoses;
		Style holding = config.matchWeapon() ? currentStyle() : Style.ANY;
		boolean dropWait = checkStatDrops(tick);

		List<Color> colors = new ArrayList<>();
		Set<Integer> soundedPots = new HashSet<>();
		Set<Integer> glowingPots = new HashSet<>();
		Map<AlertType, Color> glowingTypes = new EnumMap<>(AlertType.class);
		for (AlertType type : AlertType.values())
		{
			AlertState state = states.get(type);
			if (!isEnabled(type))
			{
				state.firedTick = -1;
				continue;
			}

			// One warning per drain: a pot fires once, then re-arms after you drink and it's no longer low
			boolean needs = needsSip(type, state, warnTicks, tick);
			boolean expiry = state.expiryPending;
			if (!needs && !expiry)
			{
				state.armed = true;
			}

			Integer potId = pots.get(type);
			if (potId != null)
			{
				requestColor(potId);
			}
			else if (warnWithoutPot(type))
			{
				potId = type.getSampleItemId();
			}
			if (potId == null)
			{
				// Nothing to drink, so nothing to warn about
				state.expiryPending = false;
				continue;
			}

			boolean heldForLogin = waitingForFirstFight && !state.timerSeen
				&& (type.getKind() != AlertType.Kind.PRAYER || !config.prayerOnLogin());
			boolean trigger = (state.armed && needs) || expiry;
			boolean remind = remindTicks > 0 && needs && state.firedTick >= 0 && tick - state.firedTick >= remindTicks
				&& state.reminders < config.reminderCount();

			// With Match my weapon on, a boost for another style waits here until you swap
			boolean styleOk = holding == Style.ANY || styleFor(type) == Style.ANY || styleFor(type) == holding;

			// Right after a brew, give you a few seconds to repot before warning about the boost it knocked down
			boolean dropOk = !dropWait || !BOOST_KINDS.contains(type.getKind());

			if ((trigger || remind) && (combatOk || type.getKind() == AlertType.Kind.SKILL) && styleOk && dropOk && !heldForLogin)
			{
				state.reminders = trigger ? 0 : state.reminders + 1;
				state.armed = false;
				state.expiryPending = false;
				if (banking)
				{
					state.firedTick = tick - glowTicks;
				}
				else
				{
					state.firedTick = tick;
					glowStart = System.currentTimeMillis();
					state.firedForExpiry = expiry && !needs;
					if (soundedPots.add(potId))
					{
						playSound(type);
					}
				}
			}

			// An expiry glow stops as soon as you drink again and the timer is back
			boolean glowing = state.firedTick >= 0 && tick - state.firedTick < glowTicks
				&& (needs || (state.firedForExpiry && !state.running));
			if (glowing && glowingPots.add(potId))
			{
				int colorId = type == AlertType.PRAYER ? type.getSampleItemId() : potId;
				Color color = resolveColor(type, colorId);
				colors.add(color);
				glowingTypes.put(type, color);
			}
		}
		activeColors = colors;
		activeHighlights = findHighlights(glowingTypes);
	}

	/** Every inventory slot holding a pot that's glowing right now, so the overlay can outline them all, not just one dose */
	private Map<Integer, Color> findHighlights(Map<AlertType, Color> glowingTypes)
	{
		if (glowingTypes.isEmpty() || !config.highlightInventory())
		{
			return Collections.emptyMap();
		}
		ItemContainer inv = client.getItemContainer(InventoryID.INV);
		if (inv == null)
		{
			return Collections.emptyMap();
		}
		Map<Integer, Color> found = new HashMap<>();
		for (Item item : inv.getItems())
		{
			if (item.getId() <= 0 || found.containsKey(item.getId()))
			{
				continue;
			}
			String name = client.getItemDefinition(item.getId()).getName().toLowerCase();
			for (Map.Entry<AlertType, Color> e : glowingTypes.entrySet())
			{
				if (isPotFor(e.getKey(), name))
				{
					found.put(item.getId(), e.getValue());
					break;
				}
			}
		}
		return found;
	}

	// Checks

	private boolean needsSip(AlertType type, AlertState state, int warnTicks, int tick)
	{
		switch (type.getKind())
		{
			case PRAYER:
				return client.getBoostedSkillLevel(Skill.PRAYER) <= config.prayerThreshold();

			case HEART:
				return client.getVarbitValue(VarbitID.IMBUED_HEART_TIMER) == 0 && statIsLow(type);

			case SURGE:
				// No buff to run out, just a 5 minute cooldown. Warn once it's ready again and your spec
				// is low enough that a dose (25%) won't go to waste
				return client.getVarbitValue(VarbitID.SURGE_POTION_TIMER) == 0
					&& client.getVarpValue(VarPlayerID.SA_ENERGY) <= SURGE_SPEC_LEVEL;

			case ABSORB:
			{
				int points = client.getVarbitValue(VarbitID.NZONE_ABSORB_POTION_EFFECTS);
				if (points == 0)
				{
					// Outside NMZ, or a fresh dream. Stay quiet until you've drunk above the threshold,
					// and drop the last warning so its reminders don't keep going after you leave
					state.armed = false;
					state.firedTick = -1;
					return true;
				}
				return points <= config.absorptionThreshold();
			}

			case TIMED:
			{
				int poison = client.getVarpValue(VarPlayerID.POISON);
				if (type == AlertType.POISON && poison > 0)
				{
					state.running = false;
					state.expiryPending = false;
					return config.poisonWhenPoisoned();
				}

				int remaining = timedRemaining(type, poison);
				boolean running = remaining > 0;
				if (state.running && !running && (type == AlertType.POISON || type == AlertType.ANTIFIRE))
				{
					state.expiryPending = true;
				}
				if (running)
				{
					state.expiryPending = false;
					state.timerSeen = true;
				}
				state.running = running;
				return running && remaining <= warnTicks;
			}

			default:
			{
				// Divines hold your boost until they run out, then your stat drops straight to base.
				// With another divine on you, warn before it ends so you can chain them with no gap.
				// With only regular pots, wait until it runs out, since drinking one before that wastes the dose.
				int divineLeft = 0;
				for (int varbit : type.getDivineVarbits())
				{
					divineLeft = Math.max(divineLeft, client.getVarbitValue(varbit));
				}

				// The game can be a tick or two late updating this, so also count down ourselves and use whichever is sooner
				if (divineLeft != state.lastDivineValue)
				{
					state.lastDivineValue = divineLeft;
					state.divineChangeTick = tick;
				}
				int divineSoon = divineLeft > 0 ? Math.max(1, Math.min(divineLeft, divineLeft - (tick - state.divineChangeTick))) : 0;
				boolean divineEnding = divineSoon > 0 && divineSoon <= warnTicks && divinesCarried.contains(type);
				return statIsLow(type) || divineEnding;
			}
		}
	}

	private enum Style
	{
		MELEE, RANGED, MAGIC, ANY
	}

	private static Style styleFor(AlertType type)
	{
		switch (type)
		{
			case ATTACK:
			case STRENGTH:
			case COMBAT:
			case ZAMORAK:
				return Style.MELEE;
			case RANGED:
			case BASTION:
				return Style.RANGED;
			case MAGIC:
			case BATTLEMAGE:
			case HEART:
				return Style.MAGIC;
			default:
				return Style.ANY;
		}
	}

	/**
	 * Boosts wear off 1 level at a time, so a drop of 2 or more in one tick means a brew, nectar or something
	 * draining you. Returns true while we're still giving you time to repot after one.
	 */
	private boolean checkStatDrops(int tick)
	{
		// A divine running out drops your stats straight to base too, but that's not a brew, so don't wait on it
		// (give it a couple of ticks either way, in case the stat and the timer don't update on the same tick)
		for (AlertType type : AlertType.values())
		{
			for (int varbit : type.getDivineVarbits())
			{
				int now = client.getVarbitValue(varbit);
				Integer before = lastDivineTimers.put(varbit, now);
				if (before != null && before > 0 && now <= 2)
				{
					divineEndTick = tick;
				}
			}
		}
		boolean divineJustEnded = divineEndTick >= 0 && tick - divineEndTick <= 2;

		int waitTicks = secondsToTicks(config.dropWait());
		for (Skill skill : BREWED_SKILLS)
		{
			int now = client.getBoostedSkillLevel(skill);
			Integer before = lastBoosted.put(skill, now);
			if (before != null && before - now >= 2 && waitTicks > 0 && !divineJustEnded)
			{
				dropWaitUntil = tick + waitTicks;
			}
		}
		return tick < dropWaitUntil;
	}

	/** Reads your attack style the same way RuneLite's Attack Styles plugin does */
	private Style currentStyle()
	{
		int weaponType = client.getVarbitValue(VarbitID.COMBAT_WEAPON_CATEGORY);
		int index = client.getVarpValue(VarPlayerID.COM_MODE);
		if (index == 4)
		{
			index += client.getVarbitValue(VarbitID.AUTOCAST_DEFMODE);
		}

		EnumComposition weaponStyles = client.getEnum(EnumID.WEAPON_STYLES);
		int styleEnum = weaponStyles == null ? -1 : weaponStyles.getIntValue(weaponType);
		if (styleEnum == -1)
		{
			return weaponType == 22 && index >= 4 ? Style.MAGIC : Style.MELEE;
		}
		EnumComposition styles = client.getEnum(styleEnum);
		int[] structs = styles == null ? new int[0] : styles.getIntVals();
		if (index < 0 || index >= structs.length)
		{
			return Style.ANY;
		}

		// Look at all the weapon's styles first. A bow has Ranging styles, while a powered staff
		// only has Accurate and Longrange, and a powered wand only has casting styles
		String[] names = new String[structs.length];
		boolean hasRanging = false;
		boolean hasLongrange = false;
		boolean hasCasting = false;
		boolean hasMelee = false;
		for (int i = 0; i < structs.length; i++)
		{
			StructComposition struct = client.getStructComposition(structs[i]);
			String n = struct == null ? null : struct.getStringValue(ParamID.ATTACK_STYLE_NAME);
			names[i] = n == null ? null : n.toLowerCase();
			if ("ranging".equals(names[i]))
			{
				hasRanging = true;
			}
			else if ("longrange".equals(names[i]))
			{
				hasLongrange = true;
			}
			else if ("casting".equals(names[i]))
			{
				hasCasting = true;
			}
			else if ("aggressive".equals(names[i]) || "controlled".equals(names[i]))
			{
				hasMelee = true;
			}
		}

		String name = names[index];
		if (name == null)
		{
			return Style.ANY;
		}
		switch (name)
		{
			case "ranging":
				return Style.RANGED;
			case "longrange":
				return hasRanging ? Style.RANGED : Style.MAGIC;
			case "casting":
				return Style.MAGIC;
			case "accurate":
				return hasLongrange && !hasRanging ? Style.MAGIC : Style.MELEE;
			case "defensive":
				return index == 5 || (hasCasting && !hasMelee) ? Style.MAGIC : Style.MELEE;
			case "other":
				return Style.ANY;
			default:
				return Style.MELEE;
		}
	}

	private boolean statIsLow(AlertType type)
	{
		int level = configLevel(type);
		for (Skill skill : type.getSkills())
		{
			int boosted = client.getBoostedSkillLevel(skill);
			if (level > 0 ? boosted <= level : boosted - client.getRealSkillLevel(skill) <= autoBoost(type))
			{
				return true;
			}
		}
		return false;
	}

	private Skill lowestSkill(AlertType type)
	{
		Skill lowest = type.getSkills()[0];
		for (Skill skill : type.getSkills())
		{
			if (client.getBoostedSkillLevel(skill) < client.getBoostedSkillLevel(lowest))
			{
				lowest = skill;
			}
		}
		return lowest;
	}

	/** Ticks left on a timed pot, or -1 if nothing is running */
	private int timedRemaining(AlertType type, int poisonValue)
	{
		switch (type)
		{
			case POISON:
				return poisonValue > 0 ? -1 : poisonRemaining(poisonValue);
			case ANTIFIRE:
				return antifireRemaining();
			case OVERLOAD:
				return overloadRemaining();
			case SALTS:
			{
				return chunkRemaining(VarbitID.TOA_MIDRAIDLOOT_STATS_TIMER);
			}
			case PRAYER_REGEN:
			{
				return chunkRemaining(VarbitID.PRAYER_REGENERATION_POTION_TIMER);
			}
			case REMEDY:
			{
				return chunkRemaining(VarbitID.STATRENEWAL_POTION_TIMER);
			}
			case ENHANCE:
				return endTickRemaining(enhanceEndTick);
			case ADRENALINE:
				return endTickRemaining(adrenalineEndTick);
			case GOADING:
			{
				return chunkRemaining(VarbitID.GOADING_POTION_TIMER);
			}
			case STAMINA:
				return client.getVarbitValue(VarbitID.STAMINA_ACTIVE) == 1
					? Math.max(1, chunkRemaining(VarbitID.STAMINA_DURATION)) : -1;
			default:
				return -1;
		}
	}

	/**
	 * Ticks of poison protection worth warning about, based on what you last drank.
	 * Anti-venom protects from venom first, then leaves some antipoison protection behind.
	 * That leftover isn't worth a warning, so it only counts if you actually drank an antipoison.
	 */
	private int poisonRemaining(int value)
	{
		if (value >= 0)
		{
			return -1;
		}

		if (lastPoisonDrink == PoisonDrink.AMBROSIA)
		{
			// Ambrosia's protection comes free with healing up in ToA, so it's not worth a warning
			return -1;
		}

		int base = Math.max(0, nextPoisonTick - client.getTickCount());
		if (value < VENOM_VALUE_CUTOFF)
		{
			if (lastPoisonDrink == PoisonDrink.ANTIPOISON)
			{
				// Antidote++ gives a little venom protection too, but it's drunk for poison,
				// so count all of it as poison protection
				return base + Math.abs((value + 1) * POISON_TICK_LENGTH);
			}
			// Still in the venom part, so this is an anti-venom
			lastPoisonDrink = PoisonDrink.ANTI_VENOM;
			return base + Math.abs((value + 1 - VENOM_VALUE_CUTOFF) * POISON_TICK_LENGTH);
		}
		if (lastPoisonDrink != PoisonDrink.ANTIPOISON)
		{
			return -1;
		}
		return base + Math.abs((value + 1) * POISON_TICK_LENGTH);
	}

	private int endTickRemaining(int endTick)
	{
		if (endTick < 0)
		{
			return -1;
		}
		int remaining = endTick - client.getTickCount();
		return remaining > 0 ? remaining : -1;
	}

	private int antifireRemaining()
	{
		int tick = client.getTickCount();
		int remaining = -1;

		int antifire = client.getVarbitValue(VarbitID.ANTIFIRE_POTION);
		if (antifire > 0)
		{
			remaining = Math.max(remaining, Math.max(0, nextAntifireTick - tick) + (antifire - 1) * ANTIFIRE_TICK_LENGTH);
		}

		int superAntifire = client.getVarbitValue(VarbitID.SUPER_ANTIFIRE_POTION);
		if (superAntifire > 0)
		{
			remaining = Math.max(remaining, Math.max(0, nextSuperAntifireTick - tick) + (superAntifire - 1) * SUPER_ANTIFIRE_TICK_LENGTH);
		}

		// A value of 1 with the next tick already passed would read as 0, keep it alive
		return remaining == 0 ? 1 : remaining;
	}

	/** Ticks left on a timer the game only updates in chunks, counting the ticks since its last update */
	private int chunkRemaining(int varbit)
	{
		int value = client.getVarbitValue(varbit);
		if (value <= 0)
		{
			return -1;
		}
		int length = CHUNKED_TIMERS.get(varbit);
		int next = nextChunkTick.getOrDefault(varbit, -1);
		if (next < 0)
		{
			return value * length;
		}
		int remaining = Math.max(0, next - client.getTickCount()) + (value - 1) * length;
		return remaining == 0 ? 1 : remaining;
	}

	private int overloadRemaining()
	{
		int value = 0;
		for (int varbit : OVERLOAD_VARBITS)
		{
			value = Math.max(value, client.getVarbitValue(varbit));
		}
		if (value <= 0)
		{
			return -1;
		}
		int remaining = Math.max(0, nextOverloadTick - client.getTickCount()) + (value - 1) * OVERLOAD_TICK_LENGTH;
		return remaining == 0 ? 1 : remaining;
	}

	/** First matching pot in the inventory for each alert type. */
	private Map<AlertType, Integer> findPots()
	{
		Map<AlertType, Integer> found = new EnumMap<>(AlertType.class);
		divinesCarried.clear();
		ambrosiaDoses = 0;
		ItemContainer inv = client.getItemContainer(InventoryID.INV);
		if (inv == null)
		{
			return found;
		}

		for (Item item : inv.getItems())
		{
			if (item.getId() <= 0)
			{
				continue;
			}
			String name = client.getItemDefinition(item.getId()).getName().toLowerCase();
			if (name.startsWith("ambrosia"))
			{
				ambrosiaDoses += doses(name);
			}
			for (AlertType type : AlertType.values())
			{
				if (isPotFor(type, name))
				{
					found.putIfAbsent(type, item.getId());
					if (name.startsWith("divine"))
					{
						divinesCarried.add(type);
					}
				}
			}
		}
		return found;
	}

	/**
	 * You just drank an ambrosia. Its venom and poison protection gets ignored, so drop any
	 * countdown we'd started for it without warning that it "ran out".
	 */
	private void ambrosiaDrunk()
	{
		lastPoisonDrink = PoisonDrink.AMBROSIA;
		AlertState poison = states.get(AlertType.POISON);
		if (poison != null)
		{
			poison.running = false;
			poison.expiryPending = false;
		}
	}

	/** Doses left from a name like "ambrosia (2)". Counts as 1 if there's no number */
	private static int doses(String name)
	{
		int open = name.lastIndexOf('(');
		int close = name.lastIndexOf(')');
		if (open >= 0 && close > open + 1)
		{
			try
			{
				return Integer.parseInt(name.substring(open + 1, close).trim());
			}
			catch (NumberFormatException e)
			{
				return 1;
			}
		}
		return 1;
	}

	private boolean isPotFor(AlertType type, String name)
	{
		if (!type.matches(name))
		{
			return false;
		}
		if (name.startsWith("moonlight potion"))
		{
			switch (type)
			{
				case PRAYER: return config.moonlightPrayer();
				case COMBAT: return config.moonlightCombat();
				case DEFENCE: return config.moonlightDefence();
				default: return false;
			}
		}
		return type != AlertType.POISON || !venomOnly || name.contains("anti-venom");
	}

	/** Anti-venom and antifire can warn with none left, so you know to teleport out */
	private boolean warnWithoutPot(AlertType type)
	{
		switch (type)
		{
			case POISON: return config.poisonNoPot();
			case ANTIFIRE: return config.antifireNoPot();
			default: return false;
		}
	}

	/** Levels above base to resip at when "Resip at level" is set to 0 */
	private static int autoBoost(AlertType type)
	{
		switch (type)
		{
			case RANGED:
			case BASTION: return 4;
			case MAGIC:
			case BATTLEMAGE: return 2;
			case HEART: return 3;
			case FISHING:
			case HUNTER:
			case AGILITY: return 1;
			default: return 5;
		}
	}

	// Config lookups

	private boolean isEnabled(AlertType type)
	{
		switch (type)
		{
			case ATTACK: return config.attackEnabled();
			case STRENGTH: return config.strengthEnabled();
			case DEFENCE: return config.defenceEnabled();
			case COMBAT: return config.combatEnabled();
			case RANGED: return config.rangedEnabled();
			case BASTION: return config.bastionEnabled();
			case MAGIC: return config.magicEnabled();
			case BATTLEMAGE: return config.battlemageEnabled();
			case ZAMORAK: return config.zamorakEnabled();
			case HEART: return config.heartEnabled();
			case SURGE: return config.surgeEnabled();
			case OVERLOAD: return config.overloadEnabled();
			case ABSORPTION: return config.absorptionEnabled();
			case SALTS: return config.saltsEnabled();
			case POISON: return config.poisonEnabled();
			case ANTIFIRE: return config.antifireEnabled();
			case PRAYER_REGEN: return config.prayerregenEnabled();
			case ENHANCE: return config.enhanceEnabled();
			case ADRENALINE: return config.adrenalineEnabled();
			case REMEDY: return config.remedyEnabled();
			case STAMINA: return config.staminaEnabled();
			case GOADING: return config.goadingEnabled();
			case FISHING: return config.fishingEnabled();
			case HUNTER: return config.hunterEnabled();
			case AGILITY: return config.agilityEnabled();
			case PRAYER: return config.prayerEnabled();
			default: return false;
		}
	}

	private int configLevel(AlertType type)
	{
		switch (type)
		{
			case ATTACK: return config.attackLevel();
			case STRENGTH: return config.strengthLevel();
			case DEFENCE: return config.defenceLevel();
			case COMBAT: return config.combatLevel();
			case RANGED: return config.rangedLevel();
			case BASTION: return config.bastionLevel();
			case MAGIC: return config.magicLevel();
			case BATTLEMAGE: return config.battlemageLevel();
			case ZAMORAK: return config.zamorakLevel();
			case HEART: return config.heartLevel();
			case FISHING: return config.fishingLevel();
			case HUNTER: return config.hunterLevel();
			case AGILITY: return config.agilityLevel();
			default: return 0;
		}
	}

	private Color configColor(AlertType type)
	{
		switch (type)
		{
			case ATTACK: return config.attackColor();
			case STRENGTH: return config.strengthColor();
			case DEFENCE: return config.defenceColor();
			case COMBAT: return config.combatColor();
			case RANGED: return config.rangedColor();
			case BASTION: return config.bastionColor();
			case MAGIC: return config.magicColor();
			case BATTLEMAGE: return config.battlemageColor();
			case ZAMORAK: return config.zamorakColor();
			case HEART: return config.heartColor();
			case SURGE: return config.surgeColor();
			case OVERLOAD: return config.overloadColor();
			case ABSORPTION: return config.absorptionColor();
			case SALTS: return config.saltsColor();
			case POISON: return config.poisonColor();
			case ANTIFIRE: return config.antifireColor();
			case PRAYER_REGEN: return config.prayerregenColor();
			case ENHANCE: return config.enhanceColor();
			case ADRENALINE: return config.adrenalineColor();
			case REMEDY: return config.remedyColor();
			case STAMINA: return config.staminaColor();
			case GOADING: return config.goadingColor();
			case FISHING: return config.fishingColor();
			case HUNTER: return config.hunterColor();
			case AGILITY: return config.agilityColor();
			case PRAYER: return config.prayerColor();
			default: return type.getDefaultColor();
		}
	}

	AlertSound configSound(AlertType type)
	{
		switch (type)
		{
			case ATTACK: return config.attackSound();
			case STRENGTH: return config.strengthSound();
			case DEFENCE: return config.defenceSound();
			case COMBAT: return config.combatSound();
			case RANGED: return config.rangedSound();
			case BASTION: return config.bastionSound();
			case MAGIC: return config.magicSound();
			case BATTLEMAGE: return config.battlemageSound();
			case ZAMORAK: return config.zamorakSound();
			case HEART: return config.heartSound();
			case SURGE: return config.surgeSound();
			case OVERLOAD: return config.overloadSound();
			case ABSORPTION: return config.absorptionSound();
			case SALTS: return config.saltsSound();
			case POISON: return config.poisonSound();
			case ANTIFIRE: return config.antifireSound();
			case PRAYER_REGEN: return config.prayerregenSound();
			case ENHANCE: return config.enhanceSound();
			case ADRENALINE: return config.adrenalineSound();
			case REMEDY: return config.remedySound();
			case STAMINA: return config.staminaSound();
			case GOADING: return config.goadingSound();
			case FISHING: return config.fishingSound();
			case HUNTER: return config.hunterSound();
			case AGILITY: return config.agilitySound();
			case PRAYER: return config.prayerSound();
			default: return AlertSound.OFF;
		}
	}

	String customFile(AlertType type)
	{
		switch (type)
		{
			case ATTACK: return config.attackCustomFile();
			case STRENGTH: return config.strengthCustomFile();
			case DEFENCE: return config.defenceCustomFile();
			case COMBAT: return config.combatCustomFile();
			case RANGED: return config.rangedCustomFile();
			case BASTION: return config.bastionCustomFile();
			case MAGIC: return config.magicCustomFile();
			case BATTLEMAGE: return config.battlemageCustomFile();
			case ZAMORAK: return config.zamorakCustomFile();
			case HEART: return config.heartCustomFile();
			case SURGE: return config.surgeCustomFile();
			case OVERLOAD: return config.overloadCustomFile();
			case ABSORPTION: return config.absorptionCustomFile();
			case SALTS: return config.saltsCustomFile();
			case POISON: return config.poisonCustomFile();
			case ANTIFIRE: return config.antifireCustomFile();
			case PRAYER_REGEN: return config.prayerregenCustomFile();
			case ENHANCE: return config.enhanceCustomFile();
			case ADRENALINE: return config.adrenalineCustomFile();
			case REMEDY: return config.remedyCustomFile();
			case STAMINA: return config.staminaCustomFile();
			case GOADING: return config.goadingCustomFile();
			case FISHING: return config.fishingCustomFile();
			case HUNTER: return config.hunterCustomFile();
			case AGILITY: return config.agilityCustomFile();
			case PRAYER: return config.prayerCustomFile();
			default: return "";
		}
	}

	// Color

	private Color resolveColor(AlertType type, int potId)
	{
		Color c = loadedColor(type, potId);
		if (c != null)
		{
			return c;
		}
		requestColor(potId);
		return configColor(type);
	}

	private Color loadedColor(AlertType type, int potId)
	{
		if (hasCustomColor(type))
		{
			return configColor(type);
		}
		Color sampled = potionColors.get(potId);
		if (sampled == null)
		{
			return null;
		}
		return config.brightenDark() ? brighten(sampled) : sampled;
	}

	/** Left at its default, the Color setting means "use the pot's own color". Anything else is a color you picked */
	private boolean hasCustomColor(AlertType type)
	{
		return !type.getDefaultColor().equals(configColor(type));
	}

	private void requestColor(int potId)
	{
		if (potionColors.containsKey(potId) || !loadingColors.add(potId))
		{
			return;
		}
		AsyncBufferedImage img = itemManager.getImage(potId);
		img.onLoaded(() ->
		{
			Color c = PotionColorSampler.sample(img);
			if (c != null)
			{
				potionColors.put(potId, c);
			}
			loadingColors.remove(potId);
		});
	}

	static Color brighten(Color c)
	{
		float[] hsb = Color.RGBtoHSB(c.getRed(), c.getGreen(), c.getBlue(), null);
		float minBrightness = 0.6f;
		if (hsb[2] >= minBrightness)
		{
			return c;
		}
		return Color.getHSBColor(hsb[0], hsb[1], minBrightness);
	}

	// Sound

	private void playSound(AlertType type)
	{
		int volume = config.volume();
		if (volume <= 0)
		{
			return;
		}

		String custom = customFile(type);
		Filepath file = customSoundFile(custom);
		if (file != null && file.exists())
		{
			try
			{
				float gain = (float) (20 * Math.log10(volume / 100.0));
				audioPlayer.play(file, gain);
				return;
			}
			catch (Exception e)
			{
				log.warn("Pot Alert couldn't play {}", file, e);
			}
		}

		AlertSound sound = configSound(type);
		if (sound != AlertSound.OFF)
		{
			client.playSoundEffect(sound.getSoundId(), Math.max(1, volume * 127 / 100));
		}
	}

	Filepath customSoundFile(String name)
	{
		if (soundDir == null || name == null || name.trim().isEmpty())
		{
			return null;
		}
		String clean = name.trim();
		clean = clean.substring(Math.max(clean.lastIndexOf('/'), clean.lastIndexOf('\\')) + 1);
		if (!clean.toLowerCase().endsWith(".wav"))
		{
			clean += ".wav";
		}
		try
		{
			return soundDir.joinSegment(clean);
		}
		catch (IllegalArgumentException e)
		{
			return null;
		}
	}

	private static int secondsToTicks(int seconds)
	{
		return (int) Math.ceil(seconds / 0.6);
	}
}
