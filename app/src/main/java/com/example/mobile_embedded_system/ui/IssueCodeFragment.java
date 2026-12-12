package com.example.mobile_embedded_system.ui;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.example.mobile_embedded_system.R;
import com.example.mobile_embedded_system.data.DeviceSerial;
import com.example.mobile_embedded_system.enroll.IssuedCode;
import com.example.mobile_embedded_system.enroll.Permissions;
import com.example.mobile_embedded_system.enroll.Role;

/**
 * Выпуск кода подключения бойцу или подкомандиру (только командир). Код показан текстом и QR; секрет отдельно,
 * крупно и не в QR: его называют голосом. После выпуска боец сразу вносится в состав и закрепляется за
 * устройством. Выпущенный код живёт только в памяти экрана: при выходе он стирается, а не сохраняется.
 */
public class IssueCodeFragment extends Fragment {

    private static final long TICK_MS = 15_000L;
    /** Поля формы по бокам экрана, dp: из ширины экрана вычитаются при выборе размера QR. */
    private static final int SIDE_PADDING_DP = 32;

    private TelemetryViewModel viewModel;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private View blockForm;
    private View blockIssued;
    private EditText editUserId;
    private EditText editSerial;
    private EditText editPath;
    private RadioGroup groupRole;
    private TextView textStatus;
    private TextView btnSubmit;
    private TextView textCode;
    private TextView textSecret;
    private TextView textExpiry;
    private TextView textRegister;
    private TextView textQrNote;
    private ImageView imageQr;

