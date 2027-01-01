package me.Fupery.ArtMap.io;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;

import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import me.Fupery.ArtMap.IO.CompressedMap;
import me.Fupery.ArtMap.IO.MapArt;
import me.Fupery.ArtMap.IO.Database.Database;
import me.Fupery.ArtMap.IO.Database.EtatOeuvre;
import me.Fupery.ArtMap.IO.Database.Map;
import me.Fupery.ArtMap.IO.Redis.RedisSync;
import me.Fupery.ArtMap.mocks.MockUtil;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;

/**
 * Deux serveurs, deux bases SQLite, un vrai Redis. Ignore si la variable
 * PEINTURES_TEST_REDIS (port local d'un Redis jetable, vide a chaque test)
 * n'est pas definie.
 */
public class SynchroTest {

    private static final String PORT = System.getenv("PEINTURES_TEST_REDIS");

    private final List<Serveur> serveurs = new ArrayList<>();

    private class Serveur {
        final String nom;
        final Database base;
        final List<EtatOeuvre> recus = new CopyOnWriteArrayList<>();
        RedisSync sync;

        Serveur(String nom) throws Exception {
            this.nom = nom;
            File dossier = Files.createTempDirectory("peintures-" + nom).toFile();
            Plugin plugin = mock(Plugin.class);
            when(plugin.getDataFolder()).thenReturn(dossier);
            base = new Database(plugin);
            serveurs.add(this);
        }

        Serveur allumer() {
            return allumer(Integer.parseInt(PORT), 30);
        }

        Serveur allumer(int port, int secondes) {
            sync = new RedisSync(new JedisPool("localhost", port), nom, base.getVersions(), recus::add,
                    Logger.getLogger("TestLogger"));
            sync.demarrer(secondes);
            return this;
        }

        void eteindre() {
            if (sync != null) {
                sync.close();
                sync = null;
            }
        }

        void signaler(int id) {
            if (sync != null) {
                sync.signaler(id);
            }
        }

        void creer(int id, String titre, int couleur) throws Exception {
            base.saveArtwork(new MapArt(id, titre, UUID.randomUUID(), "Peintre", "01-01-2027"),
                    CompressedMap.compress(id, image(couleur)));
            signaler(id);
        }

        void peindre(int id, int couleur) throws Exception {
            base.saveInProgressArt(new Map(id), image(couleur));
            signaler(id);
        }

        void renommer(int id, String titre) throws Exception {
            base.renameArtwork(base.getArtwork(id).get(), titre);
            signaler(id);
        }

        void supprimer(int id) throws Exception {
            base.deleteArtwork(base.getArtwork(id).get());
            signaler(id);
        }

        String titre(int id) throws Exception {
            return base.getArtwork(id).map(MapArt::getTitle).orElse(null);
        }

        byte[] pixels(int id) throws Exception {
            return base.getArtworkCompressedMap(id).map(CompressedMap::decompressMap).orElse(null);
        }
    }

    private static byte[] image(int couleur) {
        byte[] pixels = new byte[Map.Size.MAX.value];
        Arrays.fill(pixels, (byte) couleur);
        return pixels;
    }

    private static void attendre(String quoi, Callable<Boolean> condition) throws Exception {
        long fin = System.currentTimeMillis() + 15_000;
        while (!condition.call()) {
            assertTrue(System.currentTimeMillis() < fin, "Jamais arrive : " + quoi);
            Thread.sleep(20);
        }
    }

    @BeforeAll
    public static void preparer() throws Exception {
        Assumptions.assumeTrue(PORT != null, "PEINTURES_TEST_REDIS absent");
        new MockUtil().mockServer("1.14.4").mockArtMap();
    }

    @BeforeEach
    public void viderRedis() {
        try (Jedis jedis = new Jedis("localhost", Integer.parseInt(PORT))) {
            jedis.flushDB();
        }
    }

    @AfterEach
    public void arreter() {
        serveurs.forEach(Serveur::eteindre);
    }

    @Test
    public void unChangementPasseDansLesDeuxSens() throws Exception {
        Serveur spawn = new Serveur("spawn").allumer();
        Serveur ile = new Serveur("ile").allumer();

        spawn.creer(3000, "Chat", 5);
        attendre("creation", () -> "Chat".equals(ile.titre(3000)));
        assertArrayEquals(image(5), ile.pixels(3000));

        ile.renommer(3000, "Chien");
        attendre("renommage", () -> "Chien".equals(spawn.titre(3000)));

        ile.peindre(3000, 9);
        attendre("modification", () -> Arrays.equals(image(9), spawn.pixels(3000)));
        assertEquals("Chien", spawn.titre(3000));

        spawn.supprimer(3000);
        attendre("suppression", () -> ile.titre(3000) == null && ile.pixels(3000) == null);
    }

    @Test
    public void unChangementRecuNEstPasRepublie() throws Exception {
        Serveur spawn = new Serveur("spawn").allumer(Integer.parseInt(PORT), 1);
        Serveur ile = new Serveur("ile").allumer(Integer.parseInt(PORT), 1);
        spawn.creer(3000, "Chat", 5);
        spawn.renommer(3000, "Chien");
        attendre("arrivee", () -> "Chien".equals(ile.titre(3000)));
        Thread.sleep(2_500);
        assertTrue(spawn.recus.isEmpty(), "le spawn a recu son propre changement");
        assertTrue(ile.recus.size() <= 2, "echo : " + ile.recus.size());
        assertEquals("Chien", spawn.titre(3000));
    }

