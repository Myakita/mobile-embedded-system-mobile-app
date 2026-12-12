package com.example.mobile_embedded_system.ui;

import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.mobile_embedded_system.R;

/**
 * Журнал приказов командира: кому, какой приказ, статус по ACK бойца и причина провала. Открывается с экрана
 * «Устройства». Данные даёт {@code TelemetryViewModel#getOrderJournal} (у бойца он пуст).
 */
public class OrdersJournalFragment extends Fragment {

    public OrdersJournalFragment() {
        super(R.layout.fragment_orders_journal);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        TelemetryViewModel viewModel = new ViewModelProvider(requireActivity()).get(TelemetryViewModel.class);
        RecyclerView recycler = view.findViewById(R.id.recyclerJournal);
        TextView empty = view.findViewById(R.id.textJournalEmpty);
        OrdersJournalAdapter adapter = new OrdersJournalAdapter();
        recycler.setLayoutManager(new LinearLayoutManager(requireContext()));
        recycler.setAdapter(adapter);
        viewModel.getOrderJournal().observe(getViewLifecycleOwner(), entries -> {
            adapter.submit(entries);
            boolean none = entries == null || entries.isEmpty();
            empty.setVisibility(none ? View.VISIBLE : View.GONE);
            recycler.setVisibility(none ? View.GONE : View.VISIBLE);
        });
    }
}
