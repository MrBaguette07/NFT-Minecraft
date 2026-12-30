package me.Fupery.ArtMap.Compatibility.impl;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import com.bgsoftware.superiorskyblock.api.SuperiorSkyblockAPI;
import com.bgsoftware.superiorskyblock.api.island.Island;
import com.bgsoftware.superiorskyblock.api.island.IslandPrivilege;

import me.Fupery.ArtMap.api.Compatability.RegionHandler;
import me.Fupery.ArtMap.api.Easel.ClickType;

/**
 * Un chevalet ne se pose que sur une ile, et seulement par un joueur qui a le
 * droit d'y construire. Sans cela, un visiteur pourrait en poser un chez
 * quelqu'un d'autre, et lui seul pourrait ensuite l'enlever.
 */
public class SuperiorSkyblockCompat implements RegionHandler {

    private final boolean loaded;

    public SuperiorSkyblockCompat() {
        loaded = Bukkit.getPluginManager().isPluginEnabled("SuperiorSkyblock2");
    }

    @Override
    public boolean checkBuildAllowed(Player player, Location location) {
        Island island = SuperiorSkyblockAPI.getIslandAt(location);
        return island != null
                && island.hasPermission(SuperiorSkyblockAPI.getPlayer(player), IslandPrivilege.getByName("BUILD"));
    }

    /**
     * L'acces a un chevalet pose depend de son proprietaire (EaselOwnership), pas
     * de l'ile : un joueur qui a quitte une ile doit pouvoir reprendre le sien.
     */
    @Override
    public boolean checkInteractAllowed(Player player, Entity entity, ClickType click) {
        return true;
    }

    @Override
    public boolean isLoaded() {
        return loaded;
    }
}
