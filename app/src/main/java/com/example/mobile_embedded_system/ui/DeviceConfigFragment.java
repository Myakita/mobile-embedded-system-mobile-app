package com.example.mobile_embedded_system.ui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;

import com.example.mobile_embedded_system.R;
import com.example.mobile_embedded_system.data.local.DeviceConfigEntity;
import com.example.mobile_embedded_system.data.model.ConfigSyncState;
import com.example.mobile_embedded_system.data.model.DeviceConfigModel;

import java.util.Locale;

/**
 * Фрагмент конфигурирования интерфейсов и периферии Edge-терминала по ТЗ (§4, §11, MVP §11.50–11.59).
 */
public class DeviceConfigFragment extends Fragment {

    private TelemetryViewModel viewModel;
    private final DeviceConfigModel currentConfig = new DeviceConfigModel();

    private View bannerConfigStatus;
    private TextView textConfigSyncStatus;

    private EditText editDeviceSerial;
    private EditText editUserId;

    private CheckBox checkTemp;
    private CheckBox checkPulse;
    private CheckBox checkPressure;
    private CheckBox checkGnss;
    private CheckBox checkImu;
    private EditText editPeriodSec;

    private CheckBox checkLoraEnable;
    private EditText editLoraFreq;
    private EditText editLoraSf;

    private CheckBox checkWifiEnable;
    private EditText editWifiSsid;

    private CheckBox checkLteEnable;
    private EditText editLteApn;

    private EditText editMqttBroker;
    private EditText editNetworkRoot;
    private EditText editHierarchyPath;

    private TextView btnApplyConfig;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_device_config, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewModel = new ViewModelProvider(requireActivity()).get(TelemetryViewModel.class);

