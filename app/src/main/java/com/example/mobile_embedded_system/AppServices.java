package com.example.mobile_embedded_system;

import android.content.Context;

import com.example.mobile_embedded_system.data.local.AppDatabase;
import com.example.mobile_embedded_system.data.local.RoomSequenceStore;
import com.example.mobile_embedded_system.domain.orders.CommandSequencer;
import com.example.mobile_embedded_system.domain.orders.ReplayGuard;
import com.example.mobile_embedded_system.domain.orders.SequenceStore;
import com.example.mobile_embedded_system.domain.UnitHierarchyManager;
import com.example.mobile_embedded_system.enroll.EnrollmentIssuer;
import com.example.mobile_embedded_system.enroll.EnrollmentManager;
import com.example.mobile_embedded_system.enroll.EnrollmentRecord;
import com.example.mobile_embedded_system.enroll.EnrollmentWipeTokens;
import com.example.mobile_embedded_system.enroll.WipeTokens;
import com.example.mobile_embedded_system.security.KeyBackend;
import com.example.mobile_embedded_system.security.KeyStoreManager;
import com.example.mobile_embedded_system.security.NetworkKeyStore;
import com.example.mobile_embedded_system.security.PrefsKeyBlobStore;
import com.example.mobile_embedded_system.security.WipeSecretStore;

/**
 * Общие службы безопасности приложения: БД, хранилище ключей сетей, enrollment и счётчики приказов. Один
 * экземпляр на процесс; после стирания данных {@link #reset()} забывает его, и следующий вызов строит новый.
 *
 * <p>Первое {@link #get} открывает зашифрованную БД и обращается к Keystore, поэтому на главном потоке его
 * вызывать нельзя (прогрев делает {@code MainActivity} в фоне). Если ключ-обёртка БД потерян, бросается
 * {@link IllegalStateException}: единственный выход — {@code WipeManager}.
 */
public final class AppServices {

    private static final Object LOCK = new Object();
    private static volatile AppServices instance;
    /** Привязка к бойцу без проверки: только debug-стенд, выставляется провижинингом. В release всегда false. */
    private static volatile boolean standLenientBinding;

    private final NetworkKeyStore networkKeys;
    private final KeyStoreManager keyStoreManager;
    private final SequenceStore sequences;
    private final EnrollmentManager enrollment;
    private final CommandSequencer commandSequencer;
    private final ReplayGuard replayGuard;
    private final WipeTokens wipeTokens;
    /** Снимок текущего подключения: ViewModel строится на главном потоке и читать Room не может. */
    private volatile EnrollmentRecord enrollmentSnapshot;

    AppServices(NetworkKeyStore networkKeys, SequenceStore sequences, EnrollmentManager enrollment) {
        this(networkKeys, sequences, enrollment, NO_WIPE_TOKENS);
    }

    AppServices(NetworkKeyStore networkKeys, SequenceStore sequences, EnrollmentManager enrollment,
                WipeTokens wipeTokens) {
        this.wipeTokens = wipeTokens;
        this.networkKeys = networkKeys;
        this.keyStoreManager = new KeyStoreManager(networkKeys);
        this.sequences = sequences;
        this.enrollment = enrollment;
        this.commandSequencer = new CommandSequencer(sequences);
        this.replayGuard = new ReplayGuard(sequences, System::currentTimeMillis);
    }

    /** Служебные объекты для тестов и подмены: те же связи, что у боевых. */
    public static AppServices forTesting(NetworkKeyStore networkKeys, SequenceStore sequences,
                                         EnrollmentManager enrollment) {
        return new AppServices(networkKeys, sequences, enrollment);
    }

    /** То же с заданными токенами стирания (без них {@link #getWipeTokens()} не принимает и не выдаёт ни одного). */
    public static AppServices forTesting(NetworkKeyStore networkKeys, SequenceStore sequences,
                                         EnrollmentManager enrollment, WipeTokens wipeTokens) {
        return new AppServices(networkKeys, sequences, enrollment, wipeTokens);
    }