    @Test
    public void uneToileEnCoursSuitLeJoueur() throws Exception {
        Serveur spawn = new Serveur("spawn").allumer();
        Serveur ile = new Serveur("ile").allumer();
        spawn.peindre(3001, 7);
        attendre("toile", () -> ile.pixels(3001) != null);
        assertFalse(ile.base.getArtwork(3001).isPresent());
        ile.peindre(3001, 8);
        attendre("retour", () -> Arrays.equals(image(8), spawn.pixels(3001)));
    }

    @Test
    public void unServeurEteintRattrapeTout() throws Exception {
        Serveur spawn = new Serveur("spawn").allumer();
        Serveur ile = new Serveur("ile").allumer();
        spawn.creer(3000, "Garde", 1);
        spawn.creer(3001, "Supprime", 2);
        attendre("depart", () -> ile.titre(3000) != null && ile.titre(3001) != null);

        ile.eteindre();
        spawn.supprimer(3001);
        spawn.creer(3002, "Nouveau", 3);
        ile.renommer(3000, "Hors ligne");
        ile.allumer();

        attendre("rattrapage de l'ile", () -> ile.titre(3001) == null && "Nouveau".equals(ile.titre(3002)));
        attendre("envoi de l'ile", () -> "Hors ligne".equals(spawn.titre(3000)));
        assertFalse(spawn.base.getArtwork(3001).isPresent(), "une suppression ne doit pas revenir");
    }

    @Test
    public void unRedisVideEstRempliDepuisLesBases() throws Exception {
        Serveur spawn = new Serveur("spawn");
        Serveur ile = new Serveur("ile");
        // Meme historique des deux cotes, plus une oeuvre propre a chacun.
        for (int id = 1; id <= 60; id++) {
            spawn.base.saveArtwork(new MapArt(id, "Oeuvre" + id, UUID.randomUUID(), "P", "01-01-2026"),
                    CompressedMap.compress(id, image(id)));
        }
        ile.creer(100000, "Ile", 4);
        spawn.allumer(Integer.parseInt(PORT), 1);
        ile.allumer(Integer.parseInt(PORT), 1);
        attendre("echange initial", () -> ile.base.listMapArt().size() == 61 && spawn.base.listMapArt().size() == 61);

        viderRedis();
        attendre("Redis rempli a nouveau", () -> {
            try (Jedis jedis = new Jedis("localhost", Integer.parseInt(PORT))) {
                return jedis.hlen("peintures:v2:etats") == 61;
            }
        });
        assertEquals(61, spawn.base.listMapArt().size());
    }

    @Test
    public void unAbonnementCoupeSeRetablit() throws Exception {
        Serveur spawn = new Serveur("spawn").allumer();
        Serveur ile = new Serveur("ile").allumer();
        spawn.creer(3000, "Avant", 1);
        attendre("avant", () -> ile.titre(3000) != null);
        try (Jedis jedis = new Jedis("localhost", Integer.parseInt(PORT))) {
            jedis.sendCommand(redis.clients.jedis.Protocol.Command.CLIENT, "KILL", "TYPE", "pubsub");
        }
        spawn.creer(3001, "Pendant", 2);
        attendre("apres coupure", () -> "Pendant".equals(ile.titre(3001)));
    }

    @Test
    public void unMemeTitreDonneLeMemeResultatPartout() throws Exception {
        Serveur spawn = new Serveur("spawn");
        Serveur ile = new Serveur("ile");
        spawn.creer(3000, "Chat", 1);
        ile.creer(100000, "Chat", 2);
        spawn.allumer();
        ile.allumer();
        attendre("echange", () -> spawn.titre(100000) != null && ile.titre(3000) != null);
        for (Serveur serveur : serveurs) {
            assertEquals("Chat", serveur.titre(3000), serveur.nom);
            assertEquals("Chat (2)", serveur.titre(100000), serveur.nom);
        }
    }

    @Test
    public void unEtatIllisibleNeBloquePasLesAutres() throws Exception {
        try (Jedis jedis = new Jedis("localhost", Integer.parseInt(PORT))) {
            jedis.hset("peintures:v2:etats", "42", "{\"id\":42,\"type\":\"OEUVRE\"}");
            jedis.hset("peintures:v2:versions", "42", "99");
        }
        Serveur spawn = new Serveur("spawn").allumer();
        Serveur ile = new Serveur("ile").allumer();
        spawn.creer(3000, "Chat", 5);
        attendre("creation", () -> "Chat".equals(ile.titre(3000)));
    }

    @Test
    public void sansRedisLeJeuContinue() throws Exception {
        Serveur seul = new Serveur("seul").allumer(1, 30); // rien n'ecoute sur ce port
        long debut = System.currentTimeMillis();
        for (int i = 0; i < 20; i++) {
            seul.creer(4000 + i, "Seul" + i, i);
        }
        assertTrue(System.currentTimeMillis() - debut < 5_000, "le jeu a attendu Redis");
        assertEquals(20, seul.base.listMapArt().size());
        debut = System.currentTimeMillis();
        seul.eteindre();
        assertTrue(System.currentTimeMillis() - debut < 7_000, "arret trop long");
    }
}
