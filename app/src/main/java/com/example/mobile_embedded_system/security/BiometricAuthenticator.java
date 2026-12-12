package com.example.mobile_embedded_system.security;

import android.content.Context;

import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.FragmentActivity;

import com.example.mobile_embedded_system.R;
import com.example.mobile_embedded_system.security.AppLockPolicy.Capability;

/**
 * Системная аутентификация владельца телефона: отпечаток или экранная блокировка
 * ({@code BIOMETRIC_WEAK | DEVICE_CREDENTIAL}, единственная связка, допустимая на API 26+ вместе с PIN).
 * Экземпляр живёт дольше Activity, поэтому активность подставляется {@link #attach} в onCreate и снимается
 * {@link #detach} в onDestroy; пока её нет, запрос считается неудавшимся.
 */
public final class BiometricAuthenticator implements LockAuthenticator {

    private static final int AUTHENTICATORS =
            BiometricManager.Authenticators.BIOMETRIC_WEAK | BiometricManager.Authenticators.DEVICE_CREDENTIAL;

    private final Context appContext;
    private FragmentActivity activity;

    public BiometricAuthenticator(Context context) {
        Context app = context.getApplicationContext();
        this.appContext = app != null ? app : context;
    }

    public void attach(FragmentActivity activity) {
        this.activity = activity;
    }

    public void detach(FragmentActivity activity) {
        if (this.activity == activity) {
            this.activity = null;
        }
    }

    @Override
    public Capability capability() {
        switch (BiometricManager.from(appContext).canAuthenticate(AUTHENTICATORS)) {
            case BiometricManager.BIOMETRIC_SUCCESS:
                return Capability.AVAILABLE;
            case BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED:
                return Capability.NONE_ENROLLED;
            default:
                return Capability.UNAVAILABLE;
        }
    }

    @Override
    public void authenticate(Callback callback) {
        FragmentActivity host = activity;
        if (host == null) {
            callback.onFailure(true);
            return;
        }
        BiometricPrompt prompt = new BiometricPrompt(host, ContextCompat.getMainExecutor(host),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                        callback.onSuccess();
                    }

                    @Override
                    public void onAuthenticationError(int errorCode, CharSequence errString) {
                        boolean canceled = errorCode == BiometricPrompt.ERROR_USER_CANCELED
                                || errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON
                                || errorCode == BiometricPrompt.ERROR_CANCELED;
                        callback.onFailure(canceled);
                    }
                    // onAuthenticationFailed (одна неудачная попытка) не завершает запрос: окно остаётся.
                });
        BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                .setTitle(host.getString(R.string.biometric_title))
                .setSubtitle(host.getString(R.string.biometric_subtitle))
                .setAllowedAuthenticators(AUTHENTICATORS)
                .setConfirmationRequired(false)
                .build();
        prompt.authenticate(info);
    }
}
