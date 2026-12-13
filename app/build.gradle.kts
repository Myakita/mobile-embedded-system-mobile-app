plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.example.mobile_embedded_system"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.mobile_embedded_system"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
            all {
                it.systemProperty("protocolVectors", rootProject.file("protocol/vectors").absolutePath)
            }
        }
    }

    sourceSets {
        getByName("androidTest") {
            assets.srcDir(rootProject.file("protocol/vectors/envelope"))
        }
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        viewBinding = true
    }
    lint {
        // Литералы в макетах переносим в strings.xml по мере правок. Уровень error сломал бы сборку:
        // часть макетов (fragment_map, fragment_device_config, ...) ещё не переведена на @string.
        warning += "HardcodedText"
    }
}

dependencies {
    implementation(libs.activity.ktx)
    implementation(libs.appcompat)
    implementation(libs.constraintlayout)
    implementation(libs.material)
    testImplementation(libs.junit)
    // Настоящая SQLite на JVM: тест миграций исполняет реальный SQL, а не сверяет строки
    testImplementation(libs.sqlite.jdbc)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.ext.junit)
    // Room Database
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    annotationProcessor("androidx.room:room-compiler:$roomVersion")
    // MapLibre
    implementation("org.maplibre.gl:android-sdk:11.5.1")
    // Lifecycle & MVVM
    implementation("androidx.lifecycle:lifecycle-viewmodel:2.8.4")
    implementation("androidx.lifecycle:lifecycle-livedata:2.8.4")
    // Navigation
    val navVersion = "2.8.4"
    implementation("androidx.navigation:navigation-fragment:$navVersion")
    implementation("androidx.navigation:navigation-ui:$navVersion")
    // Тестирование LiveData / Architecture Components на JVM
    testImplementation("androidx.arch.core:core-testing:2.2.0")
    // Сетевой транспорт телеметрии MQTT (ТЗ §4.1, §14)
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
    // Биометрическая разблокировка приложения
    implementation("androidx.biometric:biometric:1.1.0")
    // Шифрованная БД: SQLCipher как SupportSQLiteOpenHelper.Factory для Room.
    // @aar не тянет транзитивные зависимости, поэтому androidx.sqlite подключён явно
    // (2.4.0 — та же версия, что у Room 2.6.1).
    implementation("net.zetetic:sqlcipher-android:4.6.1@aar")
    implementation("androidx.sqlite:sqlite:2.4.0")
    // QR кода подключения: показ (core) и считывание камерой на экране подключения (embedded).
    // minSdk 26: desugaring для zxing core 3.5.x не нужен.
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0") { isTransitive = false }
}