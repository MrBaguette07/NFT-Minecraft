package me.Fupery.ArtMap.IO.Database;

import java.util.Base64;
import java.util.UUID;

/**
 * Etat complet d'une peinture a un instant donne, tel qu'il circule entre les
 * serveurs.
 *
 * On echange toujours l'etat entier, jamais une action ("renommer",
 * "supprimer") : appliquer deux fois le meme etat ne change rien, et un serveur
 * qui a rate dix changements n'a besoin que du dernier. Serialise en JSON par
 * Gson, avec des champs plats pour rester lisible depuis redis-cli.
 */
public final class EtatOeuvre {

    public enum Type {
        /** Une oeuvre signee, avec son titre. */
        OEUVRE,
        /** Une toile commencee mais pas encore enregistree. */
        TOILE,
        /** La peinture n'existe plus. */
        SUPPRESSION
    }

    private int id;
    /** Date du changement en millisecondes : la plus grande l'emporte. */
    private long version;
    /** Serveur sur lequel le changement a eu lieu. */
    private String serveur;
    private String type;
    private int hash;
    /** Image compressee, en Base64. Absente pour une suppression. */
    private String donnees;
    private String titre;
    private String artiste;
    private String date;

    /** Constructeur requis par Gson. */
    public EtatOeuvre() {
    }

    static EtatOeuvre suppression(int id, long version) {
        EtatOeuvre etat = new EtatOeuvre();
        etat.id = id;
        etat.version = version;
        etat.type = Type.SUPPRESSION.name();
        return etat;
    }

    static EtatOeuvre toile(int id, long version, int hash, byte[] donnees) {
        EtatOeuvre etat = new EtatOeuvre();
        etat.id = id;
        etat.version = version;
        etat.type = Type.TOILE.name();
        etat.hash = hash;
        etat.donnees = Base64.getEncoder().encodeToString(donnees);
        return etat;
    }

    EtatOeuvre signer(String titre, String artiste, String date) {
        this.type = Type.OEUVRE.name();
        this.titre = titre;
        this.artiste = artiste;
        this.date = date;
        return this;
    }

    public EtatOeuvre depuis(String serveur) {
        this.serveur = serveur;
        return this;
    }

    /**
     * Verifie qu'un etat recu est utilisable avant de toucher a la base.
     *
     * @throws IllegalArgumentException Si un champ manque ou est invalide.
     */
    public void verifier() {
        if (type == null) {
            throw new IllegalArgumentException("type absent");
        }
        Type lu = Type.valueOf(type);
        if (lu != Type.SUPPRESSION && (donnees == null || getDonnees().length == 0)) {
            throw new IllegalArgumentException("image absente");
        }
        if (lu == Type.OEUVRE) {
            if (titre == null || artiste == null || date == null) {
                throw new IllegalArgumentException("titre, artiste ou date absent");
            }
            UUID.fromString(artiste);
        }
    }

    public int getId() {
        return id;
    }

    public long getVersion() {
        return version;
    }

    public String getServeur() {
        return serveur;
    }

    public Type getType() {
        return Type.valueOf(type);
    }

    public int getHash() {
        return hash;
    }

    public byte[] getDonnees() {
        return donnees == null ? null : Base64.getDecoder().decode(donnees);
    }

    public String getTitre() {
        return titre;
    }

    public String getArtiste() {
        return artiste;
    }

    public String getDate() {
        return date;
    }
}
