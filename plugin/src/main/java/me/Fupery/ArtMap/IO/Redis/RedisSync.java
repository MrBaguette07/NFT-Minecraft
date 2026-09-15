package me.Fupery.ArtMap.IO.Redis;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;

import me.Fupery.ArtMap.ArtMap;
import me.Fupery.ArtMap.IO.CompressedMap;
import me.Fupery.ArtMap.IO.MapArt;
import me.Fupery.ArtMap.IO.Database.Map;
import me.Fupery.ArtMap.api.Config.Configuration;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;
import redis.clients.jedis.JedisPubSub;
import redis.clients.jedis.exceptions.JedisException;

/**
 * Synchronise les oeuvres d'art entre les serveurs du reseau via Redis.
 *
 * Chaque serveur publie ses sauvegardes, suppressions et renommages sur un
 * canal commun, et applique les messages recus des autres serveurs a sa propre
 * base locale. La base SQLite de chaque serveur reste la copie de travail :
 * Redis ne sert qu'a propager les changements.
 */
public class RedisSync {

    /** Canal pub/sub sur lequel transitent les evenements d'oeuvres. */
    public static final String CANAL = "peintures:oeuvres";
    /** Prefixe des cles stockant les oeuvres. */
    public static final String PREFIXE = "peintures:oeuvre:";

    private final JedisPool pool;
    private final String serverId;
    private final Gson gson = new Gson();
    private final AtomicBoolean actif = new AtomicBoolean(true);
    private JedisPubSub souscription;

    private RedisSync(JedisPool pool, String serverId) {
        this.pool = pool;
        this.serverId = serverId;
    }

    /**
     * Cree la synchronisation si elle est activee dans la configuration.
     *
     * @param plugin Le plugin.
     * @param config La configuration chargee.
     * @return La synchronisation, ou null si elle est desactivee ou si la
     *         connexion a Redis echoue. Dans ce cas le plugin fonctionne
     *         normalement, sans synchronisation.
     */
    public static RedisSync create(ArtMap plugin, Configuration config) {
        if (!config.REDIS_ENABLED) {
            return null;
        }
        try {
            JedisPoolConfig poolConfig = new JedisPoolConfig();
            poolConfig.setMaxTotal(8);
            poolConfig.setMaxIdle(4);
            JedisPool pool = new JedisPool(poolConfig, config.REDIS_HOST, config.REDIS_PORT, 2000,
                    config.REDIS_PASSWORD, config.REDIS_DATABASE, null);
            // Verifie la connexion avant d'annoncer que la synchronisation est active.
            try (Jedis jedis = pool.getResource()) {
                jedis.ping();
            }
            RedisSync sync = new RedisSync(pool, config.REDIS_SERVER_ID);
            sync.ecouter(plugin);
            plugin.getLogger().info("Synchronisation Redis activee sur " + config.REDIS_HOST + ":" + config.REDIS_PORT
                    + " (serveur " + config.REDIS_SERVER_ID + ")");
            return sync;
        } catch (JedisException e) {
            plugin.getLogger().log(Level.WARNING,
                    "Connexion a Redis impossible, la synchronisation des oeuvres est desactivee.", e);
            return null;
        }
    }

