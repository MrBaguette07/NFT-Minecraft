package me.Fupery.ArtMap.api.Config;

import org.bukkit.configuration.file.FileConfiguration;

import me.Fupery.ArtMap.api.IArtMap;


public class Configuration {
    public final String  LANGUAGE;
    public final String  WORLD;
    public final int     ARTWORK_AUTO_SAVE;
    public final boolean SWEAR_FILTER;
    public final boolean DISABLE_ACTION_BAR;
    public final boolean CUSTOM_RECIPES;
    public final boolean FORCE_ART_KIT;
    public final boolean FORCE_GUI;
    public final boolean DISABLE_PAINTBRUSH;
	public final boolean HEAD_PREFETCH;
    public final long	 HEAD_PREFETCH_DELAY;
    public final long    HEAD_PREFETCH_PERIOD;
    public final boolean HEAD_FETCH_MOJANG;
    public final int     INK_USES;
    public final boolean LIMITED_INK_USES;
	public final String  BLACKLIST;
    /** Si vrai, les recettes d'artisanat (chevalet, toile, pinceau) sont retirees. */
    public final boolean DISABLE_CRAFTING;
    /** Si vrai, les joueurs ne peuvent plus dupliquer une oeuvre sur une carte vierge. */
    public final boolean DISABLE_ARTWORK_COPY;
    /** Si vrai, un chevalet ne se pose que sur une ile (SuperiorSkyblock2), jamais sur un serveur sans iles. */
    public final boolean EASEL_ISLANDS_ONLY;
    /** Synchronisation des oeuvres entre serveurs via Redis. */
    public final boolean REDIS_ENABLED;
    public final String  REDIS_HOST;
    public final int     REDIS_PORT;
    public final String  REDIS_PASSWORD;
    public final int     REDIS_DATABASE;
    /** Identifiant unique de ce serveur, pour ignorer ses propres messages. */
    public final String  REDIS_SERVER_ID;

    public Configuration(IArtMap plugin) {
        FileConfiguration configuration = plugin.getConfig();
        this.LANGUAGE = configuration.getString("language");
        String world = configuration.getString("world");
        this.WORLD = world != null ? world : "world";
        int autoSave = configuration.getInt("artworkAutoSave");
        this.ARTWORK_AUTO_SAVE = autoSave >= 30 ? autoSave : 300;
        this.SWEAR_FILTER = configuration.getBoolean("swearFilter");
        this.DISABLE_ACTION_BAR = configuration.getBoolean("disableActionBar");
        this.CUSTOM_RECIPES = configuration.getBoolean("customRecipes");
        this.FORCE_ART_KIT = configuration.getBoolean("forceArtKit");
        this.DISABLE_PAINTBRUSH = configuration.getBoolean("disablePaintbrush");
		this.FORCE_GUI = configuration.getBoolean("guiOnly", false);
		this.HEAD_PREFETCH = configuration.getBoolean("headPrefetch", true);
        this.HEAD_PREFETCH_DELAY = configuration.getLong("headPrefetchDelay", 0L);
        this.HEAD_PREFETCH_PERIOD = configuration.getLong("headPrefetchPeriod", 10000L);
        this.HEAD_FETCH_MOJANG = configuration.getBoolean("headFetchMojang", true);
        this.INK_USES = configuration.getInt("inkUses");
        this.LIMITED_INK_USES = INK_USES > 0;
		this.BLACKLIST = configuration.getString("blacklist");
        this.DISABLE_CRAFTING = configuration.getBoolean("disableCrafting", false);
        this.DISABLE_ARTWORK_COPY = configuration.getBoolean("disableArtworkCopy", false);
        this.EASEL_ISLANDS_ONLY = configuration.getBoolean("easelIslandsOnly", false);
        this.REDIS_ENABLED = configuration.getBoolean("redis.enabled", false);
        String redisHost = configuration.getString("redis.host");
        this.REDIS_HOST = redisHost != null ? redisHost : "127.0.0.1";
        this.REDIS_PORT = configuration.getInt("redis.port", 6379);
        String redisPassword = configuration.getString("redis.password");
        this.REDIS_PASSWORD = (redisPassword != null && !redisPassword.isEmpty()) ? redisPassword : null;
        this.REDIS_DATABASE = configuration.getInt("redis.database", 0);
        String serverId = configuration.getString("redis.serverId");
        this.REDIS_SERVER_ID = (serverId != null && !serverId.isEmpty()) ? serverId : "serveur-" + WORLD;
    }
}
