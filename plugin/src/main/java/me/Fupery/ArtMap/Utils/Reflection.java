package me.Fupery.ArtMap.Utils;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.map.MapView;

public class Reflection {

    public static final String NMS;

    static {
        String version = Bukkit.getServer().getClass().getPackage().getName();
        NMS = version.replace("org.bukkit.craftbukkit", "net.minecraft.server");
    }

    public Object getField(Object obj, String fieldName)
            throws NoSuchFieldException, IllegalAccessException {
        Field field;
        try {
            field = obj.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
        } catch (NoSuchFieldException e) {
            throw new NoSuchFieldException(String.format("Field '%s' could not be found in '%s'. Fields found: {%s}",
                    fieldName, obj.getClass().getName(), Arrays.asList(obj.getClass().getDeclaredFields())));
        }
        return field.get(obj);
    }

    public Object getSuperField(Object obj, String fieldName) throws NoSuchFieldException, IllegalAccessException {
        Field field;
        try {
            field = obj.getClass().getSuperclass().getDeclaredField(fieldName);
            field.setAccessible(true);
        } catch (NoSuchFieldException e) {
            throw new NoSuchFieldException(String.format("Field '%s' could not be found in '%s'. Fields found: {%s}",
                    fieldName, obj.getClass().getName(), Arrays.asList(obj.getClass().getDeclaredFields())));
        }
        return field.get(obj);
    }

    public void setField(Object obj, String fieldName, Object value)
            throws NoSuchFieldException, IllegalAccessException {
        Field field;
        try {
            field = obj.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
        } catch (NoSuchFieldException e) {
            throw new NoSuchFieldException(String.format("Field '%s' could not be found in '%s'. Fields found: [%s]",
                    fieldName, obj.getClass().getName(), Arrays.asList(obj.getClass().getDeclaredFields())));
        }
        field.set(obj, value);
    }

    public Object invokeMethod(Object obj, String methodName)
            throws NoSuchMethodException, InvocationTargetException, IllegalAccessException {
        Method method;
        try {
            method = obj.getClass().getDeclaredMethod(methodName);
            method.setAccessible(true);
        } catch (NoSuchMethodException e) {
            throw new NoSuchMethodException(String.format("Method '%s' could not be found in '%s'. Methods found: [%s]",
                    methodName, obj.getClass().getName(), Arrays.asList(obj.getClass().getDeclaredMethods())));
        }
        return method.invoke(obj);
    }

    public Object invokeMethod(Object obj, String methodName, Object... parameters)
            throws NoSuchMethodException, InvocationTargetException, IllegalAccessException {
        Method method;
        Class<?>[] parameterTypes = new Class[parameters.length];
        for (int i = 0; i < parameters.length; i++) {
            parameterTypes[i] = parameters[i].getClass();
        }
        try {
            method = obj.getClass().getDeclaredMethod(methodName, parameterTypes);
            method.setAccessible(true);
        } catch (NoSuchMethodException e) {
            throw new NoSuchMethodException(String.format("Method '%s' could not be found in '%s'. Methods found: [%s]",
                    methodName, obj.getClass().getName(), Arrays.asList(obj.getClass().getDeclaredMethods())));
        }
        return method.invoke(obj, parameters);
    }

    public Object invokeStaticMethod(String className, String methodName, Object... params)
            throws Exception {
        Class<?> obj = Class.forName(NMS + "." + className);

        Class<?>[] paramTypes = new Class[params.length];
        for (int i = 0; i < params.length; i++) paramTypes[i] = params[i].getClass();

        Method method;
        try {
            method = obj.getDeclaredMethod(methodName, paramTypes);
            method.setAccessible(true);
        } catch (NoSuchMethodException e) {
            throw new Exception(String.format("Method '%s' could not be found in '%s'. Methods found: [%s]",
                    methodName, obj.getName(), Arrays.asList(obj.getMethods())), e);
        }
        return method.invoke(null, params);
    }

    public byte[] getMap(MapView mapView) {
        byte[] colors;

        try {
            Object worldMap = getField(mapView, "worldMap");
            try {
                colors = (byte[]) getField(worldMap, "colors");
            } catch (NoSuchFieldException e) {
                //Then we must be on 1.17
                colors = (byte[]) getField(worldMap, "g");
            }
        } catch (NoSuchFieldException | SecurityException
                | IllegalArgumentException | IllegalAccessException e) {
            colors = null;
        }
        if (colors == null) {
            return new byte[128 * 128];
        }
        return colors;
    }

    /**
     * Cree une carte vierge avec un numero choisi. Bukkit ne sait creer une carte
     * qu'avec le prochain numero libre, or une peinture doit porter le meme
     * numero sur tous les serveurs.
     *
     * @param monde Le monde des cartes.
     * @param id    Le numero voulu, qui ne doit pas deja exister.
     */
    public void creerCarte(World monde, int id) throws ReflectiveOperationException {
        Object niveau = monde.getClass().getMethod("getHandle").invoke(monde);
        ClassLoader serveur = niveau.getClass().getClassLoader();
        String paquet = "net.minecraft.world.level.saveddata.maps.";
        Class<?> classeDonnees = Class.forName(paquet + "MapItemSavedData", true, serveur);
        Class<?> classeNumero = Class.forName(paquet + "MapId", true, serveur);
        Method dimension = niveau.getClass().getMethod("dimension");
        Object donnees = classeDonnees.getMethod("createFresh", double.class, double.class, byte.class,
                boolean.class, boolean.class, dimension.getReturnType())
                .invoke(null, 0d, 0d, (byte) 4, false, false, dimension.invoke(niveau));
        niveau.getClass().getMethod("setMapData", classeNumero, classeDonnees)
                .invoke(niveau, classeNumero.getConstructor(int.class).newInstance(id), donnees);
    }

    public void setWorldMap(MapView mapView, byte[] colors) throws NoSuchFieldException, IllegalAccessException {
            mapView.setCenterX(-999999);
            mapView.setCenterZ(-999999);
            
            Object worldMap = getField(mapView, "worldMap");
            try {
                setField(worldMap, "colors", colors);
            } catch (NoSuchFieldException e) {
                //Then we must be on 1.17
                setField(worldMap, "g", colors);
            }

            mapView.setScale(MapView.Scale.FARTHEST);
            marquerAEnregistrer(worldMap);
    }

    /**
     * Sans cela le serveur ignore que la carte a change et ne l'ecrit pas sur
     * le disque : le dessin precedent reviendrait au redemarrage.
     */
    private void marquerAEnregistrer(Object worldMap) {
        try {
            worldMap.getClass().getMethod("setDirty").invoke(worldMap);
        } catch (ReflectiveOperationException e) {
            // Nom different sur les anciennes versions : la base des peintures
            // redessinera la carte a son prochain chargement.
        }
    }
}
