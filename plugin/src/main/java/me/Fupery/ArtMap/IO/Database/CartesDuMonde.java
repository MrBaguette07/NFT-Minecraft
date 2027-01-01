package me.Fupery.ArtMap.IO.Database;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.logging.Level;

import org.bukkit.scheduler.BukkitTask;

import me.Fupery.ArtMap.ArtMap;
import me.Fupery.ArtMap.IO.CompressedMap;
import me.Fupery.ArtMap.Painting.ArtSession;

/**
 * Accorde les cartes du monde avec la base des peintures.
 *
 * Une peinture faite sur un autre serveur arrive dans la base sans que sa carte
 * existe ici : elle resterait invisible. Cette classe cree les cartes absentes
 * et redessine celles qui ont change.
 *
 * Les images sont lues hors du thread principal, qui ne doit jamais attendre la
 * base. Il ne fait que dessiner, quelques cartes par tick.
 */
public final class CartesDuMonde implements Runnable {

    private static final int PAR_TICK = 20;

    /** Image lue en base, ou null si la peinture a ete supprimee. */
    private static final class Dessin {
        final int id;
        final CompressedMap image;

        Dessin(int id, CompressedMap image) {
            this.id = id;
            this.image = image;
        }
    }

    private final Database base;
    private final Queue<Dessin> prets = new ConcurrentLinkedQueue<>();
    /** Cartes demandees et pas encore dessinees. */
    private final Set<Integer> enAttente = ConcurrentHashMap.newKeySet();
    private final BukkitTask tache;
    private boolean creationImpossible = false;
    private int creees = 0;
    private int redessinees = 0;

    public CartesDuMonde(Database base) {
        this.base = base;
        this.tache = ArtMap.instance().getScheduler().SYNC.runTimer(this, 1, 1);
    }

    /**
     * Lit l'image d'une peinture et demande son dessin. A appeler hors du thread
     * principal.
     */
    public void demander(int id) {
        enAttente.add(id);
        try {
            prets.add(new Dessin(id, base.getArtworkCompressedMap(id).orElse(null)));
        } catch (SQLException e) {
            ArtMap.instance().getLogger().log(Level.SEVERE, "Impossible de lire la peinture " + id, e);
        }
    }

    /**
     * Demande la verification de toutes les peintures de la base.
     */
    public void demanderTout() {
        ArtMap.instance().getScheduler().ASYNC.run(() -> {
            try {
                for (CompressedMap image : base.getVersions().images()) {
                    enAttente.add(image.getId());
                    prets.add(new Dessin(image.getId(), image));
                }
            } catch (SQLException e) {
                ArtMap.instance().getLogger().log(Level.SEVERE, "Impossible de lire les peintures", e);
            }
        });
    }

    /**
     * Un joueur vient de modifier une peinture : si un dessin plus ancien
     * attendait son tour, on en demande un a jour derriere lui.
     */
    void changementLocal(int id) {
        if (enAttente.contains(id)) {
            ArtMap.instance().getScheduler().ASYNC.run(() -> demander(id));
        }
    }

    @Override
    public void run() {
        for (int i = 0; i < PAR_TICK; i++) {
            Dessin dessin = prets.poll();
            if (dessin == null) {
                break;
            }
            enAttente.remove(dessin.id);
            try {
                dessiner(dessin);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                ArtMap.instance().getLogger().log(Level.SEVERE, "Impossible de dessiner la carte " + dessin.id, e);
            }
        }
        if (creees + redessinees > 0 && prets.isEmpty()) {
            ArtMap.instance().getLogger()
                    .info("Cartes des peintures : " + creees + " creees, " + redessinees + " redessinees.");
            creees = 0;
            redessinees = 0;
        }
    }

    private void dessiner(Dessin dessin) throws ReflectiveOperationException {
        if (enCoursDePeinture(dessin.id)) {
            return;
        }
        Map carte = new Map(dessin.id);
        byte[] pixels = dessin.image == null ? new byte[Map.Size.MAX.value] : dessin.image.decompressMap();
        if (carte.exists()) {
            if (!Arrays.equals(carte.readData(), pixels)) {
                carte.setMap(pixels, true);
                redessinees++;
            }
        } else if (dessin.image != null && !creationImpossible) {
            try {
                ArtMap.instance().getReflection().creerCarte(Map.getWorld(), dessin.id);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                // Depend de la version du serveur : inutile d'echouer mille fois.
                creationImpossible = true;
                throw e;
            }
            new Map(dessin.id).setMap(pixels, false);
            creees++;
        }
    }

    /** La toile sous le pinceau d'un joueur fait foi, sa session l'enregistrera. */
    private boolean enCoursDePeinture(int id) {
        for (UUID peintre : ArtMap.instance().getArtistHandler().getArtists()) {
            ArtSession session = ArtMap.instance().getArtistHandler().getCurrentSession(peintre);
            if (session != null && session.getMapId() == id) {
                return true;
            }
        }
        return false;
    }

    public void arreter() {
        tache.cancel();
    }
}
