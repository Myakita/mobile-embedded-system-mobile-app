package com.example.mobile_embedded_system.ui;
import com.example.mobile_embedded_system.R;

import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.LiveData;
import androidx.navigation.fragment.NavHostFragment;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PointF;
import android.graphics.Path;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;
import androidx.lifecycle.Observer;

import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import com.example.mobile_embedded_system.domain.DeviceStatusEvaluator;
import com.example.mobile_embedded_system.domain.PositionStatusEvaluator;

import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.domain.SquadAlertManager;
import com.example.mobile_embedded_system.domain.TacticalCentroidCalculator;
import com.example.mobile_embedded_system.domain.TacticalNavigationCalculator;
import com.example.mobile_embedded_system.domain.TacticalRangeRingGenerator;
import com.example.mobile_embedded_system.domain.TacticalStatusEvaluator;
import com.example.mobile_embedded_system.domain.TacticalViewPolicy;
import com.example.mobile_embedded_system.domain.TacticalWaypointManager;
import com.example.mobile_embedded_system.domain.Waypoint;
import com.example.mobile_embedded_system.transport.DirectConnectionManager;
import com.example.mobile_embedded_system.transport.DirectEndpoint;
import com.example.mobile_embedded_system.transport.StandBrokerConfig;
import com.example.mobile_embedded_system.ui.TelemetryViewModel;


import android.util.Log;
import android.widget.Toast;
import com.example.mobile_embedded_system.domain.GpxTrackSerializer;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

import org.maplibre.android.MapLibre;
import org.maplibre.android.annotations.Icon;
import org.maplibre.android.annotations.IconFactory;
import org.maplibre.android.annotations.Marker;
import org.maplibre.android.annotations.MarkerOptions;
import org.maplibre.android.annotations.Polyline;
import org.maplibre.android.annotations.PolylineOptions;
import org.maplibre.android.camera.CameraPosition;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.maps.MapView;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.OnMapReadyCallback;
import org.maplibre.android.maps.Style;
import org.maplibre.android.style.layers.BackgroundLayer;
import org.maplibre.android.style.layers.PropertyFactory;
import org.maplibre.android.style.layers.RasterLayer;
import org.maplibre.android.style.sources.RasterSource;
import org.maplibre.android.style.sources.TileSet;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Экран тактической обстановки с персональным целеуказанием и сохранением состояния (ТЗ §4.1, §6.7, §6.10).
 */
public class MapFragment extends Fragment implements OnMapReadyCallback {

    private static final int THEME_INSTRUMENT = ThemeManager.THEME_INSTRUMENT;
    private static final int THEME_DAY = ThemeManager.THEME_DAY;
    private static final int THEME_BLACKOUT = ThemeManager.THEME_BLACKOUT;

    private static final double[] RANGE_RING_RADII = {100.0, 250.0, 500.0};

    private MapView mapView;
    private MapLibreMap maplibreMap;
    private TelemetryViewModel viewModel;
    private SquadAlertManager alertManager;
    private TacticalWaypointManager waypointManager;

    private final Map<Long, Marker> waypointMarkers = new HashMap<>();
    private final Map<Long, Marker> tacticalMarkers = new HashMap<>();
    private final Map<Long, Polyline> tacticalTracks = new HashMap<>();
    private final Map<Long, TelemetryEntity> squadLatestData = new HashMap<>();
    private final List<Polyline> rangeRingPolylines = new ArrayList<>();
    private Marker centroidMarker = null;
    private Polyline dispersionPolyline = null;
    private boolean isExporting = false;
    /** Выбранный на карте боец; личность владельца это selfUserId из enrollment. */
    private long activeUserId;
    private long selfUserId;
    private Long currentAlertUserId = null;
    private static final String TAG = "MapFragment";
    // Подписки на LiveData бойцов текущей сети; снимаются точечно, не removeObservers(owner),
    // чтобы не отписать заодно наблюдателей состояния связи.
    private final List<Runnable> observerCleanups = new ArrayList<>();
    private String renderedNetworkId = null;
    private StandBrokerConfig standBroker = null;
    private boolean isTrackUp = false;

    private TextView btnMapOrientation;
    private TextView textCoords;
    private TextView textCallsign;
    private TextView textPulse;
    private TextView textTemperature;
    private TextView textPressure;
    private TextView textLinkStatus;
    private View viewStatusIndicator;
    private TextView textRangeBearing;

    private TextView btnExportSession;
    private View bannerEmergency;
    private TextView textEmergencyTitle;

    private ViewGroup containerUnitButtons;
    private final java.util.Set<Long> observedSquadUserIds = new java.util.HashSet<>();

