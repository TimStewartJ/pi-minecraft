export type JsonPrimitive = string | number | boolean | null;
export type JsonObject = { [key: string]: JsonValue | undefined };
export type JsonValue = JsonPrimitive | JsonObject | JsonValue[];

export interface Vec3Like {
  x: number;
  y: number;
  z: number;
}

export interface SerializedItem {
  name: string;
  displayName?: string | undefined;
  type: number;
  count: number;
  metadata?: number | undefined;
  slot?: number | undefined;
  /** Uses before a tool, weapon or armor piece breaks, and how many a new one has. */
  usesLeft?: number | undefined;
  usesNew?: number | undefined;
}

export interface SerializedEntity {
  id: number;
  uuid?: string | undefined;
  name?: string | undefined;
  type?: string | undefined;
  kind?: string | undefined;
  position?: Vec3Like | undefined;
  distance?: number | undefined;
  username?: string | undefined;
  health?: number | undefined;
  /** A child mob (it drops nothing when killed, and does not breed or trade until grown). */
  baby?: boolean | undefined;
  /** A villager's (or zombie villager's) profession: "farmer", "none" (unemployed), "nitwit"... */
  profession?: string | undefined;
  /** What a dropped item entity holds. */
  item?: SerializedItem | undefined;
}

export interface SerializedPlayer {
  username: string;
  uuid?: string | undefined;
  ping?: number | undefined;
  /** Game mode as the tab list shows it: "survival", "creative", "adventure" or "spectator". */
  gamemode?: string | undefined;
  position?: Vec3Like | undefined;
  distance?: number | undefined;
  /** Seen lying in a bed (only for players the NPC can see). */
  sleeping?: boolean | undefined;
}

export interface SerializedBlock {
  name: string;
  displayName?: string | undefined;
  type: number;
  position: Vec3Like;
  diggable?: boolean | undefined;
  boundingBox?: string | undefined;
}

export interface NpcStatus {
  connected: boolean;
  spawned: boolean;
  username?: string | undefined;
  host: string;
  port: number;
  version?: string | undefined;
  health?: number | undefined;
  food?: number | undefined;
  position?: Vec3Like | undefined;
  /** The dimension the NPC is in, for example minecraft:overworld or minecraft:the_nether. */
  dimension?: string | undefined;
  /** Registry id of the item in the main hand, if any. */
  heldItem?: string | undefined;
  /** What the mod's combat reflex is doing: "idle", or busy with a fight, an escape or a meal. */
  guardian?: GuardianStatus | undefined;
  /** Free main-inventory slots and the tidying reflex's settings. */
  inventory?: InventoryStatus | undefined;
  /** The agent's areas: how many protect and mine areas and named places, the mining rule, and the area the NPC stands in. */
  areas?: { protect: number; mine: number; place?: number | undefined; onlyMineInMineAreas: boolean; standingIn?: string | undefined } | undefined;
  /** Light at the feet: block light (0 = monsters can spawn), sky light (0 = underground), and the light right now. */
  light?: { block: number; sky: number; now: number } | undefined;
  /**
   * Time of day (0-23999; 0 is sunrise, about 13000 nightfall) and whether it is dark outside, which is when beds work.
   * Absent where time stands still (the Nether, the End): there is no day or night there.
   */
  time?: { day: number; dark: boolean } | undefined;
  /** Lying asleep in a bed. */
  sleeping?: boolean | undefined;
  /** Armor points worn (0-20; each cuts damage by about 4 %) and whether a shield is in the off hand. */
  protection?: { armor: number; shield: boolean } | undefined;
  /** Where the NPC last died: what it carried lies there until the items vanish. */
  lastDeath?: DeathInfo | undefined;
  /**
   * The bed it last slept in (its respawn point while the bed stands), with how far it is; gone when that bed was broken
   * since, and then where it would come back to life instead (the world spawn).
   */
  spawnBed?: { position: Vec3Like; dimension: string; slept?: boolean | undefined; distance?: number | undefined; gone?: boolean | undefined; worldSpawn?: Vec3Like | undefined } | undefined;
  /** Blocks the NPC put down only for itself and left standing (taken away by minecraft_clean_up). */
  litter?: { count: number; nearest: LitterEntry[] } | undefined;
  /**
   * Spots the NPC changed that still differ from before (dug, placed, replaced), the job running, if any, and how far
   * that job is toward its plan, when it has one.
   */
  changes?:
    | { spots: number; byKind?: Record<string, number> | undefined; job?: string | undefined; progress?: Pick<PlanProgress, "done" | "total" | "left" | "leftLowestY" | "inProtectedAreas"> | undefined }
    | undefined;
  lastError?: string | undefined;
}

