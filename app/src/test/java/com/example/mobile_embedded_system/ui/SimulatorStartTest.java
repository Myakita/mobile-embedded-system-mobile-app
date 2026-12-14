package com.example.mobile_embedded_system.ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Регрессия приёмки rc2, Р-12 (D-1): конструктор TelemetryViewModel запускал имитатор до выбора связи, пока
 * экран PIN и карта ещё грузились. Имитатор писал в записи реальных участников, и после перезапуска карточка
 * показывала его данные вместо последнего принятого кадра. Запуск имитатора и MQTT стенда решает карта
 * (LinkModePolicy.initialLink). Проверка читает исходники: ViewModel на JVM без Android не создать.
 */
public class SimulatorStartTest {

    private static String source(String name) throws IOException {
        String rel = "src/main/java/com/example/mobile_embedded_system/ui/" + name;
        for (String base : new String[]{"", "app/", "mobile_app/app/"}) {
            File file = new File(base + rel);
            if (file.isFile()) {
                return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Не найден " + rel + " от " + new File("").getAbsolutePath());
    }

    @Test
    public void viewModelConstructorDoesNotStartTheSimulator() throws IOException {
        String text = source("TelemetryViewModel.java");
        int start = text.indexOf("public TelemetryViewModel(@NonNull Application application)");
        int end = text.indexOf("Связывает транспорты, иерархию и права с подключением");
        assertTrue("конструктор не найден", start >= 0 && end > start);
        String constructor = text.substring(start, end);
        assertFalse("конструктор запускает имитатор: он пишет в записи реальных участников до выбора связи",
                constructor.contains("startMockMode()") || constructor.contains("mockGenerator.start()"));
    }

    @Test
    public void mapChoosesTheInitialLinkOnce() throws IOException {
        String text = source("MapFragment.java");
        assertTrue(text.contains("viewModel.claimInitialLink()"));
        assertTrue(text.contains("LinkModePolicy.initialLink("));
    }
}
