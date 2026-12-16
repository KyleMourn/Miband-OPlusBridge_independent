// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge;

import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import io.github.miam1ku.mibandoplusbridge.integration.PhoneWeatherSource;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWeatherEncoder;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import io.github.miam1ku.mibandoplusbridge.service.OpenMeteoClient;
import io.github.miam1ku.mibandoplusbridge.service.StandaloneWeatherCity;
import io.github.miam1ku.mibandoplusbridge.service.WeatherSync;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import io.github.miam1ku.mibandoplusbridge.ui.Copy;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiConsumer;

/** Sends an explicitly requested weather forecast through the shared live service. */
public final class WeatherActivity extends AppCompatActivity {
    private static final String DELIVERY_HINT = "发送后请在手环上核对城市、温度和预报。";
    private final OpenMeteoClient standalone = new OpenMeteoClient();
    private TextView phoneInstructions;
    private TextView status;
    private TextView delivery;
    private TextView standaloneStatus;
    private Button openWeather;
    private Button refresh;
    private Button chooseCity;
    private Button standaloneRefresh;
    private Button review;
    private BandWeatherEncoder.Sample ready;
    private OpenMeteoClient.City readyCity;
    private boolean phoneAvailable;
    private boolean running;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        BridgeScreen screen = BridgeScreen.attach(this, "天气推送", true);
        LinearLayout phoneSource = screen.section("手机内置天气");
        phoneInstructions = screen.caption(phoneSource, "1. 在 LSPosed 的桥接模块作用域中勾选一加天气（net.oneplus.weather）。"
                 + "\n2. 点「读取手机天气」，在当前页面等待一加天气后台联网刷新。"
                 + "\n3. 读到本次预报后会自动发送到手环。");
        openWeather = screen.outlined(phoneSource, "打开手机天气", this::openPhoneWeather);
        refresh = screen.filled(phoneSource, "读取手机天气", this::requestWeather);
        status = screen.bodyText(phoneSource, "点击读取本次天气并发送到手环。");

        LinearLayout external = screen.section("独立天气（Open-Meteo）");
        screen.caption(external, "天气由 Open-Meteo 提供，保持定位权限和 LSPosed 关闭也能使用。仅在手动搜索或发送时联网："
                 + "搜索时发送输入的城市名称，获取预报时发送所选城市的坐标。");
        standaloneStatus = screen.bodyText(external, standaloneCityText());
        chooseCity = screen.outlined(external, "搜索城市", this::chooseStandaloneCity);
        standaloneRefresh = screen.filled(external, "获取预报并发送", this::requestStandaloneWeather);

