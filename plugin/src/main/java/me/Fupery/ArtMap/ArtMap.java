package me.Fupery.ArtMap;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.logging.Level;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.PluginCommand;
import org.bukkit.map.MapView;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.java.JavaPluginLoader;

import me.Fupery.ArtMap.Command.CommandHandler;
import me.Fupery.ArtMap.Compatibility.CompatibilityManager;
import me.Fupery.ArtMap.Easel.Easel;
import me.Fupery.ArtMap.Easel.EaselOwnership;
import me.Fupery.ArtMap.IO.Redis.RedisSync;
import me.Fupery.ArtMap.Heads.HeadsCache;
import me.Fupery.ArtMap.IO.PixelTableManager;
import me.Fupery.ArtMap.IO.Database.CartesDuMonde;
import me.Fupery.ArtMap.IO.Database.Database;
import me.Fupery.ArtMap.IO.Database.IDatabase;
import me.Fupery.ArtMap.IO.Legacy.DatabaseConverter;
import me.Fupery.ArtMap.IO.Legacy.FlatDatabaseConverter;
import me.Fupery.ArtMap.IO.Legacy.V2DatabaseConverter;
import me.Fupery.ArtMap.IO.Protocol.ProtocolHandler;
import me.Fupery.ArtMap.Listeners.EventManager;
import me.Fupery.ArtMap.Menu.Handler.MenuHandler;
import me.Fupery.ArtMap.Painting.ArtistHandler;
import me.Fupery.ArtMap.Preview.PreviewManager;
import me.Fupery.ArtMap.Recipe.RecipeLoader;
import me.Fupery.ArtMap.Utils.Reflection;
import me.Fupery.ArtMap.Utils.Scheduler;
import me.Fupery.ArtMap.api.IArtMap;
import me.Fupery.ArtMap.api.Colour.Palette;
import me.Fupery.ArtMap.api.Config.Configuration;
import me.Fupery.ArtMap.api.Config.Lang;
import me.Fupery.ArtMap.api.Utils.VersionHandler;

public class ArtMap extends JavaPlugin implements IArtMap {

	private static ArtMap pluginInstance = null;
	private MenuHandler menuHandler;
	private ArtistHandler artistHandler;
	private VersionHandler bukkitVersion;
	private Scheduler scheduler;
	private IDatabase database;
	private RecipeLoader recipeLoader;
	private CompatibilityManager compatManager;
	private ProtocolHandler protocolHandler;
	private PixelTableManager pixelTable;
	private Configuration config;
	private EventManager eventManager;
	private PreviewManager previewManager;
	private Reflection reflection;
	private HeadsCache headsCache;
	private final ConcurrentMap<Location, Easel> easels;
	private EaselOwnership easelOwnership;
	private RedisSync redisSync;
	private CartesDuMonde cartesDuMonde;
	private Palette dyePalette;
	private boolean recipesLoaded = false;
	private boolean dbUpgradeNeeded;

	public static ArtMap instance() {
		return pluginInstance;
	}

	/**
	 * Debug method - Used for junit mocking!
	 * @param artmap The mock instance.
	 */
	public static void setInstance(ArtMap artmap) {
		pluginInstance = artmap;
	}

	public IDatabase getArtDatabase() {
		return this.database;
	}

	public Scheduler getScheduler() {
		return this.scheduler;
	}

	public ArtistHandler getArtistHandler() {
		return this.artistHandler;
	}

	public VersionHandler getBukkitVersion() {
		return this.bukkitVersion;
	}

	public RecipeLoader getRecipeLoader() {
		return this.recipeLoader;
	}

	public CompatibilityManager getCompatManager() {
		return this.compatManager;
	}

	public MenuHandler getMenuHandler() {
		return this.menuHandler;
	}

	public Configuration getConfiguration() {
		return this.config;
	}

	public ProtocolHandler getProtocolManager() {
		return this.protocolHandler;
	}

	public Palette getDyePalette() {
		return this.dyePalette;
	}

	public PreviewManager getPreviewManager() {
		return this.previewManager;
	}

	public Reflection getReflection() {
		return this.reflection;
	}

