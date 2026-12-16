// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.data;

import java.util.List;
import java.util.Locale;
import org.json.JSONException;
import org.json.JSONObject;

/** Local commissioning of a Xiaomi wearable whose WearAuthV2 credentials were already provisioned. */
public final class FirstConnection {
    public static final List<String> MODELS = List.of("miwear.watch.o66", "miwear.watch.o66tc",
            "miwear.watch.o66nfc", "miwear.watch.o66gln", "miwear.watch.o66lj",
            "miwear.watch.m66", "miwear.watch.m66nfc", "lchz.watch.m66", "lchz.watch.m67",
            "miwear.watch.n66", "miwear.watch.n66cn", "miwear.watch.n66nfc", "miwear.watch.n66tc",
            "lchz.watch.n67", "miwear.watch.n67", "miwear.watch.p67", "miwear.watch.p67cn",
            "miwear.watch.q66", "miwear.watch.q66nfc", "miwear.watch.q66tc",
            "mijia.watch.n62", "mijia.watch.n62lte", "mijia.watch.o62", "mijia.watch.o62lte",
            "miwear.watch.o63", "lchz.watch.n65", "miwear.watch.o65");

    private FirstConnection() {}

    public static JSONObject candidate(String address, String model, String region, String key) throws JSONException {
        String mac = address == null ? "" : address.strip().toUpperCase(Locale.ROOT);
        if (!BindingShape.mac(mac) || "00:00:00:00:00:00".equals(mac)
                || "FF:FF:FF:FF:FF:FF".equals(mac)) throw new IllegalArgumentException("BINDING_ADDRESS");
        JSONObject profile = profile(model);
        String country = region == null ? "" : region.strip();
        if (!country.matches("[A-Za-z]{2}")) throw new IllegalArgumentException("BINDING_REGION");
        String token = key == null || key.length() > 128 ? "" : AuthToken.normalize(key);
        if (!AuthToken.hex32(token)) throw new IllegalArgumentException("TOKEN_ENCODING_UNSUPPORTED");
        JSONObject binding = new JSONObject().put("address", mac).put("model", model)
                .put("region", country.toUpperCase(Locale.ROOT)).put("token", token.toLowerCase(Locale.ROOT))
                .put("localFirstConnection", true);
        TransportObservation.applyToBinding(binding, profile);
        return binding;
    }

    /** Do not read/write the shared transport observation while testing an unsaved candidate. */
    static boolean usesLocalProfile(JSONObject binding) {
        return binding != null && binding.optBoolean("localFirstConnection")
                && MODELS.contains(binding.optString("model", ""));
    }

    public static JSONObject profile(String model) {
        if (model == null || !MODELS.contains(model)) throw new IllegalArgumentException("FIRST_MODEL_UNSUPPORTED");
        if (TransportObservation.versionProbeModel(model)) return TransportObservation.versionProbeProfile(model);
        return TransportObservation.knownProfile(model);
    }

    /** Bluetooth type only excludes incompatible transports; the advertised name is not proof of the model. */
    public static List<String> modelsForTransport(boolean classic, boolean le) {
        return MODELS.stream().filter(model -> "GATT".equals(profile(model).optString("transport")) ? le : classic)
                .collect(java.util.stream.Collectors.toList());
    }

    static boolean vacant(boolean hasBinding, boolean hasDeviceHistory) {
        return !hasBinding && !hasDeviceHistory;
    }

    /** Some firmware reports a hardware name rather than a Mi Fitness model ID. */
    public static void checkReportedModel(String selected, String reported) {
        String id = reported.strip().toLowerCase(Locale.ROOT);
        // Region-qualified IDs seen in imports are aliases of these specific base models only.
        if (id.contains(".watch.") && !canonicalModel(id).equals(canonicalModel(selected))) {
            throw new IllegalArgumentException("FIRST_MODEL_MISMATCH");
        }
    }

    private static String canonicalModel(String model) {
        return switch (model) {
            case "miwear.watch.n66cn" -> "miwear.watch.n66";
            case "miwear.watch.o66cn" -> "miwear.watch.o66";
            case "miwear.watch.p67cn" -> "miwear.watch.p67";
            case "miwear.watch.q66cn" -> "miwear.watch.q66";
            default -> model;
        };
    }
}
