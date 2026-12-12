package com.example.mobile_embedded_system.ui;

import android.content.Context;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.example.mobile_embedded_system.R;
import com.example.mobile_embedded_system.domain.orders.CommandStatus;
import com.example.mobile_embedded_system.domain.orders.OrderJournalEntry;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** Строки журнала приказов командира: адресат, приказ, статус, причина провала и время. */
public class OrdersJournalAdapter extends RecyclerView.Adapter<OrdersJournalAdapter.Holder> {

    private final List<OrderJournalEntry> items = new ArrayList<>();

    public void submit(List<OrderJournalEntry> entries) {
        items.clear();
        if (entries != null) {
            items.addAll(entries);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_journal_row, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        holder.bind(items.get(position));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        private final TextView caption;
        private final TextView target;
        private final TextView status;
        private final TextView reason;
        private final TextView time;

        Holder(@NonNull View itemView) {
            super(itemView);
            caption = itemView.findViewById(R.id.textJournalCaption);
            target = itemView.findViewById(R.id.textJournalTarget);
            status = itemView.findViewById(R.id.textJournalStatus);
            reason = itemView.findViewById(R.id.textJournalReason);
            time = itemView.findViewById(R.id.textJournalTime);
        }

        void bind(OrderJournalEntry entry) {
            Context context = itemView.getContext();
            caption.setText(entry.getCaption());
            String serial = entry.getDestinationSerial() > 0L
                    ? context.getString(R.string.journal_row_serial_format, entry.getDestinationSerial())
                    : context.getString(R.string.journal_row_serial_unknown);
            target.setText(context.getString(R.string.journal_row_target_format, entry.getDestinationUserId())
                    + " · " + serial);
            status.setText(OrderUiText.journalStatusLabel(entry.getStatus(), entry.getFailReason()));
            status.setTextColor(resolveColor(context, statusColorAttr(entry.getStatus())));
            String why = OrderUiText.failReasonText(entry.getFailReason());
            if (why.isEmpty()) {
                reason.setVisibility(View.GONE);
            } else {
                reason.setVisibility(View.VISIBLE);
                reason.setText(why);
            }
            time.setText(context.getString(R.string.journal_row_time_format,
                    DateFormat.getTimeInstance(DateFormat.MEDIUM).format(new Date(entry.getTimestampMs()))));
        }

        private static int statusColorAttr(CommandStatus status) {
            if (status == CommandStatus.ACKNOWLEDGED) {
                return R.attr.appStatusOk;
            }
            if (status == CommandStatus.FAILED || status == CommandStatus.REJECTED) {
                return R.attr.appStatusCritical;
            }
            return R.attr.appInk;
        }

        private static int resolveColor(Context context, int attr) {
            TypedValue value = new TypedValue();
            return context.getTheme().resolveAttribute(attr, value, true) ? value.data : 0xFF888888;
        }
    }
}