export type DeathInfo = {
  position: Vec3Like;
  dimension: string;
  /** Blocks from the NPC, when in the same dimension. */
  distance?: number | undefined;
  secondsAgo?: number | undefined;
  /** Dropped items last 5 minutes while the spot is loaded: at least this long from now. */
  itemsLastAtLeastSeconds?: number | undefined;
};

export type LitterEntry = { position: Vec3Like; block: string; why: string; distance?: number | undefined };

export type InventoryStatus = { freeSlots: number; slots: number; autoTidy: boolean; tidyAt: number; full?: boolean | undefined };

/**
 * What to carry and what may be thrown away, for the items a rule matches (item ids, #tags, @tools/@armor/@food/@blocks,
 * comma-separated): carry that many (or all); the rest is thrown away never (put it in a chest), if_full (when room is
 * needed) or always (worthless).
 */
export type InventoryRule = { match: string; carry?: number | "all" | undefined; discard?: "never" | "if_full" | "always" | undefined };

/**
 * The mod's combat reflex (the guardian) takes the body when a hostile mob comes for the NPC: it fights, runs or pillars
 * up, eats afterwards, and reports. While it is busy, actions that move the body wait (see FabricBackend).
 */
export type GuardianStatus = {
  enabled: boolean;
  state: "idle" | "fight" | "creeper" | "pillar" | "dig" | "flee" | "loot" | "eat" | "escape" | "descend";
  doing?: string | undefined;
  reason?: string | undefined;
  /** How the latest engagement ended. */
  last?: GuardianReport | undefined;
};

export type GuardianReport = {
  kind: "fight" | "eat" | "escape";
  reason?: string | undefined;
  /** won, clear (the threat left), lost_sight (shooters that were at it are still near, out of its sight: not over), escaped, sheltered (pillared up, or dug in under a block overhead), took_cover (from a shooter it could not reach), left_alone (a mob it could not get at, or still there when the fight ran out of time: `leftAlone` says which and where; not taken up again unless it comes nearer or hurts it), ate, safe (out of lava, fire or water with none in or beside where it stands, out of a harmful lingering cloud past its edge, or its breath back with no dry ground in reach), not_clear (out of lava or fire, but with no spot clear of them it could walk to: `heatBeside`), no_way_out (short of air with nothing to swim to or dig quickly; the summary says where the nearest air is), died, gave_up or stopped. */
  outcome: string;
  summary: string;
  /** For an escape: what it got out of. */
  hazard?: "lava" | "fire" | "water" | undefined;
  killed?: Record<string, number> | undefined;
  health?: number | undefined;
  food?: number | undefined;
  seconds?: number | undefined;
};

export type GuardianEvent =
  | {
      type: "guardian_started";
      timestamp: number;
      kind: "fight" | "eat" | "escape";
      reason: string;
      health?: number | undefined;
      /** The action it interrupted, if any. */
      interrupted?: string | undefined;
    }
  | ({ type: "guardian_ended"; timestamp: number } & GuardianReport);

