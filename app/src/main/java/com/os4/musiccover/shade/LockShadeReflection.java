package com.os4.musiccover.shade;

import com.os4.musiccover.Xp;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Host reflection helper for {@code com.os4.musiccover.shade}.
 *
 * <p>Assembles OEM package prefixes at runtime so R8 {@code -repackageclasses} string adaptation
 * cannot rewrite SystemUI/Keyguard class names, and caches {@link Field}s on {@link ClassValue}
 * compatible per-class lookup tables cleared on retirement.
 */
public final class LockShadeReflection {
    private static final String P_SYSUI = String.join(".", "com", "android", "systemui");
    private static final String P_KG = String.join(".", "com", "android", "keyguard");
    private static final String P_MIUI_SYSUI = String.join(".", "com", "miui", "systemui");
    private static final String P_ANDROID_VIEW = String.join(".", "android", "view");

    private static final ConcurrentHashMap<String, Class<?>> CLASS_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<String, Object>> FIELD_CACHE =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<String, Object>> ZERO_ARG_METHOD_CACHE =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<String, ConcurrentHashMap<Class<?>, Object>>> SINGLE_ARG_METHOD_CACHE =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<String, Object>> METHOD_CACHE =
            new ConcurrentHashMap<>();
    private static final Object MISSING_SENTINEL = new Object();

    private LockShadeReflection() {}

    public static Class<?> sysui(ClassLoader cl, String relativeName) {
        return find(cl, P_SYSUI + "." + relativeName);
    }

    public static Class<?> keyguard(ClassLoader cl, String relativeName) {
        return find(cl, P_KG + "." + relativeName);
    }

    public static Class<?> miuiSysui(ClassLoader cl, String relativeName) {
        return find(cl, P_MIUI_SYSUI + "." + relativeName);
    }

    public static Class<?> androidView(ClassLoader cl, String relativeName) {
        return find(cl, P_ANDROID_VIEW + "." + relativeName);
    }

    public static Class<?> androidView(String relativeName) {
        return find(LockShadeReflection.class.getClassLoader(), P_ANDROID_VIEW + "." + relativeName);
    }

