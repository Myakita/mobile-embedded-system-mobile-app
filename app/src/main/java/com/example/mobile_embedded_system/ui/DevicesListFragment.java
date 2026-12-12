package com.example.mobile_embedded_system.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.mobile_embedded_system.R;
import com.example.mobile_embedded_system.data.DeviceOpResult;
import com.example.mobile_embedded_system.data.DeviceSerial;
import com.example.mobile_embedded_system.data.local.DeviceEntity;
import com.example.mobile_embedded_system.domain.HierarchyNode;
import com.example.mobile_embedded_system.enroll.Permissions;
import com.example.mobile_embedded_system.ui.widget.HoldToConfirmButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;

/**
 * Вкладка «Устройства»: устройства активной сети, регистрация и переназначение бойцу.
 * Настройка датчиков/LoRa/Wi-Fi остаётся отдельным экраном (DevicesFragment, пункт «Настройка»).
 */
public class DevicesListFragment extends Fragment {

    /** Ключ аргумента навигации к экрану настройки: серийный номер устройства (-1: не задан). */
    public static final String ARG_SERIAL = "serial";

    private TelemetryViewModel viewModel;
    private DevicesAdapter adapter;
    private TextView textCount;
    private TextView textEmpty;
    private RecyclerView recycler;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_devices, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewModel = new ViewModelProvider(requireActivity()).get(TelemetryViewModel.class);

        textCount = view.findViewById(R.id.textDevicesCount);
        textEmpty = view.findViewById(R.id.textDevicesEmpty);
        recycler = view.findViewById(R.id.recyclerDevices);

        adapter = new DevicesAdapter(viewModel::getSubjectLabel, new DevicesAdapter.Listener() {
            @Override
            public void onConfigure(DeviceEntity device) {
                openSensorConfig(device.serial);
            }

            @Override
            public void onReassign(DeviceEntity device) {
                if (viewModel.canManageDevices()) {
                    showReassignDialog(device);
                }
            }
        });
        recycler.setLayoutManager(new LinearLayoutManager(requireContext()));
        recycler.setAdapter(adapter);

        boolean canManage = viewModel.canManageDevices();
        adapter.setReassignEnabled(canManage);
        View btnRegister = view.findViewById(R.id.btnRegisterDevice);
        btnRegister.setVisibility(canManage ? View.VISIBLE : View.GONE);
        view.findViewById(R.id.textDevicesHint).setVisibility(canManage ? View.VISIBLE : View.GONE);
        btnRegister.setOnClickListener(v -> showRegisterDialog());
        view.findViewById(R.id.btnSensorConfig).setOnClickListener(v -> openSensorConfig(-1L));

        // Выпуск кодов и журнал приказов: только командиру (права проверяет и слой ViewModel).
        View rowTools = view.findViewById(R.id.rowCommanderTools);
        boolean commander = viewModel.isEnrolled() && Permissions.canIssueEnrollmentCodes(viewModel.getRole());
        rowTools.setVisibility(commander ? View.VISIBLE : View.GONE);
        view.findViewById(R.id.btnIssueCode).setOnClickListener(v -> navigateTo(R.id.issueCodeFragment));
        view.findViewById(R.id.btnOrdersJournal).setOnClickListener(v -> navigateTo(R.id.ordersJournalFragment));

