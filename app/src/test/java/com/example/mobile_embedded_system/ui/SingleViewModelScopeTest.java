package com.example.mobile_embedded_system.ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Регрессия отчёта тестов (Р-01, Р-07): карта создавала собственный TelemetryViewModel, и у неё
 * были свои сеть, иерархия, транспорты и второй генератор. Все экраны обязаны брать ViewModel
 * из области activity. Проверка читает исходники ui/: на JVM без Android другого способа
 * увидеть область ViewModelProvider нет.
 */
public class SingleViewModelScopeTest {

    private static final Pattern PROVIDER = Pattern.compile("new\\s+ViewModelProvider\\((.+?)\\)\\s*\\.get");

    private static File uiSourceDir() {
        String rel = "src/main/java/com/example/mobile_embedded_system/ui";
        for (String base : new String[]{"", "app/", "mobile_app/app/"}) {
            File dir = new File(base + rel);
            if (dir.isDirectory()) {
                return dir;
            }
        }
        throw new IllegalStateException("Не найден каталог исходников ui/ от " + new File("").getAbsolutePath());
    }

    private static List<String> providerScopes(File source) throws IOException {
        String text = new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8);
        List<String> scopes = new ArrayList<>();
        Matcher m = PROVIDER.matcher(text);
        while (m.find()) {
            scopes.add(m.group(1).trim());
        }
        return scopes;
    }

    @Test
    public void everyScreenTakesTheViewModelFromTheActivity() throws IOException {
        File[] files = uiSourceDir().listFiles((dir, name) -> name.endsWith(".java"));
        boolean anyProviderSeen = false;
        for (File file : files) {
            for (String scope : providerScopes(file)) {
                anyProviderSeen = true;
                assertTrue(file.getName() + ": ViewModelProvider(" + scope + ") создаёт второй экземпляр, нужен requireActivity()",
                        scope.startsWith("requireActivity()") || scope.startsWith("this") && file.getName().endsWith("Activity.java"));
            }
        }
        assertTrue("не нашли ни одного ViewModelProvider: тест устарел", anyProviderSeen);
    }

    @Test
    public void mapFragmentSharesTheActivityViewModel() throws IOException {
        List<String> scopes = providerScopes(new File(uiSourceDir(), "MapFragment.java"));
        assertFalse(scopes.isEmpty());
        for (String scope : scopes) {
            assertTrue(scope, scope.startsWith("requireActivity()"));
        }
    }

    /**
     * Режим связи живёт в ViewModel (LiveData). Фрагмент не должен заводить свой флаг: проверка по
     * рефлексии, а не по тексту исходника, поэтому переименование поля её не обходит. Булевы поля
     * фрагмента перечислены явно; новое булево поле заставит осознанно решить, не режим ли это связи.
     */
    @Test
    public void mapFragmentHasNoFieldHoldingLinkMode() {
        Set<String> allowedBooleans = new HashSet<>(Arrays.asList("isExporting", "isTrackUp", "stalenessActive"));
        for (Field f : MapFragment.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            Class<?> type = f.getType();
            assertFalse(f.getName() + ": режим связи хранит ViewModel, не фрагмент",
                    type == TelemetryViewModel.LinkMode.class || type == TelemetryViewModel.ConnectionState.class);
            if (type == boolean.class || type == Boolean.class) {
                assertTrue(f.getName() + ": новое булево поле MapFragment; если это режим связи, он должен жить в ViewModel",
                        allowedBooleans.contains(f.getName()));
            }
        }
    }
}