/** A player as the NPC saw them when they spoke: block position, facing, and what their line of sight met (up to 64 blocks). */
export type SpeakerInfo = {
  position: Vec3Like;
  /** Compass direction of their look: north, north-east, ... */
  facing: string;
  yaw: number;
  /** Degrees down (negative: up). */
  pitch: number;
  /** Blocks from the NPC. */
  distance?: number | undefined;
  lookingAt?: { block: string; position: Vec3Like; face: string; distance: number } | undefined;
  lookingAtEntity?: { type: string; name?: string | undefined; you?: boolean | undefined; position: Vec3Like; distance: number } | undefined;
};

export interface ObservationRequest {
  radius?: number | undefined;
  maxBlocks?: number | undefined;
  maxEntities?: number | undefined;
  maxPlayers?: number | undefined;
}

export interface Observation {
  status: NpcStatus;
  game?: {
    dimension?: string | undefined;
    gameMode?: string | undefined;
    difficulty?: string | undefined;
    timeOfDay?: number | undefined;
    isDay?: boolean | undefined;
    isRaining?: boolean | undefined;
  };
  inventory: SerializedItem[];
  players: SerializedPlayer[];
  entities: SerializedEntity[];
  nearbyBlocks: SerializedBlock[];
  blockAtCursor?: SerializedBlock | undefined;
  /** Backend caveats about what this observation does not cover. */
  notes?: string[] | undefined;
}

/**
 * What the server said about sleeping, as it says it to everyone in the world whenever someone gets into or out of a
 * bed: enough players are asleep for the night to pass, or how many are asleep and how many are needed (a server
 * setting a player cannot read otherwise).
 */
export interface SleepStatusEvent {
  type: "sleep_status";
  timestamp: number;
  /** Enough players are asleep for the night to pass. */
  enough: boolean;
  /** The server is set so that sleeping never passes the night. */
  never?: boolean | undefined;
  /** Players asleep; absent when the server only said there are enough. */
  asleep?: number | undefined;
  /** Players needed asleep for the night to pass; absent when not said. */
  needed?: number | undefined;
  /** Players in the tab list who are not spectators, the NPC included: who the server counts, as far as a player can tell. */
  active?: number | undefined;
}

/** The NPC is in another dimension than before: where it was last seen in the old one, and where it is now. */
export interface DimensionEvent {
  type: "dimension";
  timestamp: number;
  from: string;
  to: string;
  /** Its last known position in the dimension it left. */
  fromPosition?: Vec3Like | undefined;
  /** Where it arrived. */
  toPosition?: Vec3Like | undefined;
  /** It came back to life in this dimension after dying in the other (the game's respawn, not a crossing it made). */
  respawn?: boolean | undefined;
}

/**
 * The bed the NPC last slept in (its respawn point) was broken while it was not breaking it in an action the agent asked
 * for (an action that breaks it says so in its own result): it would come back to life at the world spawn.
 */
export interface SpawnBedGoneEvent {
  type: "spawn_bed_gone";
  timestamp: number;
  /** Where the bed was. */
  position: Vec3Like;
  dimension?: string | undefined;
  /** False when it never slept in it but lay down in it by day, which sets the respawn point too. */
  slept?: boolean | undefined;
  /** The NPC's own breaking did it (a reflex or pathfinding), not someone or something else. */
  byYou?: boolean | undefined;
  /** The world spawn, where it would come back to life now, and how far that is from the NPC. */
  worldSpawn?: Vec3Like | undefined;
  worldSpawnDistance?: number | undefined;
}