    /** Выпущенный код: только пока экран открыт. */
    private IssuedCode issued;
    private boolean working;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (issued == null || getView() == null) {
                return;
            }
            refreshExpiry();
            handler.postDelayed(this, TICK_MS);
        }
    };

    public IssueCodeFragment() {
        super(R.layout.fragment_issue_code);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewModel = new ViewModelProvider(requireActivity()).get(TelemetryViewModel.class);

        blockForm = view.findViewById(R.id.blockIssueForm);
        blockIssued = view.findViewById(R.id.blockIssued);
        editUserId = view.findViewById(R.id.editIssueUserId);
        editSerial = view.findViewById(R.id.editIssueSerial);
        editPath = view.findViewById(R.id.editIssuePath);
        groupRole = view.findViewById(R.id.groupIssueRole);
        textStatus = view.findViewById(R.id.textIssueStatus);
        btnSubmit = view.findViewById(R.id.btnIssueSubmit);
        textCode = view.findViewById(R.id.textIssuedCode);
        textSecret = view.findViewById(R.id.textIssuedSecret);
        textExpiry = view.findViewById(R.id.textIssuedExpiry);
        textRegister = view.findViewById(R.id.textIssuedRegister);
        textQrNote = view.findViewById(R.id.textIssuedQrNote);
        imageQr = view.findViewById(R.id.imageIssuedQr);

        View roleNote = view.findViewById(R.id.textIssueRoleNote);
        groupRole.setOnCheckedChangeListener((group, checkedId) ->
                roleNote.setVisibility(checkedId == R.id.radioIssueCommander ? View.VISIBLE : View.GONE));
        btnSubmit.setOnClickListener(v -> submit());
        view.findViewById(R.id.btnIssuedCopy).setOnClickListener(v -> copyCode());
        view.findViewById(R.id.btnIssueAnother).setOnClickListener(v -> resetForm());

        boolean allowed = viewModel.isEnrolled() && Permissions.canIssueEnrollmentCodes(viewModel.getRole());
        if (!allowed) {
            blockForm.setVisibility(View.GONE);
            showStatus(getString(R.string.issue_err_not_commander), true);
        }
    }

    @Override
    public void onDestroyView() {
        handler.removeCallbacksAndMessages(null);
        // Код и секрет не переживают экран.
        issued = null;
        if (textCode != null) {
            textCode.setText("");
        }
        if (textSecret != null) {
            textSecret.setText("");
        }
        if (imageQr != null) {
            imageQr.setImageDrawable(null);
        }
        super.onDestroyView();
    }

    // ---- Выпуск ----

    private void submit() {
        if (working) {
            return;
        }
        Long userId = IssueUiText.parseUserId(editUserId.getText().toString());
        if (userId == null) {
            showStatus(getString(R.string.issue_err_user_id), true);
            return;
        }
        Long serial = DeviceSerial.parse(editSerial.getText().toString());
        if (serial == null) {
            showStatus(getString(R.string.issue_err_serial), true);
            return;
        }
        Role role = groupRole.getCheckedRadioButtonId() == R.id.radioIssueCommander ? Role.COMMANDER : Role.FIGHTER;
        String relPath = editPath.getText().toString().trim();
        working = true;
        btnSubmit.setEnabled(false);
        showStatus(getString(R.string.issue_working), false);
        final long userIdValue = userId;
        final long serialValue = serial;
        viewModel.issueEnrollmentCode(userIdValue, serialValue, role, relPath, new TelemetryViewModel.IssueCallback() {
            @Override
            public void onIssued(IssuedCode code) {
                if (!isAdded() || getView() == null) {
                    return;
                }
                working = false;
                btnSubmit.setEnabled(true);
                showIssued(code);
                viewModel.registerIssuedCode(code, outcome -> {
                    if (isAdded() && getView() != null && issued == code) {
                        textRegister.setText(IssueUiText.registerOutcomeText(outcome, userIdValue, serialValue));
                    }
                });
            }

            @Override
            public void onRefused(String message) {
                if (!isAdded() || getView() == null) {
                    return;
                }
                working = false;
                btnSubmit.setEnabled(true);
                showStatus(message, true);
            }
        });
    }

    private void showIssued(IssuedCode code) {
        issued = code;
        textStatus.setVisibility(View.GONE);
        blockForm.setVisibility(View.GONE);
        blockIssued.setVisibility(View.VISIBLE);
        textCode.setText(code.getCode());
        textSecret.setText(IssueUiText.groupSecret(code.getSecret()));
        textRegister.setText(R.string.issue_register_pending);
        refreshExpiry();
        showQr(code.getCode());
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, TICK_MS);
    }

    /** QR целым числом пикселей на модуль под ширину экрана; не помещается: подсказка, код остаётся текстом. */
    private void showQr(String code) {
        if (!QrCodes.fits(code)) {
            imageQr.setVisibility(View.GONE);
            textQrNote.setVisibility(View.VISIBLE);
            return;
        }
        textQrNote.setVisibility(View.GONE);
        imageQr.setVisibility(View.VISIBLE);
        imageQr.post(() -> {
            if (issued == null || getView() == null) {
                return;
            }
            int width = imageQr.getWidth();
            if (width <= 0) {
                float density = getResources().getDisplayMetrics().density;
                width = getResources().getDisplayMetrics().widthPixels - Math.round(SIDE_PADDING_DP * density);
            }
            Bitmap bitmap = QrCodes.encode(code, width);
            imageQr.setImageBitmap(bitmap);
        });
    }

    private void refreshExpiry() {
        if (issued == null) {
            return;
        }
        long now = System.currentTimeMillis();
        textExpiry.setText(IssueUiText.expiryLabel(issued.getExpiresAtMs(), now));
        if (IssueUiText.minutesLeft(issued.getExpiresAtMs(), now) == 0L) {
            // Просроченный код бесполезен: секрет и QR не оставляем на экране.
            textSecret.setText("");
            imageQr.setImageDrawable(null);
        }
    }

    private void copyCode() {
        if (issued == null) {
            return;
        }
        ClipboardManager clipboard = (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) {
            return;
        }
        // Только код. Секрет в буфер не попадает никогда: он идёт другим каналом.
        ClipData clip = ClipData.newPlainText(getString(R.string.issue_code_label), issued.getCode());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
            clip.getDescription().setExtras(extras);
        }
        clipboard.setPrimaryClip(clip);
        Toast.makeText(requireContext(), R.string.issue_code_copied, Toast.LENGTH_SHORT).show();
    }

    private void resetForm() {
        handler.removeCallbacks(tick);
        issued = null;
        textCode.setText("");
        textSecret.setText("");
        imageQr.setImageDrawable(null);
        blockIssued.setVisibility(View.GONE);
        blockForm.setVisibility(View.VISIBLE);
        editUserId.setText("");
        editSerial.setText("");
        editPath.setText("");
        groupRole.check(R.id.radioIssueFighter);
        textStatus.setVisibility(View.GONE);
    }

    private void showStatus(String message, boolean error) {
        textStatus.setText(message);
        textStatus.setTextColor(resolveColor(error ? R.attr.appStatusCritical : R.attr.appInk2));
        textStatus.setVisibility(View.VISIBLE);
    }

    private int resolveColor(int attr) {
        android.util.TypedValue value = new android.util.TypedValue();
        requireContext().getTheme().resolveAttribute(attr, value, true);
        return value.data;
    }
}