        viewModel.getDevices().observe(getViewLifecycleOwner(), this::showDevices);
        // Подписи бойцов зависят от иерархии, которая может догрузиться позже списка устройств.
        viewModel.getLoadedHierarchy().observe(getViewLifecycleOwner(), id -> adapter.notifyDataSetChanged());
    }

    private void showDevices(List<DeviceEntity> devices) {
        List<DeviceEntity> list = devices != null ? devices : new ArrayList<>();
        adapter.submitList(list);
        textCount.setText(getString(R.string.devices_count_format, list.size()));
        boolean empty = list.isEmpty();
        textEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        recycler.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private void navigateTo(int destinationId) {
        NavHostFragment.findNavController(this).navigate(destinationId);
    }

    private void openSensorConfig(long serial) {
        Bundle args = new Bundle();
        args.putLong(ARG_SERIAL, serial);
        NavHostFragment.findNavController(this).navigate(R.id.deviceConfigFragment, args);
    }

    // ---- Регистрация ----

    private void showRegisterDialog() {
        List<HierarchyNode> soldiers = viewModel.getSoldierNodes();
        View form = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_device_form, null);
        EditText editSerial = form.findViewById(R.id.editDeviceFormSerial);
        Spinner spinner = form.findViewById(R.id.spinnerDeviceFormSubject);
        TextView textError = form.findViewById(R.id.textDeviceFormError);
        bindSoldiers(spinner, soldiers);

        AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.devices_register_title)
                .setView(form)
                .setPositiveButton(R.string.devices_register_confirm, null)
                .setNegativeButton(R.string.devices_dialog_cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Long serial = DeviceSerial.parse(editSerial.getText().toString());
            if (serial == null) {
                showError(textError, DeviceUiText.describe(DeviceOpResult.of(DeviceOpResult.Status.INVALID_SERIAL),
                        DeviceUiText.Op.REGISTER, 0L, "", viewModel::getSubjectLabel));
                return;
            }
            if (soldiers.isEmpty()) {
                showError(textError, getString(R.string.devices_form_no_soldiers));
                return;
            }
            HierarchyNode subject = soldiers.get(spinner.getSelectedItemPosition());
            v.setEnabled(false);
            viewModel.registerDevice(serial, String.valueOf(subject.getId()), result -> {
                v.setEnabled(true);
                onOperationResult(dialog, textError, result, DeviceUiText.Op.REGISTER, serial, subject);
            });
        }));
        dialog.show();
    }

    // ---- Переназначение (долгое нажатие + удержание для подтверждения) ----

    private void showReassignDialog(DeviceEntity device) {
        List<HierarchyNode> candidates = new ArrayList<>();
        for (HierarchyNode node : viewModel.getSoldierNodes()) {
            if (!String.valueOf(node.getId()).equals(device.subjectId)) {
                candidates.add(node);
            }
        }
        View form = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_device_form, null);
        form.findViewById(R.id.editDeviceFormSerial).setVisibility(View.GONE);
        TextView textInfo = form.findViewById(R.id.textDeviceFormInfo);
        textInfo.setVisibility(View.VISIBLE);
        textInfo.setText(getString(R.string.devices_reassign_current_format, viewModel.getSubjectLabel(device.subjectId)));
        Spinner spinner = form.findViewById(R.id.spinnerDeviceFormSubject);
        TextView textError = form.findViewById(R.id.textDeviceFormError);
        HoldToConfirmButton hold = form.findViewById(R.id.holdDeviceFormConfirm);
        hold.setVisibility(View.VISIBLE);
        bindSoldiers(spinner, candidates);

        AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.devices_reassign_title_format, device.serial))
                .setView(form)
                .setNegativeButton(R.string.devices_dialog_cancel, null)
                .create();
        hold.setOnConfirmedListener(button -> {
            if (candidates.isEmpty()) {
                showError(textError, getString(R.string.devices_form_no_soldiers));
                return;
            }
            HierarchyNode subject = candidates.get(spinner.getSelectedItemPosition());
            button.setEnabled(false);
            viewModel.reassignDevice(device.serial, String.valueOf(subject.getId()), result -> {
                button.setEnabled(true);
                onOperationResult(dialog, textError, result, DeviceUiText.Op.REASSIGN, device.serial, subject);
            });
        });
        dialog.show();
    }

    // ---- Общее ----

    private void bindSoldiers(Spinner spinner, List<HierarchyNode> soldiers) {
        List<String> labels = new ArrayList<>();
        for (HierarchyNode node : soldiers) {
            labels.add(DeviceUiText.subjectLabel(node));
        }
        ArrayAdapter<String> spinnerAdapter = new ArrayAdapter<>(requireContext(), R.layout.item_spinner_text, labels);
        spinnerAdapter.setDropDownViewResource(R.layout.item_spinner_text);
        spinner.setAdapter(spinnerAdapter);
    }

    private void onOperationResult(AlertDialog dialog, TextView textError, DeviceOpResult result,
                                   DeviceUiText.Op op, long serial, HierarchyNode subject) {
        if (!isAdded()) {
            return;
        }
        String message = DeviceUiText.describe(result, op, serial, DeviceUiText.subjectLabel(subject),
                viewModel::getSubjectLabel);
        if (result.isOk()) {
            dialog.dismiss();
            Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show();
        } else {
            showError(textError, message);
        }
    }

    private static void showError(TextView target, String message) {
        target.setText(message);
        target.setVisibility(View.VISIBLE);
    }
}