export type MinecraftEvent =
  | {
      type: "connected" | "login" | "spawned" | "respawned" | "disconnected" | "death";
      timestamp: number;
      reason?: string | undefined;
    }
  | {
      type: "chat";
      timestamp: number;
      kind: "public" | "whisper" | "system";
      username?: string | undefined;
      message: string;
      addressedToBot: boolean;
      /** Where the speaker was and what their eyes pointed at as they spoke; absent when the NPC could not see them. */
      speaker?: SpeakerInfo | undefined;
    }
  | {
      type: "player_joined" | "player_left";
      timestamp: number;
      username: string;
    }
  | {
      type: "health";
      timestamp: number;
      health: number;
      food: number;
      oxygen?: number | undefined;
    }
  | GuardianEvent
  | {
      /** dusk: it got dark outside (night, or a thunderstorm), so beds work; dawn: light again. */
      type: "dusk" | "dawn";
      timestamp: number;
      /** Time of day, 0-23999. */
      day: number;
    }
  | {
      /** The NPC lay down in a bed, or got up (woken by the morning, by being hurt, or by being told to move). */
      type: "slept" | "woke";
      timestamp: number;
      day?: number | undefined;
      dark?: boolean | undefined;
    }
  | SleepStatusEvent
  | DimensionEvent
  | SpawnBedGoneEvent
  | {
      /** Health lost to one hit, with what the game says caused it (fall, arrow, drown, in_fire...). */
      type: "hurt";
      timestamp: number;
      cause: string;
      /** Who or what dealt it, if anyone. */
      by?: string | undefined;
      amount: number;
      health: number;
      /** For a fall: how many blocks. */
      fell?: number | undefined;
      /** It happened while the combat reflex was fighting (which reports fights itself). */
      inFight: boolean;
      /** The hit in plain words: "fell 7 blocks (-5)". */
      text: string;
    }
  | {
      type: "error";
      timestamp: number;
      message: string;
    };