    public static Class<?> find(ClassLoader cl, String fqcn) {
        if (cl == null || fqcn == null) return null;
        Class<?> hit = CLASS_CACHE.get(fqcn);
        if (hit != null && hit.getClassLoader() != null) return hit;
        try {
            Class<?> cls = Xp.findClass(fqcn, cl);
            CLASS_CACHE.put(fqcn, cls);
            return cls;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void clearCache() {
        CLASS_CACHE.clear();
        FIELD_CACHE.clear();
        ZERO_ARG_METHOD_CACHE.clear();
        SINGLE_ARG_METHOD_CACHE.clear();
        METHOD_CACHE.clear();
    }

    public static Object getObj(Object obj, String field) {
        if (obj == null) return null;
        try {
            Field f = findFieldRecursive(obj.getClass(), field);
            if (f != null) return f.get(obj);
            return Xp.getObjectField(obj, field);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean setObj(Object obj, String field, Object value) {
        if (obj == null) return false;
        try {
            Field f = findFieldRecursive(obj.getClass(), field);
            if (f != null) {
                f.set(obj, value);
                return true;
            }
            Xp.setObjectField(obj, field, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static Boolean getBool(Object obj, String field) {
        Object v = getObj(obj, field);
        return v instanceof Boolean ? (Boolean) v : null;
    }

    public static boolean getBoolOr(Object obj, String field, boolean fallback) {
        Boolean v = getBool(obj, field);
        return v != null ? v : fallback;
    }

    public static boolean setBool(Object obj, String field, boolean value) {
        if (obj == null) return false;
        try {
            Field f = findFieldRecursive(obj.getClass(), field);
            if (f != null) {
                f.setBoolean(obj, value);
                return true;
            }
            Xp.setBooleanField(obj, field, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static Integer getInt(Object obj, String field) {
        Object v = getObj(obj, field);
        return v instanceof Number ? ((Number) v).intValue() : null;
    }

    public static boolean setInt(Object obj, String field, int value) {
        if (obj == null) return false;
        try {
            Field f = findFieldRecursive(obj.getClass(), field);
            if (f == null) return false;
            f.setInt(obj, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static Float getFloat(Object obj, String field) {
        Object v = getObj(obj, field);
        return v instanceof Number ? ((Number) v).floatValue() : null;
    }

    public static boolean setFloat(Object obj, String field, float value) {
        if (obj == null) return false;
        try {
            Field f = findFieldRecursive(obj.getClass(), field);
            if (f == null) return false;
            f.setFloat(obj, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static Object getStaticObj(Class<?> cls, String field) {
        if (cls == null) return null;
        try {
            Field f = findFieldRecursive(cls, field);
            return f == null ? null : f.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Object callOrNull(Object obj, String method, Object... args) {
        if (obj == null || method == null) return null;
        try {
            if (args == null || args.length == 0) {
                Method m = findZeroArgMethod(obj.getClass(), method);
                return m == null ? null : m.invoke(obj);
            }
            if (args.length == 1 && args[0] != null) {
                Method m = findSingleArgMethod(obj.getClass(), method, args[0].getClass());
                return m == null ? null : m.invoke(obj, args[0]);
            }
            return Xp.callMethod(obj, method, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Field findField(Class<?> cls, String name) {
        return findFieldRecursive(cls, name);
    }

    public static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        if (cls == null || name == null) return null;
        if (params == null || params.length == 0) {
            return findZeroArgMethod(cls, name);
        }
        String key = buildMethodKey(name, params);
        ConcurrentHashMap<String, Object> classMethods = METHOD_CACHE.get(cls);
        if (classMethods != null) {
            Object cached = classMethods.get(key);
            if (cached != null) {
                return cached == MISSING_SENTINEL ? null : (Method) cached;
            }
        }
        Method found = resolveMethodUncached(cls, name, params);
        if (classMethods == null) {
            ConcurrentHashMap<String, Object> created = new ConcurrentHashMap<>();
            ConcurrentHashMap<String, Object> prev = METHOD_CACHE.putIfAbsent(cls, created);
            classMethods = prev != null ? prev : created;
        }
        classMethods.putIfAbsent(key, found != null ? found : MISSING_SENTINEL);
        return found;
    }

    public static Method findZeroArgMethod(Class<?> cls, String name) {
        if (cls == null || name == null) return null;
        ConcurrentHashMap<String, Object> classMethods = ZERO_ARG_METHOD_CACHE.get(cls);
        if (classMethods != null) {
            Object cached = classMethods.get(name);
            if (cached != null) {
                return cached == MISSING_SENTINEL ? null : (Method) cached;
            }
        }
        Method found = resolveMethodUncached(cls, name);
        if (classMethods == null) {
            ConcurrentHashMap<String, Object> created = new ConcurrentHashMap<>();
            ConcurrentHashMap<String, Object> prev = ZERO_ARG_METHOD_CACHE.putIfAbsent(cls, created);
            classMethods = prev != null ? prev : created;
        }
        classMethods.putIfAbsent(name, found != null ? found : MISSING_SENTINEL);
        return found;
    }

    private static Method findSingleArgMethod(Class<?> cls, String name, Class<?> argClass) {
        if (cls == null || name == null || argClass == null) return null;
        ConcurrentHashMap<String, ConcurrentHashMap<Class<?>, Object>> byName = SINGLE_ARG_METHOD_CACHE.get(cls);
        if (byName != null) {
            ConcurrentHashMap<Class<?>, Object> byArg = byName.get(name);
            if (byArg != null) {
                Object cached = byArg.get(argClass);
                if (cached != null) {
                    return cached == MISSING_SENTINEL ? null : (Method) cached;
                }
            }
        }
        Method found = resolveSingleArgMethodUncached(cls, name, argClass);
        if (byName == null) {
            ConcurrentHashMap<String, ConcurrentHashMap<Class<?>, Object>> created = new ConcurrentHashMap<>();
            ConcurrentHashMap<String, ConcurrentHashMap<Class<?>, Object>> prev =
                    SINGLE_ARG_METHOD_CACHE.putIfAbsent(cls, created);
            byName = prev != null ? prev : created;
        }
        ConcurrentHashMap<Class<?>, Object> byArg = byName.get(name);
        if (byArg == null) {
            ConcurrentHashMap<Class<?>, Object> created = new ConcurrentHashMap<>();
            ConcurrentHashMap<Class<?>, Object> prev = byName.putIfAbsent(name, created);
            byArg = prev != null ? prev : created;
        }
        byArg.putIfAbsent(argClass, found != null ? found : MISSING_SENTINEL);
        return found;
    }

    private static Method resolveMethodUncached(Class<?> cls, String name, Class<?>... params) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
            }
        }
        try {
            Method m = cls.getMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Method resolveSingleArgMethodUncached(Class<?> cls, String name, Class<?> argClass) {
        Method exact = resolveMethodUncached(cls, name, argClass);
        if (exact != null) return exact;
        Class<?> prim = primitiveTypeFor(argClass);
        if (prim != null) {
            Method unboxed = resolveMethodUncached(cls, name, prim);
            if (unboxed != null) return unboxed;
        }
        Method best = null;
        Class<?> bestParam = null;
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            Method[] methods;
            try {
                methods = c.getDeclaredMethods();
            } catch (Throwable ignored) {
                continue;
            }
            for (Method m : methods) {
                if (!name.equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 1) continue;
                Class<?> pt = p[0];
                if (!isSingleArgCompatible(pt, argClass, prim)) continue;
                if (best == null || (bestParam != null && !bestParam.isPrimitive() && !pt.isPrimitive()
                        && bestParam.isAssignableFrom(pt))) {
                    best = m;
                    bestParam = pt;
                }
            }
        }
        if (best == null) {
            try {
                for (Method m : cls.getMethods()) {
                    if (!name.equals(m.getName())) continue;
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length == 1 && isSingleArgCompatible(p[0], argClass, prim)) {
                        best = m;
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (best != null) {
            try {
                best.setAccessible(true);
            } catch (Throwable ignored) {
            }
        }
        return best;
    }

    private static boolean isSingleArgCompatible(Class<?> paramType, Class<?> argClass, Class<?> argPrim) {
        if (paramType.isAssignableFrom(argClass)) return true;
        if (argPrim == null || !paramType.isPrimitive()) return false;
        if (paramType == argPrim) return true;
        if (argPrim == byte.class) {
            return paramType == short.class || paramType == int.class
                    || paramType == long.class || paramType == float.class || paramType == double.class;
        }
        if (argPrim == short.class || argPrim == char.class) {
            return paramType == int.class || paramType == long.class
                    || paramType == float.class || paramType == double.class;
        }
        if (argPrim == int.class) {
            return paramType == long.class || paramType == float.class || paramType == double.class;
        }
        if (argPrim == long.class) {
            return paramType == float.class || paramType == double.class;
        }
        return argPrim == float.class && paramType == double.class;
    }

    private static Class<?> primitiveTypeFor(Class<?> boxed) {
        if (boxed == Boolean.class) return boolean.class;
        if (boxed == Integer.class) return int.class;
        if (boxed == Float.class) return float.class;
        if (boxed == Long.class) return long.class;
        if (boxed == Double.class) return double.class;
        if (boxed == Byte.class) return byte.class;
        if (boxed == Short.class) return short.class;
        if (boxed == Character.class) return char.class;
        return null;
    }

    private static String buildMethodKey(String name, Class<?>[] params) {
        StringBuilder sb = new StringBuilder(name.length() + params.length * 16 + 2);
        sb.append(name).append('(');
        for (int i = 0; i < params.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(params[i] != null ? params[i].getName() : "null");
        }
        sb.append(')');
        return sb.toString();
    }

    private static Field findFieldRecursive(Class<?> cls, String name) {
        if (cls == null || name == null) return null;
        ConcurrentHashMap<String, Object> classFields = FIELD_CACHE.get(cls);
        if (classFields != null) {
            Object cached = classFields.get(name);
            if (cached != null) {
                return cached == MISSING_SENTINEL ? null : (Field) cached;
            }
        }
        Field found = null;
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                found = f;
                break;
            } catch (Throwable ignored) {
            }
        }
        if (classFields == null) {
            ConcurrentHashMap<String, Object> created = new ConcurrentHashMap<>();
            ConcurrentHashMap<String, Object> prev = FIELD_CACHE.putIfAbsent(cls, created);
            classFields = prev != null ? prev : created;
        }
        classFields.putIfAbsent(name, found != null ? found : MISSING_SENTINEL);
        return found;
    }

    /** Copies any entries in a static map helper cleanly if needed. */
    public static <K, V> void snapshotMap(Map<K, V> out, Map<K, V> src) {
        if (out != null && src != null) out.putAll(src);
    }
}