	public ConcurrentMap<Location,Easel> getEasels() {
		return this.easels;
	}

	/**
	 * @return La table des proprietaires de chevalets.
	 */
	public EaselOwnership getEaselOwnership() {
		return this.easelOwnership;
	}

	/**
	 * @return La synchronisation Redis, ou null si elle est desactivee.
	 */
	public RedisSync getRedisSync() {
		return this.redisSync;
	}

	/**
	 * @return Le gardien des cartes du monde, ou null avant la fin du demarrage.
	 */
	public CartesDuMonde getCartesDuMonde() {
		return this.cartesDuMonde;
	}

	public PixelTableManager getPixelTable() {
		return this.pixelTable;
	}

	public HeadsCache getHeadsCache() {
		return this.headsCache;
	}

	public boolean isDBUpgradeNeeded() {
		return this.dbUpgradeNeeded;
	}

	public void setColourPalette(Palette palette) {
		this.dyePalette = palette;
	}

	public ArtMap() {
		super();
		easels = new ConcurrentHashMap<>();
	}

	//Testing constructor
	public ArtMap(JavaPluginLoader loader, PluginDescriptionFile description, File dataFolder, File file) {
		super(loader,description,dataFolder,file);
		easels = new ConcurrentHashMap<>();
	}

	@Override
	public void onEnable() {
		try {
			pluginInstance = this;
			migrerAncienDossier();
			saveDefaultConfig();
			config = new Configuration(this);
			Lang.load(this, config);
			reflection = new Reflection();
			scheduler = new Scheduler(this);
			this.getLogger().info(() -> "Running on: " + Bukkit.getServer().getBukkitVersion());
			bukkitVersion = new VersionHandler(this);
			compatManager = new CompatibilityManager(this);
			protocolHandler = new ProtocolHandler();
			artistHandler = new ArtistHandler();
			dyePalette = compatManager.getPalette();
			Database base = new Database(this);
			database = base;
			dbUpgradeNeeded = this.checkIfDatabaseUpgradeNeeded();
			this.getLogger().info(" MC version: " + bukkitVersion.toString() ) ;
			if ((pixelTable = PixelTableManager.buildTables(this)) == null) {
				getLogger().warning(Lang.INVALID_DATA_TABLES.get());
				getPluginLoader().disablePlugin(this);
				return;
			}
			if (!recipesLoaded) {
				recipeLoader = new RecipeLoader(this, config);
				recipeLoader.loadRecipes();
				recipesLoaded = true;
			}
			eventManager = new EventManager(this, bukkitVersion);
			previewManager = new PreviewManager();
			menuHandler = new MenuHandler(this);
			PluginCommand artCommand = getCommand("peintures");
			if(artCommand!=null) {
				CommandHandler handler = new CommandHandler();
				artCommand.setExecutor(handler);
				artCommand.setTabCompleter(handler);
			} else {
				getLogger().severe("Impossible de trouver la commande /peintures");
				getPluginLoader().disablePlugin(this);
				return;
			}
			// load the artist button cache
			headsCache = new HeadsCache(this);
			easelOwnership = new EaselOwnership(getDataFolder());
			cartesDuMonde = new CartesDuMonde(base);
			cartesDuMonde.demanderTout();
			redisSync = RedisSync.create(this, config, base.getVersions(),
					etat -> cartesDuMonde.demander(etat.getId()));
		} catch( Exception e ) {
			getLogger().log(Level.SEVERE,"Failure",e);
			getPluginLoader().disablePlugin(this);
		}
	}

	@Override
	public void onDisable() {
		previewManager.endAllPreviews();
		artistHandler.stop();
		menuHandler.closeAll();
		eventManager.unregisterAll();
		if (redisSync != null) {
			redisSync.close();
			redisSync = null;
		}
		if (cartesDuMonde != null) {
			cartesDuMonde.arreter();
		}
		if (easelOwnership != null) {
			easelOwnership.save();
		}
		database.close();
//        recipeLoader.unloadRecipes();
		reloadConfig();
		pluginInstance = null;
	}

