package com.example.mobile_embedded_system.security;

import com.example.mobile_embedded_system.security.AppLockPolicy.Capability;

/**
 * Шов между {@link AppLockController} и системной аутентификацией. Контроллер ничего не знает об
 * Activity и BiometricPrompt, поэтому проверяется на JVM с подставным аутентификатором.
 *
 * <p>Реализация на BiometricPrompt в этот пакет не входит: ей нужна Activity. Её даёт P10a как
 * {@code BiometricAuthenticator} на {@code androidx.biometric} с
 * {@code BIOMETRIC_WEAK | DEVICE_CREDENTIAL} (единственная комбинация authenticators, допустимая
 * на API 26+ вместе с PIN/паролем устройства). Её {@link #capability()} сводит результат
 * {@code BiometricManager.canAuthenticate} к {@link Capability}: {@code BIOMETRIC_SUCCESS} →
 * AVAILABLE, {@code BIOMETRIC_ERROR_NONE_ENROLLED} → NONE_ENROLLED, остальное → UNAVAILABLE.
 *
 * <p>Методы вызываются из главного потока, колбэк тоже должен прийти в главном потоке.
 */
public interface LockAuthenticator {

    /** Результат запроса аутентификации. Каждый запрос завершается ровно одним вызовом. */
    interface Callback {
        void onSuccess();

        /** @param canceled {@code true}, если пользователь сам закрыл запрос */
        void onFailure(boolean canceled);
    }

    /** Текущая возможность устройства; спрашивается перед каждым решением о замке. */
    Capability capability();

    /** Показывает системный запрос; результат приходит в {@code callback}. */
    void authenticate(Callback callback);
}
