package me.Fupery.ArtMap.IO.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import me.Fupery.ArtMap.IO.CompressedMap;

/**
 * Version de chaque peinture de la base locale, et lecture ou ecriture d'un
 * etat complet.
 *
 * La version vit dans la meme base que les peintures : si on restaure une
 * ancienne copie de Art.db, ses versions reculent avec elle et le serveur
 * redemande tout ce qui lui manque. Une ligne reste apres une suppression, pour
 * que l'absence soit elle aussi datee et se propage.
 */
public final class SyncTable extends SQLiteTable {

    /** Version d'une peinture anterieure a la synchronisation, jamais modifiee depuis. */
    public static final long ORIGINE = 1L;

    SyncTable(SQLiteDatabase database) {
        super(database, "sync", "CREATE TABLE IF NOT EXISTS sync (" +
                "id      INTEGER NOT NULL PRIMARY KEY," +
                "version INTEGER NOT NULL" +
                ");");
    }

    /**
     * Date un changement local. A appeler apres l'ecriture de la peinture.
     */
    public void marquer(int id) throws SQLException {
        long maintenant = System.currentTimeMillis();
        enTransaction(connexion -> {
            // Toujours au-dessus de la version precedente, meme si l'horloge recule.
            Long precedente = version(connexion, id);
            ecrireVersion(connexion, id,
                    precedente == null ? maintenant : Math.max(maintenant, precedente + 1));
            return null;
        });
    }

    /**
     * Version de toutes les peintures connues. Une peinture presente dans la
     * base mais jamais synchronisee y figure avec la version 0.
     */
    public Map<Integer, Long> versions() throws SQLException {
        return enTransaction(connexion -> {
            Map<Integer, Long> versions = new HashMap<>();
            try (Statement requete = connexion.createStatement();
                    ResultSet lignes = requete.executeQuery(
                            "SELECT id, 0 AS version FROM maps UNION ALL SELECT id, version FROM sync;")) {
                while (lignes.next()) {
                    versions.merge(lignes.getInt("id"), lignes.getLong("version"), Math::max);
                }
            }
            return versions;
        });
    }

    /**
     * Donne la version {@link #ORIGINE} aux peintures qui n'en ont pas encore.
     */
    public void adopter(Collection<Integer> ids) throws SQLException {
        enTransaction(connexion -> {
            try (PreparedStatement requete = connexion
                    .prepareStatement("INSERT OR IGNORE INTO sync (id, version) VALUES(?,?);")) {
                for (int id : ids) {
                    requete.setInt(1, id);
                    requete.setLong(2, ORIGINE);
                    requete.addBatch();
                }
                requete.executeBatch();
            }
            return null;
        });
    }

    /**
     * Lit l'etat actuel d'une peinture, pret a etre publie.
     */
    public EtatOeuvre lire(int id) throws SQLException {
        return enTransaction(connexion -> {
            Long datee = version(connexion, id);
            long version = datee == null ? ORIGINE : datee;
            EtatOeuvre etat;
            try (PreparedStatement requete = connexion.prepareStatement("SELECT hash, map FROM maps WHERE id=?;")) {
                requete.setInt(1, id);
                try (ResultSet ligne = requete.executeQuery()) {
                    if (!ligne.next()) {
                        return EtatOeuvre.suppression(id, version);
                    }
                    etat = EtatOeuvre.toile(id, version, ligne.getInt("hash"), ligne.getBytes("map"));
                }
            }
            try (PreparedStatement requete = connexion
                    .prepareStatement("SELECT title, artist, date FROM artworks WHERE id=?;")) {
                requete.setInt(1, id);
                try (ResultSet ligne = requete.executeQuery()) {
                    if (ligne.next()) {
                        etat.signer(ligne.getString("title"), ligne.getString("artist"), ligne.getString("date"));
                    }
                }
            }
            return etat;
        });
    }