export type MinecraftAction =
  | { type: "chat"; message: string }
  | { type: "wait"; ms?: number | undefined; ticks?: number | undefined }
  | { type: "inventory" }
  | { type: "count_item"; item: string }
  | { type: "drop_item"; item: string; count?: number | undefined; timeoutMs?: number | undefined }
  | { type: "drop_inventory"; item?: string | undefined; timeoutMs?: number | undefined }
  | {
      type: "give_player_item";
      username: string;
      item: string;
      count?: number | undefined;
      range?: number | undefined;
      timeoutMs?: number | undefined;
    }
  | {
      type: "look_at";
      position?: Vec3Like | undefined;
      block?: Vec3Like | undefined;
      username?: string | undefined;
      entityId?: number | undefined;
    }
  /**
   * Walk there; with dig, dig through what is in the way when there is no walkable path (never through protected areas);
   * with stepIn, walk beside the block and take the last step into it even where it is no ground to stand on.
   * Direct walks only to the center of the current cell or one cardinal neighbor, without pathfinding.
   */
  | { type: "move_to"; position: Vec3Like; range?: number | undefined; timeoutMs?: number | undefined; dig?: boolean | undefined; stepIn?: boolean | undefined; direct?: boolean | undefined }
  | { type: "go_to_player"; username: string; range?: number | undefined; timeoutMs?: number | undefined; dig?: boolean | undefined }
  | { type: "follow_player"; username: string; range?: number | undefined }
  /** Nearest blocks of a kind; exposed: only ones with a side open to the air (not buried); source: fluid sources only. */
  | { type: "find_block"; block: string; radius?: number | undefined; count?: number | undefined; exposed?: boolean | undefined; source?: boolean | undefined }
  /** Break a block; direct does not walk to reach it or to pick up drops. */
  | { type: "dig_block"; position: Vec3Like; timeoutMs?: number | undefined; pickup?: boolean | undefined; direct?: boolean | undefined }
  /** Mine blocks (never in protected areas; with area, only inside that mine area). */
  | {
      type: "collect_block";
      block: string;
      count?: number | undefined;
      radius?: number | undefined;
      timeoutMs?: number | undefined;
      area?: string | undefined;
      /** Exactly these blocks, in this order (the agent's own choice). */
      positions?: Vec3Like[] | undefined;
      /** Count this item (or #tag) instead of the blocks' usual drops: break them until count of it are gained. */
      until?: string | undefined;
    }
  /** The body's reflex limits and habits (reset: back to the defaults first). */
  | {
      type: "reflex_policy";
      fleeAtHealth?: number | undefined;
      fleeWhenShotAtHealth?: number | undefined;
      fleeFromPackOf?: number | undefined;
      escape?: "either" | "pillar" | "run" | undefined;
      fleeWhenTwoHitsFromDeath?: boolean | undefined;
      unarmedFleeFrom?: number | undefined;
      unarmedFleeAtHealth?: number | undefined;
      torches?: boolean | undefined;
      replant?: boolean | undefined;
      cleanUpWhenIdle?: boolean | undefined;
      eatAtFood?: number | undefined;
      stopWhenHurtAtHealth?: number | undefined;
      defendPlayers?: boolean | undefined;
      closeDoors?: boolean | undefined;
      replaceWornTools?: boolean | undefined;
      carryOnAfterFights?: boolean | undefined;
      reset?: boolean | undefined;
    }
  /** What is around: structures of non-terrain blocks (extent, materials, kinds of block), villagers and owned animals, natural resources. */
  | { type: "survey_area"; radius?: number | undefined; height?: number | undefined }
  /** Facts from the game's own data about an item, block, mob, potion or #tag: recipes making and using it, what drops it, which tool mines it. */
  | { type: "lookup"; name: string }
  /** What a schematic file holds and takes to build, set down turned/mirrored (at: its low corner; layer: a map of that layer). */
  | { type: "schematic"; schematic: string; rotate?: number | undefined; mirror?: "x" | "z" | undefined; air?: "clear" | "leave" | undefined; at?: Vec3Like | undefined; layer?: number | undefined }
  /** The agent's areas (replacing the list when given) and whether mining keeps to mine areas. */
  | { type: "area_policy"; areas?: AreaSpec[] | undefined; onlyMineInMineAreas?: boolean | undefined }
  | { type: "find_container"; container?: string | undefined; radius?: number | undefined; count?: number | undefined }
  | { type: "container_contents"; position: Vec3Like; timeoutMs?: number | undefined }
  /** item: one item, or several (comma list, #tags, @tools/@armor/@food/@blocks/@all) moved at once; keep: what of those stays. */
  | { type: "deposit_item"; position: Vec3Like; item: string; count?: number | undefined; keep?: string[] | undefined; timeoutMs?: number | undefined }
  | { type: "withdraw_item"; position: Vec3Like; item: string; count?: number | undefined; keep?: string[] | undefined; timeoutMs?: number | undefined }
  | { type: "equip_item"; item: string; destination?: string | undefined; timeoutMs?: number | undefined }
  | { type: "place_block"; position: Vec3Like; item?: string | undefined; timeoutMs?: number | undefined }
  /** Right-click a block, optionally holding an item; direct only clicks a reachable face without walking. */
  | { type: "activate_block"; position: Vec3Like; item?: string | undefined; face?: BlockFace | undefined; timeoutMs?: number | undefined; direct?: boolean | undefined }
  /** Use (right-click) the item in hand, or the named one: aimed at lookAt, a block, an entity, or straight ahead; held for holdTicks (bows, shields). */
  | {
      type: "use_item";
      item?: string | undefined;
      lookAt?: Vec3Like | undefined;
      block?: Vec3Like | undefined;
      entityId?: number | undefined;
      holdTicks?: number | undefined;
      timeoutMs?: number | undefined;
    }
  /** Walk to a mob and right-click it, optionally holding an item (shears, wheat, bucket, name tag, lead). */
  | { type: "interact_entity"; entityId: number; item?: string | undefined; timeoutMs?: number | undefined }
  /** Trade with a villager or wandering trader: by offer index or the item wanted (no offer or want lists the offers). */
  | { type: "trade"; entityId: number; offer?: number | undefined; want?: string | undefined; times?: number | undefined; timeoutMs?: number | undefined }
  /** Cast a fishing rod into water ahead and reel in count catches. */
  | { type: "fish"; count?: number | undefined; timeoutMs?: number | undefined }
  /** Smelt count items in a furnace (nearest, or at position; placed from inventory if none), adding fuel, waiting and taking the output. */
  | {
      type: "smelt";
      item: string;
      count?: number | undefined;
      fuel?: string | undefined;
      position?: Vec3Like | undefined;
      radius?: number | undefined;
      wait?: boolean | undefined;
      timeoutMs?: number | undefined;
    }
  /** Set the agent's inventory rules (checked before the built-in ones) and the tidying reflex; answers with the effective policy. */
  | { type: "inventory_policy"; rules?: InventoryRule[] | undefined; tidyAt?: number | undefined; autoTidy?: boolean | undefined; reset?: boolean | undefined }
  /** Merge stacks and throw away what the rules let go; with chest, put away everything beyond what the rules keep carried. */
  | { type: "tidy_inventory"; chest?: Vec3Like | undefined; keep?: string[] | undefined; timeoutMs?: number | undefined }
  /** Walk to position (or stay) and pick up the items lying within radius: all, or the named ones (ids, #tags, @classes). */
  | { type: "pick_up_items"; position?: Vec3Like | undefined; radius?: number | undefined; items?: string[] | undefined; dig?: boolean | undefined; timeoutMs?: number | undefined }
  /** Take away the blocks the NPC put down only for itself (escape pillars, leftover scaffolding) within radius. */
  | { type: "clean_up"; radius?: number | undefined; timeoutMs?: number | undefined }
  /**
   * Place (or with block "air", clear) up to 512 blocks; scaffolding is used and removed. onlyEmpty: never break what is
   * there; followGround: heights relative to the ground under each column; preview: report only. Or work toward a plan:
   * parts (made into a plan now) or job (the open job's plan), at most limit changed spots (default 64).
   */
  | {
      type: "build";
      blocks?: BuildBlock[] | undefined;
      parts?: PlanPart[] | undefined;
      job?: boolean | undefined;
      limit?: number | undefined;
      timeoutMs?: number | undefined;
      onlyEmpty?: boolean | undefined;
      followGround?: boolean | undefined;
      preview?: boolean | undefined;
    }
  /** Begin a named job (optionally with the box it is meant to change and its plan), review it, or finish it (with a review). */
  | { type: "job"; mode: "begin" | "review" | "finish"; name?: string | undefined; from?: Vec3Like | undefined; to?: Vec3Like | undefined; plan?: PlanPart[] | undefined }
  /** The spots the NPC changed that still differ: in a box, within a radius, or of one job (everywhere when none). */
  | { type: "changes"; from?: Vec3Like | undefined; to?: Vec3Like | undefined; radius?: number | undefined; job?: string | undefined; minutes?: number | undefined }
  /** Put back what the NPC changed (in a box, radius or job): take away what it placed, fill what it dug. */
  | {
      type: "undo";
      from?: Vec3Like | undefined;
      to?: Vec3Like | undefined;
      radius?: number | undefined;
      job?: string | undefined;
      what?: "all" | "dug" | "placed" | undefined;
      preview?: boolean | undefined;
      timeoutMs?: number | undefined;
    }
  /** A top-down picture of the surroundings (PNG, in data.image) with exact facts alongside. */
  | { type: "map"; radius?: number | undefined; mode?: "surface" | "ground" | "height" | undefined }
  /** A picture drawn from the blocks: look (first person from the eyes) or slice (a vertical cut along a line). */
  | {
      type: "view";
      mode?: "look" | "slice" | "heights" | "blocks" | undefined;
      yaw?: number | undefined;
      pitch?: number | undefined;
      at?: Vec3Like | undefined;
      from?: Vec3Like | undefined;
      to?: Vec3Like | undefined;
      fov?: number | undefined;
      distance?: number | undefined;
      bottom?: number | undefined;
      top?: number | undefined;
      /** false: no numbered reference points in a look (a picture for a person, not the agent). */
      marks?: boolean | undefined;
      /** A look's size in pixels (384 x 216 by default). */
      width?: number | undefined;
      height?: number | undefined;
      /** Face the way the body faces, a little down, rather than the way the head turns. */
      steady?: boolean | undefined;
    }
  | {
      type: "craft_item";
      item: string;
      count?: number | undefined;
      useCraftingTable?: boolean | undefined;
      radius?: number | undefined;
      timeoutMs?: number | undefined;
    }
  | { type: "cancel" }
  /** Eat the named food, or the best food carried. */
  | { type: "eat"; item?: string | undefined; timeoutMs?: number | undefined }
  /** Hit a visible non-player mob until it dies (or maxHits times), chasing it unless chase is false. */
  | { type: "attack_entity"; entityId: number; maxHits?: number | undefined; chase?: boolean | undefined; timeoutMs?: number | undefined }
  /** Join a server (host or host:port). Operator-only: no Pi tool sends it. */
  | { type: "connect"; server: string }
  /** Leave the server cleanly. Operator-only: no Pi tool sends it. */
  | { type: "disconnect" }
  /**
   * The benchmark harness's reset between runs: the client forgets what it remembers of the world and its past (the
   * last fight, sightings, the respawn bed, the change ledger and job, its litter list), keeping its settings. Harness-only:
   * no Pi tool sends it.
   */
  | { type: "forget" };