	/**
	 * Recupere les donnees des anciens noms de plugin.
	 *
	 * Bukkit derive le dossier de donnees du champ 'name' de plugin.yml. Ce nom
	 * ayant change (SkylordNFT, puis ArtMap, vers Peintures), un demarrage sans
	 * migration repartirait d'une base vide et toutes les oeuvres sembleraient
	 * perdues. On deplace donc l'ancien dossier au premier lancement.
	 */
	private void migrerAncienDossier() {
		File dossierActuel = getDataFolder();
		// Un dossier deja peuple signifie que la migration a eu lieu.
		if (dossierActuel.isDirectory()) {
			String[] contenu = dossierActuel.list();
			if (contenu != null && contenu.length > 0) {
				return;
			}
		}
		File parent = dossierActuel.getParentFile();
		if (parent == null) {
			return;
		}
		for (String ancienNom : new String[] { "SkylordNFT", "SkylordPeinture", "ArtMap" }) {
			File ancien = new File(parent, ancienNom);
			if (!ancien.isDirectory() || ancien.equals(dossierActuel)) {
				continue;
			}
			// Le dossier cible existe mais est vide (verifie plus haut) : le
			// retirer pour que renameTo puisse aboutir. delete() echoue sur un
			// repertoire non vide, aucune donnee ne peut donc etre perdue ici.
			if (dossierActuel.isDirectory() && !dossierActuel.delete()) {
				getLogger().warning("Impossible de liberer le dossier " + dossierActuel.getName()
						+ ", migration abandonnee. Les donnees de plugins/" + ancienNom + " restent intactes.");
				return;
			}
			if (ancien.renameTo(dossierActuel)) {
				getLogger().info("Donnees migrees depuis plugins/" + ancienNom + " vers plugins/"
						+ dossierActuel.getName() + " (oeuvres et configuration conservees).");
			} else {
				getLogger().severe("Impossible de migrer plugins/" + ancienNom + " vers plugins/"
						+ dossierActuel.getName() + ". Renommez le dossier manuellement AVANT de redemarrer,"
						+ " sinon les oeuvres existantes ne seront pas visibles.");
			}
			return;
		}
	}

	private boolean checkIfDatabaseUpgradeNeeded() {
		DatabaseConverter flatDatabaseConverter = new FlatDatabaseConverter(instance());
		DatabaseConverter v2DatabaseConverter = new V2DatabaseConverter(instance());
		if(flatDatabaseConverter.isNeeded()) {
			instance().getLogger().log(Level.WARNING,"Flat Database Coversion needed! Pleae run '/artmap convert'");
			return true;
		}
		if(v2DatabaseConverter.isNeeded()) {
			instance().getLogger().log(Level.WARNING,"V2 Database Coversion needed! Please run '/art convert'");
			return true;
		}
		return false;
	}

	public boolean writeResource(String resourcePath, File destination) {
		String writeError = String.format("Cannot write resource '%s' to destination '%s'.", resourcePath, destination.getAbsolutePath());
		if (!destination.exists())
			try {
				if (destination.createNewFile()) {
					try (java.io.InputStream resource = getResource(resourcePath)) {
						Files.copy(resource, destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
					}
				} else {
					getLogger().warning(writeError + " Error: Destination cannot be created.");
				}
			} catch (IOException e) {
				getLogger().log(Level.SEVERE,writeError,e);
				return false;
			}
		return true;
	}

	public Reader getTextResourceFile(String fileName) {
		return getTextResource(fileName);
	}

	/**
	 * Retrieve primed gson instance.
	 * 
	 * @param pretty Enable pretty print.
	 * @return GSON instance.
	 */
	public Gson getGson(boolean pretty) {
		GsonBuilder builder = new GsonBuilder();
		if (pretty) {
			builder.setPrettyPrinting();
		}
		return builder.create();
	}

		/**
	 * Wrap retrieving map by id to keep depreciated method call in one place.
	 * 
	 * @param id The id of the map to retrieve.
	 * @return The requested MapView or null if it cannot be loaded or does not exist.
	 */
	@SuppressWarnings( "deprecation" )
	public static MapView getMap(int id) {
		return Bukkit.getMap(id);
	}

}