        initViews(view);
        // Серийный номер выбранного в списке устройства задаём ДО подписки на сохранённую конфигурацию:
        // тогда наблюдатель грузит конфигурацию именно этого устройства, а bindDataToViews заполняет
        // поле без срабатывания dirtyWatcher (он вешается позже, в setupChangeListeners).
        Bundle args = getArguments();
        long argSerial = args != null ? args.getLong(DevicesListFragment.ARG_SERIAL, -1L) : -1L;
        if (argSerial >= 0L) {
            currentConfig.setDeviceSerial(argSerial);
        }
        observePersistedConfig();
        bindDataToViews();
        setupChangeListeners();
    }

    private LiveData<DeviceConfigEntity> observedConfig;
    private Observer<DeviceConfigEntity> configObserver;

    /** Подписка на сохранённую конфигурацию текущего серийного номера; при смене номера подписывается заново. */
    private void observePersistedConfig() {
        if (observedConfig != null) {
            observedConfig.removeObserver(configObserver);
        }
        configObserver = entity -> {
            if (entity != null) {
                DeviceConfigModel loaded = entity.toModel();
                if (currentConfig.getSyncState() == ConfigSyncState.CONFIGURATION_REQUIRED) {
                    // Пользователь правит поля: ответ устройства не должен их затирать. Берём только версии и
                    // ожидание (по ним считается следующее сохранение), статус остаётся «требует обновления».
                    copySyncBookkeeping(loaded, currentConfig);
                    return;
                }
                copyConfig(loaded, currentConfig);
                bindDataToViews();
            }
        };
        observedConfig = viewModel.getDeviceConfig(currentConfig.getDeviceSerial());
        observedConfig.observe(getViewLifecycleOwner(), configObserver);
    }

    private void copyConfig(DeviceConfigModel src, DeviceConfigModel dst) {
        dst.setDeviceSerial(src.getDeviceSerial());
        dst.setUserId(src.getUserId());
        dst.setDefaultDestinationId(src.getDefaultDestinationId());
        dst.setTempEnabled(src.isTempEnabled());
        dst.setPulseEnabled(src.isPulseEnabled());
        dst.setPressureEnabled(src.isPressureEnabled());
        dst.setGnssEnabled(src.isGnssEnabled());
        dst.setImuEnabled(src.isImuEnabled());
        dst.setTelemetryPeriodSec(src.getTelemetryPeriodSec());
        dst.setLoraEnabled(src.isLoraEnabled());
        dst.setLoraFrequencyMhz(src.getLoraFrequencyMhz());
        dst.setLoraSpreadingFactor(src.getLoraSpreadingFactor());
        dst.setLoraBandwidthKhz(src.getLoraBandwidthKhz());
        dst.setLoraTxPowerDbm(src.getLoraTxPowerDbm());
        dst.setWifiEnabled(src.isWifiEnabled());
        dst.setWifiSsid(src.getWifiSsid());
        dst.setWifiPassword(src.getWifiPassword());
        dst.setLteEnabled(src.isLteEnabled());
        dst.setLteApn(src.getLteApn());
        dst.setBrokerUrl(src.getBrokerUrl());
        dst.setNetworkRoot(src.getNetworkRoot());
        dst.setHierarchyPath(src.getHierarchyPath());
        dst.setSyncState(src.getSyncState());
        dst.setLastSyncTimestampMs(src.getLastSyncTimestampMs());
        copySyncBookkeeping(src, dst);
    }

    private void copySyncBookkeeping(DeviceConfigModel src, DeviceConfigModel dst) {
        dst.setConfigVersion(src.getConfigVersion());
        dst.setAppliedVersion(src.getAppliedVersion());
        dst.setPendingRequestId(src.getPendingRequestId());
        dst.setSyncError(src.getSyncError());
    }

    private void initViews(View view) {
        bannerConfigStatus = view.findViewById(R.id.bannerConfigStatus);
        textConfigSyncStatus = view.findViewById(R.id.textConfigSyncStatus);

        editDeviceSerial = view.findViewById(R.id.editDeviceSerial);
        editUserId = view.findViewById(R.id.editUserId);

        checkTemp = view.findViewById(R.id.checkTemp);
        checkPulse = view.findViewById(R.id.checkPulse);
        checkPressure = view.findViewById(R.id.checkPressure);
        checkGnss = view.findViewById(R.id.checkGnss);
        checkImu = view.findViewById(R.id.checkImu);
        editPeriodSec = view.findViewById(R.id.editPeriodSec);

        checkLoraEnable = view.findViewById(R.id.checkLoraEnable);
        editLoraFreq = view.findViewById(R.id.editLoraFreq);
        editLoraSf = view.findViewById(R.id.editLoraSf);

        checkWifiEnable = view.findViewById(R.id.checkWifiEnable);
        editWifiSsid = view.findViewById(R.id.editWifiSsid);

        checkLteEnable = view.findViewById(R.id.checkLteEnable);
        editLteApn = view.findViewById(R.id.editLteApn);

        editMqttBroker = view.findViewById(R.id.editMqttBroker);
        editNetworkRoot = view.findViewById(R.id.editNetworkRoot);
        editHierarchyPath = view.findViewById(R.id.editHierarchyPath);

        btnApplyConfig = view.findViewById(R.id.btnApplyConfig);
        setupHoldToConfirm();
    }

    private final Handler holdHandler = new Handler(Looper.getMainLooper());
    private boolean isHolding = false;
    private static final long HOLD_DURATION_MS = 1500L;

    @SuppressLint("ClickableViewAccessibility")
    private void setupHoldToConfirm() {
        btnApplyConfig.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    isHolding = true;
                    btnApplyConfig.setText("УДЕРЖИВАЙТЕ ДЛЯ ЗАПИСИ (1.5с)...");
                    btnApplyConfig.setBackgroundColor(ThemeManager.color(requireContext(), R.attr.appStatusWarning));
                    btnApplyConfig.setTextColor(ThemeManager.color(requireContext(), R.attr.appInk));
                    triggerTactileFeedback(80);

                    holdHandler.postDelayed(() -> {
                        if (isHolding) {
                            isHolding = false;
                            btnApplyConfig.setText("ЗАПИСЬ ВЫПОЛНЕНА");
                            btnApplyConfig.setBackgroundColor(ThemeManager.color(requireContext(), R.attr.appStatusOk));
                            btnApplyConfig.setTextColor(ThemeManager.color(requireContext(), R.attr.appInk));
                            triggerTactileFeedback(250);
                            applyAndTransmitConfig();
                            btnApplyConfig.postDelayed(this::resetApplyButtonState, 1500L);
                        }
                    }, HOLD_DURATION_MS);
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (isHolding) {
                        isHolding = false;
                        holdHandler.removeCallbacksAndMessages(null);
                        resetApplyButtonState();
                    }
                    return true;
            }
            return false;
        });
    }

    private void resetApplyButtonState() {
        if (btnApplyConfig == null || !isAdded()) return;
        btnApplyConfig.setText("ЗАПИСАТЬ КОНФИГУРАЦИЮ [УДЕРЖАНИЕ 1.5с]");
        TypedValue tvInk = new TypedValue();
        TypedValue tvSurface = new TypedValue();
        requireContext().getTheme().resolveAttribute(R.attr.appInk, tvInk, true);
        requireContext().getTheme().resolveAttribute(R.attr.appSurface, tvSurface, true);
        btnApplyConfig.setBackgroundColor(tvInk.data);
        btnApplyConfig.setTextColor(tvSurface.data);
    }

    @SuppressLint("MissingPermission")
    private void triggerTactileFeedback(long ms) {
        try {
            Vibrator vibrator = (Vibrator) requireContext().getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator != null && vibrator.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
                } else {
                    vibrator.vibrate(ms);
                }
            }
        } catch (Exception ignored) {}
    }

    /** true, пока поля заполняются из модели: программная подстановка текста не есть правка пользователя. */
    private boolean binding = false;

    private void bindDataToViews() {
        binding = true;
        try {
            fillViews();
        } finally {
            binding = false;
        }
        updateSyncStatusUI(currentConfig.getSyncState());
    }

    private void fillViews() {
        editDeviceSerial.setText(String.valueOf(currentConfig.getDeviceSerial()));
        editUserId.setText(String.valueOf(currentConfig.getUserId()));

        checkTemp.setChecked(currentConfig.isTempEnabled());
        checkPulse.setChecked(currentConfig.isPulseEnabled());
        checkPressure.setChecked(currentConfig.isPressureEnabled());
        checkGnss.setChecked(currentConfig.isGnssEnabled());
        checkImu.setChecked(currentConfig.isImuEnabled());
        editPeriodSec.setText(String.valueOf(currentConfig.getTelemetryPeriodSec()));

        checkLoraEnable.setChecked(currentConfig.isLoraEnabled());
        editLoraFreq.setText(String.valueOf(currentConfig.getLoraFrequencyMhz()));
        editLoraSf.setText(String.valueOf(currentConfig.getLoraSpreadingFactor()));

        checkWifiEnable.setChecked(currentConfig.isWifiEnabled());
        editWifiSsid.setText(currentConfig.getWifiSsid());

        checkLteEnable.setChecked(currentConfig.isLteEnabled());
        editLteApn.setText(currentConfig.getLteApn());

        editMqttBroker.setText(currentConfig.getBrokerUrl());
        editNetworkRoot.setText(currentConfig.getNetworkRoot());
        editHierarchyPath.setText(currentConfig.getHierarchyPath());
    }

    private void setupChangeListeners() {
        TextWatcher dirtyWatcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                markConfigDirty();
            }

            @Override
            public void afterTextChanged(Editable s) {}
        };

        editDeviceSerial.addTextChangedListener(dirtyWatcher);
        editUserId.addTextChangedListener(dirtyWatcher);
        editPeriodSec.addTextChangedListener(dirtyWatcher);
        editLoraFreq.addTextChangedListener(dirtyWatcher);
        editLoraSf.addTextChangedListener(dirtyWatcher);
        editWifiSsid.addTextChangedListener(dirtyWatcher);
        editLteApn.addTextChangedListener(dirtyWatcher);
        editMqttBroker.addTextChangedListener(dirtyWatcher);
        editNetworkRoot.addTextChangedListener(dirtyWatcher);
        editHierarchyPath.addTextChangedListener(dirtyWatcher);

        View.OnClickListener checkListener = v -> markConfigDirty();
        checkTemp.setOnClickListener(checkListener);
        checkPulse.setOnClickListener(checkListener);
        checkPressure.setOnClickListener(checkListener);
        checkGnss.setOnClickListener(checkListener);
        checkImu.setOnClickListener(checkListener);
        checkLoraEnable.setOnClickListener(checkListener);
        checkWifiEnable.setOnClickListener(checkListener);
        checkLteEnable.setOnClickListener(checkListener);
    }

    private void markConfigDirty() {
        if (binding) return;
        if (currentConfig.getSyncState() != ConfigSyncState.CONFIGURATION_REQUIRED) {
            currentConfig.setSyncState(ConfigSyncState.CONFIGURATION_REQUIRED);
            updateSyncStatusUI(ConfigSyncState.CONFIGURATION_REQUIRED);
        }
    }

    private void updateSyncStatusUI(ConfigSyncState state) {
        if (bannerConfigStatus == null || textConfigSyncStatus == null) return;

        StringBuilder status = new StringBuilder("СТАТУС КОНФИГУРАЦИИ: ")
                .append(state.getDescription().toUpperCase(Locale.getDefault()));
        if (state == ConfigSyncState.APPLIED && currentConfig.getAppliedVersion() > 0) {
            status.append(" (ВЕРСИЯ ").append(currentConfig.getAppliedVersion()).append(")");
        } else if (state == ConfigSyncState.PENDING && currentConfig.getConfigVersion() > 0) {
            status.append(" (ВЕРСИЯ ").append(currentConfig.getConfigVersion()).append(", УСТРОЙСТВО НЕ ПОДТВЕРДИЛО)");
        } else if (state == ConfigSyncState.ERROR && currentConfig.getSyncError() != null) {
            status.append(": ").append(currentConfig.getSyncError().toUpperCase(Locale.getDefault()));
        }
        textConfigSyncStatus.setText(status.toString());

        int bgAttr;
        switch (state) {
            case APPLIED:
                bgAttr = R.attr.appStatusOk;
                break;
            case PENDING:
            case CONFIGURATION_REQUIRED:
                bgAttr = R.attr.appStatusWarning;
                break;
            case ERROR:
            default:
                bgAttr = R.attr.appStatusCritical;
                break;
        }
        bannerConfigStatus.setBackgroundColor(ThemeManager.color(requireContext(), bgAttr));
    }

    private void applyAndTransmitConfig() {
        try {
            long typedSerial = Long.parseLong(editDeviceSerial.getText().toString().trim());
            boolean serialChanged = typedSerial != currentConfig.getDeviceSerial();
            currentConfig.setDeviceSerial(typedSerial);
            currentConfig.setUserId(Long.parseLong(editUserId.getText().toString().trim()));
            int periodSec = Integer.parseInt(editPeriodSec.getText().toString().trim());
            if (!DeviceConfigModel.isValidTelemetryPeriod(periodSec)) {
                throw new IllegalArgumentException("Период передачи телеметрии должен быть от "
                        + DeviceConfigModel.MIN_TELEMETRY_PERIOD_SEC + " до "
                        + DeviceConfigModel.MAX_TELEMETRY_PERIOD_SEC + " секунд (ТЗ §18.1)");
            }
            currentConfig.setTelemetryPeriodSec(periodSec);

            currentConfig.setTempEnabled(checkTemp.isChecked());
            currentConfig.setPulseEnabled(checkPulse.isChecked());
            currentConfig.setPressureEnabled(checkPressure.isChecked());
            currentConfig.setGnssEnabled(checkGnss.isChecked());
            currentConfig.setImuEnabled(checkImu.isChecked());

            currentConfig.setLoraEnabled(checkLoraEnable.isChecked());
            currentConfig.setLoraFrequencyMhz(Integer.parseInt(editLoraFreq.getText().toString().trim()));
            currentConfig.setLoraSpreadingFactor(Integer.parseInt(editLoraSf.getText().toString().trim()));

            currentConfig.setWifiEnabled(checkWifiEnable.isChecked());
            currentConfig.setWifiSsid(editWifiSsid.getText().toString().trim());

            currentConfig.setLteEnabled(checkLteEnable.isChecked());
            currentConfig.setLteApn(editLteApn.getText().toString().trim());

            currentConfig.setBrokerUrl(editMqttBroker.getText().toString().trim());
            currentConfig.setNetworkRoot(editNetworkRoot.getText().toString().trim());
            currentConfig.setHierarchyPath(editHierarchyPath.getText().toString().trim());

            String invalid = currentConfig.validationError();
            if (invalid != null) {
                throw new IllegalArgumentException(invalid);
            }

            // «Применено» после этого появится только по ответу устройства; до него статус — «ожидает применения»
            currentConfig.setSyncState(ConfigSyncState.PENDING);
            updateSyncStatusUI(ConfigSyncState.PENDING);
            viewModel.saveAndTransmitDeviceConfig(currentConfig, result -> {
                if (!isAdded()) return;
                if (result.saved && serialChanged) {
                    // Статус «Применено» приходит по записи этого устройства: после сохранения экран следует за введённым номером
                    observePersistedConfig();
                }
                if (!result.saved) {
                    currentConfig.setSyncState(ConfigSyncState.CONFIGURATION_REQUIRED);
                    updateSyncStatusUI(ConfigSyncState.CONFIGURATION_REQUIRED);
                }
                Toast.makeText(requireContext(), result.message, Toast.LENGTH_LONG).show();
            });

        } catch (Exception e) {
            // Ввод не принят и не сохранён: это не ответ устройства, поэтому не ERROR, а «требует обновления»
            currentConfig.setSyncState(ConfigSyncState.CONFIGURATION_REQUIRED);
            updateSyncStatusUI(ConfigSyncState.CONFIGURATION_REQUIRED);
            Toast.makeText(requireContext(), "ОШИБКА ВВОДА ПАРАМЕТРОВ: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }
}