/** An area the agent decided about: protect (leave it as it is) or mine (digging welcome). */
/** An area of the agent's; `dimension` is where it lies (absent: the overworld). */
export type AreaSpec = { name: string; kind: "protect" | "mine" | "place"; dimension?: string | undefined; from: Vec3Like; to: Vec3Like; note?: string | undefined };

export type BlockFace = "up" | "down" | "north" | "south" | "east" | "west";

export type BuildBlock = { x: number; y: number; z: number; block: string };

/**
 * One part of a plan, as the mod takes it: a box (`from`, `to`, `fill`) or a single spot (`x`, `y`, `z`), and what it
 * should end as (`block`; air = removed). `only` (block names, #tags, comma-separated) limits the part to spots holding a
 * matching block when the plan is made; `keep` leaves its spots as they are. Later parts win per spot.
 */
export type PlanPart =
  | { from: Vec3Like; to: Vec3Like; block?: string; fill?: "hollow" | "walls"; only?: string; keep?: true }
  | { x: number; y: number; z: number; block?: string; only?: string; keep?: true }
  /** A schematic file (absolute path) with its low west-north corner at x, y, z, turned clockwise by rotate after mirror. */
  | { schematic: string; x: number; y: number; z: number; rotate?: number; mirror?: "x" | "z"; air?: "clear" | "leave"; only?: string };

/**
 * A plan measured against the world (the mod's job and build answers carry it whole; the status the first four):
 * spots as planned, of all, still to do (in loaded chunks), the lowest layer with spots left, and more.
 */
export type PlanProgress = {
  done: number;
  total: number;
  left: number;
  leftLowestY?: number | undefined;
  unloaded?: number | undefined;
  byLayer?: { y: number; left: number }[] | undefined;
  nearestLeft?: (Vec3Like & { now: string; want: string })[] | undefined;
  stuck?: (Vec3Like & { reason: string })[] | undefined;
  /** Spots left inside the NPC's own protected areas that hold a block the work would have to break, per area: the worker leaves them as they are (it fills the empty ones). */
  inProtectedAreas?: { name: string; from: Vec3Like; to: Vec3Like; spots: number }[] | undefined;
  ratePerHour?: number | undefined;
};

export interface ActionResult {
  ok: boolean;
  action: MinecraftAction["type"];
  message?: string | undefined;
  data?: JsonValue | undefined;
}
