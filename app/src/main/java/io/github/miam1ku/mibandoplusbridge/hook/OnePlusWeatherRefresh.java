// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.hook;

import java.lang.reflect.Proxy;
import java.util.function.Consumer;

/** Adapter for the observed OnePlus Weather service; unknown versions fail back to read-only. */
final class OnePlusWeatherRefresh {
    // The scene used by OnePlus Weather’s background MorningReminder refresh.
    private static final int BACKGROUND_SCENE = 11000;

    private OnePlusWeatherRefresh() {}

    static boolean request(ClassLoader loader, String locationKey, Consumer<Boolean> complete)
            throws ReflectiveOperationException {
        Class<?> privacy = loader.loadClass("com.oplus.weather.privacy.PrivacyStatement");
        if (!Boolean.TRUE.equals(privacy.getMethod("isPrivacyAgreed")
                .invoke(privacy.getField("INSTANCE").get(null)))) return false;

        Class<?> service = loader.loadClass("com.oplus.weather.service.service.WeatherInfoService");
        Class<?> function0 = loader.loadClass("kotlin.jvm.functions.Function0");
        Class<?> function1 = loader.loadClass("kotlin.jvm.functions.Function1");
        Object unit = loader.loadClass("kotlin.Unit").getField("INSTANCE").get(null);
        Object target = service.getConstructor().newInstance();
        service.getMethod("setAllowAllUpdateOnLanguageChanged", boolean.class).invoke(target, false);
        service.getMethod("updateWeatherInfo", String.class, boolean.class, boolean.class,
                boolean.class, boolean.class, boolean.class, function0, function1, int.class)
                .invoke(target, locationKey, false, true, false, false, false,
                        callback(function0, unit, () -> complete.accept(true)),
                        callback(function1, unit, () -> complete.accept(false)), BACKGROUND_SCENE);
        return true;
    }

    private static Object callback(Class<?> type, Object unit, Runnable callback) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            return switch (method.getName()) {
                case "invoke" -> { callback.run(); yield unit; }
                case "toString" -> "BridgeWeatherCallback";
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> throw new UnsupportedOperationException(method.getName());
            };
        });
    }
}
