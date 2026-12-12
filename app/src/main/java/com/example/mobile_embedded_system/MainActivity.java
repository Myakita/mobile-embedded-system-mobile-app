package com.example.mobile_embedded_system;

import android.content.pm.ApplicationInfo;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavController;
import androidx.navigation.NavDestination;
import androidx.navigation.NavOptions;
import androidx.navigation.fragment.NavHostFragment;
import androidx.navigation.ui.NavigationUI;

import com.example.mobile_embedded_system.enroll.EnrollmentCodeInput;
import com.example.mobile_embedded_system.enroll.EnrollmentRecord;
import com.example.mobile_embedded_system.enroll.Permissions;
import com.example.mobile_embedded_system.enroll.Role;
import com.example.mobile_embedded_system.enroll.StandProvisioner;
import com.example.mobile_embedded_system.security.AndroidWipeTargets;
import com.example.mobile_embedded_system.security.AppLock;
import com.example.mobile_embedded_system.security.AppLockController;
import com.example.mobile_embedded_system.security.BiometricAuthenticator;
import com.example.mobile_embedded_system.security.KeyBackend;
import com.example.mobile_embedded_system.security.NetworkKeyStore;
import com.example.mobile_embedded_system.security.PrefsKeyBlobStore;
import com.example.mobile_embedded_system.security.WipeManager;
import com.example.mobile_embedded_system.ui.TelemetryViewModel;
import com.example.mobile_embedded_system.ui.ThemeManager;
import com.google.android.material.bottomnavigation.BottomNavigationView;

import org.maplibre.android.MapLibre;

import java.util.Collections;

/**
 * Оболочка и ворота приложения. Ни один экран с ViewModel не создаётся, пока не пройдены три шага:
 * прогрев защищённого хранилища (в фоне), разблокировка владельцем телефона и подключение к сети (enrollment).
 * До этого всё закрыто {@code gate_overlay}; навигация стоит на пустом {@code gateFragment}.
 * В release окно помечено FLAG_SECURE: скриншоты и миниатюра в списке приложений чёрные.
 */
public class MainActivity extends AppCompatActivity {

    /** Провижининг стенда читает файлы один раз на процесс, а не на каждое пересоздание Activity. */
    private static boolean standProvisionChecked;

