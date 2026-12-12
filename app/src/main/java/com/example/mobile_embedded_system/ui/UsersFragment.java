package com.example.mobile_embedded_system.ui;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.mobile_embedded_system.R;
import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.domain.TacticalStatusEvaluator;
import com.example.mobile_embedded_system.enroll.Permissions;
import com.example.mobile_embedded_system.ui.widget.HoldToConfirmButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Фрагмент состава и реестра участников группы по ТЗ (§1.81–1.84, §6.8.2).
 */
public class UsersFragment extends Fragment {

    private enum FilterMode { ALL, OK, ALERT, STALE }

    private TelemetryViewModel viewModel;
    private UsersAdapter adapter;
    private final Map<Long, TelemetryEntity> squadData = new HashMap<>();
    private final List<LiveData<TelemetryEntity>> squadSources = new ArrayList<>();

    private TextView textUserCountSummary;
    private EditText editUserSearch;
    private TextView btnFilterAll;
    private TextView btnFilterOk;
    private TextView btnFilterAlert;
    private TextView btnFilterOffline;

    private FilterMode currentFilter = FilterMode.ALL;
    private String currentSearchQuery = "";

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_users, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewModel = new ViewModelProvider(requireActivity()).get(TelemetryViewModel.class);

        initViews(view);
        setupRecyclerView(view);
        setupFilters();
        observeSquadTelemetry();
    }

    private void initViews(View view) {
        textUserCountSummary = view.findViewById(R.id.textUserCountSummary);
        editUserSearch = view.findViewById(R.id.editUserSearch);
        btnFilterAll = view.findViewById(R.id.btnFilterAll);
        btnFilterOk = view.findViewById(R.id.btnFilterOk);
        btnFilterAlert = view.findViewById(R.id.btnFilterAlert);
        btnFilterOffline = view.findViewById(R.id.btnFilterOffline);

        editUserSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                currentSearchQuery = s.toString().trim().toLowerCase(Locale.US);
                applyFilterAndSearch();
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });
    }

    private void setupRecyclerView(View view) {
        RecyclerView recyclerView = view.findViewById(R.id.recyclerUsers);
        recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));

        adapter = new UsersAdapter(new UsersAdapter.OnUserClickListener() {
            @Override
            public void onUserClick(UsersAdapter.UserItem userItem) {
                viewModel.setSelectedUnitId(userItem.userId);
                Toast.makeText(requireContext(), "ВЫБРАН БОЕЦ: " + userItem.callsign, Toast.LENGTH_SHORT).show();
                try {
                    NavHostFragment.findNavController(UsersFragment.this).navigate(R.id.mapFragment);
                } catch (Exception ignored) {}
            }

            @Override
            public void onUserLongClick(UsersAdapter.UserItem userItem) {
                showCommandSelectionDialog(userItem);
            }
        });

        recyclerView.setAdapter(adapter);
    }

    private void showCommandSelectionDialog(UsersAdapter.UserItem userItem) {
        final boolean canWipe = viewModel.isEnrolled() && Permissions.canWipeRemotely(viewModel.getRole());
        List<String> commands = new ArrayList<>();
        commands.add(UiText.commandLabel("CHECK_IN"));
        commands.add(UiText.commandLabel("HOLD"));
        commands.add(UiText.commandLabel("RETURN"));
        if (canWipe) {
            commands.add(getString(R.string.wipe_remote_action));
        }
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle("ПРИКАЗ -> " + userItem.callsign)
            .setItems(commands.toArray(new String[0]), (dialog, which) -> {
                String cmdName;
                TelemetryViewModel.DispatchCallback done;
                switch (which) {
                    case 0:
                        cmdName = UiText.commandLabel("CHECK_IN");
                        done = result -> onOrderResult(result, cmdName, userItem.callsign);
                        final TelemetryViewModel.DispatchCallback cbCheckIn = done;
                        OrderAuth.confirm(requireContext(), () -> viewModel.dispatchCheckInCommand(userItem.userId, cbCheckIn));
                        break;
                    case 1:
                        cmdName = UiText.commandLabel("HOLD");
                        done = result -> onOrderResult(result, cmdName, userItem.callsign);
                        final TelemetryViewModel.DispatchCallback cbHold = done;
                        OrderAuth.confirm(requireContext(), () -> viewModel.dispatchHoldCommand(userItem.userId, cbHold));
                        break;
                    case 2:
                        cmdName = UiText.commandLabel("RETURN");
                        done = result -> onOrderResult(result, cmdName, userItem.callsign);
                        final TelemetryViewModel.DispatchCallback cbReturn = done;
                        OrderAuth.confirm(requireContext(), () -> viewModel.dispatchReturnCommand(userItem.userId, cbReturn));
                        break;
                    case 3:
                        if (canWipe) {
                            showRemoteWipeDialog(userItem);
                        }
                        break;
                    default:
                        return;
                }
            })
            .setNegativeButton("ОТМЕНА", null)
            .show();
    }

    /**
     * Удалённое стирание бойца: отдельное окно с удержанием кнопки, затем свежая аутентификация владельца
     * ({@code OrderAuth}) и только после неё отправка. Отправка и итог: тост «СТИРАНИЕ ОТПРАВЛЕНО» или причина отказа.
     */
    private void showRemoteWipeDialog(UsersAdapter.UserItem userItem) {
        View form = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_remote_wipe, null);
        HoldToConfirmButton hold = form.findViewById(R.id.holdRemoteWipe);
        // Красное оформление: кнопка необратимого приказа не должна быть похожа на остальные.
        hold.setBackgroundColor(resolveColor(R.attr.appEmergencyBg));
        hold.setTextColor(resolveColor(R.attr.appEmergencyText));
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.wipe_remote_title_format, userItem.callsign))
                .setView(form)
                .setNegativeButton("ОТМЕНА", null)
                .create();
        hold.setOnConfirmedListener(button -> {
            button.setEnabled(false);
            dialog.dismiss();
            final TelemetryViewModel.DispatchCallback cbWipe = result -> onWipeResult(result, userItem.callsign);
            OrderAuth.confirm(requireContext(), () -> viewModel.dispatchWipeCommand(userItem.userId, cbWipe));
        });
        dialog.show();
    }

    private void onWipeResult(TelemetryViewModel.DispatchResult result, String callsign) {
        if (!isAdded()) {
            return;
        }
        if (result.accepted) {
            Toast.makeText(requireContext(), getString(R.string.wipe_remote_sent, callsign), Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(requireContext(), getString(R.string.wipe_remote_refused, result.reason), Toast.LENGTH_LONG).show();
        }
    }

    private void onOrderResult(TelemetryViewModel.DispatchResult result, String cmdName, String callsign) {
        if (!isAdded()) {
            return;
        }
        if (result.accepted) {
            Toast.makeText(requireContext(), "ПРИКАЗ ПРИНЯТ: " + cmdName + " -> " + callsign, Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(requireContext(), "ПРИКАЗ НЕ ПРИНЯТ: " + cmdName + " (" + result.reason + ")", Toast.LENGTH_LONG).show();
        }
    }

    private void setupFilters() {
        btnFilterAll.setOnClickListener(v -> setFilter(FilterMode.ALL));
        btnFilterOk.setOnClickListener(v -> setFilter(FilterMode.OK));
        btnFilterAlert.setOnClickListener(v -> setFilter(FilterMode.ALERT));
        btnFilterOffline.setOnClickListener(v -> setFilter(FilterMode.STALE));

        updateFilterButtonsUI();
    }

    private void setFilter(FilterMode mode) {
        this.currentFilter = mode;
        updateFilterButtonsUI();
        applyFilterAndSearch();
    }

    private void updateFilterButtonsUI() {
        int inkColor = resolveColor(R.attr.appInk);
        int surfaceColor = resolveColor(R.attr.appSurface);

        applyButtonStyle(btnFilterAll, currentFilter == FilterMode.ALL, inkColor, surfaceColor, surfaceColor, inkColor);
        applyButtonStyle(btnFilterOk, currentFilter == FilterMode.OK, inkColor, surfaceColor, surfaceColor, inkColor);
        applyButtonStyle(btnFilterAlert, currentFilter == FilterMode.ALERT, inkColor, surfaceColor, surfaceColor, inkColor);
        applyButtonStyle(btnFilterOffline, currentFilter == FilterMode.STALE, inkColor, surfaceColor, surfaceColor, inkColor);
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

    private void observeSquadTelemetry() {
        subscribeToSquad();
        // The hierarchy is loaded from the DB asynchronously and the squad is empty until then:
        // rebuild the subscriptions once the active network's hierarchy is in.
        viewModel.getLoadedHierarchy().observe(getViewLifecycleOwner(), network -> {
            if (network != null && network.equals(viewModel.getActiveNetworkId().getValue())) {
                subscribeToSquad();
            }
        });
    }

    private void subscribeToSquad() {
        for (LiveData<TelemetryEntity> source : squadSources) {
            source.removeObservers(getViewLifecycleOwner());
        }
        squadSources.clear();
        squadData.clear();
        for (long userId : viewModel.getSquadUserIds()) {
            LiveData<TelemetryEntity> source = viewModel.getLatestTelemetry(userId);
            squadSources.add(source);
            source.observe(getViewLifecycleOwner(), entity -> {
                if (entity != null) {
                    squadData.put(entity.userId, entity);
                    applyFilterAndSearch();
                }
            });
        }
        applyFilterAndSearch();
    }

    private void applyFilterAndSearch() {
        List<UsersAdapter.UserItem> filteredList = new ArrayList<>();
        long nowMs = System.currentTimeMillis();
        List<Long> squadIds = viewModel.getSquadUserIds();

        for (long userId : squadIds) {
            String callsign = getCallsignByUserId(userId);
            long serial = getSerialByUserId(userId);
            TelemetryEntity telemetry = squadData.get(userId);

            // 1. Поиск
            boolean matchesSearch = currentSearchQuery.isEmpty()
                    || callsign.toLowerCase(Locale.US).contains(currentSearchQuery)
                    || String.valueOf(userId).contains(currentSearchQuery)
                    || String.valueOf(serial).contains(currentSearchQuery);

            if (!matchesSearch) {
                continue;
            }

            // 2. Фильтр по статусу
            boolean matchesFilter = true;
            if (telemetry != null) {
                long nowSec = nowMs / 1000L;
                com.example.mobile_embedded_system.domain.PositionStatusEvaluator.PositionState posState =
                        com.example.mobile_embedded_system.domain.PositionStatusEvaluator.evaluate(telemetry, nowSec);
                boolean isStale = (posState == com.example.mobile_embedded_system.domain.PositionStatusEvaluator.PositionState.STALE);
                TacticalStatusEvaluator.Status status = TacticalStatusEvaluator.evaluate(telemetry.pulseBpm, telemetry.temperatureCelsius);

                if (currentFilter == FilterMode.OK) {
                    matchesFilter = (!isStale && status == TacticalStatusEvaluator.Status.OK);
                } else if (currentFilter == FilterMode.ALERT) {
                    matchesFilter = (!isStale && (status == TacticalStatusEvaluator.Status.WARNING || status == TacticalStatusEvaluator.Status.CRITICAL));
                } else if (currentFilter == FilterMode.STALE) {
                    matchesFilter = isStale;
                }
            } else if (currentFilter != FilterMode.ALL) {
                matchesFilter = (currentFilter == FilterMode.STALE);
            }

            if (matchesFilter) {
                filteredList.add(new UsersAdapter.UserItem(userId, callsign, serial, telemetry));
            }
        }

        adapter.setItems(filteredList);
        textUserCountSummary.setText(String.format(Locale.US, "%d ИЗ %d ЧЕЛ.", filteredList.size(), squadIds.size()));
    }

    private String getCallsignByUserId(long userId) {
        return viewModel.getCallsignForUser(userId);
    }

    private long getSerialByUserId(long userId) {
        return viewModel.getSerialForUser(userId);
    }

    private int resolveColor(int attrResId) {
        TypedValue typedValue = new TypedValue();
        if (requireContext().getTheme().resolveAttribute(attrResId, typedValue, true)) {
            return typedValue.data;
        }
        return 0xFF888888;
    }
}
