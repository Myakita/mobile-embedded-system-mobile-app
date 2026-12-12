package com.example.mobile_embedded_system;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.widget.TextView;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.enroll.EnrollmentPayload;
import com.example.mobile_embedded_system.enroll.EnrollmentRecord;
import com.example.mobile_embedded_system.enroll.Role;
import com.example.mobile_embedded_system.security.CryptoAlgorithm;
import com.example.mobile_embedded_system.ui.TelemetryViewModel;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Smoke checks for navigation and the built-in telemetry simulator of an enrolled COMMANDER (user 1001, network
 * mesh-a). The app is closed until it is enrolled, so the test enrolls first. Run it on a device or emulator
 * WITHOUT a screen lock: a lock would put the system authentication prompt in front of the app.
 */
@RunWith(AndroidJUnit4.class)
public class MainActivitySmokeTest {

    private ActivityScenario<MainActivity> scenario;

    private static final class RuleCompat {
        private final ActivityScenario<MainActivity> scenario;

        RuleCompat(ActivityScenario<MainActivity> scenario) {
            this.scenario = scenario;
        }

        ActivityScenario<MainActivity> getScenario() {
            return scenario;
        }
    }

    private RuleCompat activityRule;

    @Before
    public void enrollCommanderAndLaunch() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AppServices services = AppServices.get(context);
        byte[] key = new byte[16];
        Arrays.fill(key, (byte) 7);
        EnrollmentPayload payload = EnrollmentPayload.builder()
                .networkId("mesh-a")
                .role(Role.COMMANDER)
                .userId(1001L)
                .serial("99881100")
                .rootTopic("mesh-a")
                .hierarchyPath("BN1/CO2/PL3/SQ1")
                .keyId(1L)
                .keyAlgorithm(CryptoAlgorithm.AES_128_GCM)
                .key(key.clone())
                .brokerHost("localhost")
                .brokerPort(8883)
                .caPem("-----BEGIN CERTIFICATE-----".getBytes(StandardCharsets.US_ASCII))
                .notAfterEpochSec(System.currentTimeMillis() / 1000L + 1800L)
                .nonce(new byte[16])
                .build();
        services.enrollment().enroll(EnrollmentRecord.from(payload), key);
        services.refreshEnrollment();
        scenario = ActivityScenario.launch(MainActivity.class);
        activityRule = new RuleCompat(scenario);
        // Прогрев хранилища и ворота идут в фоне: ждём, пока откроются вкладки.
        waitUntilDisplayed(R.id.bottom_navigation);
        addSoldiersUnderOwner(1002L, 1003L);
    }

    /** Командир сам добавляет бойцов в дерево (демо-бойцов у подключённого владельца нет). Идемпотентно. */
    private void addSoldiersUnderOwner(long... userIds) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000L;
        AtomicReference<Boolean> done = new AtomicReference<>(false);
        while (!done.get() && System.currentTimeMillis() < deadline) {
            scenario.onActivity(activity -> {
                com.example.mobile_embedded_system.domain.UnitHierarchyManager hierarchy =
                        new ViewModelProvider(activity).get(TelemetryViewModel.class).getHierarchyManager();
                com.example.mobile_embedded_system.domain.HierarchyNode owner = hierarchy.findNodeByUserId(1001L);
                if (owner == null) {
                    return; // дерево ещё грузится из БД
                }
                for (long userId : userIds) {
                    if (hierarchy.findNodeByUserId(userId) == null) {
                        hierarchy.addNode("Боец [" + userId + "]",
                                com.example.mobile_embedded_system.domain.HierarchyNode.NodeType.SOLDIER,
                                owner.getId(), userId);
                    }
                }
                done.set(true);
            });
            if (!done.get()) {
                Thread.sleep(200L);
            }
        }
        assertTrue("Дерево командира не загрузилось", done.get());
    }

    @After
    public void closeActivity() {
        if (scenario != null) {
            scenario.close();
        }
    }

    private static void waitUntilDisplayed(int viewId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000L;
        AssertionError last = null;
        while (System.currentTimeMillis() < deadline) {
            try {
                onView(withId(viewId)).check(matches(isDisplayed()));
                return;
            } catch (AssertionError | RuntimeException e) {
                if (e instanceof AssertionError) {
                    last = (AssertionError) e;
                }
                Thread.sleep(200L);
            }
        }
        throw last != null ? last : new AssertionError("view " + viewId + " not displayed");
    }

    @Test
    public void launchAndNavigateThroughAllTabs() throws InterruptedException {
        onView(withId(R.id.bottom_navigation)).check(matches(isDisplayed()));
        waitUntilDisplayed(R.id.mapView);

        selectTab(R.id.usersFragment, R.id.recyclerUsers);
        selectTab(R.id.hierarchyFragment, R.id.recyclerHierarchy);
        selectTab(R.id.devicesFragment, R.id.btnRegisterDevice);
        selectTab(R.id.settingsFragment, R.id.textMqttStatusBadge);
        selectTab(R.id.mapFragment, R.id.mapView);
    }

    @Test
    public void usersScreenShowsSimulatedVitals() throws InterruptedException {
        selectTab(R.id.usersFragment, R.id.recyclerUsers);
        onView(withId(R.id.textUserCountSummary))
                .check(matches(withText("3 ИЗ 3 ЧЕЛ.")));

        // Observe the same activity-scoped state as UsersFragment. This waits for
        // actual simulator output without relying on a broker or a fixed sleep.
        CountDownLatch telemetryReady = new CountDownLatch(1);
        AtomicReference<LiveData<TelemetryEntity>> latestRef = new AtomicReference<>();
        AtomicReference<Observer<TelemetryEntity>> observerRef = new AtomicReference<>();
        activityRule.getScenario().onActivity(activity -> {
            TelemetryViewModel viewModel = new ViewModelProvider(activity)
                    .get(TelemetryViewModel.class);
            LiveData<TelemetryEntity> latest = viewModel.getLatestTelemetry(1001L);
            Observer<TelemetryEntity> observer = entity -> {
                if (entity != null) {
                    telemetryReady.countDown();
                }
            };
            latestRef.set(latest);
            observerRef.set(observer);
            latest.observeForever(observer);
        });

        try {
            assertTrue("No mock telemetry received within 10 seconds",
                    telemetryReady.await(10, TimeUnit.SECONDS));
        } finally {
            activityRule.getScenario().onActivity(activity -> {
                LiveData<TelemetryEntity> latest = latestRef.get();
                Observer<TelemetryEntity> observer = observerRef.get();
                if (latest != null && observer != null) {
                    latest.removeObserver(observer);
                }
            });
        }

        onView(withId(R.id.recyclerUsers)).check((view, noViewFound) -> {
            if (noViewFound != null) {
                throw noViewFound;
            }
            RecyclerView users = (RecyclerView) view;
            assertNotNull(users.getAdapter());
            assertEquals(3, users.getAdapter().getItemCount());

            boolean vitalsVisible = false;
            for (int i = 0; i < users.getChildCount(); i++) {
                View row = users.getChildAt(i);
                TextView vitals = row.findViewById(R.id.textUserVitals);
                if (vitals != null && vitals.getText().toString().contains("уд/мин")
                        && vitals.getText().toString().contains("°C")) {
                    vitalsVisible = true;
                    break;
                }
            }
            assertTrue("No simulated vital signs are visible in the users list", vitalsVisible);
        });
    }

    private void selectTab(int tabId, int screenViewId) {
        onView(withId(tabId)).perform(click());
        onView(withId(screenViewId)).check(matches(isDisplayed()));
    }
}
