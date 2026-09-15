package me.Fupery.ArtMap.Easel;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import me.Fupery.ArtMap.ArtMap;

/**
 * Garde en memoire le proprietaire de chaque chevalet et le rend persistant
 * dans chevalets.yml.
 *
 * Un chevalet appartient au joueur qui l'a pose. Seul son proprietaire (ou un
 * joueur disposant de la permission peintures.admin) peut l'utiliser ou le
 * casser.
 */
public class EaselOwnership {

    /** Permission permettant d'ignorer la propriete d'un chevalet. */
    public static final String BYPASS_PERMISSION = "peintures.admin";

    private static final String FILE_NAME = "chevalets.yml";
    private static final String SECTION = "chevalets";

    private final ConcurrentHashMap<String, UUID> owners = new ConcurrentHashMap<>();
    private final File file;

    public EaselOwnership(File dataFolder) {
        this.file = new File(dataFolder, FILE_NAME);
        load();
    }

    /**
     * Construit la cle de stockage d'un chevalet a partir de sa position.
     * Le monde est inclus pour eviter toute collision entre dimensions.
     */
    private static String key(Location location) {
        return location.getWorld().getName() + ";" + location.getBlockX() + ";" + location.getBlockY() + ";"
                + location.getBlockZ();
    }

    /**
     * Enregistre le proprietaire d'un chevalet.
     *
     * @param location La position du chevalet.
     * @param owner    Le joueur qui pose le chevalet.
     */
    public void setOwner(Location location, UUID owner) {
        owners.put(key(location), owner);
        saveAsync();
    }

    /**
     * @param location La position du chevalet.
     * @return Le proprietaire du chevalet, ou vide si le chevalet n'en a pas
     *         (chevalet pose avant l'ajout de la propriete).
     */
    public Optional<UUID> getOwner(Location location) {
        return Optional.ofNullable(owners.get(key(location)));
    }

    /**
     * Oublie le proprietaire d'un chevalet qui vient d'etre casse.
     *
     * @param location La position du chevalet.
     */
    public void removeOwner(Location location) {
        if (owners.remove(key(location)) != null) {
            saveAsync();
        }
    }

    /**
     * Determine si un joueur peut utiliser ou casser le chevalet.
     *
     * Les chevalets sans proprietaire connu restent accessibles a tous, afin de
     * ne pas bloquer ceux qui existaient avant l'ajout de la propriete.
     *
     * @param location La position du chevalet.
     * @param player   Le joueur qui tente d'interagir.
     * @return Vrai si l'acces est autorise.
     */
    public boolean canAccess(Location location, Player player) {
        if (player.hasPermission(BYPASS_PERMISSION)) {
            return true;
        }
        Optional<UUID> owner = getOwner(location);
        return !owner.isPresent() || owner.get().equals(player.getUniqueId());
    }

    /**
     * @param location La position du chevalet.
     * @return Le nom du proprietaire du chevalet, ou "inconnu" s'il n'a jamais
     *         rejoint le serveur.
     */
    public String getOwnerName(Location location) {
        Optional<UUID> owner = getOwner(location);
        if (!owner.isPresent()) {
            return "inconnu";
        }
        String name = Bukkit.getOfflinePlayer(owner.get()).getName();
        return (name != null) ? name : "inconnu";
    }

    private void load() {
        if (!file.exists()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        // Une liste plate "monde;x;y;z=uuid" : les noms de monde peuvent contenir
        // des '.', que Bukkit interpreterait comme un separateur de chemin si on
        // utilisait des cles de section.
        for (String entry : yaml.getStringList(SECTION)) {
            int separator = entry.lastIndexOf('=');
            if (separator < 0) {
                continue;
            }
            try {
                owners.put(entry.substring(0, separator), UUID.fromString(entry.substring(separator + 1)));
            } catch (IllegalArgumentException e) {
                ArtMap.instance().getLogger().warning("Proprietaire de chevalet invalide ignore : " + entry);
            }
        }
    }

    private void saveAsync() {
        ArtMap.instance().getScheduler().ASYNC.run(this::save);
    }

    /**
     * Ecrit la table des proprietaires sur le disque.
     */
    public synchronized void save() {
        YamlConfiguration yaml = new YamlConfiguration();
        List<String> entries = new ArrayList<>(owners.size());
        for (Map.Entry<String, UUID> entry : owners.entrySet()) {
            entries.add(entry.getKey() + "=" + entry.getValue());
        }
        yaml.set(SECTION, entries);
        try {
            yaml.save(file);
        } catch (IOException e) {
            ArtMap.instance().getLogger().log(Level.SEVERE, "Impossible de sauvegarder " + FILE_NAME, e);
        }
    }

    /**
     * Retire de la table les chevalets d'un monde qui n'existe plus.
     *
     * @param world Le monde a verifier.
     */
    public void purgeMissingWorld(World world) {
        owners.keySet().removeIf(k -> k.startsWith(world.getName() + ";"));
        saveAsync();
    }
}
