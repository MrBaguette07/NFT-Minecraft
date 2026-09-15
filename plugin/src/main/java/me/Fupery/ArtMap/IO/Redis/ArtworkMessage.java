package me.Fupery.ArtMap.IO.Redis;

import java.util.Base64;

import me.Fupery.ArtMap.IO.CompressedMap;
import me.Fupery.ArtMap.IO.MapArt;

/**
 * Message echange entre serveurs sur le canal Redis.
 *
 * Serialise en JSON par Gson. Les champs sont volontairement plats pour rester
 * lisibles depuis redis-cli.
 */
public class ArtworkMessage {

    public enum Type {
        /** Une oeuvre a ete sauvegardee ou modifiee. */
        SAUVEGARDE,
        /** Une oeuvre a ete supprimee. */
        SUPPRESSION,
        /** Une oeuvre a ete renommee. */
        RENOMMAGE
    }

    private String type;
    /** Serveur emetteur, pour ignorer nos propres messages. */
    private String serveur;
    private int id;
    private String titre;
    private String artiste;
    private String nomArtiste;
    private String date;
    /** Donnees de l'image compressees, encodees en Base64. Absent pour une suppression. */
    private String donnees;
    /** Ancien titre, uniquement pour un renommage. */
    private String ancienTitre;

    /** Constructeur requis par Gson. */
    public ArtworkMessage() {
    }

    private ArtworkMessage(Type type, String serveur, MapArt art) {
        this.type = type.name();
        this.serveur = serveur;
        this.id = art.getMapId();
        this.titre = art.getTitle();
        this.artiste = art.getArtist().toString();
        this.nomArtiste = art.getArtistName();
        this.date = art.getDate();
    }

    /**
     * Construit un message de sauvegarde, image comprise.
     *
     * @param serveur Identifiant du serveur emetteur.
     * @param art     L'oeuvre sauvegardee.
     * @param map     L'image compressee de l'oeuvre.
     */
    public static ArtworkMessage sauvegarde(String serveur, MapArt art, CompressedMap map) {
        ArtworkMessage message = new ArtworkMessage(Type.SAUVEGARDE, serveur, art);
        if (map != null) {
            message.donnees = Base64.getEncoder().encodeToString(map.getCompressedMap());
        }
        return message;
    }

    /**
     * Construit un message de suppression.
     *
     * @param serveur Identifiant du serveur emetteur.
     * @param art     L'oeuvre supprimee.
     */
    public static ArtworkMessage suppression(String serveur, MapArt art) {
        return new ArtworkMessage(Type.SUPPRESSION, serveur, art);
    }

    /**
     * Construit un message de renommage.
     *
     * @param serveur     Identifiant du serveur emetteur.
     * @param art         L'oeuvre, portant deja son nouveau titre.
     * @param ancienTitre Le titre precedent.
     */
    public static ArtworkMessage renommage(String serveur, MapArt art, String ancienTitre) {
        ArtworkMessage message = new ArtworkMessage(Type.RENOMMAGE, serveur, art);
        message.ancienTitre = ancienTitre;
        return message;
    }

    public Type getType() {
        return Type.valueOf(this.type);
    }

    public String getServeur() {
        return this.serveur;
    }

    public int getId() {
        return this.id;
    }

    public String getTitre() {
        return this.titre;
    }

    public String getArtiste() {
        return this.artiste;
    }

    public String getNomArtiste() {
        return this.nomArtiste;
    }

    public String getDate() {
        return this.date;
    }

    public String getAncienTitre() {
        return this.ancienTitre;
    }

    /**
     * @return L'image compressee, ou null si le message n'en transporte pas.
     */
    public byte[] getDonnees() {
        return (this.donnees == null) ? null : Base64.getDecoder().decode(this.donnees);
    }
}
