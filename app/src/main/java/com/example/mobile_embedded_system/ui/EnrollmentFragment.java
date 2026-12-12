package com.example.mobile_embedded_system.ui;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.example.mobile_embedded_system.AppServices;
import com.example.mobile_embedded_system.MainActivity;
import com.example.mobile_embedded_system.R;
import com.example.mobile_embedded_system.enroll.EnrollmentCodeInput;
import com.example.mobile_embedded_system.enroll.EnrollmentCodec;
import com.example.mobile_embedded_system.enroll.EnrollmentManager;
import com.example.mobile_embedded_system.enroll.EnrollmentRecord;
import com.journeyapps.barcodescanner.ScanContract;
import com.journeyapps.barcodescanner.ScanOptions;

/**
 * Экран подключения: код от командира плюс секрет из 12 символов. Роль и userId приходят внутри кода, на экране
 * их не выбрать. Код можно ввести или считать камерой с QR командира; секрет всегда вводится вручную. Работает
 * только со службами безопасности, ViewModel телеметрии здесь не создаётся: она строится после успешного
 * подключения.
 */
public class EnrollmentFragment extends Fragment {

    private EditText editCode;
    private EditText editSecret;
    private TextView textStatus;
    private TextView btnSubmit;
    private boolean working;

    /** Результат сканирования: текст QR или null, если пользователь вернулся без кода. */
    private final ActivityResultLauncher<ScanOptions> scanLauncher =
            registerForActivityResult(new ScanContract(), result -> onScanned(result.getContents()));
    private final ActivityResultLauncher<String> cameraPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    launchScan();
                } else {
                    showInfo(R.string.enroll_scan_denied, true);
                }
            });

    public EnrollmentFragment() {
        super(R.layout.fragment_enrollment);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        editCode = view.findViewById(R.id.editEnrollCode);
        editSecret = view.findViewById(R.id.editEnrollSecret);
        textStatus = view.findViewById(R.id.textEnrollStatus);
        btnSubmit = view.findViewById(R.id.btnEnrollSubmit);
        btnSubmit.setOnClickListener(v -> submit());
        view.findViewById(R.id.btnEnrollScan).setOnClickListener(v -> startScan());
        view.findViewById(R.id.btnEnrollPaste).setOnClickListener(v -> pasteFromClipboard());
    }

    @Override
    public void onStart() {
        super.onStart();
        // Код может прийти ссылкой mes://enroll?code=…, пока экран закрыт или уже открыт.
        EnrollmentCodeInput.attach(code -> {
            if (isAdded() && getView() != null) {
                getView().post(() -> fillCode(code));
            }
        });
    }

    @Override
    public void onStop() {
        EnrollmentCodeInput.detach();
        super.onStop();
    }

    // ---- Буфер обмена ----

    /** Подставляет код из буфера: на эмуляторе без камеры это основной путь (буфер общий с компьютером). */
    private void pasteFromClipboard() {
        if (working) {
            return;
        }
        ClipboardManager clipboard =
                (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            showInfo(R.string.enroll_paste_empty, true);
            return;
        }
        CharSequence text = clip.getItemAt(0).coerceToText(requireContext());
        String code = EnrollmentCodeInput.extract(text == null ? null : text.toString());
        if (code == null) {
            showInfo(R.string.enroll_paste_not_code, true);
            return;
        }
        fillCode(code);
    }

    private void fillCode(String code) {
        editCode.setText(code);
        showInfo(R.string.enroll_scan_filled, false);
        editSecret.requestFocus();
    }

    // ---- QR ----

    private void startScan() {
        if (working) {
            return;
        }
        if (!requireContext().getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            showInfo(R.string.enroll_scan_no_camera, true);
            return;
        }
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            launchScan();
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA);
        }
    }

    private void launchScan() {
        ScanOptions options = new ScanOptions();
        options.setDesiredBarcodeFormats(ScanOptions.QR_CODE);
        options.setPrompt(getString(R.string.enroll_scan_prompt));
        options.setBeepEnabled(false);
        options.setOrientationLocked(false);
        options.setBarcodeImageEnabled(false);
        try {
            scanLauncher.launch(options);
        } catch (RuntimeException e) {
            showInfo(R.string.enroll_scan_no_camera, true);
        }
    }

    /** Подставляет считанный код в поле; секрет остаётся ручным вводом. */
    private void onScanned(@Nullable String contents) {
        if (contents == null || !isAdded() || getView() == null) {
            return;
        }
        String code = EnrollmentCodeInput.extract(contents);
        if (code != null) {
            fillCode(code);
        } else {
            showInfo(R.string.enroll_scan_not_code, true);
        }
    }

    private void showInfo(int messageRes, boolean error) {
        if (!isAdded() || getView() == null) {
            return;
        }
        textStatus.setTextColor(resolveColor(error ? R.attr.appStatusCritical : R.attr.appInk2));
        textStatus.setText(messageRes);
    }

    private void submit() {
        if (working) {
            return;
        }
        final String code = editCode.getText().toString();
        final String secret = EnrollmentCodec.normalizeSecret(editSecret.getText().toString());
        if (secret == null) {
            textStatus.setText(R.string.enroll_err_secret_format);
            return;
        }
        working = true;
        textStatus.setTextColor(resolveColor(R.attr.appInk2));
        textStatus.setText(R.string.enroll_working);
        final android.content.Context app = requireContext().getApplicationContext();
        // PBKDF2, расшифровка и запись в БД: не на главном потоке.
        new Thread(() -> {
            int messageRes = enroll(app, code, secret);
            View root = getView();
            if (root == null) {
                working = false;
                return;
            }
            root.post(() -> {
                working = false;
                if (!isAdded()) {
                    return;
                }
                if (messageRes == 0) {
                    editSecret.setText("");
                    editCode.setText("");
                    ((MainActivity) requireActivity()).onEnrolled();
                } else {
                    textStatus.setTextColor(resolveColor(R.attr.appStatusCritical));
                    textStatus.setText(messageRes);
                }
            });
        }, "enroll").start();
    }

    /** @return 0 при успехе, иначе строка с причиной отказа */
    private static int enroll(android.content.Context app, String code, String secret) {
        EnrollmentCodec.DecodeResult decoded =
                EnrollmentCodec.decode(code, secret, System.currentTimeMillis() / 1000L);
        if (!decoded.isOk()) {
            return decodeMessage(decoded.getError());
        }
        try {
            EnrollmentRecord record = EnrollmentRecord.from(decoded.getPayload());
            AppServices services = AppServices.get(app);
            services.enrollment().enroll(record, decoded.getPayload().getKey());
            services.refreshEnrollment();
            return 0;
        } catch (EnrollmentManager.EnrollmentException e) {
            return failureMessage(e.getFailure());
        } catch (IllegalArgumentException e) {
            return R.string.enroll_err_field;
        } catch (RuntimeException e) {
            return R.string.enroll_err_other;
        }
    }

    static int decodeMessage(EnrollmentCodec.DecodeResult.Error error) {
        switch (error) {
            case MALFORMED:
                return R.string.enroll_err_malformed;
            case UNSUPPORTED_VERSION:
                return R.string.enroll_err_version;
            case BAD_PIN_OR_TAMPERED:
                return R.string.enroll_err_secret;
            case EXPIRED:
                return R.string.enroll_err_expired;
            case BAD_ROLE:
            case BAD_FIELD:
                return R.string.enroll_err_field;
            default:
                return R.string.enroll_err_other;
        }
    }

    static int failureMessage(EnrollmentManager.Failure failure) {
        switch (failure) {
            case NETWORK_MISMATCH:
                return R.string.enroll_err_network_mismatch;
            case KEY_REJECTED:
                return R.string.enroll_err_key;
            case STORAGE:
                return R.string.enroll_err_storage;
            default:
                return R.string.enroll_err_other;
        }
    }

    private int resolveColor(int attr) {
        android.util.TypedValue value = new android.util.TypedValue();
        requireContext().getTheme().resolveAttribute(attr, value, true);
        return value.data;
    }
}
