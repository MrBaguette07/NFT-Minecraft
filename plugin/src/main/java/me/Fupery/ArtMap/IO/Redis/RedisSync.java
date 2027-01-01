package me.Fupery.ArtMap.IO.Redis;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.google.gson.Gson;

import me.Fupery.ArtMap.ArtMap;
import me.Fupery.ArtMap.IO.Database.EtatOeuvre;
import me.Fupery.ArtMap.IO.Database.SyncTable;
import me.Fupery.ArtMap.api.Config.Configuration;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;
import redis.clients.jedis.JedisPubSub;
import redis.clients.jedis.exceptions.JedisException;

/**
 * Garde les peintures identiques sur tous les serveurs du reseau.
 *
 * Redis conserve le dernier etat connu de chaque peinture et sa version. Apres
 * un changement, le serveur publie le nouvel etat puis previent les autres, qui
 * le recuperent aussitot. Ce message ne sert qu'a aller vite : a la connexion
 * puis regulierement, chaque serveur compare toutes ses versions a celles de
 * Redis, prend ce qui est plus recent et envoie ce qui manque. Un redemarrage,
 * une coupure ou un Redis vide se rattrapent donc tout seuls.
 *
 * La base SQLite locale reste la copie de travail : sans Redis, le jeu continue.
 */
public class RedisSync {

    /** Etat complet de chaque peinture, par numero de carte. */
    static final String ETATS = "peintures:v2:etats";
    /** Version de chaque peinture, par numero de carte. */
    static final String VERSIONS = "peintures:v2:versions";
    /** Canal qui annonce les changements, sous la forme "numero serveur". */
    static final String CANAL = "peintures:v2:canal";

    /** N'ecrit que si la version est plus recente que celle de Redis. */
    private static final String PUBLIER = "local v = redis.call('HGET', KEYS[2], ARGV[1])\n"
            + "if v and tonumber(v) >= tonumber(ARGV[2]) then return 0 end\n"
            + "redis.call('HSET', KEYS[1], ARGV[1], ARGV[3])\n"
            + "redis.call('HSET', KEYS[2], ARGV[1], ARGV[2])\n"
            + "redis.call('PUBLISH', ARGV[4], ARGV[1] .. ' ' .. ARGV[5])\n"
            + "return 1";

    private static final int COMPARAISON_SECONDES = 30;
    private static final int RECONNEXION_MS = 5_000;
    private static final int LOT = 500;

    private final JedisPool pool;
    private final String serverId;
    private final SyncTable table;
    private final Consumer<EtatOeuvre> surChangement;
    private final Logger journal;
    private final Gson gson = new Gson();
    /** Un seul thread : les changements partent et s'appliquent dans l'ordre. */
    private final ScheduledExecutorService file;
    private final Thread ecoute;
    private volatile boolean actif = true;
    private volatile JedisPubSub souscription;
    /** Evite de repeter le meme avertissement tant que Redis ne repond pas. */
    private volatile boolean enPanne = false;
    /** Peintures annoncees par les autres serveurs, pas encore recuperees. */
    private final Set<String> annonces = ConcurrentHashMap.newKeySet();
    /** Confine a {@link #file}. */
    private boolean dejaConnecte = false;
    /** Etats illisibles deja signales, avec leur version. Confine a {@link #file}. */
    private final Map<Integer, Long> illisibles = new HashMap<>();

    public RedisSync(JedisPool pool, String serverId, SyncTable table, Consumer<EtatOeuvre> surChangement, Logger journal) {
        this.pool = pool;
        this.serverId = serverId;
        this.table = table;
        this.surChangement = surChangement;
        this.journal = journal;
        this.file = Executors.newSingleThreadScheduledExecutor(tache -> demon(tache, "Peintures-Synchro"));
        this.ecoute = demon(this::ecouter, "Peintures-Ecoute");
    }

    private static Thread demon(Runnable tache, String nom) {
        Thread thread = new Thread(tache, nom);
        thread.setDaemon(true);
        return thread;
    }

    /**
     * Cree la synchronisation si elle est activee dans la configuration. Si
     * Redis ne repond pas encore, elle se connectera des qu'il sera disponible.
     *
     * @param plugin        Le plugin.
     * @param config        La configuration chargee.
     * @param table         Les versions des peintures locales.
     * @param surChangement Appele pour chaque changement recu d'un autre serveur,
     *                      hors du thread principal.
     * @return La synchronisation, ou null si elle est desactivee.
     */
    public static RedisSync create(ArtMap plugin, Configuration config, SyncTable table,
            Consumer<EtatOeuvre> surChangement) {
        if (!config.REDIS_ENABLED) {
            return null;
        }
        JedisPoolConfig poolConfig = new JedisPoolConfig();
        poolConfig.setMaxTotal(4);
        JedisPool pool = new JedisPool(poolConfig, config.REDIS_HOST, config.REDIS_PORT, 2000,
                config.REDIS_PASSWORD, config.REDIS_DATABASE, null);
        RedisSync sync = new RedisSync(pool, config.REDIS_SERVER_ID, table, surChangement, plugin.getLogger());
        sync.demarrer(COMPARAISON_SECONDES);
        return sync;
    }