    /**
     * Applique des etats venus d'un autre serveur. Ceux qui sont plus anciens
     * que la base locale sont ignores, et rien n'est republie.
     *
     * @param etats    Les etats recus, deja verifies.
     * @param aEgalite Vrai pour qu'un etat de meme version l'emporte sur le local.
     * @return Les etats reellement appliques.
     */
    public List<EtatOeuvre> appliquer(Collection<EtatOeuvre> etats, boolean aEgalite) throws SQLException {
        return enTransaction(connexion -> {
            List<EtatOeuvre> retenus = new ArrayList<>();
            for (EtatOeuvre etat : etats) {
                Long locale = version(connexion, etat.getId());
                if (locale == null || etat.getVersion() > locale
                        || (aEgalite && etat.getVersion() == locale)) {
                    retenus.add(etat);
                }
            }
            // Les titres sont uniques : on libere d'abord tous ceux du lot, pour
            // qu'un titre passe d'une oeuvre a une autre sans faux conflit.
            for (EtatOeuvre etat : retenus) {
                modifier(connexion, "DELETE FROM artworks WHERE id=?;", etat.getId());
            }
            retenus.sort(Comparator.comparingInt(EtatOeuvre::getId));
            for (EtatOeuvre etat : retenus) {
                if (etat.getType() == EtatOeuvre.Type.SUPPRESSION) {
                    modifier(connexion, "DELETE FROM maps WHERE id=?;", etat.getId());
                } else {
                    modifier(connexion, "INSERT OR REPLACE INTO maps (id, hash, map) VALUES(?,?,?);",
                            etat.getId(), etat.getHash(), etat.getDonnees());
                }
                if (etat.getType() == EtatOeuvre.Type.OEUVRE) {
                    modifier(connexion, "INSERT INTO artworks (title, id, artist, date) VALUES(?,?,?,?);",
                            reserverTitre(connexion, etat), etat.getId(), etat.getArtiste(), etat.getDate());
                }
                ecrireVersion(connexion, etat.getId(), etat.getVersion());
            }
            return retenus;
        });
    }

    /**
     * Deux serveurs coupes l'un de l'autre peuvent donner le meme titre a deux
     * oeuvres. Le plus petit numero de carte garde alors le titre, l'autre
     * recoit un suffixe : la regle donne le meme resultat sur chaque serveur.
     */
    private String reserverTitre(Connection connexion, EtatOeuvre etat) throws SQLException {
        Integer occupant = numeroDuTitre(connexion, etat.getTitre());
        if (occupant == null) {
            return etat.getTitre();
        }
        String libre = titreLibre(connexion, etat.getTitre());
        if (occupant < etat.getId()) {
            return libre;
        }
        modifier(connexion, "UPDATE artworks SET title=? WHERE id=?;", libre, occupant);
        return etat.getTitre();
    }

    private String titreLibre(Connection connexion, String titre) throws SQLException {
        int numero = 2;
        while (numeroDuTitre(connexion, titre + " (" + numero + ")") != null) {
            numero++;
        }
        return titre + " (" + numero + ")";
    }

    private Integer numeroDuTitre(Connection connexion, String titre) throws SQLException {
        try (PreparedStatement requete = connexion.prepareStatement("SELECT id FROM artworks WHERE title=?;")) {
            requete.setString(1, titre);
            try (ResultSet ligne = requete.executeQuery()) {
                return ligne.next() ? ligne.getInt("id") : null;
            }
        }
    }

    /**
     * @return Les images de toutes les peintures, lues en une seule requete.
     */
    List<CompressedMap> images() throws SQLException {
        return enTransaction(connexion -> {
            List<CompressedMap> images = new ArrayList<>();
            try (Statement requete = connexion.createStatement();
                    ResultSet lignes = requete.executeQuery("SELECT id, hash, map FROM maps ORDER BY id;")) {
                while (lignes.next()) {
                    images.add(new CompressedMap(lignes.getInt("id"), lignes.getInt("hash"), lignes.getBytes("map")));
                }
            }
            return images;
        });
    }

    private Long version(Connection connexion, int id) throws SQLException {
        try (PreparedStatement requete = connexion.prepareStatement("SELECT version FROM sync WHERE id=?;")) {
            requete.setInt(1, id);
            try (ResultSet ligne = requete.executeQuery()) {
                return ligne.next() ? ligne.getLong("version") : null;
            }
        }
    }

    private void ecrireVersion(Connection connexion, int id, long version) throws SQLException {
        modifier(connexion, "INSERT OR REPLACE INTO sync (id, version) VALUES(?,?);", id, version);
    }

    private void modifier(Connection connexion, String sql, Object... valeurs) throws SQLException {
        try (PreparedStatement requete = connexion.prepareStatement(sql)) {
            for (int i = 0; i < valeurs.length; i++) {
                requete.setObject(i + 1, valeurs[i]);
            }
            requete.executeUpdate();
        }
    }

    private interface Travail<T> {
        T faire(Connection connexion) throws SQLException;
    }

    private <T> T enTransaction(Travail<T> travail) throws SQLException {
        manager.getLock().lock();
        try (Connection connexion = manager.getConnection()) {
            if (connexion == null) {
                throw new SQLException("Base de donnees des peintures inaccessible");
            }
            connexion.setAutoCommit(false);
            try {
                T resultat = travail.faire(connexion);
                connexion.commit();
                return resultat;
            } catch (SQLException | RuntimeException e) {
                connexion.rollback();
                throw e;
            }
        } finally {
            manager.getLock().unlock();
        }
    }
}