    /** Токенов нет: {@code verify} всегда false, {@code tokenFor} всегда 0. Для тестов и сборок без хранилища. */
    private static final WipeTokens NO_WIPE_TOKENS = new WipeTokens() {
        @Override
        public boolean verify(long presented) {
            return false;
        }

        @Override
        public long tokenFor(long serial) {
            return 0L;
        }
    };

    public static AppServices get(Context context) {
        AppServices current = instance;
        if (current == null) {
            synchronized (LOCK) {
                current = instance;
                if (current == null) {
                    current = build(context.getApplicationContext());
                    instance = current;
                }
            }
        }
        return current;
    }

    /** @return true, если службы уже построены (БД открыта): тогда {@link #get} не блокирует поток. */
    public static boolean isReady() {
        return instance != null;
    }

    /** Забывает экземпляр (после стирания данных, когда БД закрыта и файлы удалены). */
    public static void reset() {
        synchronized (LOCK) {
            instance = null;
        }
    }

    /** Подмена экземпляра в инструментальных тестах. */
    public static void install(AppServices services) {
        synchronized (LOCK) {
            instance = services;
        }
    }

    private static AppServices build(Context app) {
        AppDatabase db = AppDatabase.getInstance(app);
        KeyBackend backend = new KeyBackend.AndroidKeyBackend();
        NetworkKeyStore keys = new NetworkKeyStore(backend, new PrefsKeyBlobStore(app));
        // Токен стирания, commanderWipeKey и отложенный состав: свой файл настроек, но тот же ключ-обёртка,
        // поэтому NetworkKeyStore.clear() при стирании делает и их нечитаемыми.
        WipeSecretStore wipeSecrets = new WipeSecretStore(backend, new PrefsKeyBlobStore(app, WipeSecretStore.PREFS_NAME));
        RoomSequenceStore store = new RoomSequenceStore(db.seqDao());
        EnrollmentManager manager = new EnrollmentManager(db.enrollmentDao(), keys, store,
                System::currentTimeMillis, wipeSecrets);
        AppServices services = new AppServices(keys, store, manager, new EnrollmentWipeTokens(wipeSecrets));
        services.refreshEnrollment();
        return services;
    }

    public static boolean isStandLenientBinding() {
        return standLenientBinding;
    }

    public static void setStandLenientBinding(boolean lenient) {
        standLenientBinding = lenient;
    }

    public NetworkKeyStore networkKeys() {
        return networkKeys;
    }

    public KeyStoreManager keyStoreManager() {
        return keyStoreManager;
    }

    public SequenceStore sequences() {
        return sequences;
    }

    public EnrollmentManager enrollment() {
        return enrollment;
    }

    /**
     * Подключение, каким оно было при последнем {@link #refreshEnrollment()} (null: не подключено). Читается без
     * обращения к БД, поэтому годится для главного потока.
     */
    public EnrollmentRecord enrollmentSnapshot() {
        return enrollmentSnapshot;
    }

    /** Перечитывает подключение из БД. Не на главном потоке; вызывать после enroll и после снятия подключения. */
    public void refreshEnrollment() {
        enrollmentSnapshot = enrollment.current();
    }

    /**
     * Токены удалённого стирания: {@code verify} на стороне бойца, {@code tokenFor} на стороне командира. Ходят в
     * хранилище и Keystore, поэтому не с главного потока.
     */
    public WipeTokens getWipeTokens() {
        return wipeTokens;
    }

    /**
     * Выпускающий коды подключения для этого командира. Менеджер иерархии отдаёт ViewModel
     * ({@code TelemetryViewModel.getHierarchyManager()}), {@code serials} может быть null.
     */
    public EnrollmentIssuer enrollmentIssuer(UnitHierarchyManager hierarchy, EnrollmentIssuer.SerialLookup serials) {
        return new EnrollmentIssuer(enrollment, networkKeys, wipeTokens, hierarchy, serials);
    }

    public CommandSequencer commandSequencer() {
        return commandSequencer;
    }

    public ReplayGuard replayGuard() {
        return replayGuard;
    }
}
