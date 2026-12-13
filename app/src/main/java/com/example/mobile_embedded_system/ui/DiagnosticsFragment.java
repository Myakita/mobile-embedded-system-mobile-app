package com.example.mobile_embedded_system.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.example.mobile_embedded_system.MainActivity;
import com.example.mobile_embedded_system.R;
import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.data.model.PacketDiagnosticsModel;
import com.example.mobile_embedded_system.security.CryptoErrorCode;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Фрагмент диагностики сетевого транспорта и статистики пакетов по ТЗ (§21, MVP §1.98–1.101).
 */
public class DiagnosticsFragment extends Fragment {

    private TelemetryViewModel viewModel;
    private long selectedUnitId;
    /** Бойцы, которых показывают кнопки выбора (до трёх первых из состава); остальные кнопки скрыты. */
    private final long[] unitIds = new long[3];
    private int unitCount;

    private TextView textMqttStatusBadge;
    private TextView textDiagBroker;
    private TextView textDiagLastReconnect;
    private TextView textDiagSubscription;

    private TextView textStatTotal;
    private TextView textStatTelemetry;
    private TextView textStatCommand;
    private TextView textStatDuplicates;
    private TextView textStatCryptoErrors;
    private TextView textDiagCryptoBreakdown;
    private TextView textStatMalformed;

    private TextView[] unitButtons;
    private TextView btnWipeAll;

    private TextView textDiagDeviceSerial;
    private TextView textDiagLastSeq;
    private TextView textDiagLastTimestamp;
    private TextView textDiagLastSeen;

    private TextView btnResetDiagCounters;

    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm:ss", Locale.US);

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_diagnostics, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewModel = new ViewModelProvider(requireActivity()).get(TelemetryViewModel.class);