    public void demarrer(int secondesEntreComparaisons) {
        ecoute.start();
        file.scheduleWithFixedDelay(() -> proteger(this::comparer), secondesEntreComparaisons, secondesEntreComparaisons,
                TimeUnit.SECONDS);
    }

    /**
     * Annonce qu'une peinture locale vient de changer. Rend la main aussitot :
     * une panne de Redis ne doit jamais bloquer le jeu.
     *
     * @param id Le numero de la carte.
     */
    public void signaler(int id) {
        enfiler(() -> {
            // Pendant une panne, inutile d'attendre Redis pour chaque peinture :
            // la prochaine comparaison enverra tout.
            if (!enPanne && !publier(id)) {
                recuperer(Collections.singleton(String.valueOf(id)), true);
            }
        });
    }

    private void ecouter() {
        while (actif) {
            try (Jedis jedis = pool.getResource()) {
                JedisPubSub abonnement = new JedisPubSub() {
                    @Override
                    public void onSubscribe(String canal, int nombre) {
                        // Abonne d'abord, comparaison ensuite : rien ne se perd entre les deux.
                        enfiler(RedisSync.this::comparer);
                    }

                    @Override
                    public void onMessage(String canal, String message) {
                        String[] parties = message.split(" ", 2);
                        if (parties.length == 2 && !serverId.equals(parties[1])) {
                            annonces.add(parties[0]);
                            enfiler(RedisSync.this::recupererAnnonces);
                        }
                    }
                };
                souscription = abonnement;
                if (actif) {
                    jedis.subscribe(abonnement, CANAL);
                }
            } catch (JedisException e) {
                signalerPanne(e);
            } catch (RuntimeException e) {
                journal.log(Level.SEVERE, "Ecoute des peintures interrompue, nouvelle tentative.", e);
            }
            if (actif) {
                try {
                    Thread.sleep(RECONNEXION_MS);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    /** Une rafale d'annonces est traitee en une seule fois. */
    private void recupererAnnonces() throws SQLException {
        List<String> ids = new ArrayList<>(annonces);
        annonces.removeAll(ids);
        recuperer(ids, false);
    }

    private interface Tache {
        void executer() throws SQLException;
    }

    private void enfiler(Tache tache) {
        try {
            file.execute(() -> proteger(tache));
        } catch (RejectedExecutionException e) {
            // Arret en cours : la version est deja en base, la comparaison du
            // prochain demarrage fera le reste.
        }
    }

    /** Une erreur ne doit jamais arreter la file ni la comparaison reguliere. */
    private void proteger(Tache tache) {
        try {
            tache.executer();
        } catch (JedisException e) {
            signalerPanne(e);
        } catch (SQLException | RuntimeException e) {
            journal.log(Level.SEVERE, "Synchronisation des peintures en erreur, nouvel essai bientot.", e);
        }
    }

    private void signalerPanne(JedisException e) {
        if (actif && !enPanne) {
            enPanne = true;
            journal.log(Level.WARNING, "Redis ne repond pas, les peintures seront synchronisees a son retour : "
                    + e.getMessage());
        }
    }

    /**
     * Compare toutes les versions locales a celles de Redis, dans les deux sens.
     */
    private void comparer() throws SQLException {
        Map<String, String> distantes;
        try (Jedis jedis = pool.getResource()) {
            distantes = jedis.hgetAll(VERSIONS);
        }
        if (!dejaConnecte || enPanne) {
            journal.info(dejaConnecte ? "Redis repond a nouveau."
                    : "Synchronisation des peintures active (serveur " + serverId + ").");
            dejaConnecte = true;
            enPanne = false;
        }
        Map<Integer, Long> locales = table.versions();
        Set<String> aRecuperer = new HashSet<>();
        for (Map.Entry<String, String> distante : distantes.entrySet()) {
            int id = Integer.parseInt(distante.getKey());
            long version = Long.parseLong(distante.getValue());
            Long locale = locales.get(id);
            if ((locale == null || version > locale) && !Long.valueOf(version).equals(illisibles.get(id))) {
                aRecuperer.add(distante.getKey());
            }
        }
        int recues = recuperer(aRecuperer, false);
        List<Integer> aEnvoyer = new ArrayList<>();
        for (Map.Entry<Integer, Long> locale : locales.entrySet()) {
            String distante = distantes.get(String.valueOf(locale.getKey()));
            if (distante == null || locale.getValue() > Long.parseLong(distante)) {
                aEnvoyer.add(locale.getKey());
            }
        }
        table.adopter(aEnvoyer);
        int envoyees = 0;
        List<String> refusees = new ArrayList<>();
        for (int id : aEnvoyer) {
            if (publier(id)) {
                envoyees++;
            } else {
                refusees.add(String.valueOf(id));
            }
        }
        recuperer(refusees, true);
        if (recues > 0 || envoyees > 0) {
            journal.info("Peintures synchronisees : " + recues + " recues, " + envoyees + " envoyees.");
        }
    }

    /**
     * Envoie l'etat actuel d'une peinture. Il est relu en base au moment de
     * l'envoi, donc plusieurs changements rapproches donnent le bon resultat.
     *
     * @return Faux si un autre serveur a fait mieux, ou exactement en meme temps.
     *         Redis tranche : il faut alors recuperer son etat.
     */
    private boolean publier(int id) throws SQLException {
        EtatOeuvre etat = table.lire(id).depuis(serverId);
        List<String> cles = new ArrayList<>();
        cles.add(ETATS);
        cles.add(VERSIONS);
        List<String> valeurs = new ArrayList<>();
        valeurs.add(String.valueOf(id));
        valeurs.add(String.valueOf(etat.getVersion()));
        valeurs.add(gson.toJson(etat));
        valeurs.add(CANAL);
        valeurs.add(serverId);
        try (Jedis jedis = pool.getResource()) {
            return Long.valueOf(1L).equals(jedis.eval(PUBLIER, cles, valeurs));
        }
    }

    /**
     * Lit des etats dans Redis et les applique a la base locale.
     *
     * @return Le nombre de peintures reellement modifiees.
     */
    private int recuperer(Collection<String> ids, boolean aEgalite) throws SQLException {
        if (ids.isEmpty()) {
            return 0;
        }
        List<String> champs = new ArrayList<>(ids);
        List<EtatOeuvre> etats = new ArrayList<>();
        try (Jedis jedis = pool.getResource()) {
            for (int debut = 0; debut < champs.size(); debut += LOT) {
                List<String> lot = champs.subList(debut, Math.min(debut + LOT, champs.size()));
                List<String> bruts = jedis.hmget(ETATS, lot.toArray(new String[0]));
                for (int i = 0; i < lot.size(); i++) {
                    EtatOeuvre etat = decoder(jedis, lot.get(i), bruts.get(i));
                    if (etat != null && !(aEgalite && serverId.equals(etat.getServeur()))) {
                        etats.add(etat);
                    }
                }
            }
        }
        List<EtatOeuvre> appliques = table.appliquer(etats, aEgalite);
        for (EtatOeuvre etat : appliques) {
            surChangement.accept(etat);
        }
        return appliques.size();
    }

    /** @return L'etat, ou null s'il est inutilisable. Signale une seule fois par version. */
    private EtatOeuvre decoder(Jedis jedis, String champ, String brut) {
        try {
            EtatOeuvre etat = gson.fromJson(brut, EtatOeuvre.class);
            if (etat == null) {
                throw new IllegalArgumentException("etat absent");
            }
            etat.verifier();
            if (etat.getId() != Integer.parseInt(champ)) {
                throw new IllegalArgumentException("numero de carte incoherent");
            }
            return etat;
        } catch (RuntimeException e) {
            String version = jedis.hget(VERSIONS, champ);
            if (version != null) {
                illisibles.put(Integer.parseInt(champ), Long.parseLong(version));
            }
            journal.log(Level.WARNING, "Peinture " + champ + " illisible dans Redis, ignoree : " + e.getMessage());
            return null;
        }
    }

    /**
     * Envoie les derniers changements puis ferme les connexions.
     */
    public void close() {
        actif = false;
        JedisPubSub abonnement = souscription;
        if (abonnement != null && abonnement.isSubscribed()) {
            try {
                abonnement.unsubscribe();
            } catch (JedisException e) {
                // La connexion est deja tombee, rien a faire de plus.
            }
        }
        ecoute.interrupt();
        file.shutdown();
        try {
            if (!file.awaitTermination(5, TimeUnit.SECONDS)) {
                file.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        pool.close();
    }
}