    private int currentThemeMode;
    private TextView textGpsStatus;
    private TextView textBatteryStatus;

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateBatteryStatus(intent);
        }
    };

    private final Handler stalenessHandler = new Handler(Looper.getMainLooper());
    private boolean stalenessActive;
    private final Runnable stalenessRunnable = new Runnable() {
        @Override
        public void run() {
            if (!stalenessActive) return;
            checkPositionStaleness();
            if (stalenessActive) {
                stalenessHandler.postDelayed(this, 1000L);
            }
        }
    };

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        MapLibre.getInstance(requireContext());
        return inflater.inflate(R.layout.fragment_map, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        // Тема уже применена в MainActivity.onCreate (ThemeManager.applyBeforeCreate).
        currentThemeMode = ThemeManager.current(requireContext());

        super.onViewCreated(view, savedInstanceState);
        

        alertManager = new SquadAlertManager();
        viewModel = new ViewModelProvider(requireActivity()).get(TelemetryViewModel.class);
        waypointManager = viewModel.getWaypointManager();

        selfUserId = viewModel.getSelfUserId();
        activeUserId = viewModel.getSelectedUnitId();
        isTrackUp = viewModel.isTrackUp();

        initViews(view, savedInstanceState);
        setupThemeButtons();
        setupSquadButtons();
        updateThemeButtonsUI(currentThemeMode);
        updateSquadButtonsUI();

        viewModel.getConnectionState().observe(getViewLifecycleOwner(), state -> {
            if (textLinkStatus == null) return;
            switch (state) {
                case CONNECTING:
                    textLinkStatus.setText("СВЯЗЬ: ПОИСК СЕТИ...");
                    textLinkStatus.setTextColor(resolveThemeColor(R.attr.appStatusWarning));
                    break;
                case CONNECTED:
                    textLinkStatus.setText("СВЯЗЬ: ЭФИР (MQTT)");
                    textLinkStatus.setTextColor(resolveThemeColor(R.attr.appStatusOk));
                    break;
                case DIRECT_WIFI:
                    textLinkStatus.setText("СВЯЗЬ: ПРЯМОЕ WI-FI");
                    textLinkStatus.setTextColor(resolveThemeColor(R.attr.appStatusOk));
                    break;
                case DISCONNECTED:
                    textLinkStatus.setText("СВЯЗЬ: ОТКЛЮЧЕНО [TAP]");
                    textLinkStatus.setTextColor(resolveThemeColor(R.attr.appStatusCritical));
                    break;
                case MOCK_MODE:
                    textLinkStatus.setText("СВЯЗЬ: ИМИТАТОР [TAP]");
                    textLinkStatus.setTextColor(resolveThemeColor(R.attr.appInk2));
                    break;
            }
        });

        viewModel.getActiveNetworkId().observe(getViewLifecycleOwner(), netId -> {
            if (netId != null && !netId.equals(renderedNetworkId)) {
                // Смена сети (и первый показ): всё нарисованное принадлежит прежней сети.
                renderedNetworkId = netId;
                resetNetworkView();
            }
            refreshSquad();
        });

        viewModel.getLoadedHierarchy().observe(getViewLifecycleOwner(), loadedNetworkId -> {
            // Состав сети грузится из БД асинхронно: кнопки и подписки строим, когда он готов.
            if (loadedNetworkId != null && loadedNetworkId.equals(viewModel.getActiveNetworkId().getValue())) {
                refreshSquad();
            }
        });

        mapView.getMapAsync(this);
    }

    private void initViews(View view, Bundle savedInstanceState) {
        textCoords = requireView().findViewById(R.id.textCoords);
        textCallsign = requireView().findViewById(R.id.textCallsign);
        textPulse = requireView().findViewById(R.id.textPulse);
        textTemperature = requireView().findViewById(R.id.textTemperature);
        textPressure = requireView().findViewById(R.id.textPressure);
        textLinkStatus = requireView().findViewById(R.id.textLinkStatus);
        viewStatusIndicator = requireView().findViewById(R.id.viewStatusIndicator);
        textRangeBearing = requireView().findViewById(R.id.textRangeBearing);
        btnExportSession = requireView().findViewById(R.id.btnExportSession);
        btnExportSession.setOnClickListener(v -> exportActiveUnitSession());
        textGpsStatus = requireView().findViewById(R.id.textGpsStatus);
        textBatteryStatus = requireView().findViewById(R.id.textBatteryStatus);

        btnMapOrientation = requireView().findViewById(R.id.btnMapOrientation);
        btnMapOrientation.setOnClickListener(v -> toggleMapOrientation());
        updateMapOrientationUI();

        bannerEmergency = requireView().findViewById(R.id.bannerEmergency);
        textEmergencyTitle = requireView().findViewById(R.id.textEmergencyTitle);

        bannerEmergency.setOnClickListener(v -> {
            if (currentAlertUserId != null) {
                selectActiveUnit(currentAlertUserId);
            }
        });

        textLinkStatus.setOnClickListener(v -> {
            if (standBroker != null && standBroker.getDirectTelemetryPort() > 0
                    && (requireContext().getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                new AlertDialog.Builder(requireContext())
                        .setItems(new String[]{"Прямое Wi-Fi (стенд)", "MQTT (стенд)"}, (dialog, selected) -> {
                            if (selected == 0) {
                                viewModel.startStandDirectTelemetry(standBroker.getDirectTelemetryPort());
                            } else {
                                startMqtt();
                            }
                        }).show();
                return;
            }
            // Режим связи хранится во ViewModel и переживает пересоздание экрана. Действие выбирает
            // чистая функция от режима и реального состояния: после неудачного MQTT нажатие повторяет
            // MQTT, а не уводит в имитатор.
            LinkModePolicy.TapAction action = LinkModePolicy.onBadgeTap(
                    viewModel.getLinkMode().getValue(), viewModel.getConnectionState().getValue());
            if (action == LinkModePolicy.TapAction.START_MQTT) {
                showLinkChoiceDialog();
            } else {
                viewModel.startMockMode();
            }
        });
        // Из «ОТКЛЮЧЕНО» в имитатор: долгое нажатие на бейдж.
        textLinkStatus.setOnLongClickListener(v -> {
            viewModel.startMockMode();
            return true;
        });

        // Тестовый стенд: если рядом лежит конфигурация брокера, сразу включаем MQTT с ней; иначе имитатор.
        // Выбор делается один раз и здесь, а не в конструкторе ViewModel: до него имитатор писал бы данные
        // в записи реальных участников (Р-12).
        standBroker = loadStandBroker();
        if (viewModel.claimInitialLink()) {
            if (LinkModePolicy.initialLink(standBroker != null) == LinkModePolicy.TapAction.START_MQTT) {
                startMqtt();
            } else {
                viewModel.startMockMode();
            }
        }

        containerUnitButtons = requireView().findViewById(R.id.containerUnitButtons);

        View panelTelemetry = requireView().findViewById(R.id.panelTelemetry);
        panelTelemetry.setOnClickListener(v -> snapCameraToActiveUnit());
        panelTelemetry.setOnLongClickListener(v -> {
            if (!viewModel.canDispatchOrders()) {
                return false;
            }
            showTacticalCommandDialog(activeUserId);
            return true;
        });

        mapView = requireView().findViewById(R.id.mapView);
        mapView.onCreate(savedInstanceState);
    }

    private void startMqtt() {
        String clientId = "unit_terminal_" + System.currentTimeMillis();
        if (standBroker != null) {
            viewModel.startMqttMode(standBroker.getBrokerUrl(), clientId, standBroker.getSecurity());
        } else {
            // Публичного брокера нет: только брокер из подключения (ssl, свой CA).
            if (!viewModel.startEnrolledMqttMode(clientId) && isAdded()) {
                Toast.makeText(requireContext(), R.string.map_no_broker, Toast.LENGTH_LONG).show();
            }
        }
    }

    /** Выбор канала по нажатию на бейдж: эфир (MQTT) или прямое Wi-Fi к устройству. */
    private void showLinkChoiceDialog() {
        new AlertDialog.Builder(requireContext())
                .setItems(new String[]{"Эфир (MQTT)", "Прямое Wi-Fi (устройство)"}, (dialog, selected) -> {
                    if (selected == 0) {
                        startMqtt();
                    } else {
                        showDirectWifiDialog();
                    }
                }).show();
    }

    /** Адрес Edge-терминала для прямого Wi-Fi: host:port или host (порт по умолчанию). */
    private void showDirectWifiDialog() {
        EditText input = new EditText(requireContext());
        input.setSingleLine(true);
        input.setText(DirectConnectionManager.DEFAULT_EDGE_HOST + ":" + DirectConnectionManager.DEFAULT_EDGE_PORT);
        new AlertDialog.Builder(requireContext())
                .setView(input)
                .setPositiveButton("Подключить", (dialog, which) -> {
                    try {
                        DirectEndpoint endpoint = DirectEndpoint.parse(input.getText().toString());
                        viewModel.startDirectWifiMode(endpoint.getHost(), endpoint.getPort());
                    } catch (IllegalArgumentException e) {
                        Toast.makeText(requireContext(), e.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    /**
     * Брокер тестового стенда из каталога приложения; null на обычном устройстве. Если файлы
     * есть, но неверны, автозапуск MQTT не происходит: стенд не должен сам уйти на публичный брокер.
     */
    private StandBrokerConfig loadStandBroker() {
        File filesDir = requireContext().getExternalFilesDir(null);
        if (filesDir == null) {
            return null;
        }
        File dir = new File(filesDir, StandBrokerConfig.DIR_NAME);
        try {
            return StandBrokerConfig.load(dir);
        } catch (IOException | IllegalArgumentException e) {
            Log.e(TAG, "Конфигурация брокера стенда в " + dir + " неверна, MQTT не запускаем", e);
            return null;
        }
    }

    private void setupSquadButtons() {
        if (containerUnitButtons == null) return;
        containerUnitButtons.removeAllViews();

        List<Long> unitIds = viewModel.getSquadUserIds();
        int inkColor = resolveThemeColor(R.attr.appInk);
        int bgColor = resolveThemeColor(R.attr.appBg);

        for (int i = 0; i < unitIds.size(); i++) {
            long uid = unitIds.get(i);
            TextView btn = new TextView(requireContext());
            btn.setTextAppearance(requireContext(), R.style.Text_Label);
            btn.setText(viewModel.getCallsignForUser(uid));
            btn.setGravity(android.view.Gravity.CENTER);
            btn.setBackgroundColor(bgColor);
            btn.setTextColor(inkColor);
            btn.setPadding(dpToPx(8), 0, dpToPx(8), 0);
            btn.setTag(uid);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.MATCH_PARENT
            );
            lp.setMarginEnd(dpToPx(4));
            btn.setLayoutParams(lp);
            btn.setMinWidth(dpToPx(64));

            btn.setOnClickListener(v -> selectActiveUnit(uid));
            btn.setOnLongClickListener(v -> {
                showTacticalCommandDialog(uid);
                return true;
            });
            containerUnitButtons.addView(btn);
        }
    }

    private int dpToPx(int dp) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, getResources().getDisplayMetrics()
        );
    }

    private void toggleMapOrientation() {
        isTrackUp = !isTrackUp;
        viewModel.setTrackUp(isTrackUp);
        updateMapOrientationUI();
        snapCameraToActiveUnit();
    }

    private void updateMapOrientationUI() {
        if (btnMapOrientation == null) return;
        if (isTrackUp) {
            btnMapOrientation.setText("КУРС: СЛЕДИТЬ");
            btnMapOrientation.setTextColor(resolveThemeColor(R.attr.appStatusOk));
        } else {
            btnMapOrientation.setText("КУРС: СЕВЕР");
            btnMapOrientation.setTextColor(resolveThemeColor(R.attr.appInk));
        }
    }

    private void selectActiveUnit(long userId) {
        activeUserId = userId;
        viewModel.setSelectedUnitId(userId);
        updateSquadButtonsUI();

        TelemetryEntity entity = squadLatestData.get(activeUserId);
        if (entity != null) {
            updateDashboard(entity);
            snapCameraToActiveUnit();
        }
        updateNavigationLine();
    }

    private void snapCameraToActiveUnit() {
        TelemetryEntity entity = squadLatestData.get(activeUserId);
        if (maplibreMap != null && entity != null) {
            CameraPosition.Builder builder = new CameraPosition.Builder()
                    .target(new LatLng(entity.latitude, entity.longitude));

            if (isTrackUp) {
                builder.bearing(entity.headingDegrees);
            } else {
                builder.bearing(0.0);
            }

            maplibreMap.easeCamera(CameraUpdateFactory.newCameraPosition(builder.build()), 400);
        }
    }

    private void updateSquadButtonsUI() {
        if (containerUnitButtons == null) return;
        int inkColor = resolveThemeColor(R.attr.appInk);
        int surfaceColor = resolveThemeColor(R.attr.appSurface);
        int bgColor = resolveThemeColor(R.attr.appBg);

        for (int i = 0; i < containerUnitButtons.getChildCount(); i++) {
            View child = containerUnitButtons.getChildAt(i);
            if (child instanceof TextView && child.getTag() instanceof Long) {
                long uid = (Long) child.getTag();
                applyButtonStyle((TextView) child, activeUserId == uid, inkColor, surfaceColor, bgColor, inkColor);
            }
        }
    }

    private void setupThemeButtons() {
        requireView().findViewById(R.id.btnThemeDay).setOnClickListener(v -> switchTheme(THEME_DAY));
        requireView().findViewById(R.id.btnThemeInstrument).setOnClickListener(v -> switchTheme(THEME_INSTRUMENT));
        requireView().findViewById(R.id.btnThemeBlackout).setOnClickListener(v -> switchTheme(THEME_BLACKOUT));
    }

    private void updateThemeButtonsUI(int activeMode) {
        int inkColor = resolveThemeColor(R.attr.appInk);
        int surfaceColor = resolveThemeColor(R.attr.appSurface);
        int bgColor = resolveThemeColor(R.attr.appBg);

        applyButtonStyle(requireView().findViewById(R.id.btnThemeDay), activeMode == THEME_DAY, inkColor, surfaceColor, bgColor, inkColor);
        applyButtonStyle(requireView().findViewById(R.id.btnThemeInstrument), activeMode == THEME_INSTRUMENT, inkColor, surfaceColor, bgColor, inkColor);
        applyButtonStyle(requireView().findViewById(R.id.btnThemeBlackout), activeMode == THEME_BLACKOUT, inkColor, surfaceColor, bgColor, inkColor);
    }

    private void applyButtonStyle(TextView btn, boolean isActive, int activeBg, int activeText, int inactiveBg, int inactiveText) {
        if (isActive) {
            btn.setBackgroundColor(activeBg);
            btn.setTextColor(activeText);
        } else {
            btn.setBackgroundColor(inactiveBg);
            btn.setTextColor(inactiveText);
        }
    }

    private void switchTheme(int mode) {
        if (currentThemeMode == mode) {
            return;
        }
        if (maplibreMap != null) {
            CameraPosition pos = maplibreMap.getCameraPosition();
            viewModel.saveCameraState(
                    pos.target.getLatitude(),
                    pos.target.getLongitude(),
                    pos.zoom,
                    pos.bearing
            );
        }
        viewModel.setSelectedUnitId(activeUserId);
        viewModel.setTrackUp(isTrackUp);

        ThemeManager.select(requireActivity(), mode);
    }

    @Override
    public void onMapReady(@NonNull MapLibreMap map) {
        this.maplibreMap = map;

        // A restored MapView may still own annotations from the previous view.
        // Reset the SDK registry before rebuilding our marker and polyline maps.
        resetNetworkView();

        map.getUiSettings().setLogoEnabled(false);
        map.getUiSettings().setAttributionEnabled(false);

        map.setOnMarkerClickListener(marker -> {
            for (Map.Entry<Long, Marker> entry : tacticalMarkers.entrySet()) {
                if (entry.getValue().equals(marker)) {
                    long clickedUserId = entry.getKey();
                    if (clickedUserId == activeUserId) {
                        showTacticalCommandDialog(clickedUserId);
                    } else {
                        selectActiveUnit(clickedUserId);
                    }
                    return true;
                }
            }
            return false;
        });

        map.addOnMapLongClickListener(point -> {
            // Долгое нажатие по метке ориентира предлагает её удалить, а не ставит новую цель.
            Waypoint tapped = findTappedWaypoint(point);
            if (tapped != null) {
                showWaypointDeleteDialog(tapped);
                return true;
            }

            if (!viewModel.canDispatchOrders()) {
                return false; // роль бойца: приказы не отдаёт, цель на карте не ставится
            }
            Waypoint wp = waypointManager.addWaypoint(point.getLatitude(), point.getLongitude());

            // Метку и линию наведения рисуем только если приказ принят; итог приходит с потока отправки.
            final long targetUserId = activeUserId;
            OrderAuth.confirm(requireContext(), () -> viewModel.dispatchTargetCommand(targetUserId, wp, result -> {
                if (!isAdded()) {
                    waypointManager.removeWaypoint(wp.getId());
                    return;
                }
                if (!result.accepted) {
                    waypointManager.removeWaypoint(wp.getId());
                    Toast.makeText(requireContext(), "ПРИКАЗ НЕ ПРИНЯТ: " + result.reason, Toast.LENGTH_LONG).show();
                    return;
                }

                // Прежняя цель бойца и её метка снимаются при назначении новой.
                waypointManager.assignTargetToUnit(targetUserId, wp.getId());
                syncWaypointMarkers();
                updateNavigationLine();
                triggerTactileAlert();

                String text = result.sentOverAir
                        ? "ПРИКАЗ ОТПРАВЛЕН -> БОЕЦ [" + targetUserId + "]"
                        : "ПРИКАЗ ПРИНЯТ (ИМИТАТОР) -> БОЕЦ [" + targetUserId + "]";
                Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show();
            }), () -> waypointManager.removeWaypoint(wp.getId()));
            return true;
        });

        int mapBgColor = resolveThemeColor(R.attr.appBg);
        ThemeManager.RasterTint rasterTint = ThemeManager.rasterTintFor(currentThemeMode);

        Style.Builder offlineStyle = new Style.Builder()
                .withSource(new RasterSource("local-raster",
                        new TileSet("2.2.0", "asset://tiles/{z}/{x}/{y}.png"), 256))
                .withLayer(new BackgroundLayer("background-layer")
                        .withProperties(PropertyFactory.backgroundColor(mapBgColor)))
                .withLayer(new RasterLayer("raster-layer", "local-raster")
                        .withProperties(
                                PropertyFactory.rasterOpacity(rasterTint.opacity),
                                PropertyFactory.rasterBrightnessMax(rasterTint.brightnessMax),
                                PropertyFactory.rasterSaturation(rasterTint.saturation),
                                PropertyFactory.rasterContrast(rasterTint.contrast)));

        map.setStyle(offlineStyle, style -> {
            if (viewModel.hasSavedCamera()) {
                map.setCameraPosition(new CameraPosition.Builder()
                        .target(new LatLng(viewModel.getLastLat(), viewModel.getLastLon()))
                        .zoom(viewModel.getLastZoom())
                        .bearing(viewModel.getLastBearing())
                        .build());
            } else {
                LatLng initialPosition = new LatLng(55.753912, 37.620811);
                map.setCameraPosition(new CameraPosition.Builder()
                        .target(initialPosition)
                        .zoom(14.0)
                        .build());
            }

            syncWaypointMarkers();

            for (TelemetryEntity entity : squadLatestData.values()) {
                updateUnitMarker(entity);
            }

            observeSquadTelemetry();
        });
    }

    private void showTacticalCommandDialog(long userId) {
        String callsign = viewModel.getCallsignForUser(userId);
        String[] commands = {
            UiText.commandLabel("CHECK_IN"),
            UiText.commandLabel("HOLD"),
            UiText.commandLabel("RETURN")
        };
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle("ПРИКАЗ -> " + callsign)
            .setItems(commands, (dialog, which) -> {
                String cmdName;
                TelemetryViewModel.DispatchCallback done;
                switch (which) {
                    case 0:
                        cmdName = UiText.commandLabel("CHECK_IN");
                        done = result -> onOrderResult(result, cmdName, callsign);
                        final TelemetryViewModel.DispatchCallback cbCheckIn = done;
                        OrderAuth.confirm(requireContext(), () -> viewModel.dispatchCheckInCommand(userId, cbCheckIn));
                        break;
                    case 1:
                        cmdName = UiText.commandLabel("HOLD");
                        done = result -> onOrderResult(result, cmdName, callsign);
                        final TelemetryViewModel.DispatchCallback cbHold = done;
                        OrderAuth.confirm(requireContext(), () -> viewModel.dispatchHoldCommand(userId, cbHold));
                        break;
                    case 2:
                        cmdName = UiText.commandLabel("RETURN");
                        done = result -> onOrderResult(result, cmdName, callsign);
                        final TelemetryViewModel.DispatchCallback cbReturn = done;
                        OrderAuth.confirm(requireContext(), () -> viewModel.dispatchReturnCommand(userId, cbReturn));
                        break;
                    default:
                        return;
                }
            })
            .setNegativeButton("ОТМЕНА", null)
            .show();
    }

    private void onOrderResult(TelemetryViewModel.DispatchResult result, String cmdName, String callsign) {
        if (!isAdded()) {
            return;
        }
        if (result.accepted) {
            // HOLD и RETURN снимают прежний ориентир бойца (его убирает VM).
            syncWaypointMarkers();
            updateNavigationLine();
            Toast.makeText(requireContext(), "ПРИКАЗ ПРИНЯТ: " + cmdName + " -> " + callsign, Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(requireContext(), "ПРИКАЗ НЕ ПРИНЯТ: " + cmdName + " (" + result.reason + ")", Toast.LENGTH_LONG).show();
        }
    }

    private void updateNavigationLine() {
        TelemetryEntity activeEntity = squadLatestData.get(activeUserId);
        if (activeEntity == null) {
            textRangeBearing.setVisibility(View.GONE);
            return;
        }

        Waypoint assignedWp = waypointManager.getAssignedWaypointForUnit(activeUserId);
        if (assignedWp != null) {
            TacticalWaypointManager.NavInfo nav = waypointManager.calculateNav(
                    activeEntity.latitude, activeEntity.longitude, assignedWp
            );
            if (nav != null) {
                textRangeBearing.setVisibility(View.VISIBLE);
                if (TacticalNavigationCalculator.hasReachedTarget(nav.distanceMeters)) {
                    textRangeBearing.setText(String.format(
                            Locale.US,
                            "БОЕЦ [%d] -> ЦЕЛЬ [%s] ДОСТИГНУТА (ПЕЛЕНГ: %03d°)",
                            activeUserId,
                            assignedWp.getCallsign(),
                            Math.round(nav.bearingDegrees)
                    ));
                } else {
                    textRangeBearing.setText(String.format(
                            Locale.US,
                            "БОЕЦ [%d] -> ЦЕЛЬ [%s]: %d м  |  ПЕЛЕНГ: %03d°",
                            activeUserId,
                            assignedWp.getCallsign(),
                            Math.round(nav.distanceMeters),
                            Math.round(nav.bearingDegrees)
                    ));
                }
            }
        } else {
            if (activeUserId == selfUserId) {
                textRangeBearing.setVisibility(View.GONE);
            } else {
                TelemetryEntity commander = squadLatestData.get(selfUserId);
                if (commander != null) {
                    double dist = TacticalNavigationCalculator.calculateDistanceMeters(
                            commander.latitude, commander.longitude,
                            activeEntity.latitude, activeEntity.longitude
                    );
                    double bearing = TacticalNavigationCalculator.calculateBearingDegrees(
                            commander.latitude, commander.longitude,
                            activeEntity.latitude, activeEntity.longitude
                    );
                    textRangeBearing.setVisibility(View.VISIBLE);
                    textRangeBearing.setText(String.format(
                            Locale.US,
                            "ОТ КМД -> ДИСТ: %d м  |  ПЕЛЕНГ: %03d°",
                            Math.round(dist),
                            Math.round(bearing)
                    ));
                } else {
                    textRangeBearing.setVisibility(View.GONE);
                }
            }
        }
    }

    private void renderWaypointMarker(Waypoint wp, long targetUserId) {
        if (maplibreMap == null) return;

        LatLng position = new LatLng(wp.getLatitude(), wp.getLongitude());
        Bitmap bitmap = createWaypointBitmap();
        Icon icon = IconFactory.getInstance(requireContext()).fromBitmap(bitmap);

        Marker marker = maplibreMap.addMarker(new MarkerOptions()
                .position(position)
                .title(wp.getCallsign() + " -> БОЕЦ [" + targetUserId + "]")
                .snippet("ОРИЕНТИР / БОЕВОЕ УКАЗАНИЕ")
                .icon(icon));

        waypointMarkers.put(wp.getId(), marker);
    }

    private Bitmap createWaypointBitmap() {
        int sizePx = 56;
        Bitmap bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);

        int accentColor = resolveThemeColor(R.attr.appStatusWarning);
        int surfaceColor = resolveThemeColor(R.attr.appSurface);

        Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(surfaceColor);

        Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(3.5f);
        strokePaint.setColor(accentColor);

        Path diamond = new Path();
        diamond.moveTo(sizePx / 2f, 6f);
        diamond.lineTo(sizePx - 6f, sizePx / 2f);
        diamond.lineTo(sizePx / 2f, sizePx - 6f);
        diamond.lineTo(6f, sizePx / 2f);
        diamond.close();

        canvas.drawPath(diamond, fillPaint);
        canvas.drawPath(diamond, strokePaint);

        canvas.drawLine(sizePx / 2f, 14f, sizePx / 2f, sizePx - 14f, strokePaint);
        canvas.drawLine(14f, sizePx / 2f, sizePx - 14f, sizePx / 2f, strokePaint);

        return bitmap;
    }

    /** Кнопки бойцов и подписки по текущему составу сети (повторный вызов безопасен). */
    private void refreshSquad() {
        setupSquadButtons();
        ensureActiveUnitInSquad();
        updateSquadButtonsUI();
        if (maplibreMap != null) {
            observeSquadTelemetry();
        }
    }

    /** Выбранный боец другой сети не должен оставаться выбранным: берём первого из состава. */
    private void ensureActiveUnitInSquad() {
        List<Long> unitIds = viewModel.getSquadUserIds();
        if (!unitIds.isEmpty() && !unitIds.contains(activeUserId)) {
            activeUserId = unitIds.get(0);
            viewModel.setSelectedUnitId(activeUserId);
        }
    }

    private void observeSquadTelemetry() {
        long sinceSec = (System.currentTimeMillis() / 1000L) - TacticalViewPolicy.TRACK_WINDOW_SEC;
        for (long userId : viewModel.getSquadUserIds()) {
            if (!observedSquadUserIds.add(userId)) {
                continue;
            }

            LiveData<TelemetryEntity> latest = viewModel.getLatestTelemetry(userId);
            Observer<TelemetryEntity> latestObserver = entity -> onLatestTelemetry(userId, entity);
            latest.observe(getViewLifecycleOwner(), latestObserver);
            observerCleanups.add(() -> latest.removeObserver(latestObserver));

            LiveData<List<TelemetryEntity>> history = viewModel.getHistory(userId, sinceSec);
            Observer<List<TelemetryEntity>> historyObserver = items -> {
                if (maplibreMap == null) {
                    return;
                }
                updateUnitTrack(userId, items);
            };
            history.observe(getViewLifecycleOwner(), historyObserver);
            observerCleanups.add(() -> history.removeObserver(historyObserver));
        }
    }

    private void onLatestTelemetry(long userId, TelemetryEntity entity) {
        long nowMs = System.currentTimeMillis();
        // null значит «данных нет» (смена сети, пустая БД); слишком старый кадр тоже.
        if (entity == null || TacticalViewPolicy.isExpired(entity, nowMs)) {
            removeUnitFromView(userId);
            return;
        }
        if (maplibreMap == null) {
            return;
        }
        squadLatestData.put(entity.userId, entity);
        checkTargetReached(entity);
        handleSquadAlerts(entity);
        updateUnitMarker(entity);
        updateSquadCentroid();

        if (entity.userId == selfUserId) {
            updateRangeRings(entity.latitude, entity.longitude);
        }

        if (entity.userId == activeUserId) {
            updateDashboard(entity);
            updateNavigationLine();

            if (isTrackUp && maplibreMap != null) {
                CameraPosition newPos = new CameraPosition.Builder()
                        .target(new LatLng(entity.latitude, entity.longitude))
                        .bearing(entity.headingDegrees)
                        .zoom(maplibreMap.getCameraPosition().zoom)
                        .build();
                maplibreMap.easeCamera(CameraUpdateFactory.newCameraPosition(newPos), 400);
            }
        } else if (activeUserId != selfUserId && entity.userId == selfUserId) {
            if (waypointManager.getAssignedWaypointForUnit(activeUserId) == null) {
                updateNavigationLine();
            }
        }
    }

    /** Цель достигнута (единый порог): снимаем назначение, цель имитатора и метку. */
    private void checkTargetReached(TelemetryEntity entity) {
        Waypoint reached = waypointManager.pollReachedTarget(
                entity.userId, entity.latitude, entity.longitude, entity.receivedAtMs);
        if (reached == null) {
            return;
        }
        viewModel.clearUnitTarget(entity.userId);
        removeWaypointMarker(reached.getId());
        if (isAdded()) {
            Toast.makeText(requireContext(),
                    getCallsignByUserId(entity.userId) + " ДОСТИГ ЦЕЛИ " + reached.getCallsign(),
                    Toast.LENGTH_SHORT).show();
        }
    }

    /** Боец пропал (нет данных или молчит дольше порога): убираем маркер, трек, тревогу и пересчитываем центроид. */
    private void removeUnitFromView(long userId) {
        squadLatestData.remove(userId);
        if (maplibreMap != null) {
            Marker marker = tacticalMarkers.remove(userId);
            if (marker != null) {
                maplibreMap.removeMarker(marker);
            }
            Polyline track = tacticalTracks.remove(userId);
            if (track != null) {
                maplibreMap.removePolyline(track);
            }
            if (userId == selfUserId) {
                for (Polyline ring : rangeRingPolylines) {
                    maplibreMap.removePolyline(ring);
                }
                rangeRingPolylines.clear();
            }
            updateSquadCentroid();
        } else {
            tacticalMarkers.remove(userId);
            tacticalTracks.remove(userId);
        }
        alertManager.clearUnit(userId);
        if (!alertManager.hasActiveCriticalAlert() && bannerEmergency != null) {
            bannerEmergency.setVisibility(View.GONE);
            currentAlertUserId = null;
        }
        if (textRangeBearing != null) {
            updateNavigationLine();
        }
    }

    /**
     * Сбрасывает всё, что нарисовано и накоплено по прежней сети: аннотации карты, данные бойцов,
     * метки, треки, кольца, центроид, баннер тревоги и подписки. Вызывается при смене сети,
     * в onMapReady и в onDestroyView.
     */
    private void resetNetworkView() {
        for (Runnable cleanup : observerCleanups) {
            cleanup.run();
        }
        observerCleanups.clear();
        observedSquadUserIds.clear();

        if (maplibreMap != null) {
            maplibreMap.removeAnnotations();
        }
        squadLatestData.clear();
        tacticalMarkers.clear();
        tacticalTracks.clear();
        waypointMarkers.clear();
        rangeRingPolylines.clear();
        centroidMarker = null;
        dispersionPolyline = null;

        if (alertManager != null) {
            alertManager.reset();
        }
        currentAlertUserId = null;
        if (bannerEmergency != null) {
            bannerEmergency.setVisibility(View.GONE);
        }
        if (textRangeBearing != null) {
            textRangeBearing.setVisibility(View.GONE);
        }
        resetDashboard();
    }

    private void resetDashboard() {
        if (textCoords == null) return;
        textCoords.setText("--");
        textCallsign.setText("--");
        textPulse.setText("--");
        textTemperature.setText("--");
        textPressure.setText("--");
        updateGnssStatus(null);
    }

    private void removeWaypointMarker(long waypointId) {
        Marker marker = waypointMarkers.remove(waypointId);
        if (marker != null && maplibreMap != null) {
            maplibreMap.removeMarker(marker);
        }
    }

    /** Метки ориентиров всегда соответствуют TacticalWaypointManager: лишние убираем, недостающие рисуем. */
    private void syncWaypointMarkers() {
        if (maplibreMap == null) return;
        java.util.Set<Long> live = new java.util.HashSet<>();
        for (Waypoint wp : waypointManager.getWaypoints()) {
            live.add(wp.getId());
            if (!waypointMarkers.containsKey(wp.getId())) {
                Long assignedUnit = waypointManager.getUnitAssignedToWaypoint(wp.getId());
                renderWaypointMarker(wp, assignedUnit != null ? assignedUnit : 0L);
            }
        }
        for (Long id : new ArrayList<>(waypointMarkers.keySet())) {
            if (!live.contains(id)) {
                removeWaypointMarker(id);
            }
        }
    }

    /**
     * Метка ориентира под пальцем: сравниваем экранные расстояния в пикселях (радиус привязан к
     * иконке 56 px, см. {@link WaypointHitTest}), а не метры, которые на стандартном зуме давали
     * радиус в сотни метров и мешали поставить вторую цель рядом.
     */
    private Waypoint findTappedWaypoint(LatLng tap) {
        if (maplibreMap == null) return null;
        List<Waypoint> all = waypointManager.getWaypoints();
        if (all.isEmpty()) return null;
        PointF tapPx = maplibreMap.getProjection().toScreenLocation(tap);
        float[] xs = new float[all.size()];
        float[] ys = new float[all.size()];
        for (int i = 0; i < all.size(); i++) {
            PointF p = maplibreMap.getProjection().toScreenLocation(
                    new LatLng(all.get(i).getLatitude(), all.get(i).getLongitude()));
            xs[i] = p.x;
            ys[i] = p.y;
        }
        int hit = WaypointHitTest.nearestHit(tapPx.x, tapPx.y, xs, ys);
        return hit >= 0 ? all.get(hit) : null;
    }

    private void showWaypointDeleteDialog(Waypoint wp) {
        Long unit = waypointManager.getUnitAssignedToWaypoint(wp.getId());
        String message = unit != null
                ? "Цель бойца [" + unit + "] будет снята."
                : "Ориентир не закреплён за бойцом.";
        new AlertDialog.Builder(requireContext())
                .setTitle("УДАЛИТЬ ОРИЕНТИР " + wp.getCallsign() + "?")
                .setMessage(message)
                .setPositiveButton("УДАЛИТЬ", (dialog, which) -> deleteWaypoint(wp.getId()))
                .setNegativeButton("ОТМЕНА", null)
                .show();
    }

    private void deleteWaypoint(long waypointId) {
        Long unit = waypointManager.getUnitAssignedToWaypoint(waypointId);
        waypointManager.removeWaypoint(waypointId);
        if (unit != null) {
            viewModel.clearUnitTarget(unit);
        }
        syncWaypointMarkers();
        updateNavigationLine();
    }

    private void updateRangeRings(double centerLat, double centerLon) {
        if (maplibreMap == null) return;

        int ringColor = resolveThemeColor(R.attr.appHairline);

        if (rangeRingPolylines.isEmpty()) {
            for (double radius : RANGE_RING_RADII) {
                List<TacticalRangeRingGenerator.GeoPoint> geoPoints =
                        TacticalRangeRingGenerator.generateRingPoints(centerLat, centerLon, radius);

                List<LatLng> mapPoints = new ArrayList<>(geoPoints.size());
                for (TacticalRangeRingGenerator.GeoPoint gp : geoPoints) {
                    mapPoints.add(new LatLng(gp.latitude, gp.longitude));
                }

                Polyline polyline = maplibreMap.addPolyline(new PolylineOptions()
                        .addAll(mapPoints)
                        .color(ringColor)
                        .width(1.2f));

                rangeRingPolylines.add(polyline);
            }
        } else {
            for (int i = 0; i < RANGE_RING_RADII.length; i++) {
                double radius = RANGE_RING_RADII[i];
                List<TacticalRangeRingGenerator.GeoPoint> geoPoints =
                        TacticalRangeRingGenerator.generateRingPoints(centerLat, centerLon, radius);

                List<LatLng> mapPoints = new ArrayList<>(geoPoints.size());
                for (TacticalRangeRingGenerator.GeoPoint gp : geoPoints) {
                    mapPoints.add(new LatLng(gp.latitude, gp.longitude));
                }

                if (i < rangeRingPolylines.size()) {
                    rangeRingPolylines.get(i).setPoints(mapPoints);
                }
            }
        }
    }

    private void updateSquadCentroid() {
        if (maplibreMap == null) return;
        TacticalCentroidCalculator.CentroidResult result = TacticalCentroidCalculator.calculate(squadLatestData.values());
        if (result == null || result.unitCount < 2) {
            if (centroidMarker != null) {
                maplibreMap.removeMarker(centroidMarker);
                centroidMarker = null;
            }
            if (dispersionPolyline != null) {
                maplibreMap.removePolyline(dispersionPolyline);
                dispersionPolyline = null;
            }
            return;
        }

        LatLng centerLatLng = new LatLng(result.latitude, result.longitude);

        if (centroidMarker == null) {
            Bitmap bmp = createCentroidBitmap();
            Icon icon = IconFactory.getInstance(requireContext()).fromBitmap(bmp);
            centroidMarker = maplibreMap.addMarker(new MarkerOptions()
                    .position(centerLatLng)
                    .title("ЦЕНТРОИД ГРУППЫ")
                    .snippet(String.format(Locale.US, "Бойцов: %d, Радиус: %.0f м", result.unitCount, result.dispersionRadiusMeters))
                    .icon(icon));
        } else {
            centroidMarker.setPosition(centerLatLng);
            centroidMarker.setSnippet(String.format(Locale.US, "Бойцов: %d, Радиус: %.0f м", result.unitCount, result.dispersionRadiusMeters));
        }

        List<LatLng> circlePoints = new ArrayList<>(result.dispersionCirclePoints.size());
        for (TacticalRangeRingGenerator.GeoPoint gp : result.dispersionCirclePoints) {
            circlePoints.add(new LatLng(gp.latitude, gp.longitude));
        }

        int dispersionColor = resolveThemeColor(R.attr.appInk2);
        if (dispersionPolyline == null) {
            dispersionPolyline = maplibreMap.addPolyline(new PolylineOptions()
                    .addAll(circlePoints)
                    .color(dispersionColor)
                    .width(1.5f));
        } else {
            dispersionPolyline.setPoints(circlePoints);
            dispersionPolyline.setColor(dispersionColor);
        }
    }

    private Bitmap createCentroidBitmap() {
        int sizePx = 48;
        Bitmap bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);

        int inkColor = resolveThemeColor(R.attr.appInk);
        int surfaceColor = resolveThemeColor(R.attr.appSurface);

        Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setColor(surfaceColor);

        Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(3f);
        strokePaint.setColor(inkColor);

        Paint centerDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        centerDotPaint.setStyle(Paint.Style.FILL);
        centerDotPaint.setColor(inkColor);

        float center = sizePx / 2f;
        canvas.drawCircle(center, center, 18f, bgPaint);
        canvas.drawCircle(center, center, 18f, strokePaint);
        canvas.drawCircle(center, center, 10f, strokePaint);
        canvas.drawCircle(center, center, 4f, centerDotPaint);

        return bitmap;
    }

    private void handleSquadAlerts(TelemetryEntity entity) {
        SquadAlertManager.AlertInfo alert = alertManager.processTelemetry(entity);

        if (alert != null) {
            currentAlertUserId = alert.userId;
            bannerEmergency.setVisibility(View.VISIBLE);
            textEmergencyTitle.setText("ТРЕВОГА: " + viewModel.getCallsignForUser(alert.userId) + " • " + alert.reason.toUpperCase(Locale.ROOT));
            if (alert.isNewAlert) {
                triggerTactileAlert();
            }
        } else if (!alertManager.hasActiveCriticalAlert()) {
            bannerEmergency.setVisibility(View.GONE);
            currentAlertUserId = null;
        }
    }

    @SuppressLint("MissingPermission")
    private void triggerTactileAlert() {
        Vibrator vibrator = (Vibrator) requireContext().getSystemService(Context.VIBRATOR_SERVICE);
        if (vibrator != null && vibrator.hasVibrator()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(150, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vibrator.vibrate(150);
            }
        }
    }

    private void updateUnitMarker(TelemetryEntity entity) {
        if (entity == null) return;

        long nowSec = System.currentTimeMillis() / 1000L;
        PositionStatusEvaluator.PositionState posState = PositionStatusEvaluator.evaluate(entity, nowSec);

        // Устранение артефакта "Нулевого острова" (0°, 0°) и статуса UNKNOWN (AC-01 / ТЗ §6.10)
        boolean isZeroCoord = (Math.abs(entity.latitude) < 0.0001 && Math.abs(entity.longitude) < 0.0001);
        if (posState == PositionStatusEvaluator.PositionState.UNKNOWN || isZeroCoord) {
            Marker existing = tacticalMarkers.remove(entity.userId);
            if (existing != null && maplibreMap != null) {
                maplibreMap.removeMarker(existing);
            }
            return;
        }

        LatLng position = new LatLng(entity.latitude, entity.longitude);

        boolean isStale = (posState == PositionStatusEvaluator.PositionState.STALE);
        int statusColor = isStale ? resolveThemeColor(R.attr.appInk2) : resolveUnitStatusColor(entity);

        boolean isActive = (entity.userId == activeUserId);
        boolean isCritical = (!isStale && resolveUnitStatus(entity) == TacticalStatusEvaluator.Status.CRITICAL);

        Bitmap markerBitmap = createTacticalMarkerBitmap((float) entity.headingDegrees, statusColor, isActive, isCritical, isStale);
        Icon icon = IconFactory.getInstance(requireContext()).fromBitmap(markerBitmap);

        String callsign = getCallsignByUserId(entity.userId);
        String snippet = "ЧСС: " + UiText.formatPulse(entity.pulseBpm) + " | " + String.format(Locale.US, "%.2f", entity.temperatureCelsius) + " °C"
                + (isStale ? " [" + posState.getLabel() + "]" : "");

        Marker marker = tacticalMarkers.get(entity.userId);
        if (marker == null) {
            marker = maplibreMap.addMarker(new MarkerOptions()
                    .position(position)
                    .title(callsign)
                    .snippet(snippet)
                    .icon(icon));
            tacticalMarkers.put(entity.userId, marker);
        } else {
            marker.setPosition(position);
            marker.setIcon(icon);
            marker.setTitle(callsign);
            marker.setSnippet(snippet);
        }
    }

    private void updateUnitTrack(long userId, List<TelemetryEntity> history) {
        if (maplibreMap == null) return;

        // Скользящее окно считается от «сейчас» на каждом обновлении: запрос в БД привязан ко времени
        // подписки и сам по себе окно не сдвигает. Трек молчащего бойца не рисуем.
        long nowMs = System.currentTimeMillis();
        List<TelemetryEntity> window = TacticalViewPolicy.trimTrack(history, nowMs);
        if (window.isEmpty() || TacticalViewPolicy.isExpired(window.get(window.size() - 1), nowMs)) {
            Polyline existing = tacticalTracks.remove(userId);
            if (existing != null) {
                maplibreMap.removePolyline(existing);
            }
            return;
        }

        List<LatLng> points = new ArrayList<>(window.size());
        for (TelemetryEntity item : window) {
            points.add(new LatLng(item.latitude, item.longitude));
        }

        int trackColor = resolveThemeColor(R.attr.appHairline);
        Polyline polyline = tacticalTracks.get(userId);

        if (polyline == null) {
            polyline = maplibreMap.addPolyline(new PolylineOptions()
                    .addAll(points)
                    .color(trackColor)
                    .width(2.0f));
            tacticalTracks.put(userId, polyline);
        } else {
            polyline.setPoints(points);
        }
    }

    private void updateDashboard(TelemetryEntity entity) {
        textCoords.setText(String.format(Locale.US, "%.5f° N  %.5f° E", entity.latitude, entity.longitude));
        textCallsign.setText(getCallsignByUserId(entity.userId));
        textPulse.setText(UiText.formatPulse(entity.pulseBpm));
        textTemperature.setText(String.format(Locale.US, "%.2f °C", entity.temperatureCelsius));
        textPressure.setText(String.format(Locale.US, "%d/%d", entity.pressureSys, entity.pressureDia));
        updateGnssStatus(entity);

        int statusColor = resolveUnitStatusColor(entity);
        viewStatusIndicator.setBackgroundColor(statusColor);
    }

    private TacticalStatusEvaluator.Status resolveUnitStatus(TelemetryEntity entity) {
        return TacticalStatusEvaluator.evaluate(entity.pulseBpm, entity.temperatureCelsius);
    }

    private int resolveUnitStatusColor(TelemetryEntity entity) {
        TacticalStatusEvaluator.Status status = resolveUnitStatus(entity);
        int statusAttr;
        switch (status) {
            case CRITICAL:
                statusAttr = R.attr.appStatusCritical;
                break;
            case WARNING:
                statusAttr = R.attr.appStatusWarning;
                break;
            case OK:
            default:
                statusAttr = R.attr.appStatusOk;
                break;
        }
        return resolveThemeColor(statusAttr);
    }

    private String getCallsignByUserId(long userId) {
        return viewModel.getCallsignForUser(userId);
    }

    private Bitmap createTacticalMarkerBitmap(float headingDegrees, int arrowColor, boolean isActive, boolean isCritical, boolean isStale) {
        int sizePx = 64;
        Bitmap bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);

        int surfaceBg = resolveThemeColor(R.attr.appSurface);
        int strokeColor;
        if (isStale) {
            strokeColor = resolveThemeColor(R.attr.appHairline);
        } else if (isCritical) {
            strokeColor = resolveThemeColor(R.attr.appStatusCritical);
        } else if (isActive) {
            strokeColor = resolveThemeColor(R.attr.appInk);
        } else {
            strokeColor = resolveThemeColor(R.attr.appHairline);
        }

        Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setColor(surfaceBg);
        canvas.drawRect(4, 4, sizePx - 4, sizePx - 4, bgPaint);

        Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth((isActive || isCritical) ? 5f : 3f);
        strokePaint.setColor(strokeColor);
        canvas.drawRect(4, 4, sizePx - 4, sizePx - 4, strokePaint);

        canvas.save();
        canvas.rotate(headingDegrees, sizePx / 2.0f, sizePx / 2.0f);

        Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        arrowPaint.setStyle(Paint.Style.FILL);
        arrowPaint.setColor(arrowColor);
        if (isStale) {
            arrowPaint.setAlpha(90);
        }

        Path arrowPath = new Path();
        arrowPath.moveTo(sizePx / 2.0f, 12f);
        arrowPath.lineTo(sizePx - 16f, sizePx - 14f);
        arrowPath.lineTo(sizePx / 2.0f, sizePx - 22f);
        arrowPath.lineTo(16f, sizePx - 14f);
        arrowPath.close();

        canvas.drawPath(arrowPath, arrowPaint);
        canvas.restore();

        return bitmap;
    }

    private int resolveThemeColor(int attrResId) {
        return ThemeManager.color(requireContext(), attrResId);
    }

    @Override
    public void onStart() {
        super.onStart();
        mapView.onStart();
        Intent stickyBattery = requireContext().registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (stickyBattery != null) {
            updateBatteryStatus(stickyBattery);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        mapView.onResume();
        stalenessActive = true;
        stalenessHandler.removeCallbacks(stalenessRunnable);
        stalenessHandler.post(stalenessRunnable);
    }

    @Override
    public void onPause() {
        stalenessActive = false;
        stalenessHandler.removeCallbacks(stalenessRunnable);
        super.onPause();
        mapView.onPause();
    }

    @Override
    public void onStop() {
        super.onStop();
        mapView.onStop();
        try {
            requireContext().unregisterReceiver(batteryReceiver);
        } catch (IllegalArgumentException ignored) {
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (mapView != null) {
            mapView.onSaveInstanceState(outState);
        }
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        mapView.onLowMemory();
    }

    @Override
    public void onDestroyView() {
        stalenessActive = false;
        stalenessHandler.removeCallbacks(stalenessRunnable);
        resetNetworkView();
        maplibreMap = null;
        renderedNetworkId = null;
        super.onDestroyView();
        if (mapView != null) {
            mapView.onDestroy();
            mapView = null;
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
    }

    private void exportActiveUnitSession() {
        if (isExporting) {
            return;
        }
        isExporting = true;
        triggerTactileAlert();

        File baseDir = requireContext().getExternalFilesDir(null);
        viewModel.exportTrackSession(activeUserId, baseDir, TelemetryViewModel.ExportFormat.BOTH, new TelemetryViewModel.ExportCallback() {
            @Override
            public void onSuccess(String fileName, int count) {
                isExporting = false;
                if (isAdded()) {
                    Toast.makeText(requireContext(), "ЭКСПОРТ: " + fileName + " (" + count + " ТОЧЕК)", Toast.LENGTH_LONG).show();
                }
            }

            @Override
            public void onError(String error) {
                isExporting = false;
                if (isAdded()) {
                    Toast.makeText(requireContext(), error, Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    private void updateGnssStatus(TelemetryEntity entity) {
        if (textGpsStatus == null) return;
        if (entity == null) {
            textGpsStatus.setText("ГНСС: НЕТ СВЯЗИ");
            textGpsStatus.setTextColor(resolveThemeColor(R.attr.appStatusCritical));
            return;
        }

        long nowSec = System.currentTimeMillis() / 1000L;
        PositionStatusEvaluator.PositionState posState = PositionStatusEvaluator.evaluate(entity, nowSec);
        long ageSec = PositionStatusEvaluator.calculateAgeSeconds(entity, nowSec);
        DeviceStatusEvaluator.GnssState state = DeviceStatusEvaluator.evaluateGnss(entity.positionQuality);

        String fixLabel;
        int fixColor;
        switch (state) {
            case FIX_3D:
                fixLabel = "3D FIX";
                fixColor = resolveThemeColor(R.attr.appStatusOk);
                break;
            case FIX_2D:
                fixLabel = "2D FIX";
                fixColor = resolveThemeColor(R.attr.appStatusWarning);
                break;
            case NO_FIX:
            default:
                fixLabel = "NO FIX";
                fixColor = resolveThemeColor(R.attr.appStatusCritical);
                break;
        }

        if (posState == PositionStatusEvaluator.PositionState.STALE) {
            textGpsStatus.setText(String.format(Locale.US, "ГНСС: %s [УСТАРЕЛО %dс]", fixLabel, ageSec));
            textGpsStatus.setTextColor(resolveThemeColor(R.attr.appStatusWarning));
        } else if (posState == PositionStatusEvaluator.PositionState.UNKNOWN) {
            textGpsStatus.setText(String.format(Locale.US, "ГНСС: %s [НЕТ ДАННЫХ]", fixLabel));
            textGpsStatus.setTextColor(resolveThemeColor(R.attr.appStatusCritical));
        } else {
            textGpsStatus.setText(String.format(Locale.US, "ГНСС: %s", fixLabel));
            textGpsStatus.setTextColor(fixColor);
        }
    }

    private void updateBatteryStatus(Intent intent) {
        if (textBatteryStatus == null || intent == null) return;

        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);

        boolean isCharging = (status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL);

        int pct = (scale > 0) ? Math.round((level / (float) scale) * 100) : level;
        DeviceStatusEvaluator.BatteryState state = DeviceStatusEvaluator.evaluateBattery(pct);

        String text = "АКБ ТЕРМИНАЛА: " + pct + "%" + (isCharging ? " [СЕТЬ]" : "");
        textBatteryStatus.setText(text);

        if (isCharging) {
            textBatteryStatus.setTextColor(resolveThemeColor(R.attr.appStatusOk));
        } else {
            switch (state) {
                case CRITICAL:
                    textBatteryStatus.setTextColor(resolveThemeColor(R.attr.appStatusCritical));
                    break;
                case WARNING:
                    textBatteryStatus.setTextColor(resolveThemeColor(R.attr.appStatusWarning));
                    break;
                case NORMAL:
                default:
                    textBatteryStatus.setTextColor(resolveThemeColor(R.attr.appInk));
                    break;
            }
        }
    }

    private void checkPositionStaleness() {
        if (maplibreMap == null) return;

        // Боец, молчащий дольше порога, пропадает с карты, из squadLatestData и центроида.
        long nowMs = System.currentTimeMillis();
        List<Long> expired = new ArrayList<>();
        for (TelemetryEntity entity : squadLatestData.values()) {
            if (TacticalViewPolicy.isExpired(entity, nowMs)) {
                expired.add(entity.userId);
            }
        }
        for (Long userId : expired) {
            removeUnitFromView(userId);
        }

        syncWaypointMarkers();
        for (TelemetryEntity entity : squadLatestData.values()) {
            updateUnitMarker(entity);
        }
        TelemetryEntity active = squadLatestData.get(activeUserId);
        if (active != null) {
            updateGnssStatus(active);
        }
    }
}