        initViews(view);
        setupUnitButtons();
        observeDiagnosticsAndTelemetry();
    }

    private void initViews(View view) {
        textMqttStatusBadge = view.findViewById(R.id.textMqttStatusBadge);
        textDiagBroker = view.findViewById(R.id.textDiagBroker);
        textDiagLastReconnect = view.findViewById(R.id.textDiagLastReconnect);
        textDiagSubscription = view.findViewById(R.id.textDiagSubscription);

        textStatTotal = view.findViewById(R.id.textStatTotal);
        textStatTelemetry = view.findViewById(R.id.textStatTelemetry);
        textStatCommand = view.findViewById(R.id.textStatCommand);
        textStatDuplicates = view.findViewById(R.id.textStatDuplicates);
        textStatCryptoErrors = view.findViewById(R.id.textStatCryptoErrors);
        textDiagCryptoBreakdown = view.findViewById(R.id.textDiagCryptoBreakdown);
        textStatMalformed = view.findViewById(R.id.textStatMalformed);

        unitButtons = new TextView[] {
                view.findViewById(R.id.btnDiag1001),
                view.findViewById(R.id.btnDiag1002),
                view.findViewById(R.id.btnDiag1003)};
        btnWipeAll = view.findViewById(R.id.btnWipeAll);
        btnWipeAll.setOnClickListener(v -> confirmWipe());

        textDiagDeviceSerial = view.findViewById(R.id.textDiagDeviceSerial);
        textDiagLastSeq = view.findViewById(R.id.textDiagLastSeq);
        textDiagLastTimestamp = view.findViewById(R.id.textDiagLastTimestamp);
        textDiagLastSeen = view.findViewById(R.id.textDiagLastSeen);

        btnResetDiagCounters = view.findViewById(R.id.btnResetDiagCounters);
        btnResetDiagCounters.setOnClickListener(v -> {
            PacketDiagnosticsModel model = viewModel.getDiagnosticsModel();
            if (model != null) {
                model.resetCounters();
                updateDiagnosticsUI();
                Toast.makeText(requireContext(), "СЧЁТЧИКИ ПАКЕТОВ СБРОШЕНЫ", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void setupUnitButtons() {
        java.util.List<Long> squad = viewModel.getSquadUserIds();
        unitCount = Math.min(squad.size(), unitIds.length);
        for (int i = 0; i < unitButtons.length; i++) {
            if (i < unitCount) {
                final long userId = squad.get(i);
                unitIds[i] = userId;
                unitButtons[i].setText("[" + userId + "]");
                unitButtons[i].setVisibility(View.VISIBLE);
                unitButtons[i].setOnClickListener(v -> selectUnit(userId));
            } else {
                unitButtons[i].setVisibility(View.GONE);
            }
        }
        long preferred = viewModel.getSelectedUnitId();
        boolean listed = false;
        for (int i = 0; i < unitCount; i++) {
            listed |= unitIds[i] == preferred;
        }
        selectedUnitId = listed ? preferred : (unitCount > 0 ? unitIds[0] : viewModel.getSelfUserId());
        updateUnitButtonsUI();
    }

    /** «Стереть всё»: подтверждение, затем стирание и возврат к подключению. */
    private void confirmWipe() {
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.wipe_title)
                .setMessage(R.string.wipe_message)
                .setNegativeButton(R.string.wipe_cancel, null)
                .setPositiveButton(R.string.wipe_confirm, (dialog, which) -> {
                    btnWipeAll.setEnabled(false);
                    final android.content.Context app = requireContext().getApplicationContext();
                    final MainActivity host = (MainActivity) requireActivity();
                    viewModel.wipeAll(report -> {
                        String message = report.allOk()
                                ? app.getString(R.string.wipe_done)
                                : app.getString(R.string.wipe_partial, String.valueOf(report.failedSteps()));
                        Toast.makeText(app, message, Toast.LENGTH_LONG).show();
                        host.onWiped();
                    });
                })
                .show();
    }

    private void selectUnit(long userId) {
        this.selectedUnitId = userId;
        updateUnitButtonsUI();
        observeSelectedUnitTelemetry();
    }

    private void updateUnitButtonsUI() {
        int inkColor = resolveThemeColor(R.attr.appInk);
        int surfaceColor = resolveThemeColor(R.attr.appSurface);
        int bgColor = resolveThemeColor(R.attr.appBg);

        for (int i = 0; i < unitCount; i++) {
            applyButtonStyle(unitButtons[i], selectedUnitId == unitIds[i], inkColor, surfaceColor, bgColor, inkColor);
        }
    }

    private int resolveThemeColor(int attrResId) {
        return ThemeManager.color(requireContext(), attrResId);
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

    private void observeDiagnosticsAndTelemetry() {
        updateDiagnosticsUI();
        observeSelectedUnitTelemetry();

        viewModel.getConnectionState().observe(getViewLifecycleOwner(), state -> updateDiagnosticsUI());
    }

    private void observeSelectedUnitTelemetry() {
        viewModel.getLatestTelemetry(selectedUnitId).observe(getViewLifecycleOwner(), entity -> {
            if (entity != null) {
                updateUnitDiagnosticsUI(entity);
            } else {
                textDiagDeviceSerial.setText(R.string.diag_device_serial_empty);
                textDiagLastSeq.setText(R.string.diag_last_sequence_empty);
                textDiagLastTimestamp.setText(R.string.diag_last_timestamp_empty);
                textDiagLastSeen.setText(R.string.diag_last_seen_empty);
            }
        });
    }

    private void updateDiagnosticsUI() {
        PacketDiagnosticsModel model = viewModel.getDiagnosticsModel();
        if (model == null) return;

        textMqttStatusBadge.setText(UiText.connectionStateLabel(model.getConnectionState()));
        textDiagBroker.setText(String.format(Locale.US, "БРОКЕР: %s", model.getBrokerUrl()));
        textDiagLastReconnect.setText(String.format(Locale.US, "ПОСЛ. ПЕРЕПОДКЛЮЧЕНИЕ: %s",
                timeFormat.format(new Date(model.getLastReconnectTimestampMs()))));
        textDiagSubscription.setText(String.format(Locale.US, "ПОДПИСКА: %s", model.getActiveSubscriptionTopic()));

        textStatTotal.setText(String.valueOf(model.getTotalPacketsReceived()));
        textStatTelemetry.setText(String.valueOf(model.getTelemetryPacketsCount()));
        textStatCommand.setText(String.valueOf(model.getCommandPacketsCount()));
        textStatDuplicates.setText(String.valueOf(model.getDuplicatesDroppedCount()));
        textStatCryptoErrors.setText(String.valueOf(model.getDecryptionErrorsCount()));
        textDiagCryptoBreakdown.setText(getString(R.string.diag_crypto_breakdown,
                model.getCryptoErrorCount(CryptoErrorCode.UNKNOWN_KEY),
                model.getCryptoErrorCount(CryptoErrorCode.AUTHENTICATION_FAILED),
                model.getCryptoErrorCount(CryptoErrorCode.DECRYPTION_FAILED),
                model.getCryptoErrorCount(CryptoErrorCode.UNSUPPORTED_CRYPTO)));
        textStatMalformed.setText(String.valueOf(model.getMalformedPacketsCount()));
    }

    private void updateUnitDiagnosticsUI(TelemetryEntity entity) {
        textDiagDeviceSerial.setText(getString(R.string.diag_device_serial, entity.deviceSerial));
        textDiagLastSeq.setText(getString(R.string.diag_last_sequence, entity.sequence));
        textDiagLastTimestamp.setText(getString(R.string.diag_last_timestamp,
                timeFormat.format(new Date(entity.timestamp * 1000L)), entity.timestamp));
        textDiagLastSeen.setText(getString(R.string.diag_last_seen,
                timeFormat.format(new Date(entity.receivedAtMs))));
    }
}