    /**
     * Ouvre l'abonnement au canal dans un thread dedie. L'appel a subscribe()
     * est bloquant, il ne peut donc pas tourner sur le thread principal.
     */
    private void ecouter(ArtMap plugin) {
        this.souscription = new JedisPubSub() {
            @Override
            public void onMessage(String canal, String message) {
                traiter(message);
            }
        };
        plugin.getScheduler().ASYNC.run(() -> {
            while (actif.get()) {
                try (Jedis jedis = pool.getResource()) {
                    jedis.subscribe(souscription, CANAL);
                } catch (JedisException e) {
                    if (!actif.get()) {
                        return;
                    }
                    plugin.getLogger().log(Level.WARNING, "Abonnement Redis interrompu, nouvelle tentative dans 10s.",
                            e);
                    try {
                        Thread.sleep(10_000L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        });
    }

    /**
     * Applique un message recu d'un autre serveur a la base locale.
     */
    private void traiter(String brut) {
        ArtworkMessage message;
        try {
            message = gson.fromJson(brut, ArtworkMessage.class);
        } catch (JsonSyntaxException e) {
            ArtMap.instance().getLogger().log(Level.WARNING, "Message Redis illisible ignore.", e);
            return;
        }
        if (message == null || message.getServeur() == null) {
            return;
        }
        // Un serveur ignore ses propres publications.
        if (serverId.equals(message.getServeur())) {
            return;
        }
        try {
            switch (message.getType()) {
                case SAUVEGARDE:
                    appliquerSauvegarde(message);
                    break;
                case SUPPRESSION:
                    appliquerSuppression(message);
                    break;
                case RENOMMAGE:
                    appliquerRenommage(message);
                    break;
            }
        } catch (Exception e) {
            ArtMap.instance().getLogger().log(Level.SEVERE,
                    "Echec de l'application d'un changement recu de " + message.getServeur(), e);
        }
    }

    private void appliquerSauvegarde(ArtworkMessage message) throws Exception {
        byte[] donnees = message.getDonnees();
        if (donnees == null) {
            return;
        }
        MapArt art = new MapArt(message.getId(), message.getTitre(),
                java.util.UUID.fromString(message.getArtiste()), message.getNomArtiste(), message.getDate());
        CompressedMap carte = new CompressedMap(message.getId(), java.util.Arrays.hashCode(donnees), donnees);

        // L'ecriture de la carte doit se faire sur le thread principal : elle
        // touche aux MapView du serveur.
        ArtMap.instance().getScheduler().SYNC.run(() -> {
            try {
                Optional<MapArt> existante = ArtMap.instance().getArtDatabase().getArtwork(message.getId());
                if (existante.isPresent()) {
                    ArtMap.instance().getArtDatabase().deleteArtwork(existante.get());
                }
                ArtMap.instance().getArtDatabase().saveArtwork(art, carte);
                new Map(message.getId()).setMap(carte.decompressMap(), true);
            } catch (Exception e) {
                ArtMap.instance().getLogger().log(Level.SEVERE,
                        "Echec de l'enregistrement local de l'oeuvre " + message.getTitre(), e);
            }
        });
    }

    private void appliquerSuppression(ArtworkMessage message) {
        ArtMap.instance().getScheduler().SYNC.run(() -> {
            try {
                Optional<MapArt> art = ArtMap.instance().getArtDatabase().getArtwork(message.getId());
                if (art.isPresent()) {
                    ArtMap.instance().getArtDatabase().deleteArtwork(art.get());
                }
            } catch (Exception e) {
                ArtMap.instance().getLogger().log(Level.SEVERE,
                        "Echec de la suppression locale de l'oeuvre " + message.getTitre(), e);
            }
        });
    }

    private void appliquerRenommage(ArtworkMessage message) {
        ArtMap.instance().getScheduler().SYNC.run(() -> {
            try {
                Optional<MapArt> art = ArtMap.instance().getArtDatabase().getArtwork(message.getId());
                if (art.isPresent()) {
                    ArtMap.instance().getArtDatabase().renameArtwork(art.get(), message.getTitre());
                }
            } catch (Exception e) {
                ArtMap.instance().getLogger().log(Level.SEVERE,
                        "Echec du renommage local de l'oeuvre " + message.getTitre(), e);
            }
        });
    }

    /**
     * Publie une oeuvre sauvegardee vers les autres serveurs.
     *
     * @param art  L'oeuvre sauvegardee.
     * @param map  L'image compressee de l'oeuvre.
     */
    public void publierSauvegarde(MapArt art, CompressedMap map) {
        publier(ArtworkMessage.sauvegarde(serverId, art, map), art.getMapId(), false);
    }

    /**
     * Publie la suppression d'une oeuvre vers les autres serveurs.
     *
     * @param art L'oeuvre supprimee.
     */
    public void publierSuppression(MapArt art) {
        publier(ArtworkMessage.suppression(serverId, art), art.getMapId(), true);
    }

    /**
     * Publie le renommage d'une oeuvre vers les autres serveurs.
     *
     * @param art         L'oeuvre portant son nouveau titre.
     * @param ancienTitre Le titre precedent.
     */
    public void publierRenommage(MapArt art, String ancienTitre) {
        publier(ArtworkMessage.renommage(serverId, art, ancienTitre), art.getMapId(), false);
    }

    /**
     * Ecrit l'oeuvre dans Redis et notifie les autres serveurs. L'envoi est
     * asynchrone : une panne de Redis ne doit jamais bloquer le jeu.
     *
     * @param message  Le message a publier.
     * @param id       L'identifiant de l'oeuvre concernee.
     * @param supprime Vrai s'il faut retirer la cle plutot que l'ecrire.
     */
    private void publier(ArtworkMessage message, int id, boolean supprime) {
        String charge = gson.toJson(message);
        ArtMap.instance().getScheduler().ASYNC.run(() -> {
            try (Jedis jedis = pool.getResource()) {
                if (supprime) {
                    jedis.del(PREFIXE + id);
                } else {
                    jedis.set(PREFIXE + id, charge);
                }
                jedis.publish(CANAL, charge);
            } catch (JedisException e) {
                ArtMap.instance().getLogger().log(Level.WARNING,
                        "Publication Redis impossible, l'oeuvre reste enregistree localement.", e);
            }
        });
    }

    /**
     * Ferme l'abonnement et le pool de connexions.
     */
    public void close() {
        actif.set(false);
        if (souscription != null && souscription.isSubscribed()) {
            try {
                souscription.unsubscribe();
            } catch (JedisException e) {
                // La connexion est peut-etre deja tombee, rien a faire de plus.
            }
        }
        pool.close();
    }
}
