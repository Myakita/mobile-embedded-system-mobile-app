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
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.mobile_embedded_system.R;
import com.example.mobile_embedded_system.domain.orders.IncomingOrder;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * Экран приказов бойца: что приказано, от кого, цель и кнопка «Принял». Сигнал (вибрация, уведомление) даёт
 * {@code OrderNotifier} в момент приёма; здесь только список и ответ. Ответ «Принял» остаётся внутри
 * приложения: по сети командиру он пока не уходит.
 */
public class FighterOrdersFragment extends Fragment {

    private TelemetryViewModel viewModel;
    private OrdersAdapter adapter;
    private TextView textEmpty;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_fighter_orders, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewModel = new ViewModelProvider(requireActivity()).get(TelemetryViewModel.class);
        textEmpty = view.findViewById(R.id.textOrdersEmpty);
        RecyclerView recycler = view.findViewById(R.id.recyclerOrders);
        recycler.setLayoutManager(new LinearLayoutManager(requireContext()));
        adapter = new OrdersAdapter();
        recycler.setAdapter(adapter);
        viewModel.getIncomingOrders().observe(getViewLifecycleOwner(), orders -> {
            adapter.submit(orders);
            textEmpty.setVisibility(orders == null || orders.isEmpty() ? View.VISIBLE : View.GONE);
        });
    }

    private void acknowledge(IncomingOrder order) {
        viewModel.acknowledgeOrder(order.getId(), changed -> {
            if (!changed && isAdded()) {
                Toast.makeText(requireContext(), R.string.orders_ack_failed, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private final class OrdersAdapter extends RecyclerView.Adapter<OrdersAdapter.Holder> {
        private final List<IncomingOrder> items = new ArrayList<>();

        void submit(List<IncomingOrder> orders) {
            items.clear();
            if (orders != null) {
                items.addAll(orders);
            }
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_order_row, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            IncomingOrder order = items.get(position);
            holder.kind.setText(OrderUiText.kindLabel(order.getKind()));
            holder.meta.setText(getString(R.string.orders_from_format, order.getSourceUserId()) + " · "
                    + DateFormat.getTimeInstance(DateFormat.MEDIUM).format(new Date(order.getReceivedAtMs())));
            if (order.hasTarget()) {
                holder.target.setVisibility(View.VISIBLE);
                holder.target.setText(getString(R.string.orders_target_format, order.getLatitude(), order.getLongitude()));
            } else if (order.getKind() == IncomingOrder.Kind.ASSIGN_TARGET) {
                holder.target.setVisibility(View.VISIBLE);
                holder.target.setText(R.string.orders_no_target);
            } else {
                holder.target.setVisibility(View.GONE);
            }
            holder.status.setText(OrderUiText.statusLabel(order.getStatus(), true));
            holder.ack.setVisibility(order.isPending() ? View.VISIBLE : View.GONE);
            holder.ack.setOnClickListener(v -> acknowledge(order));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        final class Holder extends RecyclerView.ViewHolder {
            final TextView kind;
            final TextView meta;
            final TextView target;
            final TextView status;
            final TextView ack;

            Holder(@NonNull View itemView) {
                super(itemView);
                kind = itemView.findViewById(R.id.textOrderKind);
                meta = itemView.findViewById(R.id.textOrderMeta);
                target = itemView.findViewById(R.id.textOrderTarget);
                status = itemView.findViewById(R.id.textOrderStatus);
                ack = itemView.findViewById(R.id.btnOrderAck);
            }
        }
    }
}