    private AppLockController lock;
    private BiometricAuthenticator authenticator;
    private NavController navController;
    private BottomNavigationView bottomNav;
    private View gateOverlay;
    private TextView gateMessage;
    private TextView gateAction;
    private boolean warm;
    private boolean warming;
    private int shownMenuRes = R.menu.bottom_nav_menu;
    /** ViewModel, на события которой уже подписаны (удалённое стирание, состав из кода): повторно не подписываемся. */
    private TelemetryViewModel observedViewModel;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // Стиль темы ставится до super.onCreate: все макеты и фрагменты создаются уже в цветах
        // выбранной темы (ДЕНЬ / ПРИБОР / МАСКИРОВКА). Night-режим уже выставил UnitMonitorApp.
        ThemeManager.applyBeforeCreate(this);
        super.onCreate(savedInstanceState);
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0) {
            getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        }
        MapLibre.getInstance(this);

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);

        setContentView(R.layout.activity_main);
        ThemeManager.applySystemBars(this);
        offerEnrollmentLink(getIntent());

        View rootView = findViewById(R.id.main_root);
        if (rootView != null) {
            ViewCompat.setOnApplyWindowInsetsListener(rootView, (v, insets) -> {
                int statusBarHeight = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top;
                int navBarHeight = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
                v.setPadding(0, statusBarHeight, 0, navBarHeight);
                return insets;
            });
        }

        gateOverlay = findViewById(R.id.gate_overlay);
        gateMessage = findViewById(R.id.gate_message);
        gateAction = findViewById(R.id.gate_action);
        bottomNav = findViewById(R.id.bottom_navigation);
        bottomNav.setVisibility(View.GONE);
        showGate(R.string.gate_loading, 0, null);

        authenticator = AppLock.authenticator(this);
        authenticator.attach(this);
        lock = AppLock.controller(this);

        NavHostFragment navHostFragment = (NavHostFragment) getSupportFragmentManager()
                .findFragmentById(R.id.nav_host_fragment);
        if (navHostFragment != null) {
            navController = navHostFragment.getNavController();
            NavigationUI.setupWithNavController(bottomNav, navController);
            if (savedInstanceState != null && !AppServices.isReady()) {
                // Процесс пересоздан (или данные стёрты): восстановленный экран с ViewModel не нужен,
                // сначала ворота.
                navController.navigate(R.id.gateFragment, null,
                        new NavOptions.Builder().setPopUpTo(R.id.nav_graph, true).build());
            }
        }
        startWarmup();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (warm) {
            evaluateLock();
        }
    }

    @Override
    protected void onStop() {
        lock.onAppStopped();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        authenticator.detach(this);
        super.onDestroy();
    }

    // ---- Прогрев хранилища ----

    /** Открывает зашифрованную БД и Keystore вне главного потока; на стенде заодно применяет провижининг. */
    private void startWarmup() {
        if (AppServices.isReady() && standProvisionChecked) {
            warm = true;
            evaluateLock();
            return;
        }
        if (warming) {
            return;
        }
        warming = true;
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            try {
                AppServices services = AppServices.get(app);
                if (!standProvisionChecked) {
                    StandProvisioner.Result result = StandProvisioner.provisionIfPresent(app, services.enrollment());
                    if (result.getStatus() == StandProvisioner.Status.PROVISIONED) {
                        services.refreshEnrollment();
                    }
                    AppServices.setStandLenientBinding(result.isLenientBinding());
                    standProvisionChecked = true;
                }
                runOnUiThread(this::onWarm);
            } catch (RuntimeException e) {
                // Чаще всего потерян ключ-обёртка БД: данные не открыть, выход один: стереть.
                android.util.Log.e("MainActivity", "Хранилище не открывается: " + e.getMessage());
                runOnUiThread(this::onWarmFailed);
            }
        }, "warmup").start();
    }

    private void onWarm() {
        warming = false;
        warm = true;
        evaluateLock();
    }

    private void onWarmFailed() {
        warming = false;
        showGate(R.string.gate_storage_failed, R.string.gate_wipe, this::wipeWithoutServices);
    }

    /** Стирание, когда службы не открылись (ViewModel нет): ключи и файлы, без остановки транспортов. */
    private void wipeWithoutServices() {
        showGate(R.string.gate_wiping, 0, null);
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            NetworkKeyStore keys = new NetworkKeyStore(new KeyBackend.AndroidKeyBackend(), new PrefsKeyBlobStore(app));
            new WipeManager(new AndroidWipeTargets(app, Collections.<AndroidWipeTargets.TransportStopper>emptyList(), keys)).wipe();
            AppServices.reset();
            runOnUiThread(this::startWarmup);
        }, "wipe-no-services").start();
    }

    // ---- Замок ----

    private void evaluateLock() {
        if (lock.onAppStarted()) {
            showGate(R.string.gate_locked, R.string.gate_unlock, this::requestUnlock);
            requestUnlock();
        } else {
            proceed();
        }
    }

    private void requestUnlock() {
        lock.requestUnlock(new AppLockController.Listener() {
            @Override
            public void onUnlocked() {
                proceed();
            }

            @Override
            public void onDenied(boolean canceled) {
                showGate(R.string.gate_denied, R.string.gate_retry, MainActivity.this::requestUnlock);
            }

            @Override
            public void onBlocked() {
                showGate(R.string.gate_no_screen_lock, R.string.gate_retry, MainActivity.this::evaluateLock);
            }
        });
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        offerEnrollmentLink(intent);
    }

    /** Ссылка {@code mes://enroll?code=…} (adb или другое приложение): код уходит на экран подключения. */
    private static void offerEnrollmentLink(android.content.Intent intent) {
        if (intent == null || intent.getData() == null) {
            return;
        }
        String code = EnrollmentCodeInput.extract(intent.getData().toString());
        if (code != null) {
            EnrollmentCodeInput.offer(code);
        }
    }

    // ---- Вход в приложение ----

    /** Замок открыт, службы готовы: на подключение, если его нет, иначе на экраны роли. */
    private void proceed() {
        EnrollmentRecord record = AppServices.get(this).enrollmentSnapshot();
        if (record == null) {
            bottomNav.setVisibility(View.GONE);
            goTo(R.id.enrollmentFragment);
        } else {
            EnrollmentCodeInput.clear();
            configureNavigationFor(record.getRole());
            observeOrderEvents();
            bottomNav.setVisibility(View.VISIBLE);
            NavDestination current = navController.getCurrentDestination();
            if (current == null || current.getId() == R.id.gateFragment || current.getId() == R.id.enrollmentFragment) {
                goTo(R.id.mapFragment);
            }
        }
        hideGate();
    }

    /**
     * События ViewModel, которые не принадлежат ни одному экрану. Боец: данные стёрты по приказу командира
     * (то же, что после «Стереть всё»: назад к подключению). Командир: итог внесения состава из кода MES2.
     * ViewModel создаётся только после подключения, поэтому подписка здесь, а не в onCreate.
     */
    private void observeOrderEvents() {
        TelemetryViewModel viewModel = new ViewModelProvider(this).get(TelemetryViewModel.class);
        if (viewModel == observedViewModel) {
            return;
        }
        observedViewModel = viewModel;
        viewModel.getRemoteWipeDone().observe(this, report -> {
            if (report == null) {
                return;
            }
            String message = getString(R.string.wipe_remote_done);
            if (!report.allOk()) {
                message += " " + getString(R.string.wipe_partial, String.valueOf(report.failedSteps()));
            }
            Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show();
            onWiped();
        });
        viewModel.getRosterApplied().observe(this, line -> {
            if (line != null) {
                Toast.makeText(getApplicationContext(), line, Toast.LENGTH_LONG).show();
            }
        });
    }

    /** Вызывается экраном подключения после успешного enrollment. */
    public void onEnrolled() {
        proceed();
    }

    /**
     * Вызывается после полного стирания данных: ViewModel мертва, службы сброшены. Замок закрывается, хранилище
     * ViewModel очищается, Activity пересоздаётся и проходит ворота заново (дальше экран подключения).
     */
    public void onWiped() {
        lock.lockNow();
        getViewModelStore().clear();
        AppServices.reset();
        warm = false;
        recreate();
    }

    private void goTo(int destinationId) {
        NavDestination current = navController.getCurrentDestination();
        if (current != null && current.getId() == destinationId) {
            return;
        }
        navController.navigate(destinationId, null,
                new NavOptions.Builder().setPopUpTo(R.id.nav_graph, true).build());
    }

    /**
     * Вкладки по роли: командир видит карту, состав, иерархию, устройства и сеть; боец — карту, приказы и сеть.
     * Меню заменяется целиком (в BottomNavigationView не больше пяти пунктов, скрытые тоже считаются).
     */
    private void configureNavigationFor(Role role) {
        int menuRes = Permissions.canSeeUsersAndHierarchy(role) ? R.menu.bottom_nav_menu : R.menu.bottom_nav_menu_fighter;
        if (menuRes == shownMenuRes) {
            return;
        }
        shownMenuRes = menuRes;
        bottomNav.getMenu().clear();
        bottomNav.inflateMenu(menuRes);
    }

    // ---- Оверлей ----

    private void showGate(int messageRes, int actionRes, Runnable action) {
        gateOverlay.setVisibility(View.VISIBLE);
        gateMessage.setText(messageRes);
        if (actionRes == 0 || action == null) {
            gateAction.setVisibility(View.GONE);
            gateAction.setOnClickListener(null);
        } else {
            gateAction.setText(actionRes);
            gateAction.setVisibility(View.VISIBLE);
            gateAction.setOnClickListener(v -> action.run());
        }
    }

    private void hideGate() {
        gateOverlay.setVisibility(View.GONE);
    }
}