        LinearLayout band = screen.section("手环");
        long lastConfirmed = getSharedPreferences("weather-sync", 0).getLong("confirmedAtMs", 0);
        delivery = screen.bodyText(band, lastConfirmed > 0
                 ? "上次收到手环应答：" + time(lastConfirmed) + "\n" + DELIVERY_HINT : DELIVERY_HINT);
        review = screen.outlined(band, "核对手环城市", () -> submitWeather(true));
    }

    @Override protected void onResume() {
        super.onResume();
        phoneAvailable = PhoneWeatherSource.available(this);
        int phoneVisibility = phoneAvailable ? View.VISIBLE : View.GONE;
        phoneInstructions.setVisibility(phoneVisibility);
        openWeather.setVisibility(phoneVisibility);
        refresh.setVisibility(phoneVisibility);
        if (!phoneAvailable) {
            status.setText("当前可使用下方的独立天气。要读取一加天气，请先在手机上启用它。");
        } else if (!running && ready == null) {
            status.setText("点击读取本次天气并发送到手环。");
        }
        updateControls();
    }

    private void openPhoneWeather() {
        try {
            Intent launcher = getPackageManager().getLaunchIntentForPackage(PhoneWeatherSource.PACKAGE);
            if (launcher != null) {
                startActivity(launcher);
                status.setText("返回后请点「读取手机天气」。");
                return;
            }
        } catch (RuntimeException ignored) {
            // Some system builds expose the weather app only through the launcher or widget.
        }
        new MaterialAlertDialogBuilder(this).setTitle("打开手机天气")
                .setMessage("请从手机桌面或天气小组件打开一加天气并刷新，再回到桥接读取。")
                .setPositiveButton("知道了", null).show();
    }

    private void requestWeather() {
        if (running || !active() || !phoneAvailable) return;
        ready = null;
        readyCity = null;
        running = true;
        status.setText("正在后台刷新手机天气…");
        delivery.setText("等待读到本次预报后自动发送…");
        updateControls();
        try {
            PhoneWeatherSource.read(getApplicationContext(), true).whenComplete((reading, error) ->
                    runOnUiThread(() -> finishRead(reading, error)));
        } catch (RuntimeException error) {
            finishRead(null, error);
        }
    }

    private void finishRead(PhoneWeatherSource.Reading reading, Throwable error) {
        if (!active()) return;
        running = false;
        if (error != null || reading == null || reading.origin() != PhoneWeatherSource.Origin.PHONE_REFRESHED) {
            status.setText(Copy.weatherError(error == null ? "WEATHER_PHONE_REFRESH_FAILED" : failureCode(error)));
            delivery.setText("推送已取消，手环保留原天气。");
            updateControls();
            return;
        }
        ready = reading.sample();
        status.setText("城市：" + locationText(ready) + "\n当前温度：" + temperatureText(ready)
                + "\n天气发布时间：" + time(ready.publishedAtMs())
                + "\n逐日：" + ready.daily().size() + " 天，逐时：" + ready.hourly().size() + " 小时"
                + "\n一加天气已完成本次后台刷新；发布时间以天气源为准。");
        submitWeather(false);
    }

    private String standaloneCityText() {
        var city = StandaloneWeatherCity.readManual(this);
        return city == null ? "请先搜索并选择城市。" : "已选城市：" + city.label();
    }

    private void chooseStandaloneCity() {
        if (running || !active()) return;
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setHint("城市名称");
        new MaterialAlertDialogBuilder(this).setTitle("搜索 Open-Meteo 城市").setView(input)
                .setMessage("点击搜索后，将把输入的城市名称发给 Open-Meteo。")
                .setNegativeButton("取消", null).setPositiveButton("联网搜索", (dialog, which) -> {
                    if (running || !active()) return;
                    String query = input.getText().toString();
                    standaloneStatus.setText("正在搜索城市…");
                    runStandalone(() -> standalone.search(query), this::showStandaloneCities);
                }).show();
    }

    private void showStandaloneCities(List<OpenMeteoClient.City> cities, Throwable error) {
        if (error != null) {
            standaloneStatus.setText(standaloneCityText() + "\n" + standaloneError(error));
            return;
        }
        if (cities.isEmpty()) {
            standaloneStatus.setText(standaloneCityText() + "\n搜索结果为空，请换一个名称再试。");
            return;
        }
        standaloneStatus.setText(standaloneCityText());
        String[] labels = cities.stream().map(OpenMeteoClient.City::label).toArray(String[]::new);
        new MaterialAlertDialogBuilder(this).setTitle("请选择城市")
                .setItems(labels, (dialog, index) -> {
                    if (!StandaloneWeatherCity.write(this, cities.get(index))) {
                        standaloneStatus.setText("城市保存中断，请重试。");
                        return;
                    }
                    if (readyCity != null) {
                        ready = null;
                        readyCity = null;
                    }
                    standaloneStatus.setText(standaloneCityText());
                    updateControls();
                }).setNegativeButton("取消", null).show();
    }

    private void requestStandaloneWeather() {
        if (running || !active()) return;
        var chosen = StandaloneWeatherCity.readManual(this);
        if (chosen == null) return;
        ready = null;
        readyCity = null;
        standaloneStatus.setText("正在向 Open-Meteo 获取预报…");
        delivery.setText("等待读取本次预报…");
        runStandalone(() -> PhoneWeatherSource.validate(standalone.forecast(chosen), System.currentTimeMillis()),
                (sample, error) -> {
                    if (error != null || !chosen.equals(StandaloneWeatherCity.readManual(this))) {
                        standaloneStatus.setText(standaloneCityText() + "\n" + (error != null
                                ? standaloneError(error) : "所选城市已变化，请重新获取预报。"));
                        delivery.setText("推送已取消，手环保留原天气。");
                        return;
                    }
                    ready = sample;
                    readyCity = chosen;
                    standaloneStatus.setText("城市：" + chosen.label() + "\n当前温度：" + temperatureText(sample)
                            + "\n天气时间：" + time(sample.publishedAtMs()) + "\n来源：Open-Meteo");
                    submitWeather(false);
                });
    }

    private <T> void runStandalone(Callable<T> request, BiConsumer<T, Throwable> done) {
        running = true;
        updateControls();
        CompletableFuture.supplyAsync(() -> {
            try { return request.call(); }
            catch (Exception error) { throw new CompletionException(error); }
        }).whenComplete((value, error) -> runOnUiThread(() -> {
            if (!active()) return;
            running = false;
            done.accept(value, error);
            updateControls();
        }));
    }

    private static String standaloneError(Throwable error) {
        return switch (failureCode(error)) {
            case "WEATHER_CITY_QUERY_LENGTH" -> "请输入 2 至 80 个字符的城市名称。";
            case "WEATHER_FORECAST_STALE", "WEATHER_SOURCE_STALE" -> "Open-Meteo 预报已过期，请稍后重新获取。";
            default -> "获取 Open-Meteo 数据时中断，请检查网络后重试。";
        };
    }

    private void submitWeather(boolean inspect) {
        BandWeatherEncoder.Sample sample = ready;
        if (sample == null || running || !active()) return;
        running = true;
        updateControls();
        delivery.setText(inspect ? "正在读取手环城市…" : "正在自动发送天气并等待手环应答…");
        BandLiveService.requestWeather(this, sample, inspect, readyCity).whenComplete((ignored, error) -> runOnUiThread(() -> {
            if (!active()) return;
            running = false;
            delivery.setText(error == null
                    ? inspect ? reviewText(sample) : "手环已应答。" + DELIVERY_HINT
                    : (inspect ? "城市核对中断：" : "天气已读取，推送中断：") + deliveryError(error));
            updateControls();
        }));
    }

    private String deliveryError(Throwable error) {
        String code = failureCode(error);
        if (readyCity != null) {
            if ("WEATHER_PREVIEW_CHANGED".equals(code)) return "所选城市已变化，请重新获取预报。";
            if ("WEATHER_FORECAST_STALE".equals(code)) return standaloneError(error);
        }
        return Copy.weatherError(code);
    }

    private boolean active() { return !isFinishing() && !isDestroyed(); }

    private void updateControls() {
        openWeather.setEnabled(phoneAvailable && !running);
        refresh.setEnabled(phoneAvailable && !running);
        chooseCity.setEnabled(!running);
        standaloneRefresh.setEnabled(!running && StandaloneWeatherCity.readManual(this) != null);
        review.setEnabled(ready != null && !running);
    }

    public static String failureCode(Throwable error) {
        if (error == null) return "";
        while ((error instanceof java.util.concurrent.CompletionException
                || error instanceof java.util.concurrent.ExecutionException) && error.getCause() != null) error = error.getCause();
        if (error instanceof WeatherSync.Failure failure) return failure.code;
        String message = error.getMessage();
        return message != null && message.matches("[A-Z_]{1,80}") ? message : "WEATHER_UNAVAILABLE";
    }

    private static String time(long value) { return DateFormat.getDateTimeInstance().format(new Date(value)); }

    private static String locationText(BandWeatherEncoder.Sample sample) {
        return sample.cityName().equals(sample.locationName()) ? sample.cityName()
                : sample.cityName() + " / " + sample.locationName();
    }

    private static String temperatureText(BandWeatherEncoder.Sample sample) {
        return sample.temperature() + ("f".equals(sample.unit()) ? "℉" : "℃");
    }

    private String reviewText(BandWeatherEncoder.Sample sample) {
        var prefs = getSharedPreferences("weather-city-review", 0);
        var text = new StringBuilder(readyCity == null ? "手机天气：" : "Open-Meteo：")
                .append(locationText(sample)).append("\n编号：").append(sample.locationKey());
        int count = prefs.getInt("bandCount", 0);
        if (count == 0) return text.append("\n手环城市列表暂空。").toString();
        for (int i = 0; i < count; i++) {
            text.append("\n手环城市：").append(prefs.getString("bandName" + i, ""))
                    .append("\n编号：").append(prefs.getString("bandCode" + i, ""));
        }
        return text.toString();
    }

}
