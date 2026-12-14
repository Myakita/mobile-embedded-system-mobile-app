package com.example.mobile_embedded_system.ui;

import android.app.AlertDialog;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.mobile_embedded_system.R;
import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.data.local.NetworkEntity;
import com.example.mobile_embedded_system.domain.HierarchyNode;
import com.example.mobile_embedded_system.domain.UnitHierarchyManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Фрагмент дерева иерархии и автоматической генерации топиков по ТЗ (§1.8–1.12, §5.8–5.12).
 */
public class HierarchyFragment extends Fragment {

    private TelemetryViewModel viewModel;
    private UnitHierarchyManager hierarchyManager;
    private HierarchyAdapter adapter;
    private final List<androidx.lifecycle.LiveData<TelemetryEntity>> telemetrySources = new ArrayList<>();
    private final Map<Long, TelemetryEntity> squadData = new HashMap<>();

    private final androidx.activity.result.ActivityResultLauncher<String> exportHierarchy =
            registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.CreateDocument(
                    "application/json"), uri -> {
                if (uri == null) return;
                try (java.io.OutputStream out = requireContext().getContentResolver().openOutputStream(uri, "wt")) {
                    org.json.JSONObject snapshot = hierarchyManager.accessSnapshot();
                    out.write(snapshot.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    Toast.makeText(requireContext(), "Иерархия экспортирована", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(requireContext(), "Ошибка экспорта: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_hierarchy, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewModel = new ViewModelProvider(requireActivity()).get(TelemetryViewModel.class);
        hierarchyManager = viewModel.getHierarchyManager();

        initViews(view);
        setupRecyclerView(view);
        observeSquadTelemetry();
        viewModel.getActiveNetworkId().observe(getViewLifecycleOwner(), ignored -> refreshHierarchy());
        viewModel.getLoadedHierarchy().observe(getViewLifecycleOwner(), network -> {
            if (network.equals(viewModel.getActiveNetworkId().getValue())) refreshHierarchy();
        });
        viewModel.getAllNetworks().observe(getViewLifecycleOwner(), networks ->
                view.findViewById(R.id.btnSelectHierarchyNetwork).setOnClickListener(v -> {
                    List<String> names = new ArrayList<>();
                    for (NetworkEntity network : networks) {
                        names.add(network.name);
                    }
                    names.add("Добавить сеть");
                    new AlertDialog.Builder(requireContext()).setTitle("Выбрать сеть")
                            .setItems(names.toArray(new String[0]), (dialog, index) -> {
                                if (index == networks.size()) {
                                    showAddNetworkDialog(networks);
                                } else {
                                    viewModel.setActiveNetwork(networks.get(index));
                                }
                            }).show();
                }));
    }

    private void showAddNetworkDialog(List<NetworkEntity> networks) {
        EditText input = new EditText(requireContext());
        input.setSingleLine(true);
        input.setHint("ID сети и корень MQTT");
        new AlertDialog.Builder(requireContext()).setTitle("Добавить сеть").setView(input)
                .setPositiveButton("Добавить", (dialog, which) -> {
                    String id = input.getText().toString().trim();
                    if (!id.matches("[A-Za-z0-9._-]+") || networks.stream()
                            .anyMatch(network -> id.equals(network.id) || id.equals(network.mqttRoot))) {
                        Toast.makeText(requireContext(), "Укажите уникальный ID сети", Toast.LENGTH_LONG).show();
                        return;
                    }
                    viewModel.createNetwork(id, id, id);
                }).setNegativeButton("Отмена", null).show();
    }

    private void initViews(View view) {
        view.findViewById(R.id.btnExportHierarchy).setOnClickListener(v -> exportHierarchy.launch("hierarchy.json"));
        TextView btnAddNode = view.findViewById(R.id.btnAddNode);
        btnAddNode.setOnClickListener(v -> showAddNodeDialog());
    }

    private void setupRecyclerView(View view) {
        RecyclerView recyclerView = view.findViewById(R.id.recyclerHierarchy);
        recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));

        adapter = new HierarchyAdapter(hierarchyManager, squadData, hierarchyManager.getCurrentNetworkId(), new HierarchyAdapter.OnNodeClickListener() {
            @Override
            public void onNodeClick(HierarchyNode node) {
                if (node.getUserId() != null) {
                    viewModel.setSelectedUnitId(node.getUserId());
                    Toast.makeText(requireContext(), "ВЫБРАН ЮНИТ: " + node.getName(), Toast.LENGTH_SHORT).show();
                    try {
                        NavHostFragment.findNavController(HierarchyFragment.this).navigate(R.id.mapFragment);
                    } catch (Exception ignored) {}
                } else {
                    Toast.makeText(requireContext(), "УЗЕЛ ИЕРАРХИИ: " + node.getName(), Toast.LENGTH_SHORT).show();
                }
            }

            @Override
            public void onNodeLongClick(HierarchyNode node) {
                showNodeActionsDialog(node);
            }
        });

        recyclerView.setAdapter(adapter);
    }

    private void showNodeActionsDialog(HierarchyNode node) {
        CharSequence[] actions = new CharSequence[]{"Переместить узел...", "Удалить узел"};
        new AlertDialog.Builder(requireContext())
                .setTitle("ДЕЙСТВИЕ: " + node.getName())
                .setItems(actions, (dialog, which) -> {
                    if (which == 0) {
                        showMoveNodeDialog(node);
                    } else if (which == 1) {
                        showDeleteNodeDialog(node);
                    }
                })
                .setNegativeButton("ОТМЕНА", null)
                .show();
    }

    private void showMoveNodeDialog(HierarchyNode node) {
        List<HierarchyNode> allNodes = new ArrayList<>();
        collectAllNodesRecursive(hierarchyManager.getRootNodes(), allNodes);

        List<String> options = new ArrayList<>();
        List<Long> parentIds = new ArrayList<>();

        options.add("── Корень (верхний уровень) ──");
        parentIds.add(null);

        for (HierarchyNode candidate : allNodes) {
            if (candidate.getId() != node.getId() && candidate.getType() != HierarchyNode.NodeType.SOLDIER) {
                options.add("[" + candidate.getType() + "] " + candidate.getName());
                parentIds.add(candidate.getId());
            }
        }

        CharSequence[] items = options.toArray(new CharSequence[0]);
        new AlertDialog.Builder(requireContext())
                .setTitle("ПЕРЕМЕСТИТЬ: " + node.getName())
                .setItems(items, (dialog, which) -> {
                    Long targetParentId = parentIds.get(which);
                    try {
                        if (hierarchyManager.findNodeById(node.getId()) != node
                                || !hierarchyManager.moveNode(node.getId(), targetParentId)) {
                            throw new IllegalArgumentException("Узел больше не принадлежит выбранной сети");
                        }
                        if (adapter != null) {
                            adapter.updateData();
                        }
                        Toast.makeText(requireContext(), "УЗЕЛ УСПЕШНО ПЕРЕМЕЩЕН", Toast.LENGTH_SHORT).show();
                    } catch (IllegalArgumentException e) {
                        Toast.makeText(requireContext(), "ОТКАЗ: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("ОТМЕНА", null)
                .show();
    }

    private void collectAllNodesRecursive(List<HierarchyNode> nodes, List<HierarchyNode> out) {
        for (HierarchyNode n : nodes) {
            out.add(n);
            collectAllNodesRecursive(n.getChildren(), out);
        }
    }

    private void refreshHierarchy() {
        squadData.clear();
        adapter.setNetworkRoot(hierarchyManager.getCurrentNetworkId());
        observeSquadTelemetry();
    }

    private void observeSquadTelemetry() {
        for (androidx.lifecycle.LiveData<TelemetryEntity> source : telemetrySources) {
            source.removeObservers(getViewLifecycleOwner());
        }
        telemetrySources.clear();
        String network = hierarchyManager.getCurrentNetworkId();
        for (long userId : viewModel.getSquadUserIds()) {
            androidx.lifecycle.LiveData<TelemetryEntity> source = viewModel.getLatestTelemetry(userId);
            telemetrySources.add(source);
            source.observe(getViewLifecycleOwner(), entity -> {
                if (entity != null && network.equals(entity.networkId)) {
                    squadData.put(entity.userId, entity);
                    if (adapter != null) {
                        adapter.updateData();
                    }
                }
            });
        }
    }

    private void showAddNodeDialog() {
        AlertDialog.Builder builder = new AlertDialog.Builder(requireContext());
        builder.setTitle("ДОБАВИТЬ УЗЕЛ ИЕРАРХИИ");

        android.widget.LinearLayout form = new android.widget.LinearLayout(requireContext());
        form.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        form.setPadding(pad, 0, pad, 0);
        final EditText input = new EditText(requireContext());
        input.setHint("Название (например, 2-е Отделение)");
        final EditText soldierId = new EditText(requireContext());
        soldierId.setHint("userId бойца (если добавляете бойца)");
        soldierId.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        form.addView(input);
        form.addView(soldierId);
        builder.setView(form);

        builder.setPositiveButton("СОЗДАТЬ", (dialog, which) -> {
            String nodeName = input.getText().toString().trim();
            String idText = soldierId.getText().toString().trim();
            try {
                HierarchyNode created = idText.isEmpty() ? addSquad(nodeName) : addSoldier(nodeName, idText);
                if (created == null) {
                    return;
                }
                if (adapter != null) {
                    adapter.updateData();
                }
                String topic = hierarchyManager.generateMqttTelemetryTopic(created, hierarchyManager.getCurrentNetworkId());
                Toast.makeText(requireContext(), "УЗЕЛ СОЗДАН. МАРШРУТ: " + topic, Toast.LENGTH_LONG).show();
            } catch (SecurityException e) {
                Toast.makeText(requireContext(), "ПРАВКА ИЕРАРХИИ ЗАПРЕЩЕНА", Toast.LENGTH_LONG).show();
            }
        });

        builder.setNegativeButton("ОТМЕНА", (dialog, which) -> dialog.cancel());
        builder.show();
    }

    private HierarchyNode addSquad(String nodeName) {
        if (nodeName.isEmpty()) {
            return null;
        }
        return hierarchyManager.addNode(nodeName, HierarchyNode.NodeType.SQUAD,
                hierarchyManager.findNodeById(3L) == null ? null : 3L, null);
    }

    /** Боец встаёт под узел владельца: право командовать им появляется только после этого. */
    private HierarchyNode addSoldier(String nodeName, String idText) {
        long userId;
        try {
            userId = Long.parseLong(idText);
        } catch (NumberFormatException e) {
            userId = -1L;
        }
        HierarchyNode owner;
        try {
            // В только что созданной сети узла владельца ещё нет: он появляется с первым бойцом (D-2).
            owner = hierarchyManager.ensureOwnNode();
        } catch (SecurityException e) {
            Toast.makeText(requireContext(), "ПРАВКА ИЕРАРХИИ ЗАПРЕЩЕНА", Toast.LENGTH_LONG).show();
            return null;
        }
        String error = null;
        if (userId <= 0) {
            error = "userId бойца — положительное число";
        } else if (owner == null) {
            error = "В дереве нет вашего узла";
        } else if (hierarchyManager.findNodeByUserId(userId) != null) {
            error = "Боец [" + userId + "] уже в дереве";
        }
        if (error != null) {
            Toast.makeText(requireContext(), error, Toast.LENGTH_LONG).show();
            return null;
        }
        String name = nodeName.isEmpty() ? "Боец [" + userId + "]" : nodeName;
        return hierarchyManager.addNode(name, HierarchyNode.NodeType.SOLDIER, owner.getId(), userId);
    }

    private void showDeleteNodeDialog(HierarchyNode node) {
        new AlertDialog.Builder(requireContext())
                .setTitle("УДАЛЕНИЕ УЗЛА")
                .setMessage("Удалить узел '" + node.getName() + "' из структуры подразделения?")
                .setPositiveButton("УДАЛИТЬ", (dialog, which) -> {
                    hierarchyManager.removeNode(node.getId());
                    if (adapter != null) {
                        adapter.updateData();
                    }
                    Toast.makeText(requireContext(), "УЗЕЛ УДАЛЕН. ТОПИКИ ПЕРЕСЧИТАНЫ.", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("ОТМЕНА", null)
                .show();
    }
}
